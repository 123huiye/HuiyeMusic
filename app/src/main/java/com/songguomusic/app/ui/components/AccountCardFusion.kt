package com.songguomusic.app.ui.components

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A moving rounded card and the source disc expressed in the same pixel coordinates. */
internal data class AccountCardFusion(
    val body: Rect,
    val cornerRadius: Float,
    val sourceCenter: Offset,
    val sourceRadius: Float,
    val smoothness: Float,
    val horizontalSplit: Boolean = false,
) {
    private val bodyCenter = body.center
    private val halfWidth = body.width / 2f
    private val halfHeight = body.height / 2f
    private val bodyRadius = cornerRadius.coerceIn(0f, minOf(halfWidth, halfHeight).coerceAtLeast(0f))
    private val blend = smoothness.coerceAtLeast(0f)
    private val discBounds = Rect(
        sourceCenter.x - sourceRadius,
        sourceCenter.y - sourceRadius,
        sourceCenter.x + sourceRadius,
        sourceCenter.y + sourceRadius,
    )
    private val discAbsorbed = sourceRadius <= 0f ||
        bodyDistance(sourceCenter.x, sourceCenter.y) + sourceRadius + blend <= 0f
    private val bodyAbsorbed = !discAbsorbed && (body.isEmpty ||
        length(
            abs(bodyCenter.x - sourceCenter.x) + halfWidth,
            abs(bodyCenter.y - sourceCenter.y) + halfHeight,
        ) + blend <= sourceRadius)

    /** The carrier bounds allow for the largest possible outward displacement of the blend. */
    val bounds: Rect = when {
        discAbsorbed -> body
        bodyAbsorbed -> discBounds
        else -> Rect(
            minOf(body.left, discBounds.left),
            minOf(body.top, discBounds.top),
            maxOf(body.right, discBounds.right),
            maxOf(body.bottom, discBounds.bottom),
        ).inflate(blend / 4f)
    }

    // Refraction uses the same primitive shortcuts as the CPU clip.
    val materialBody: Rect get() = if (bodyAbsorbed) discBounds else body
    val materialCornerRadius: Float get() = if (bodyAbsorbed) sourceRadius else bodyRadius
    val materialSourceRadius: Float get() = if (bodyAbsorbed || discAbsorbed) 0f else sourceRadius

    fun translate(delta: Offset): AccountCardFusion =
        copy(body = body.translate(delta), sourceCenter = sourceCenter + delta)

    fun distance(point: Offset): Float = distance(point.x, point.y)

    private var cachedOutline: Outline? = null
    private var cachedTranslatedOffset: Offset = Offset.Unspecified
    private var cachedTranslatedOutline: Outline? = null

    fun outline(offset: Offset = Offset.Zero): Outline {
        val outline = cachedOutline ?: traceOutline().also { cachedOutline = it }
        if (offset == Offset.Zero) return outline
        if (cachedTranslatedOffset == offset) cachedTranslatedOutline?.let { return it }
        val translated = when (outline) {
            is Outline.Rectangle -> Outline.Rectangle(outline.rect.translate(offset))
            is Outline.Rounded -> {
                val rounded = outline.roundRect
                val rect = Rect(rounded.left, rounded.top, rounded.right, rounded.bottom)
                Outline.Rounded(RoundRect(rect.translate(offset), rounded.topLeftCornerRadius))
            }
            is Outline.Generic -> Outline.Generic(Path().apply { addPath(outline.path, offset) })
        }
        cachedTranslatedOffset = offset
        cachedTranslatedOutline = translated
        return translated
    }

    private fun traceOutline(): Outline {
        if (discAbsorbed) return roundedOutline(body, bodyRadius)
        if (bodyAbsorbed) return roundedOutline(discBounds, sourceRadius)
        if (horizontalSplit && abs(sourceCenter.y - bodyCenter.y) < .001f) return horizontalOutline()

        val origin = overlapCenter()
        val reach = length(
            maxOf(origin.x - bounds.left, bounds.right - origin.x),
            maxOf(origin.y - bounds.top, bounds.bottom - origin.y),
        )
        fun boundary(direction: Offset): Offset {
            var inner = 0f
            var outer = reach
            repeat(10) {
                val at = (inner + outer) / 2f
                if (distance(origin.x + at * direction.x, origin.y + at * direction.y) <= 0f) {
                    inner = at
                } else {
                    outer = at
                }
            }
            return origin + direction * ((inner + outer) / 2f)
        }

        val path = Path()
        fun append(fromDirection: Offset, from: Offset, toDirection: Offset, to: Offset, depth: Int) {
            // Extra samples resolve the shoulders of the disc and corners on a large card.
            val chordCenter = (from + to) * .5f
            if (depth > 0 && abs(distance(chordCenter)) > .45f) {
                val bisector = fromDirection + toDirection
                val direction = bisector / length(bisector.x, bisector.y)
                val edge = boundary(direction)
                append(fromDirection, from, direction, edge, depth - 1)
                append(direction, edge, toDirection, to, depth - 1)
            } else {
                path.lineTo(to.x, to.y)
            }
        }

        var direction = fusionRays.first()
        var edge = boundary(direction)
        val first = edge
        path.moveTo(edge.x, edge.y)
        for (index in 1..fusionRays.size) {
            val nextDirection = fusionRays[index % fusionRays.size]
            val nextEdge = if (index == fusionRays.size) first else boundary(nextDirection)
            append(direction, edge, nextDirection, nextEdge, 2)
            direction = nextDirection
            edge = nextEdge
        }
        path.close()
        return Outline.Generic(path)
    }

    private fun horizontalOutline(): Outline {
        val discOnLeft = sourceCenter.x < bodyCenter.x
        val gap = if (discOnLeft) body.left - discBounds.right else discBounds.left - body.right
        if (blend <= 0f || gap >= blend) {
            val capsule = Path().apply { addRoundRect(RoundRect(body, CornerRadius(bodyRadius))) }
            val disc = Path().apply { addOval(discBounds) }
            val shape = if (gap >= 0f) capsule.apply { addPath(disc) }
                else Path.combine(PathOperation.Union, capsule, disc)
            return Outline.Generic(shape)
        }

        val leftCenter = minOf(sourceCenter.x, bodyCenter.x)
        val rightCenter = maxOf(sourceCenter.x, bodyCenter.x)
        val path = Path()
        // Along the common centerline, the best the smooth minimum can bridge is half
        // its width. Include the pinch explicitly so a subpixel gap never gets skipped.
        if (gap >= blend / 2f) {
            val pinch = if (discOnLeft) (discBounds.right + body.left) / 2f
                else (body.right + discBounds.left) / 2f
            traceHorizontalSpan(path, horizontalEdge(leftCenter, bounds.left), horizontalEdge(leftCenter, pinch))
            traceHorizontalSpan(path, horizontalEdge(rightCenter, pinch), horizontalEdge(rightCenter, bounds.right))
        } else {
            traceHorizontalSpan(path, horizontalEdge(leftCenter, bounds.left), horizontalEdge(rightCenter, bounds.right))
        }
        return Outline.Generic(path)
    }

    private fun horizontalEdge(inside: Float, outside: Float): Float {
        var inner = inside
        var outer = outside
        repeat(14) {
            val x = (inner + outer) / 2f
            if (distance(x, bodyCenter.y) <= 0f) inner = x else outer = x
        }
        return (inner + outer) / 2f
    }

    internal fun horizontalHalfHeight(x: Float): Float? {
        if (distance(x, bodyCenter.y) > 0f) return null
        var inner = 0f
        var outer = bounds.bottom - bodyCenter.y
        // Both fields increase away from the shared centerline, so each vertical ray
        // has a single outer boundary even when the horizontal neck separates.
        repeat(12) {
            val height = (inner + outer) / 2f
            if (distance(x, bodyCenter.y + height) <= 0f) inner = height else outer = height
        }
        return (inner + outer) / 2f
    }

    private fun traceHorizontalSpan(path: Path, start: Float, end: Float) {
        val steps = ceil((end - start) / 8f).toInt().coerceIn(2, 192)
        val points = ArrayList<Offset>(steps + 8)
        fun append(from: Offset, to: Offset, depth: Int) {
            val chord = (from + to) * .5f
            if (depth > 0 && abs(distance(chord.x, bodyCenter.y + chord.y)) > .35f) {
                val boundary = Offset(chord.x, horizontalHalfHeight(chord.x) ?: 0f)
                append(from, boundary, depth - 1)
                append(boundary, to, depth - 1)
            } else {
                points.add(to)
            }
        }
        points.add(Offset(start, horizontalHalfHeight(start) ?: 0f))
        for (step in 1..steps) {
            val x = start + (end - start) * step / steps
            append(points.last(), Offset(x, horizontalHalfHeight(x) ?: 0f), 3)
        }
        val first = points.first()
        path.moveTo(first.x, bodyCenter.y - first.y)
        for (i in 1 until points.size) path.lineTo(points[i].x, bodyCenter.y - points[i].y)
        for (i in points.indices.reversed()) path.lineTo(points[i].x, bodyCenter.y + points[i].y)
        path.close()
    }

    /**
     * The rounded rectangle is its inset box expanded by the corner radius.
     * The segment from the nearest point on that box to the disc center crosses both shapes.
     */
    private fun overlapCenter(): Offset {
        val coreHalfWidth = halfWidth - bodyRadius
        val coreHalfHeight = halfHeight - bodyRadius
        val fromCenter = sourceCenter - bodyCenter
        val nearest = bodyCenter + Offset(
            fromCenter.x.coerceIn(-coreHalfWidth, coreHalfWidth),
            fromCenter.y.coerceIn(-coreHalfHeight, coreHalfHeight),
        )
        val separation = sourceCenter - nearest
        val reach = length(separation.x, separation.y)
        if (reach <= bodyRadius) return sourceCenter
        val overlap = ((reach - sourceRadius + bodyRadius) / 2f).coerceIn(0f, bodyRadius)
        return nearest + separation * (overlap / reach)
    }

    private fun bodyDistance(x: Float, y: Float): Float =
        roundedBoxDistance(x - bodyCenter.x, y - bodyCenter.y, halfWidth, halfHeight, bodyRadius)

    private fun distance(x: Float, y: Float): Float {
        val card = bodyDistance(x, y)
        if (discAbsorbed) return card
        val disc = length(x - sourceCenter.x, y - sourceCenter.y) - sourceRadius
        if (bodyAbsorbed) return disc
        // The smooth minimum matches the source-control fusion used in the bottom bar.
        val distance = minOf(card, disc)
        if (blend <= 0f) return distance
        val overlap = (blend - abs(card - disc)).coerceAtLeast(0f)
        return distance - overlap * overlap / (4f * blend)
    }
}

internal fun accountCardBodyDistance(bounds: Rect, cornerRadius: Float, point: Offset): Float {
    val halfWidth = bounds.width / 2f
    val halfHeight = bounds.height / 2f
    val radius = cornerRadius.coerceIn(0f, minOf(halfWidth, halfHeight).coerceAtLeast(0f))
    return roundedBoxDistance(point.x - bounds.center.x, point.y - bounds.center.y, halfWidth, halfHeight, radius)
}

private fun roundedBoxDistance(x: Float, y: Float, halfWidth: Float, halfHeight: Float, radius: Float): Float {
    val horizontal = abs(x) - halfWidth + radius
    val vertical = abs(y) - halfHeight + radius
    return length(maxOf(horizontal, 0f), maxOf(vertical, 0f)) + minOf(maxOf(horizontal, vertical), 0f) - radius
}

private fun roundedOutline(rect: Rect, radius: Float): Outline =
    if (radius <= 0f) Outline.Rectangle(rect) else Outline.Rounded(RoundRect(rect, CornerRadius(radius)))

private fun length(x: Float, y: Float): Float = sqrt(x * x + y * y)

private val fusionRays = List(72) { index ->
    val angle = 2 * PI * index / 72
    Offset(cos(angle).toFloat(), sin(angle).toFloat())
}
