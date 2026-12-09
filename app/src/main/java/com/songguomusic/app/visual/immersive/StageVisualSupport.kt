package com.songguomusic.app.visual.immersive

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.songguomusic.app.player.AudioVisualFeatures
import com.songguomusic.app.player.DrumHit
import com.songguomusic.app.ui.motion.FloatResponseSpringSpec
import com.songguomusic.app.ui.motion.responsePeriodSeconds
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/** Sample the latest real audio without making the Compose tree observe every FFT hop. */
internal fun StageFrame.withAudio(
    features: AudioVisualFeatures,
    active: Boolean,
    nowMs: Long,
    consumedAtBoundary: AudioVisualFeatures? = null,
): StageFrame {
    val fresh = active && playing && nowMs - features.capturedAtMs in 0L..500L
    val boundaryPositionUs = consumedAtBoundary?.playbackPositionUs ?: Long.MIN_VALUE
    return copy(
        bass = if (fresh) features.bass else 0f, mid = if (fresh) features.mid else 0f,
        treble = if (fresh) features.treble else 0f, energy = if (fresh) features.energy else 0f,
        beatTracking = true, beatId = if (fresh) features.beatId else 0L,
        beatStrength = if (fresh) features.beatStrength else 0f,
        beatAgeSeconds = if (fresh && features.beatTimeUs != Long.MIN_VALUE)
            ((features.playbackPositionUs - features.beatTimeUs) / 1_000_000f).coerceAtLeast(0f) else 2f,
        beatSnap = features.snap, audioPositionUs = features.playbackPositionUs,
        beatFromMap = fresh && features.beatFromMap,
        nextBeatSeconds = if (fresh && features.nextBeatTimeUs != Long.MIN_VALUE)
            (features.nextBeatTimeUs - features.playbackPositionUs) / 1_000_000f else 2f,
        nextBeatStrength = if (fresh) features.nextBeatStrength else 0f,
        audioFrameTimeUs = features.presentationTimeUs, onset = if (fresh) features.onset else 0f,
        // Visibility/playback can change twice before the next GL frame. A boundary
        // snapshot consumes held hits even when no paused/offscreen frame was drawn.
        kick = if (fresh && !features.kick.wasConsumedAt(consumedAtBoundary?.kick, boundaryPositionUs)) features.kick else DrumHit.NONE,
        snare = if (fresh && !features.snare.wasConsumedAt(consumedAtBoundary?.snare, boundaryPositionUs)) features.snare else DrumHit.NONE,
        hat = if (fresh && !features.hat.wasConsumedAt(consumedAtBoundary?.hat, boundaryPositionUs)) features.hat else DrumHit.NONE,
        typedDrumTracking = true,
    )
}

private fun DrumHit.wasConsumedAt(boundary: DrumHit?, positionUs: Long): Boolean =
    boundary != null && id == boundary.id && (boundary.timeUs == Long.MIN_VALUE ||
        positionUs == Long.MIN_VALUE || boundary.timeUs <= positionUs)

internal fun List<StageLyric>.sameWindow(other: List<StageLyric>): Boolean =
    size == other.size && indices.all { index ->
        val a = this[index]; val b = other[index]
        a.key == b.key && a.text == b.text && a.translation == b.translation && a.offset == b.offset
    }

/** Screen-fraction contract shared with the Compose shelf hit region. */
internal object StageShelfLayout {
    const val CARD_ASPECT = 2.65f
    const val REVEAL_TRAVEL_HEIGHTS = .85f
    const val CAMERA_DISTANCE = 6.8f
    const val FACE_OFFSET = 0.075f
    private const val FRONT_DEPTH = 0.84f

    data class Card(val x: Float, val y: Float, val z: Float, val width: Float, val height: Float, val yaw: Float)

    fun card(distance: Float, halfHeight: Float, aspect: Float, centerFraction: Float, heightFraction: Float, detail: Float, leftInsetFraction: Float? = null, cardAspect: Float = CARD_ASPECT): Card {
        val focus = exp(-distance * distance * 2.1f)
        val yaw = -distance.coerceIn(-1.5f, 1.5f) * 30f
        val angle = Math.toRadians(yaw.toDouble())
        val z = FRONT_DEPTH - abs(distance) * 0.42f - distance * distance * 0.025f - detail * 1.2f
        val faceDepth = z + FACE_OFFSET * cos(angle).toFloat()
        val depthFactor = (CAMERA_DISTANCE - faceDepth) / CAMERA_DISTANCE
        val frontDepthFactor = (CAMERA_DISTANCE - FRONT_DEPTH - FACE_OFFSET) / CAMERA_DISTANCE
        val height = 2f * halfHeight * heightFraction * frontDepthFactor * (0.9f + focus * 0.1f)
        // Compensate the texture face normal as well as perspective, keeping its centre on
        // the same baseline throughout a fractional drag rather than stacking cards upward.
        val horizontalShift = leftInsetFraction?.takeIf { it.isFinite() }?.let {
            // Project the focused face's left edge onto the shared player margin.
            2f * it + heightFraction * cardAspect / aspect - 1f
        } ?: 0f
        val x = halfHeight * aspect * (distance * 0.76f + horizontalShift) * depthFactor - FACE_OFFSET * sin(angle).toFloat()
        val y = halfHeight * (1f - 2f * centerFraction) * depthFactor
        return Card(x, y, z, height * cardAspect, height, yaw)
    }
}

/** Analytic damped spring: equal elapsed time gives the same entrance at 30, 60 or 120 Hz. */
internal class StageShelfSpring {
    private val response = StageScalarResponse(0f)
    val value: Float get() = response.value
    val isRunning: Boolean get() = response.isRunning

    fun advance(open: Boolean, delta: Float, reducedMotion: Boolean): Float {
        return response.advance(if (open) 1f else 0f, delta, reducedMotion)
    }
}

/** The GL thread uses the same bounded spatial response as Compose, with no Snapshot writes. */
internal class StageScalarResponse(initial: Float, durationMillis: Int = 260) {
    private val spec = FloatResponseSpringSpec(durationMillis, responsePeriodSeconds(durationMillis))
    var value = initial
        private set
    var velocity = 0f
        private set
    private var target = initial
    private var start = initial
    private var startVelocity = 0f
    private var elapsed = 0L
    val isRunning: Boolean get() = value != target || velocity != 0f

    fun snap(next: Float) {
        if (!next.isFinite()) return
        value = next; target = next; start = next
        velocity = 0f; startVelocity = 0f; elapsed = 0L
    }

    fun advance(next: Float, deltaSeconds: Float, reducedMotion: Boolean = false): Float {
        if (!next.isFinite()) return value
        if (reducedMotion) { snap(next); return value }
        if (next != target) {
            start = value; startVelocity = velocity; target = next; elapsed = 0L
        }
        val delta = deltaSeconds.takeIf { it.isFinite() && it > 0f } ?: return value
        elapsed = (elapsed + (delta.toDouble() * 1_000_000_000.0).roundToLong())
            .coerceAtMost(spec.getDurationNanos(start, target, startVelocity))
        value = spec.getValueFromNanos(elapsed, start, target, startVelocity)
        velocity = spec.getVelocityFromNanos(elapsed, start, target, startVelocity)
        return value
    }
}

/** Only visual autonomous time is scaled; audio timestamps and finger/Pager values stay live. */
internal fun stageMotionDelta(deltaSeconds: Float, durationScale: Float, reducedMotion: Boolean): Float =
    if (reducedMotion || !durationScale.isFinite() || durationScale <= 0f || !deltaSeconds.isFinite()) 0f
    else (deltaSeconds.coerceAtLeast(0f).toDouble() / durationScale)
        .coerceAtMost(.25).toFloat()

/** A paused scene still follows the display cadence during a real surface transition. */
internal fun StageFrame.hasPendingSpatialTransition(): Boolean {
    if (reducedMotion) return false
    fun pending(value: Float?, open: Boolean) = value != null && value.isFinite() &&
        value in 0f..1f && value != if (open) 1f else 0f
    return (shelfOpen && shelfPositionMoving) || pending(shelfReveal, shelfOpen) || pending(detailReveal, detailOpen)
}

internal data class ArtworkSwatch(val argb: Int, val population: Int)

internal fun artworkHsl(color: Color): FloatArray {
    val hi = maxOf(color.red, color.green, color.blue)
    val lo = minOf(color.red, color.green, color.blue)
    val delta = hi - lo
    val light = (hi + lo) / 2f
    if (delta < .0001f) return floatArrayOf(0f, 0f, light)
    val saturation = delta / (1f - abs(2f * light - 1f)).coerceAtLeast(.0001f)
    val sector = when (hi) {
        color.red -> (color.green - color.blue) / delta
        color.green -> (color.blue - color.red) / delta + 2f
        else -> (color.red - color.green) / delta + 4f
    }
    return floatArrayOf((sector * 60f + 360f) % 360f, saturation, light)
}

/** Aggregate actual neighbouring swatches: a tiny vivid logo must not beat the cover itself. */
internal fun representativeArtworkColor(swatches: List<ArtworkSwatch>): Int {
    val samples = swatches.filter { it.population > 0 }
    if (samples.isEmpty()) return 0xFF889397.toInt()
    val total = samples.sumOf { it.population }.toDouble()
    val families = samples.groupBy {
        val hsl = artworkHsl(Color(it.argb))
        if (hsl[1] < .12f || hsl[2] < .055f || hsl[2] > .965f) -1
        else ((hsl[0] + 15f) / 30f).toInt() % 12
    }
    val coloured = families.filter { (hue, group) -> hue >= 0 && group.sumOf { it.population } >= total * .12 }
    val chosen = (if (coloured.isEmpty()) families else coloured).values.maxBy { group ->
        group.sumOf { it.population * (.8 + .2 * artworkHsl(Color(it.argb))[1]) }
    }
    val population = chosen.sumOf { it.population }.toDouble()
    fun channel(shift: Int) = (chosen.sumOf { ((it.argb ushr shift) and 255) * it.population.toDouble() } / population).roundToInt()
    return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** Match perceived brightness across hues, while keeping muted artwork muted. */
internal fun artworkBackgroundColor(source: Color): Color {
    val hsl = artworkHsl(source)
    val saturation = (hsl[1] * .82f).coerceIn(0f, .72f)
    val target = .070f + hsl[2] * .016f
    var low = 0f
    var high = .8f
    repeat(14) {
        val middle = (low + high) / 2f
        if (Color.hsl(hsl[0], saturation, middle).luminance() < target) low = middle else high = middle
    }
    return Color.hsl(hsl[0], saturation, (low + high) / 2f)
}

/** One short transition for a real song change; artwork loads and audio peaks are not triggers. */
internal class StageSongTransition(private val elapsedRealtimeMs: () -> Long) {
    /** Negative means inactive; otherwise a bounded 0..1 travel phase. */
    var progress = -1f
        private set
    private var lastSongKey: String? = null
    private var pendingDeadline: Long? = null
    private var lastAdvanceMs: Long? = null
    private val travel = StageScalarResponse(0f, 320)

    fun advance(deltaSeconds: Float, songKey: String, playing: Boolean, reducedMotion: Boolean,
        manualDurationScale: Float = 1f): Boolean {
        val delta = if (deltaSeconds.isFinite()) deltaSeconds.coerceIn(0f, 0.25f) else 0f
        val now = elapsedRealtimeMs()
        val hiddenGap = lastAdvanceMs?.let { ((now - it) / 1000f - delta).coerceAtLeast(0f) } ?: 0f
        lastAdvanceMs = now
        if (songKey.isNotBlank() && songKey != lastSongKey) {
            // The first known song is the initial view, not a track change.
            pendingDeadline = if (lastSongKey != null && !reducedMotion) now + MAX_BUFFER_MILLIS else null
            progress = -1f
            lastSongKey = songKey
        }
        if (reducedMotion) {
            progress = -1f
            pendingDeadline = null
            travel.snap(0f)
            return false
        }
        if (progress >= 0f) {
            // The surface can stop rendering while this song keeps playing. A later frame
            // must expire old travel instead of continuing it with a freshly reset delta.
            if (!playing || hiddenGap > .25f) {
                progress = -1f
            }
            else {
                progress = travel.advance(1f, stageMotionDelta(delta, manualDurationScale, reducedMotion))
                if (progress >= 1f) progress = -1f
            }
            return false
        }
        val deadline = pendingDeadline
        if (deadline != null) {
            if (now >= deadline) pendingDeadline = null
            else if (playing) {
                pendingDeadline = null
                travel.snap(0f)
                progress = 0f
                return true
            }
        }
        return false
    }

    companion object {
        private const val MAX_BUFFER_MILLIS = 3_000L
    }
}

/** Every variable input consumed by the unchanged native background shader. */
internal data class StageBackgroundDrawState(
    val width: Int,
    val height: Int,
    val artwork: Int,
    val previousArtwork: Int,
    val red: Float,
    val green: Float,
    val blue: Float,
    val artworkBlend: Float,
    val hasArtwork: Float,
    val aspect: Float,
    val energy: Float,
    val flowX: Float,
    val flowY: Float,
    val flowZ: Float,
    val shelf: Float,
    val detail: Float,
    val shelfFloor: Float,
) {
    val isFinite: Boolean get() = width > 0 && height > 0 && red.isFinite() && green.isFinite() &&
        blue.isFinite() && artworkBlend.isFinite() && hasArtwork.isFinite() && aspect.isFinite() &&
        energy.isFinite() && flowX.isFinite() && flowY.isFinite() && flowZ.isFinite() &&
        shelf.isFinite() && detail.isFinite() && shelfFloor.isFinite()
}

/**
 * Sleep only after actual presented background inputs repeat exactly. No epsilon,
 * truncated music release, image downsampling or lower playback cadence is used.
 * The view's input revision also covers activation, resize, artwork and appearance.
 */
internal class StageBackgroundIdlePolicy {
    private var previous: StageBackgroundDrawState? = null
    private var revision = Long.MIN_VALUE
    private var repeated = 0

    fun recordPresented(
        state: StageBackgroundDrawState?,
        inputRevision: Long,
        eligible: Boolean,
        hasPendingMotion: Boolean,
    ) {
        if (!eligible || hasPendingMotion || state?.isFinite != true) {
            reset()
            return
        }
        repeated = if (revision == inputRevision && previous == state) (repeated + 1).coerceAtMost(2) else 0
        previous = state
        revision = inputRevision
    }

    fun canSleep(inputRevision: Long, eligible: Boolean, hasPendingMotion: Boolean): Boolean =
        eligible && !hasPendingMotion && revision == inputRevision && repeated >= 2

    fun reset() {
        previous = null
        revision = Long.MIN_VALUE
        repeated = 0
    }
}

internal const val ShelfRasterWarmMillis = 30_000L

/** Five completed owned rasters. Eviction drops references, never recycles published values. */
internal class ShelfWarmRasterCache<K : Any, V : Any>(
    private val capacity: Int = 5,
    private val warmMillis: Long = ShelfRasterWarmMillis,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val isUsable: (V) -> Boolean = { true },
) {
    init { require(capacity in 1..5 && warmMillis >= 0) }
    private val entries = LinkedHashMap<K, V>(capacity, .75f, true)
    private var wanted = emptySet<K>()
    private var generation = 0L
    private var idleAt: Long? = null
    private var closed = false

    @Synchronized fun begin(keys: Set<K>): Long {
        expireElapsed()
        generation++
        wanted = keys.take(capacity).toSet()
        if (wanted.isEmpty()) {
            if (entries.isNotEmpty() && idleAt == null) idleAt = nowMillis()
        } else {
            idleAt = null
            entries.keys.retainAll(wanted)
        }
        return generation
    }

    @Synchronized fun isCurrent(token: Long): Boolean = !closed && token == generation
    @Synchronized fun get(key: K): V? {
        expireElapsed()
        return entries[key]?.takeIf(isUsable)
    }

    fun prepare(token: Long, key: K, stillValid: () -> Boolean, create: () -> V, discardUnpublished: (V) -> Unit): Boolean {
        synchronized(this) {
            if (!isCurrent(token) || key !in wanted || !stillValid() || entries[key]?.let(isUsable) == true) return false
        }
        val value = create()
        synchronized(this) {
            if (!isCurrent(token) || key !in wanted || !stillValid() || !isUsable(value)) {
                discardUnpublished(value)
                return false
            }
            entries[key] = value
            while (entries.size > capacity) entries.remove(entries.keys.first())
        }
        return true
    }

    @Synchronized fun idleRemaining(token: Long): Long =
        if (isCurrent(token) && wanted.isEmpty()) idleAt?.let { (warmMillis - (nowMillis() - it)).coerceAtLeast(0) } ?: 0L else 0L

    @Synchronized fun expireIdle(token: Long): Boolean =
        isCurrent(token) && wanted.isEmpty() && expireElapsed()

    /** Visible readers retain their bounded rasters; hidden/idle memory pressure can release all. */
    @Synchronized fun trim(keepVisible: Boolean): Boolean {
        if (keepVisible && wanted.isNotEmpty()) return entries.keys.removeAll { it !in wanted }
        generation++
        wanted = emptySet()
        idleAt = null
        entries.clear()
        return true // In-flight owners were invalidated even when no value completed yet.
    }

    @Synchronized fun close() { closed = true; generation++; wanted = emptySet(); idleAt = null; entries.clear() }
    @Synchronized fun size(): Int = entries.size

    private fun expireElapsed(): Boolean {
        val since = idleAt ?: return false
        if (wanted.isNotEmpty() || nowMillis() - since < warmMillis) return false
        idleAt = null
        val changed = entries.isNotEmpty()
        entries.clear()
        return changed
    }
}
