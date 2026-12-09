package com.songguomusic.app.player

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.os.Build
import androidx.media3.common.Player
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.player.listening.ListeningEventReducer
import com.songguomusic.app.player.listening.ListeningPlaybackState
import com.songguomusic.app.player.listening.ListeningTime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async

/** The first insertion seeds an empty queue; later insertions go after its current item. */
internal fun <T> playNextBatchInsertionOrder(items: List<T>, queueIsEmpty: Boolean): List<T> =
    if (queueIsEmpty && items.isNotEmpty()) listOf(items.first()) + items.drop(1).asReversed()
    else items.asReversed()

/** A system rating may only change the source-qualified item that is still actually playing. */
internal fun isCurrentSystemFavoriteRatingRequest(
    mediaId: String?, currentMediaId: String?, currentSongKey: String?, favoriteSongKey: String?,
): Boolean = currentSongKey != null && mediaId == currentSongKey &&
    currentMediaId == currentSongKey && favoriteSongKey == currentSongKey

internal enum class VisualPcmEncoding(val bytesPerSample: Int) { PCM_16(2), PCM_FLOAT(4) }

/** A byte anchor, not packet arrival, determines the PTS of each complete source frame. */
internal fun pcmTimeAtByte(anchorUs: Long, anchorByte: Long, byte: Long, frameBytes: Int, rate: Int): Long {
    if (anchorUs == Long.MIN_VALUE || anchorByte < 0 || byte < anchorByte || frameBytes <= 0 || rate <= 0) return Long.MIN_VALUE
    return anchorUs + (byte / frameBytes - anchorByte / frameBytes) * 1_000_000L / rate
}

/** Choose only the starting item; keep the displayed queue order and existing navigation policy. */
internal fun collectionPlaybackStartIndex(
    songCount: Int,
    currentMode: PlayMode,
    shuffleOverride: Boolean? = null,
    random: Random = Random.Default,
): Int? {
    if (songCount <= 0) return null
    val shuffle = shuffleOverride ?: (currentMode == PlayMode.SHUFFLE)
    return if (shuffle) random.nextInt(songCount) else 0
}

/** Handles the synchronous promotion path, which Media3's notification listener cannot catch. */
internal inline fun guardedPlaybackServiceStart(onRejected: () -> Unit, start: () -> Int): Int =
    try {
        start()
    } catch (error: IllegalStateException) {
        if (Build.VERSION.SDK_INT < 31 || error !is ForegroundServiceStartNotAllowedException) throw error
        onRejected()
        Service.START_NOT_STICKY
    }

/** The transport action stays available while a requested song is replacing or buffering. */
internal fun shouldMiniPlayPauseShowPause(
    pendingAutoStart: Boolean,
    playWhenReady: Boolean,
    playbackState: Int,
    hasMediaItem: Boolean,
    playbackSuppressed: Boolean,
    hasPlayerError: Boolean,
): Boolean = !playbackSuppressed && (pendingAutoStart || (
    playWhenReady && hasMediaItem && !hasPlayerError &&
        (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)
))

/** Versioned little-endian header length, UTF-8 metadata, then unchanged source PCM bytes. */
internal fun encodeEmilyPcmBinary(metadata: String, parts: List<ByteArray>): ByteArray {
    val header = metadata.toByteArray(Charsets.UTF_8)
    require(header.size <= 1_048_576)
    val size = parts.fold(4L + header.size) { total, bytes -> total + bytes.size }
    require(size <= 1_310_720L)
    return ByteArray(size.toInt()).also { output ->
        ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN).putInt(header.size).put(header)
        var at = 4 + header.size
        for (bytes in parts) { bytes.copyInto(output, at); at += bytes.size }
    }
}

/** PCM forwarding is independent of which native visual outputs are actually observed. */
internal enum class NativeAudioAnalysisMode { NONE, ENERGY_ONLY, FULL }

/** Complete feature subscribers need FFT/drums just as spectrum subscribers do. */
internal fun nativeAudioAnalysisMode(
    analysisEnabled: Boolean,
    energySubscribers: Int,
    featureSubscribers: Int,
    spectrumSubscribers: Int,
): NativeAudioAnalysisMode = when {
    !analysisEnabled -> NativeAudioAnalysisMode.NONE
    featureSubscribers > 0 || spectrumSubscribers > 0 -> NativeAudioAnalysisMode.FULL
    energySubscribers > 0 -> NativeAudioAnalysisMode.ENERGY_ONLY
    else -> NativeAudioAnalysisMode.NONE
}

/** Worker-owned bounded media-time queue. Decoded future audio must never animate early. */
internal class VisualPresentationQueue {
    private val frames = ArrayDeque<AudioVisualFrame>()
    val isEmpty: Boolean get() = frames.isEmpty()
    fun clear() = frames.clear()
    fun offer(frame: AudioVisualFrame) {
        if (frames.size == 384) frames.removeFirst()
        frames.addLast(frame)
    }
    fun takeDue(positionUs: Long): AudioVisualFrame? {
        var latest: AudioVisualFrame? = null
        while (frames.isNotEmpty() && frames.first().features.presentationTimeUs <= positionUs) {
            latest = frames.removeFirst()
        }
        // After an output discontinuity discard old visual events, do not replay them.
        return latest?.takeIf { positionUs - it.features.presentationTimeUs <= 180_000L }
    }
}

private const val LOCAL_WAKE_MEDIA_ID_PREFIX = "LOCAL:"
private const val LOCAL_WAKE_MEDIA_PATH_PREFIX = "/external/audio/media/"

/** Accept only the local track identity and MediaStore URI issued together by the song model. */
internal fun isLocalMediaStoreWakeItem(mediaId: String, scheme: String?, authority: String?, path: String?): Boolean {
    if (scheme != "content" || authority != "media" || path == null ||
        !path.startsWith(LOCAL_WAKE_MEDIA_PATH_PREFIX) || !mediaId.startsWith(LOCAL_WAKE_MEDIA_ID_PREFIX)) return false
    val pathIdStart = LOCAL_WAKE_MEDIA_PATH_PREFIX.length
    val idLength = path.length - pathIdStart
    return idLength > 0 && mediaId.length == LOCAL_WAKE_MEDIA_ID_PREFIX.length + idLength &&
        (pathIdStart until path.length).all { path[it] in '0'..'9' } &&
        mediaId.regionMatches(LOCAL_WAKE_MEDIA_ID_PREFIX.length, path, pathIdStart, idLength)
}

internal inline fun usesOnlyLocalPlaybackWakeSources(
    itemCount: Int,
    lazyOnlineQueue: Boolean,
    isLocalItem: (Int) -> Boolean,
): Boolean = !lazyOnlineQueue && itemCount > 0 && (0 until itemCount).all(isLocalItem)

/** Immutable worker-owned bytes. A native audio callback buffer must never be retained here. */
internal data class EmilyPcmChunk(
    val bytes: ByteArray, val bytePosition: Long, val generation: Long,
    val presentationUs: Long, val rate: Int, val channels: Int,
    val encoding: String, val capturedAtMs: Long,
)

/** Join only sample-aligned source bytes with the same exact integer presentation clock. */
internal fun canJoinEmilyPcmChunks(first: EmilyPcmChunk, joinedBytes: Int, next: EmilyPcmChunk): Boolean {
    if (first.generation != next.generation || first.rate != next.rate ||
        first.channels != next.channels || first.encoding != next.encoding ||
        first.rate <= 0 || first.channels !in 1..32 || joinedBytes <= 0) return false
    val sampleBytes = when (first.encoding) { "float32" -> 4; "pcm16" -> 2; else -> return false }
    val frameBytes = first.channels * sampleBytes
    if (first.bytePosition < 0 || first.bytePosition > Long.MAX_VALUE - joinedBytes ||
        first.bytePosition % frameBytes != 0L || joinedBytes % frameBytes != 0 ||
        next.bytes.size % frameBytes != 0 || next.bytePosition != first.bytePosition + joinedBytes ||
        first.presentationUs == Long.MIN_VALUE) return false
    val elapsedUs = (joinedBytes / frameBytes).toLong() * 1_000_000L / first.rate
    return first.presentationUs <= Long.MAX_VALUE - elapsedUs &&
        next.presentationUs == first.presentationUs + elapsedUs
}

internal data class PlayNextQueuePlan(
    val removalIndexesDescending: List<Int>,
    val currentIsTarget: Boolean,
)

/**
 * “下一首播放”在队列中只保留一份目标歌曲。
 *
 * 若目标正在播放，只移除它的其他副本；否则先移除全部旧位置，再由调用方把唯一一份
 * 插入当前歌曲之后。索引倒序返回，便于同步修改播放器和内存列表而不产生索引偏移。
 */
internal fun planPlayNextQueueMutation(
    queueStableKeys: List<String>,
    currentIndex: Int,
    targetStableKey: String,
): PlayNextQueuePlan {
    val currentIsTarget = queueStableKeys.getOrNull(currentIndex) == targetStableKey
    val removals = queueStableKeys.indices
        .reversed()
        .filter { index ->
            queueStableKeys[index] == targetStableKey && (!currentIsTarget || index != currentIndex)
        }
    return PlayNextQueuePlan(
        removalIndexesDescending = removals,
        currentIsTarget = currentIsTarget,
    )
}

/** Ledger sampling while audio runs is independent of whether a UI observes progress. */
internal object PlaybackClockCadence {
    const val PLAYING_INTERVAL_MS = 250L
    // Event-driven positionTickerWakeups wake the ticker immediately on any playback/session change;
    // backing off idle health polling avoids 1Hz background CPU wakeups when paused/idle.
    const val IDLE_HEALTH_INTERVAL_MS = 20_000L

    fun intervalMs(actuallyPlaying: Boolean, workPending: Boolean): Long =
        if (actuallyPlaying || workPending) PLAYING_INTERVAL_MS else IDLE_HEALTH_INTERVAL_MS

    fun shouldSample(state: ListeningPlaybackState, previous: ListeningPlaybackState?,
                     now: ListeningTime? = null, previousTime: ListeningTime? = null): Boolean =
        state.isActuallyPlaying || state != previous ||
            now != null && (previousTime == null || clockContextChanged(previousTime, now))

    private fun clockContextChanged(before: ListeningTime, now: ListeningTime): Boolean = runCatching {
        if (before.zoneId != now.zoneId) return@runCatching true
        val predicted = Math.addExact(before.epochMs, Math.subtractExact(now.monotonicMs, before.monotonicMs))
        val drift = Math.subtractExact(now.epochMs, predicted)
        if (drift > ListeningEventReducer.WALL_CLOCK_TOLERANCE_MS ||
            drift < -ListeningEventReducer.WALL_CLOCK_TOLERANCE_MS) return@runCatching true
        val zone = ZoneId.of(now.zoneId)
        zone.rules.getOffset(Instant.ofEpochMilli(before.epochMs)) != zone.rules.getOffset(Instant.ofEpochMilli(now.epochMs))
    }.getOrDefault(true)
}

/** Main-thread intents wait for the authoritative queue, never a display-only song preview. */
internal class StartupPlaybackActions {
    private var restoring = false
    private data class PendingAction(val startsPlayback: Boolean, val run: () -> Unit)
    private val pending = ArrayList<PendingAction>()

    fun begin() { restoring = true }

    fun defer(startsPlayback: Boolean = true, action: () -> Unit): Boolean {
        if (!restoring) return false
        pending.add(PendingAction(startsPlayback, action))
        return true
    }

    fun cancelPendingPlayback() { pending.removeAll { it.startsPlayback } }

    fun finish(): Boolean {
        restoring = false
        if (pending.isEmpty()) return false
        val actions = pending.toList()
        pending.clear()
        actions.forEach { it.run() }
        return true
    }

    fun abandon() {
        restoring = false
        pending.clear()
    }
}

/** Armed only by focus loss; silence can recover even a clip shorter than our sampling interval. */
internal class InterruptionResumeGate {
    private var mediaId: String? = null
    private var startedAt = 0L
    private var heardOtherMedia = false
    private var quietSince: Long? = null
    val pending: Boolean get() = mediaId != null

    fun arm(id: String, nowMs: Long) {
        mediaId = id
        startedAt = nowMs
        heardOtherMedia = false
        quietSince = null
    }

    fun cancel() { mediaId = null; quietSince = null; heardOtherMedia = false }

    fun sample(id: String?, nowMs: Long, musicActive: Boolean, communicationActive: Boolean): Boolean {
        if (!pending) return false
        if (id != mediaId) { cancel(); return false }
        // Let our own AudioTrack drain; it must not count as the interrupting app.
        if (nowMs - startedAt < 450L) return false
        if (communicationActive) { quietSince = null; return false }
        if (musicActive) { heardOtherMedia = true; quietSince = null; return false }
        val quietStart = quietSince ?: nowMs.also { quietSince = it }
        // A focus-loss callback itself proves an interruption. Give a new app longer to start
        // when its AudioTrack was not observed, but never wait for an already finished short clip.
        if (!heardOtherMedia && nowMs - startedAt < 1800L) return false
        if (nowMs - quietStart < 900L) return false
        cancel()
        return true
    }
}

/** Writes captured queue snapshots off the player thread, preserving their submission order. */
internal class OrderedPlaybackCheckpointWriter(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private var tail = CompletableDeferred(Unit)

    @Synchronized
    fun enqueue(write: suspend () -> Unit): Deferred<Unit> {
        val previous = tail
        val completed = CompletableDeferred<Unit>()
        val job = scope.async(dispatcher, start = CoroutineStart.LAZY) {
            previous.await()
            write()
        }
        // Cancellation before dispatch must not let the next snapshot overtake an earlier write.
        // Keep the ordering fence independent of the caller's cancellable Job.
        job.invokeOnCompletion {
            previous.invokeOnCompletion { completed.complete(Unit) }
        }
        tail = completed
        job.start()
        return job
    }
}

/**
 * Copies source bytes into BaseAudioProcessor-owned output without an intermediate array.
 * The reserve callback is retained once, not allocated for each audio packet.
 */
internal class PcmPassThroughBuffer(private val reserveOutput: (Int) -> ByteBuffer) {
    private var outputStorage: ByteBuffer? = null
    private var aliasScratch: ByteArray? = null

    fun copyInput(input: ByteBuffer) {
        val size = input.remaining()
        if (size == 0) return
        if (input === outputStorage) {
            // BaseAudioProcessor clears its reusable buffer when reserving output.
            // Preserve this exact input object's cursor/data before that clear.
            var scratch = aliasScratch
            if (scratch == null || scratch.size < size) {
                scratch = ByteArray(size)
                aliasScratch = scratch
            }
            input.get(scratch, 0, size)
            outputStorage = reserveOutput(size).apply { put(scratch, 0, size); flip() }
        } else {
            // Bulk put also preserves overlapping duplicate/slice/read-only views:
            // ByteBuffer's contract is as if their bytes first used a temporary.
            outputStorage = reserveOutput(size).apply { put(input); flip() }
        }
    }

    fun reset() {
        outputStorage = null
        aliasScratch = null
    }
}

internal data class PlaybackTimelineRecovery(
    val index: Int,
    val song: Song,
    val positionMs: Long,
    val lazyQueue: Boolean,
)

/** A new ExoPlayer's index is zero, not the remembered logical queue position. */
internal fun planPlaybackTimelineRecovery(
    queue: List<Song>,
    currentKey: String?,
    positionMs: Long,
): PlaybackTimelineRecovery? {
    val index = queue.indexOfFirst { it.stableKey == currentKey }
    val song = queue.getOrNull(index) ?: return null
    return PlaybackTimelineRecovery(
        index = index,
        song = song,
        positionMs = positionMs.coerceAtLeast(0L),
        lazyQueue = queue.any { !it.isLocal },
    )
}

/** Reject late URL resolutions after another queue, another song, or a service release. */
internal fun canApplyPlaybackTimelineRecovery(
    request: Long,
    currentRequest: Long,
    targetKey: String,
    currentKey: String?,
    targetStillInQueue: Boolean,
    samePlayer: Boolean,
    timelineEmpty: Boolean,
): Boolean = request == currentRequest && targetKey == currentKey &&
    targetStillInQueue && samePlayer && timelineEmpty
