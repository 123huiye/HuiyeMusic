package com.songguomusic.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as SystemAudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.os.HandlerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Media3 owns focus; also recover when a paused external app keeps its transient focus. */
@UnstableApi
internal class PlaybackInterruptionHandler(
    private val context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    initialSettings: PlaybackInterruptionSettings,
    private val onPendingChanged: (Boolean) -> Unit,
    private val resume: () -> Unit,
) : Player.Listener {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val gate = InterruptionResumeGate()
    private var settings = initialSettings
    private var watch: Job? = null
    private var receiverRegistered = false
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var generation = 0L
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) cancelResume()
        }
    }

    init { player.addListener(this) }

    fun updateSettings(value: PlaybackInterruptionSettings) {
        val old = settings
        settings = value
        if (!value.resumeAfterInterruption || value.allowConcurrentPlayback) cancelResume()
        if (old.allowConcurrentPlayback != value.allowConcurrentPlayback) {
            player.setAudioAttributes(player.audioAttributes, !value.allowConcurrentPlayback)
        }
        if (!value.resumeAfterInterruption &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
            player.pause()
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        Log.i("SongInterruption", "ready=$playWhenReady reason=$reason suppression=${player.playbackSuppressionReason}")
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS &&
            settings.resumeAfterInterruption && !settings.allowConcurrentPlayback && player.playerError == null) {
            watchInterruption()
        } else if (playWhenReady && isTransientlySuppressed()) {
            if (settings.resumeAfterInterruption && !settings.allowConcurrentPlayback) watchInterruption()
        } else {
            cancelResume()
        }
    }

    private fun isTransientlySuppressed() =
        player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS

    private fun watchInterruption() {
        if (gate.pending) return
        val id = player.currentMediaItem?.mediaId ?: return
        cancelResume()
        val request = generation
        gate.arm(id, SystemClock.elapsedRealtime())
        onPendingChanged(true)
        // No special permissions or package inspection. Poll only while this interruption is pending.
        ContextCompat.registerReceiver(context, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        // Wake on audio changes, with polling as a fallback for missing vendor callbacks.
        // Neither can execute if the OS freezes the process; expose background settings in UI.
        val changes = Channel<Unit>(Channel.CONFLATED)
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                if (request == generation) changes.trySend(Unit)
            }
        }
        playbackCallback = callback
        audioManager.registerAudioPlaybackCallback(callback, HandlerCompat.createAsync(Looper.getMainLooper()))
        watch = scope.launch {
            try {
                val startedAtMs = SystemClock.elapsedRealtime()
                var lastActivity: Pair<Boolean, Boolean>? = null
                while (gate.pending) {
                    // Bound watch duration (10 min) so switching permanently to another media app
                    // does not keep polling or pin the foreground service indefinitely.
                    if (SystemClock.elapsedRealtime() - startedAtMs >= MAX_INTERRUPTION_WATCH_MS) {
                        Log.i("SongInterruption", "interruption watch expired after ${MAX_INTERRUPTION_WATCH_MS}ms")
                        break
                    }
                    withTimeoutOrNull(250) { changes.receive() }
                    if ((player.playWhenReady && !isTransientlySuppressed()) || player.playerError != null ||
                        player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) break
                    // Filter out non-media/system sonification tracks so touch clicks or brief UI
                    // cues cannot indefinitely block interruption recovery.
                    val mediaActive = audioManager.activePlaybackConfigurations.any(::isInterruptingAudioConfig)
                    val communicationActive = audioManager.mode != AudioManager.MODE_NORMAL
                    val activity = mediaActive to communicationActive
                    if (activity != lastActivity) {
                        Log.i("SongInterruption", "activeAudio=${activity.first} communication=${activity.second}")
                        lastActivity = activity
                    }
                    val shouldResume = gate.sample(player.currentMediaItem?.mediaId, SystemClock.elapsedRealtime(),
                        activity.first, activity.second)
                    if (shouldResume) {
                        // One attempt only. Media3 requests focus before allowing audio output.
                        Log.i("SongInterruption", "quiet recovery; transient=${isTransientlySuppressed()}")
                        resume()
                        break
                    }
                }
            } finally {
                changes.close()
                if (request == generation) stopWatching()
            }
        }
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (isTransientlySuppressed()) {
            if (!settings.resumeAfterInterruption) player.pause()
            else if (player.playWhenReady && !settings.allowConcurrentPlayback) watchInterruption()
        } else if (player.playWhenReady) cancelResume()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { cancelResume() }
    override fun onPlayerError(error: PlaybackException) { cancelResume() }

    fun cancelResume() {
        generation++
        watch?.cancel()
        watch = null
        stopWatching()
    }

    private fun stopWatching() {
        gate.cancel()
        onPendingChanged(false)
        playbackCallback?.let(audioManager::unregisterAudioPlaybackCallback)
        playbackCallback = null
        if (receiverRegistered) {
            context.unregisterReceiver(noisyReceiver)
            receiverRegistered = false
        }
    }

    fun release() { cancelResume(); player.removeListener(this) }

    companion object {
        private const val MAX_INTERRUPTION_WATCH_MS = 10 * 60_000L

        private fun isInterruptingAudioConfig(config: AudioPlaybackConfiguration): Boolean =
            when (config.audioAttributes.usage) {
                SystemAudioAttributes.USAGE_MEDIA,
                SystemAudioAttributes.USAGE_GAME,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                SystemAudioAttributes.USAGE_ALARM,
                SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                SystemAudioAttributes.USAGE_ASSISTANT,
                SystemAudioAttributes.USAGE_UNKNOWN,
                -> true
                else -> false
            }
    }
}
