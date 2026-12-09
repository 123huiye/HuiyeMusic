package com.songguomusic.app.visual.immersive

import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.exp

/**
 * Continuous decoded-PCM roles, separate from the discrete drum responses. These
 * are sustained low-frequency level, timbre and energy, not voice/pitch recognition.
 * The owning GL thread advances a fixed number of scalar states, not particle objects.
 */
internal class StageMusicMotion(
    private val elapsedRealtimeMs: () -> Long = SystemClock::elapsedRealtime,
) {
    // Fast-attack / smooth-release envelopes so motion locks onto real song rhythm instead of lagging 1-2s behind.
    private val bodyResponse = MusicResponse(attackSeconds = .075f, releaseSeconds = .26f)
    private val flowResponse = MusicResponse(attackSeconds = .11f, releaseSeconds = .34f)
    private val brightnessResponse = MusicResponse(attackSeconds = .095f, releaseSeconds = .28f)
    private val intensityResponse = MusicResponse(attackSeconds = .28f, releaseSeconds = .72f)

    val body: Float get() = bodyResponse.value
    val flow: Float get() = flowResponse.value
    val brightness: Float get() = brightnessResponse.value
    val intensity: Float get() = intensityResponse.value
    /** Wrapped radians; the shader uses integer harmonics so crossing 2π is continuous. */
    var flowTime = 0f
        private set

    private var lastAdvanceMs = Long.MIN_VALUE
    private var previousSong: String? = null
    private var previousAudioPositionUs = Long.MIN_VALUE
    private var previousPlaying = false
    private var releaseRemaining = 0f

    fun advance(frame: StageFrame, deltaSeconds: Float) {
        val dt = if (deltaSeconds.isFinite()) deltaSeconds.coerceIn(0f, .25f) else 0f
        val now = elapsedRealtimeMs()
        val hiddenGap = if (lastAdvanceMs != Long.MIN_VALUE)
            ((now - lastAdvanceMs) / 1000f - dt).coerceAtLeast(0f) else 0f
        lastAdvanceMs = now
        val sameSong = previousSong == frame.songKey
        val changedSong = previousSong != null && !sameSong
        val seeked = if (sameSong && frame.audioPositionUs != Long.MIN_VALUE &&
            previousAudioPositionUs != Long.MIN_VALUE) {
            val mediaAdvance = (frame.audioPositionUs.toDouble() - previousAudioPositionUs.toDouble()) / 1_000_000.0
            mediaAdvance < -.05 ||
                (frame.playing && previousPlaying && abs(mediaAdvance - (dt + hiddenGap)) > .40)
        } else false
        if (changedSong || seeked) releaseRemaining = .34f

        if (hiddenGap > .25f) {
            // Expire the old field while the retained surface was asleep. Do not
            // integrate the missed phase or replay the hidden section on reentry.
            advanceResponses(0f, 0f, 0f, 0f, hiddenGap, fastRelease = true)
            releaseRemaining = (releaseRemaining - hiddenGap).coerceAtLeast(0f)
        }
        if (frame.reducedMotion) {
            bodyResponse.reset(); flowResponse.reset()
            brightnessResponse.reset(); intensityResponse.reset()
            releaseRemaining = 0f
        } else {
            val retiring = releaseRemaining > 0f
            val audible = frame.playing && frame.songKey.isNotBlank() && !retiring
            val bass = if (audible) frame.bass.unit() else 0f
            val mid = if (audible) frame.mid.unit() else 0f
            val treble = if (audible) frame.treble.unit() else 0f
            val energy = if (audible) frame.energy.unit() else 0f
            val flowTarget = mid * .80f + treble * .20f
            // A relative high-frequency share is a timbre descriptor. The floor
            // makes silence neutral instead of amplifying noise into a bright field.
            val brightnessTarget = treble / (bass * .30f + mid * .70f + treble + .06f)
            advanceResponses(bass, flowTarget, brightnessTarget, energy, dt,
                fastRelease = !frame.playing || frame.songKey.isBlank() || retiring)
            releaseRemaining = (releaseRemaining - dt).coerceAtLeast(0f)
            if (frame.playing && frame.songKey.isNotBlank()) {
                // Music response keeps real time; tie flow speed more cleanly to rhythmic energy.
                flowTime = (flowTime + dt * (.18f + flow * .22f + intensity * .14f)) % TWO_PI
            }
        }
        previousSong = frame.songKey
        previousAudioPositionUs = frame.audioPositionUs
        previousPlaying = frame.playing
    }

    private fun advanceResponses(body: Float, flow: Float, brightness: Float, intensity: Float,
        seconds: Float, fastRelease: Boolean) {
        bodyResponse.advance(body, seconds, fastRelease)
        flowResponse.advance(flow, seconds, fastRelease)
        brightnessResponse.advance(brightness, seconds, fastRelease)
        intensityResponse.advance(intensity, seconds, fastRelease)
    }

    /** Asymmetric critically damped follow: crisp musical attacks with smooth, musical release. */
    private class MusicResponse(
        private val attackSeconds: Float,
        private val releaseSeconds: Float,
    ) {
        var value = 0f
            private set
        private var velocity = 0f

        fun advance(target: Float, seconds: Float, fastRelease: Boolean) {
            if (!seconds.isFinite() || seconds <= 0f) return
            val settle = when {
                fastRelease -> .22f
                target >= value -> attackSeconds
                else -> releaseSeconds
            }
            val rate = 3.9f / settle
            val offset = value - target
            val carried = velocity + rate * offset
            val decay = exp(-rate * seconds)
            val nextValue = target + (offset + carried * seconds) * decay
            val nextVelocity = (velocity - rate * carried * seconds) * decay
            value = nextValue.coerceIn(0f, 1f)
            velocity = when {
                nextValue <= 0f && nextVelocity < 0f -> 0f
                nextValue >= 1f && nextVelocity > 0f -> 0f
                else -> nextVelocity
            }
        }

        fun reset() { value = 0f; velocity = 0f }
    }

    private fun Float.unit() = if (isFinite()) coerceIn(0f, 1f) else 0f

    companion object {
        private const val TWO_PI = 6.2831853f
    }
}
