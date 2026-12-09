package com.songguomusic.app.player

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** Causal, level-relative transient tendencies, not isolated instruments or a BPM clock. */
internal class DrumOnsetDetector(private val hopSeconds: Float) {
    private val previous = FloatArray(4)
    private val floor = FloatArray(4)
    private val means = FloatArray(3)
    private val deviations = FloatArray(3)
    private val cooldowns = FloatArray(3)
    private val sequences = LongArray(3)
    private val strengths = FloatArray(3)
    private val confidences = FloatArray(3)
    private val adaptation = 1f - exp(-hopSeconds / .85f)
    private val floorAdaptation = 1f - exp(-hopSeconds / .55f)
    var sequence = 0L
        private set
    var strength = 0f
        private set
    var snap = 0f
        private set
    val kickSequence get() = sequences[0]
    val snareSequence get() = sequences[1]
    val hatSequence get() = sequences[2]
    val kickStrength get() = strengths[0]
    val snareStrength get() = strengths[1]
    val hatStrength get() = strengths[2]
    val kickConfidence get() = confidences[0]
    val snareConfidence get() = confidences[1]
    val hatConfidence get() = confidences[2]

    fun reset() {
        previous.fill(0f)
        floor.fill(0f)
        means.fill(0f)
        deviations.fill(0f)
        cooldowns.fill(0f)
        sequences.fill(0L)
        strengths.fill(0f)
        confidences.fill(0f)
        sequence = 0L
        strength = 0f
        snap = 0f
    }

    /** The legacy return value remains a kick/snare attack; hats have their own sequence. */
    fun advance(bands: FloatArray, rms: Float): Boolean {
        fun rise(i: Int): Float = (max(0f, bands[i] - previous[i]) /
            max(.012f, floor[i] * .7f + previous[i] * .3f)).coerceAtMost(3f)
        val low = rise(0)
        val body = rise(1)
        val vocal = rise(2)
        val high = rise(3)
        val highSupport = (bands[3] / max(.02f, bands[2] * .22f)).coerceIn(0f, 1f)
        val highAttack = high * highSupport
        val broadAttack = (vocal / 1.5f).coerceAtMost(1f) *
            (bands[2] / max(.025f, bands[3] * .30f)).coerceAtMost(1f)
        val bodySupport = max((bands[1] / max(.014f, bands[2] * .12f)).coerceAtMost(1f), broadAttack)
        val vocalLeak = max(0f, vocal - low * .6f - body * .5f - highAttack * .4f)
        val lowPresent = bands[0] > max(.009f, bands[3] * .055f)
        val kickSupport = (bands[0] / max(.012f, bands[1] * .75f + bands[2] * .10f)).coerceIn(0f, 1f)
        val kickScore = if (lowPresent) max(0f, low * .74f + body * .26f - vocalLeak * .12f) else 0f
        // A snare-like attack needs both a high transient and a body/broadband transient.
        val snarePresent = bands[1] > max(.006f, bands[3] * .06f) || broadAttack > .35f
        val snareScore = if (snarePresent) max(0f,
            highAttack * .62f * bodySupport + body * .18f + broadAttack * .20f - vocalLeak * .14f) else 0f
        // Bright attacks can coexist with a kick; broadband body reduces a snare's hat leakage.
        val brightness = (bands[3] / max(.018f, bands[1] * .6f + bands[2] * .18f)).coerceIn(0f, 1f)
        val hatScore = max(0f, highAttack * brightness * (1f - .4f * broadAttack * bodySupport) - vocalLeak * .08f)

        val kick = advanceChannel(0, kickScore, kickSupport, rms > .006f && lowPresent,
            minimum = .24f, margin = .08f, refractory = .105f)
        val snare = advanceChannel(1, snareScore, bodySupport * highSupport, rms > .0055f && snarePresent,
            minimum = .26f, margin = .08f, refractory = .095f)
        advanceChannel(2, hatScore, brightness, rms > .004f && bands[3] > .012f,
            minimum = .28f, margin = .10f, refractory = .052f)
        if (kick || snare) {
            sequence++
            val kickValue = if (kick) kickStrength else 0f
            val snareValue = if (snare) snareStrength else 0f
            strength = max(kickValue, snareValue)
            snap = (snareValue / max(.001f, kickValue + snareValue)).coerceIn(0f, 1f)
        }
        for (i in 0..3) {
            floor[i] += (bands[i] - floor[i]) * floorAdaptation
            previous[i] = bands[i]
        }
        return kick || snare
    }

    private fun advanceChannel(
        channel: Int,
        score: Float,
        timbreSupport: Float,
        audible: Boolean,
        minimum: Float,
        margin: Float,
        refractory: Float,
    ): Boolean {
        cooldowns[channel] = (cooldowns[channel] - hopSeconds).coerceAtLeast(0f)
        val threshold = max(minimum, means[channel] + deviations[channel] * 1.5f)
        val hit = audible && cooldowns[channel] == 0f && score > threshold + margin
        if (hit) {
            sequences[channel]++
            strengths[channel] = sqrt(((score - threshold) / (threshold + .7f)).coerceIn(.04f, 1f))
            // Confidence expresses transient contrast and timbre support, not classification probability.
            confidences[channel] = (((score - threshold) / (threshold + .25f)).coerceIn(0f, 1f) * .7f +
                timbreSupport.coerceIn(0f, 1f) * .3f).coerceIn(0f, 1f)
            cooldowns[channel] = refractory
        }
        deviations[channel] += (abs(score - means[channel]) - deviations[channel]) * adaptation
        means[channel] += (score - means[channel]) * adaptation
        return hit
    }
}
