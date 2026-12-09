package com.songguomusic.app.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.songguomusic.app.ui.motion.SurfaceAnchor
import kotlin.math.abs

/** Keep the current presentation when the menu clock reverses or its measured destination moves. */
internal class ButtonCardPopoverMotion(
    private val sourceElevationPx: Float,
    private val cardElevationPx: Float,
    private val cornerPx: Float,
) {
    var destination by mutableStateOf<Rect?>(null)
    var pose by mutableStateOf<ButtonGlassPose?>(null)
        private set
    private var segment: Segment? = null
    private var lastProgress: Float? = null
    private var previewStart: ButtonGlassPose? = null

    fun advance(anchor: SurfaceAnchor?, target: Rect?, progress: Float, opening: Boolean, previewExit: Float = 0f) {
        if (anchor == null || target == null) {
            reset()
            return
        }
        val clock = progress.coerceIn(0f, 1f)
        val card = ButtonGlassPose(target, cornerPx.coerceAtMost(target.size.minDimension / 2f),
            cardElevationPx, 1f)
        val source = ButtonGlassPose(anchor.bounds, anchor.radius, sourceElevationPx, 0f, contentAlpha = 0f)
        if (previewExit > 0f) {
            val start = previewStart ?: (pose ?: card).also { previewStart = it }
            pose = shallowCardBackPose(start, source.bounds, previewExit)
            // A real release takes this painted outline as its start, not the close curve's.
            segment = null
            lastProgress = clock
            return
        }
        previewStart = null
        val endProgress = if (opening) 1f else 0f
        val previous = segment
        val entering = pose
        if (clock == endProgress) {
            pose = if (opening) card else source
            segment = null
        } else {
            val travel = if (previous != null && previous.matches(source, card, opening)) previous else {
                val startProgress = lastProgress ?: (1f - endProgress)
                val start = entering ?: if (opening) source else card
                Segment(source, card, opening, startProgress, AccountCardTravel(source, card, start, !opening))
                    .also { segment = it }
            }
            val remaining = abs(endProgress - travel.startProgress)
            val fraction = if (remaining <= .0001f) 0f else
                ((clock - travel.startProgress) / (endProgress - travel.startProgress)).coerceIn(0f, 1f)
            pose = travel.motion.sample(fraction)
        }
        lastProgress = clock
    }

    fun reset() {
        segment = null
        lastProgress = null
        previewStart = null
        pose = null
    }

    private data class Segment(
        val source: ButtonGlassPose,
        val card: ButtonGlassPose,
        val opening: Boolean,
        val startProgress: Float,
        val motion: AccountCardTravel,
    ) {
        fun matches(source: ButtonGlassPose, card: ButtonGlassPose, opening: Boolean) =
            this.source == source && this.card == card && this.opening == opening
    }
}

/** Follow an edge gesture without starting the close animation's blur, glyph or text fade. */
internal fun shallowCardBackPose(open: ButtonGlassPose, source: Rect, fraction: Float): ButtonGlassPose {
    val scale = 1f - .34f * fraction
    val center = open.bounds.center
    val toward = source.center - center
    val distance = toward.getDistance()
    val travel = minOf(distance * .55f, source.size.minDimension * 1.6f) * fraction
    val offset = if (distance > 0f) toward * (travel / distance) else Offset.Zero
    fun shift(point: Offset): Offset = center + (point - center) * scale + offset
    val bounds = Rect(shift(open.bounds.topLeft), shift(open.bounds.bottomRight))
    val radius = open.cornerRadiusPx * scale
    return open.copy(bounds = bounds, cornerRadiusPx = radius,
        accountFusion = open.accountFusion?.let {
            it.copy(body = bounds, cornerRadius = radius, sourceCenter = shift(it.sourceCenter),
                sourceRadius = it.sourceRadius * scale, smoothness = it.smoothness * scale)
        },
        accountContentScale = (open.accountContentScale ?: 1f) * scale)
}

internal fun isFluidButtonCardAnchor(anchor: SurfaceAnchor?): Boolean {
    if (anchor == null || anchor.continuousPanel || (!anchor.embeddedIcon && anchor.visual?.foreground == null)) return false
    val bounds = anchor.bounds
    return bounds.size.minDimension > 0f && bounds.size.maxDimension <= bounds.size.minDimension * 1.40f
}

internal fun SurfaceAnchor.fitEmbeddedGlyph(scale: Float): SurfaceAnchor {
    if (!embeddedIcon || scale <= 0f || scale >= 1f) return this
    val half = Offset(bounds.width, bounds.height) * (scale / 2f)
    return copy(bounds = Rect(bounds.center - half, bounds.center + half), radius = bounds.size.minDimension * scale / 2f)
}
