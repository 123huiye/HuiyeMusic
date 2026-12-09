package com.songguomusic.app.visual.immersive

import com.songguomusic.app.player.DrumHit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Timestamped drum responses, paused breathing, and one bounded pause-to-play entrance. */
internal class StagePlaybackMotion(private val elapsedRealtimeMs: () -> Long) {
    private val kickResponse = StageTransientEnvelope(115f, 10.5f)
    private val snareResponse = StageTransientEnvelope(160f, 16f)
    private val hatResponse = StageTransientEnvelope(240f, 26f)
    val kick: Float get() = kickResponse.value
    val snare: Float get() = snareResponse.value
    val hat: Float get() = hatResponse.value
    /** Compatibility for standalone render fixtures; production visuals use the three roles. */
    val beat: Float get() = max(kick, snare * .7f)
    var glow = 0f
        private set
    var rippleAge = 2f
        private set
    var rippleStrength = 0f
        private set
    var rippleX = 0f
        private set
    var rippleY = -.28f
        private set
    var previousRippleAge = 2f
        private set
    var previousRippleStrength = 0f
        private set
    var previousRippleX = 0f
        private set
    var previousRippleY = 0f
        private set
    var snareY = .08f
        private set
    private var desiredSnareY = .08f
    private val snarePositionResponse = StageScalarResponse(.08f, 110)
    private var previousKickId = 0L
    private var previousSnareId = 0L
    private var previousHatId = 0L
    private var previousBeatId = 0L
    private var typedEventsSeen = false
    var breathing = 0f
        private set
    var resumeProgress = -1f
        private set
    // Percussion deforms only the artwork interior. Readable text and its anchors do
    // not inherit a second whole-scene bounce on every drum hit.
    val scale: Float get() = 1f + breathing * .018f + entrance * .045f
    val entrance: Float get() = if (resumeProgress >= 0f) sin(resumeProgress * Math.PI.toFloat()) else 0f
    private var phase = 0f
    private var pausedBlend = 0f
    private val pausedResponse = StageScalarResponse(0f, 260)
    private val resumeResponse = StageScalarResponse(0f, 320)
    private var previousPlaying: Boolean? = null
    private var previousSong = ""
    private var previousBass = 0f
    private var previousOnset = 0f
    private var hitCooldown = 0f
    private var lastAdvanceMs: Long? = null
    private var previousAudioPositionUs = Long.MIN_VALUE

    fun advance(frame: StageFrame, deltaSeconds: Float) {
        val dt = if (deltaSeconds.isFinite()) deltaSeconds.coerceIn(0f, .25f) else 0f
        val visualDt = stageMotionDelta(dt, frame.manualMotionDurationScale, frame.reducedMotion)
        val sameSong = frame.songKey.isNotBlank() && frame.songKey == previousSong
        val now = elapsedRealtimeMs()
        val hiddenGap = lastAdvanceMs?.let { ((now - it) / 1000f - dt).coerceAtLeast(0f) } ?: 0f
        lastAdvanceMs = now
        if (!sameSong) {
            previousKickId = 0L; previousSnareId = 0L; previousHatId = 0L; previousBeatId = 0L
            typedEventsSeen = false
            resetPercussion()
        }
        // A retained surface can sleep for minutes. Musical envelopes expire in
        // real time, independently of the user-selected UI animation duration.
        val elapsed = dt + hiddenGap
        val positionAdvance = if (frame.audioPositionUs != Long.MIN_VALUE && previousAudioPositionUs != Long.MIN_VALUE)
            (frame.audioPositionUs.toDouble() - previousAudioPositionUs.toDouble()) / 1_000_000.0 else null
        val jumped = sameSong && positionAdvance != null &&
            (positionAdvance < -.05 || (frame.playing && previousPlaying == true && abs(positionAdvance - elapsed) > .35))
        if (jumped) {
            resetPercussion()
            consumeHeldEvents(frame)
            previousBeatId = frame.beatId
        }
        kickResponse.advance(elapsed)
        snareResponse.advance(elapsed)
        hatResponse.advance(elapsed)
        rippleAge = (rippleAge + elapsed).coerceAtMost(2f)
        previousRippleAge = (previousRippleAge + elapsed).coerceAtMost(2f)
        if (hiddenGap > .25f) glow *= exp(-hiddenGap * 5f)
        val hasTypedEvents = frame.kick.id != 0L || frame.snare.id != 0L || frame.hat.id != 0L
        typedEventsSeen = typedEventsSeen || hasTypedEvents
        if (frame.reducedMotion) {
            breathing = 0f; pausedBlend = 0f; resumeProgress = -1f
            pausedResponse.snap(0f)
            resumeResponse.snap(0f)
            resetPercussion()
            consumeHeldEvents(frame)
        } else {
            phase = (phase + visualDt * 1.08f) % (2f * Math.PI.toFloat())
            pausedBlend = pausedResponse.advance(if (!frame.playing && frame.songKey.isNotBlank()) 1f else 0f,
                visualDt)
            breathing = sin(phase) * pausedBlend
            hitCooldown = (hitCooldown - dt).coerceAtLeast(0f)
            if (frame.playing) {
                if (frame.typedDrumTracking || typedEventsSeen) {
                    // A future event remains pending. A stale event is consumed once;
                    // it must not be replayed after pause, reduce-motion or reentry.
                    val kickAge = eventAge(frame.kick, frame.audioPositionUs)
                    if (frame.kick.id != 0L && frame.kick.id != previousKickId && kickAge != null && kickAge >= 0f) {
                        previousKickId = frame.kick.id
                        if (kickAge <= .18f) {
                            val strength = frame.kick.visualStrength()
                            kickResponse.add(strength, kickAge)
                            startRipple(frame.kick.timeUs, kickAge, strength)
                        }
                    }
                    val snareAge = eventAge(frame.snare, frame.audioPositionUs)
                    if (frame.snare.id != 0L && frame.snare.id != previousSnareId && snareAge != null && snareAge >= 0f) {
                        previousSnareId = frame.snare.id
                        if (snareAge <= .18f) {
                            snareResponse.add(frame.snare.visualStrength(), snareAge)
                            desiredSnareY = .08f + .18f * musicPhase(frame.snare.timeUs, 13_000_000L)
                        }
                    }
                    val hatAge = eventAge(frame.hat, frame.audioPositionUs)
                    if (frame.hat.id != 0L && frame.hat.id != previousHatId && hatAge != null && hatAge >= 0f) {
                        previousHatId = frame.hat.id
                        if (hatAge <= .18f) hatResponse.add(frame.hat.visualStrength(), hatAge)
                    }
                } else advanceLegacyPreview(frame)
            } else {
                consumeHeldEvents(frame)
                rippleStrength *= exp(-dt * 8f)
                previousRippleStrength *= exp(-dt * 8f)
            }
            val light = kick * .38f + snare * .42f + hat * .14f
            glow += (light - glow) * (1f - exp(-dt * if (light > glow) 22f else 5f))
            if (hiddenGap > .25f) snarePositionResponse.snap(desiredSnareY)
            snareY = snarePositionResponse.advance(desiredSnareY, dt)
            if (!sameSong || !frame.playing || hiddenGap > .25f) resumeProgress = -1f
            if (sameSong && previousPlaying == false && frame.playing && hiddenGap <= .25f) {
                resumeResponse.snap(0f)
                resumeProgress = 0f
            } else if (resumeProgress >= 0f) {
                resumeProgress = resumeResponse.advance(1f, visualDt)
                if (resumeProgress >= 1f) resumeProgress = -1f
            }
        }
        if (frame.beatId != 0L) previousBeatId = frame.beatId
        previousPlaying = frame.playing
        previousSong = frame.songKey
        previousAudioPositionUs = frame.audioPositionUs
        previousBass = if (frame.playing) frame.bass.unit() else 0f
        previousOnset = if (frame.playing) frame.onset.unit() else 0f
    }

    /** Old fixtures without typed events retain one attack, never a duplicate detector. */
    private fun advanceLegacyPreview(frame: StageFrame) {
        val rise = max(0f, frame.bass.unit() - previousBass)
        val onset = frame.onset.unit()
        val attack = max(onset, rise * 3.5f)
        val age = frame.beatAgeSeconds.takeIf { it.isFinite() && it >= 0f } ?: 2f
        val triggered = if (frame.beatTracking) frame.beatId != 0L && frame.beatId != previousBeatId && age <= .18f
            else hitCooldown == 0f && attack > .035f && (onset - previousOnset > .012f || rise > .018f)
        if (!triggered) return
        val strength = if (frame.beatTracking) frame.beatStrength.unit() else sqrt(attack).coerceAtMost(1f)
        val eventAge = if (frame.beatTracking) age else 0f
        kickResponse.add(strength, eventAge)
        snareResponse.add(strength * frame.beatSnap.unit() * .45f, eventAge)
        val timeUs = frame.audioPositionUs.takeUnless { it == Long.MIN_VALUE } ?: (phase * 1_000_000f).toLong()
        startRipple(timeUs, eventAge, strength * (1f - frame.beatSnap.unit() * .24f))
        hitCooldown = .24f
    }

    private fun startRipple(timeUs: Long, age: Float, strength: Float) {
        // Avoid double-firing on the exact same transient (<80ms), while never dropping real fast beats.
        if (rippleStrength > 0f && rippleAge < .08f) {
            if (strength > rippleStrength) rippleStrength = strength
            return
        }
        previousRippleAge = rippleAge
        previousRippleStrength = rippleStrength
        previousRippleX = rippleX; previousRippleY = rippleY
        // Anchor ripples tightly around the artwork center so beat pulses feel grounded and cohesive.
        rippleX = .09f * musicPhase(timeUs, 11_000_000L)
        rippleY = -.04f + .06f * musicPhase(timeUs, 17_000_000L)
        rippleAge = age
        rippleStrength = strength
    }

    private fun consumeHeldEvents(frame: StageFrame) {
        fun DrumHit.discardable(): Boolean = id != 0L &&
            (frame.audioPositionUs == Long.MIN_VALUE || timeUs == Long.MIN_VALUE || timeUs <= frame.audioPositionUs)
        if (frame.kick.discardable()) previousKickId = frame.kick.id
        if (frame.snare.discardable()) previousSnareId = frame.snare.id
        if (frame.hat.discardable()) previousHatId = frame.hat.id
    }

    private fun resetPercussion() {
        kickResponse.reset(); snareResponse.reset(); hatResponse.reset()
        glow = 0f; rippleAge = 2f; rippleStrength = 0f
        previousRippleStrength = 0f; previousRippleAge = 2f; hitCooldown = 0f
    }

    private fun eventAge(hit: DrumHit, positionUs: Long): Float? =
        if (positionUs == Long.MIN_VALUE || hit.timeUs == Long.MIN_VALUE) null
        else ((positionUs.toDouble() - hit.timeUs.toDouble()) / 1_000_000.0).toFloat()

    private fun DrumHit.visualStrength(): Float = strength.unit() * (.45f + confidence.unit() * .55f)
    private fun musicPhase(timeUs: Long, periodUs: Long): Float =
        sin((timeUs % periodUs).toDouble() / periodUs * (2.0 * Math.PI)).toFloat()
    private fun Float.unit() = if (isFinite()) coerceIn(0f, 1f) else 0f
}
