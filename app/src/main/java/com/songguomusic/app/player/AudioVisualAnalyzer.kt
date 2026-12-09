package com.songguomusic.app.player

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

const val SPECTRUM_BAND_COUNT = 32

/** Latest immutable event per channel; an unknown media time is never published as a hit. */
data class DrumHit(
    val id: Long = 0L,
    val timeUs: Long = Long.MIN_VALUE,
    val strength: Float = 0f,
    val confidence: Float = 0f,
) {
    companion object { val NONE = DrumHit() }
}

/** Decoded-PCM timbre and discrete drum events on the sink's media timeline, not a BPM guess. */
data class AudioVisualFeatures(
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    val energy: Float = 0f,
    val onset: Float = 0f,
    /** Elapsed realtime of publication; the renderer uses this to reject stale snapshots. */
    val capturedAtMs: Long = 0L,
    val presentationTimeUs: Long = Long.MIN_VALUE,
    val beatId: Long = 0L,
    val beatStrength: Float = 0f,
    val beatTimeUs: Long = Long.MIN_VALUE,
    val snap: Float = 0f,
    val playbackPositionUs: Long = Long.MIN_VALUE,
    val clockSynchronized: Boolean = false,
    val beatFromMap: Boolean = false,
    val nextBeatTimeUs: Long = Long.MIN_VALUE,
    val nextBeatStrength: Float = 0f,
    val kick: DrumHit = DrumHit.NONE,
    val snare: DrumHit = DrumHit.NONE,
    val hat: DrumHit = DrumHit.NONE,
)

internal data class AudioVisualFrame(
    val levels: FloatArray,
    val features: AudioVisualFeatures,
    val analysisMode: NativeAudioAnalysisMode = NativeAudioAnalysisMode.FULL,
)

/** Single-worker analysis. All substantial buffers are reused, away from the audio callback. */
internal class AudioVisualAnalyzer @JvmOverloads constructor(
    private val sampleRate: Int,
    private val spectralTransform: (FloatArray, FloatArray) -> Unit = Fft::fft,
) {
    companion object {
        const val WINDOW_SIZE = 2048
        const val HOP_SIZE = WINDOW_SIZE / 4
        private const val SILENCE_RMS = 0.0001f
    }
    init { require(sampleRate > 0) }
    // Preserve a ~43 ms spectral window and ~11 ms hop for high-resolution sources.
    // A fixed 2048 window at 96/192 kHz mistakes low-note phase variation for attacks.
    private val windowSize = when { sampleRate <= 48_000 -> 2048; sampleRate <= 96_000 -> 4096; else -> 8192 }
    private val hopSize = windowSize / 4
    private val samples = FloatArray(windowSize)
    private val real = FloatArray(windowSize)
    private val imaginary = FloatArray(windowSize)
    private val hann = FloatArray(windowSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (windowSize - 1))).toFloat()
    }
    private val bandPower = FloatArray(SPECTRUM_BAND_COUNT)
    private val previousBands = FloatArray(SPECTRUM_BAND_COUNT)
    private val envelopes = FloatArray(SPECTRUM_BAND_COUNT)
    private val upperFrequency = minOf(20_000f, sampleRate / 2f)
    private val binBands = IntArray(windowSize / 2) { bin ->
        val frequency = bin * sampleRate.toFloat() / windowSize
        if (frequency < 30f || frequency > upperFrequency || upperFrequency <= 30f) -1
        else ((ln(frequency / 30f) / ln(upperFrequency / 30f)) * SPECTRUM_BAND_COUNT)
            .toInt().coerceIn(0, SPECTRUM_BAND_COUNT - 1)
    }
    private val hopSeconds = hopSize.toFloat() / sampleRate
    private val attack = (1.0 - exp(-hopSeconds / 0.035)).toFloat()
    private val release = (1.0 - exp(-hopSeconds / 0.22)).toFloat()
    private val onsetDecay = exp(-hopSeconds / 0.095).toFloat()
    private val fluxAdaptation = (1.0 - exp(-hopSeconds / 0.65)).toFloat()
    private val drumPower = FloatArray(4)
    private val drum = DrumOnsetDetector(hopSeconds)
    private var beatTimeUs = Long.MIN_VALUE
    private var kick = DrumHit.NONE
    private var snare = DrumHit.NONE
    private var hat = DrumHit.NONE
    private var filled = 0
    private var sampleCount = 0L
    private var lastOnsetSample = -sampleRate.toLong()
    private var silenceWindows = 0
    private var bass = 0f
    private var mid = 0f
    private var treble = 0f
    private var energy = 0f
    private var onset = 0f
    private var fluxAverage = 0f
    private var analysisMode = NativeAudioAnalysisMode.FULL
    private val noSpectrum = FloatArray(0)

    /** Keep the exact rolling samples/energy clock when consumers change capability. */
    fun setAnalysisMode(mode: NativeAudioAnalysisMode) {
        require(mode != NativeAudioAnalysisMode.NONE)
        if (analysisMode == mode) return
        analysisMode = mode
        clearSpectralEnvelopes()
        drum.reset()
        beatTimeUs = Long.MIN_VALUE
        kick = DrumHit.NONE; snare = DrumHit.NONE; hat = DrumHit.NONE
        lastOnsetSample = sampleCount - sampleRate
    }

    fun reset() {
        filled = 0
        drum.reset()
        beatTimeUs = Long.MIN_VALUE
        kick = DrumHit.NONE
        snare = DrumHit.NONE
        hat = DrumHit.NONE
        sampleCount = 0L
        lastOnsetSample = -sampleRate.toLong()
        samples.fill(0f)
        silenceWindows = 0
        clearEnvelopes()
    }

    fun addSample(sample: Float, capturedAtMs: Long, sampleTimeUs: Long = Long.MIN_VALUE): AudioVisualFrame? {
        samples[filled++] = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
        sampleCount++
        if (filled != windowSize) return null
        val frame = analyze(capturedAtMs, if (sampleTimeUs == Long.MIN_VALUE) sampleTimeUs else sampleTimeUs - windowSize / 2L * 1_000_000L / sampleRate)
        samples.copyInto(samples, destinationOffset = 0, startIndex = hopSize)
        filled = windowSize - hopSize
        return frame
    }

    private fun analyze(capturedAtMs: Long, presentationTimeUs: Long): AudioVisualFrame {
        val full = analysisMode == NativeAudioAnalysisMode.FULL
        var squareSum = 0f
        for (i in samples.indices) {
            val sample = samples[i]
            squareSum += sample * sample
            if (full) {
                real[i] = sample * hann[i]
                imaginary[i] = 0f
            }
        }
        val rms = sqrt(squareSum / windowSize)
        silenceWindows = if (rms < SILENCE_RMS) silenceWindows + 1 else 0
        if (silenceWindows >= 2) {
            clearEnvelopes()
            if (full) {
                drumPower.fill(0f)
                drum.advance(drumPower, 0f)
            }
            return AudioVisualFrame(if (full) FloatArray(SPECTRUM_BAND_COUNT) else noSpectrum, AudioVisualFeatures(
                capturedAtMs = capturedAtMs, presentationTimeUs = presentationTimeUs,
                kick = kick, snare = snare, hat = hat), analysisMode)
        }
        if (!full) {
            val rawEnergy = (rms * sqrt(2f)).coerceIn(0f, 1f)
            energy = envelope(energy, rawEnergy)
            return AudioVisualFrame(noSpectrum, AudioVisualFeatures(energy = energy,
                capturedAtMs = capturedAtMs, presentationTimeUs = presentationTimeUs), analysisMode)
        }
        spectralTransform(real, imaginary)
        bandPower.fill(0f)
        drumPower.fill(0f)
        var bassPower = 0f
        var midPower = 0f
        var treblePower = 0f
        for (bin in 1 until windowSize / 2) {
            val frequency = bin * sampleRate.toFloat() / windowSize
            val power = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
            when {
                frequency in 20f..<250f -> bassPower += power
                frequency in 250f..<2500f -> midPower += power
                frequency in 2500f..20_000f -> treblePower += power
            }
            if (frequency in 38f..<155f) drumPower[0] += power
            if (frequency in 130f..<420f) drumPower[1] += power
            if (frequency in 420f..<2600f) drumPower[2] += power
            if (frequency in 1800f..9000f) drumPower[3] += power
            val band = binBands[bin]
            if (band >= 0) bandPower[band] += power
        }
        // Hann-window energy correction. A full-amplitude sine measures approximately 1.
        val normalization = 32f / (3f * windowSize * windowSize)
        fun normalized(power: Float) = sqrt(power * normalization).coerceIn(0f, 1f)
        for (i in drumPower.indices) drumPower[i] = normalized(drumPower[i])
        val previousKick = drum.kickSequence
        val previousSnare = drum.snareSequence
        val previousHat = drum.hatSequence
        if (drum.advance(drumPower, rms)) beatTimeUs = presentationTimeUs
        // Retain each channel's latest object across FFT frames. A later hat cannot erase a
        // kick while StateFlow or the GL thread samples less frequently than analysis.
        if (presentationTimeUs != Long.MIN_VALUE) {
            if (drum.kickSequence != previousKick)
                kick = DrumHit(drum.kickSequence, presentationTimeUs, drum.kickStrength, drum.kickConfidence)
            if (drum.snareSequence != previousSnare)
                snare = DrumHit(drum.snareSequence, presentationTimeUs, drum.snareStrength, drum.snareConfidence)
            if (drum.hatSequence != previousHat)
                hat = DrumHit(drum.hatSequence, presentationTimeUs, drum.hatStrength, drum.hatConfidence)
        }
        val rawEnergy = (rms * sqrt(2f)).coerceIn(0f, 1f)
        var flux = 0f
        for (i in bandPower.indices) {
            val raw = normalized(bandPower[i])
            flux += max(0f, raw - previousBands[i])
            previousBands[i] = raw
            envelopes[i] = envelope(envelopes[i], raw.pow(0.7f))
        }
        flux /= SPECTRUM_BAND_COUNT
        val onsetThreshold = max(0.004f, fluxAverage * 1.8f)
        val cooledDown = sampleCount - lastOnsetSample >= sampleRate * 0.14f
        onset *= onsetDecay
        if (rawEnergy > 0.035f && flux > onsetThreshold && cooledDown) {
            onset = ((flux - onsetThreshold) / (onsetThreshold + 0.015f)).coerceIn(0.15f, 1f)
            lastOnsetSample = sampleCount
        }
        fluxAverage += (flux - fluxAverage) * fluxAdaptation
        bass = envelope(bass, normalized(bassPower).pow(0.7f))
        mid = envelope(mid, normalized(midPower).pow(0.7f))
        treble = envelope(treble, normalized(treblePower).pow(0.7f))
        energy = envelope(energy, rawEnergy)
        return AudioVisualFrame(envelopes.copyOf(), AudioVisualFeatures(bass, mid, treble, energy, onset, capturedAtMs,
            presentationTimeUs, drum.sequence, drum.strength, beatTimeUs, drum.snap,
            kick = kick, snare = snare, hat = hat))
    }

    private fun envelope(previous: Float, target: Float): Float =
        previous + (target - previous) * if (target > previous) attack else release

    private fun clearEnvelopes() {
        clearSpectralEnvelopes()
        energy = 0f
    }

    private fun clearSpectralEnvelopes() {
        previousBands.fill(0f)
        envelopes.fill(0f)
        bass = 0f
        mid = 0f
        treble = 0f
        onset = 0f
        fluxAverage = 0f
    }
}
