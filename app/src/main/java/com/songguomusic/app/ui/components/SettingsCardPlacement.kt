package com.songguomusic.app.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.referenceAnchoredCardTarget
import kotlin.math.roundToInt

/** The same measurement/placement plan drives Layout and its untransformed motion target. */
internal data class SettingsCardLayoutPlan(
    val constraints: Constraints,
    val safeBounds: IntRect,
    val source: Rect?,
    val centerYFraction: Float? = null,
    val centerYPx: Float? = null,
    val followSourceUpward: Boolean = false,
) {
    fun bounds(measuredSize: IntSize): IntRect {
        val center = centerYFraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        if (center != null) {
            val left = safeBounds.left + (safeBounds.width - measuredSize.width) / 2
            val targetY = centerYPx?.takeIf { it.isFinite() }
                ?: (safeBounds.top + safeBounds.height * center)
            val defaultTop = targetY - measuredSize.height / 2f
            // A scrolled opener can lift this card, but never changes its measured size
            // or pulls it down. The topmost navigation keeps its hard safety boundary.
            val preferredTop = if (followSourceUpward && source != null)
                minOf(defaultTop, source.top) else defaultTop
            val top = preferredTop
                .roundToInt().coerceIn(safeBounds.top,
                    (safeBounds.bottom - measuredSize.height).coerceAtLeast(safeBounds.top))
            return IntRect(IntOffset(left, top), measuredSize)
        }
        val anchor = source
        if (anchor == null) return IntRect(IntOffset(
            safeBounds.left + (safeBounds.width - measuredSize.width) / 2,
            safeBounds.top + (safeBounds.height - measuredSize.height) / 2,
        ), measuredSize)
        // Keep the existing source-relative vertical position so the card remains
        // attached to its button. Only its horizontal endpoint is centered.
        val target = referenceAnchoredCardTarget(anchor,
            Rect(safeBounds.left.toFloat(), safeBounds.top.toFloat(),
                safeBounds.right.toFloat(), safeBounds.bottom.toFloat()),
            measuredSize.width.toFloat(), measuredSize.height.toFloat())
        val left = safeBounds.left + (safeBounds.width - measuredSize.width) / 2
        return IntRect(left, target.top.roundToInt(),
            left + measuredSize.width, target.bottom.roundToInt())
    }
}

/** A source chooses the travelling origin, never a smaller Settings measurement budget. */
internal fun settingsCardLayoutPlan(
    viewport: IntSize,
    safeBounds: IntRect,
    preferredWidth: Int,
    source: Rect?,
    centerYFraction: Float? = null,
    followSourceUpward: Boolean = false,
    centerInSafeArea: Boolean = false,
): SettingsCardLayoutPlan {
    val validSource = settingsCardValidSource(viewport, source)
    val width = preferredWidth.coerceAtMost(safeBounds.width)
    val fraction = centerYFraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    val center = fraction?.let {
        // Center against the full screen, then fit both halves around that same point.
        // An exceptionally small/occluded viewport falls back to its usable midpoint.
        val requested = if (centerInSafeArea) safeBounds.top + safeBounds.height * it
            else viewport.height * it
        if (requested >= safeBounds.top + .5f && requested <= safeBounds.bottom - .5f) requested
        else safeBounds.top + safeBounds.height / 2f
    }
    val maxHeight = center?.let {
        (2f * minOf(it - safeBounds.top, safeBounds.bottom - it)).toInt()
            .coerceIn(1, safeBounds.height)
    } ?: safeBounds.height
    return SettingsCardLayoutPlan(
        Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = maxHeight),
        safeBounds, validSource, fraction, center, followSourceUpward,
    )
}

private fun settingsCardValidSource(viewport: IntSize, source: Rect?): Rect? = source?.takeIf {
        it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() &&
            it.width > 0f && it.height > 0f &&
            it.overlaps(Rect(0f, 0f, viewport.width.toFloat(), viewport.height.toFloat()))
}

/** Let a visible opener meet the bottom edge without crossing system or IME insets. */
internal fun settingsCardSafeBottom(
    defaultBottom: Int, systemBottom: Int, viewport: IntSize, source: Rect?,
): Int {
    val anchorBottom = settingsCardValidSource(viewport, source)?.bottom
        ?.takeIf { it <= systemBottom.toFloat() }?.roundToInt() ?: defaultBottom
    return anchorBottom.coerceIn(defaultBottom, systemBottom)
}

/** Fit the complete Settings card first, retaining the reference's source-corner attachment. */
@Composable
internal fun SettingsCardPlacement(
    anchor: () -> SurfaceAnchor?,
    modifier: Modifier = Modifier,
    onPlaced: (Rect) -> Unit = {},
    placeContent: () -> Boolean = { true },
    centerYFraction: Float? = null,
    bottomClearance: Dp = 0.dp,
    topClearance: Dp = 0.dp,
    followSourceUpward: Boolean = false,
    horizontalPadding: Dp = 12.dp,
    centerAboveIme: Boolean = false,
    content: @Composable () -> Unit,
) {
    // One owner applies these insets. The frame's settings branch does not also
    // use navigationBarsPadding/imePadding, including while the IME is animating.
    val safeInsets = WindowInsets.safeDrawing.union(WindowInsets.ime)
    val imeInsets = WindowInsets.ime
    var screenOrigin by remember { mutableStateOf<Offset?>(null) }
    Layout(
        modifier = modifier.fillMaxSize().onGloballyPositioned {
            screenOrigin = it.localToScreen(Offset.Zero)
        },
        content = content,
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        if (width == 0 || height == 0) return@Layout layout(width, height) { }
        val edge = 12.dp.roundToPx()
        val horizontal = horizontalPadding.roundToPx()
        val safeLeft = (safeInsets.getLeft(this, layoutDirection) + horizontal).coerceIn(0, width - 1)
        val safeRight = (width - safeInsets.getRight(this, layoutDirection) - horizontal)
            .coerceIn(safeLeft + 1, width)
        val clearanceTop = if (topClearance.value.isFinite()) topClearance.roundToPx().coerceIn(0, height) else 0
        val safeTop = (safeInsets.getTop(this) + edge + clearanceTop).coerceIn(0, height - 1)
        val systemBottom = (height - safeInsets.getBottom(this)).coerceIn(safeTop + 1, height)
        val defaultBottom = (systemBottom - edge).coerceIn(safeTop + 1, systemBottom)
        val source = screenOrigin?.let { origin -> anchor()?.bounds?.translate(-origin) }
        val centered = centerYFraction?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        val clearance = if (bottomClearance.value.isFinite()) bottomClearance.roundToPx().coerceAtLeast(0) else 0
        val safeBottom = if (centered != null || clearance > 0)
            (defaultBottom - clearance).coerceAtLeast(safeTop + 1)
            else settingsCardSafeBottom(defaultBottom, systemBottom, IntSize(width, height), source)
        val safeWidth = safeRight - safeLeft

        // The control supplies the motion origin and attached corner. Measure the complete
        // card before the common reference geometry chooses its safe destination.
        val preferredWidth = safeWidth
        val plan = settingsCardLayoutPlan(IntSize(width, height),
            IntRect(safeLeft, safeTop, safeRight, safeBottom), preferredWidth, source, centered,
            followSourceUpward, centerInSafeArea = centerAboveIme && imeInsets.getBottom(this) > 0)
        // Measure against the whole usable viewport. In particular, a bottom source must
        // not turn the existing 440-540dp Settings body into a 240dp scroll viewport.
        val card = measurables.single().measure(plan.constraints)
        val destination = plan.bounds(IntSize(card.width, card.height))
        screenOrigin?.let { origin ->
            // Supply the static destination directly. Reading a child's global
            // coordinates after its graphics layer moves would feed animation
            // translation back into the next frame's endpoint.
            onPlaced(Rect(origin + Offset(destination.left.toFloat(), destination.top.toFloat()),
                Size(card.width.toFloat(), card.height.toFloat())))
        }
        layout(width, height) {
            // The opening/return modifier supplies the only animated translation.
            if (placeContent()) card.place(destination.left, destination.top)
        }
    }
}
