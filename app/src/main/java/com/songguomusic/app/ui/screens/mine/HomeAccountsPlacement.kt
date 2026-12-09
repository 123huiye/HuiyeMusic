package com.songguomusic.app.ui.screens.mine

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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.referenceCardMorphTarget
import kotlin.math.roundToInt

/** Measurement and the static liquid destination share this same placement plan. */
internal data class HomeAccountsLayoutPlan(
    val constraints: Constraints,
    val safeBounds: IntRect,
    val source: Rect?,
    val iconInset: Int,
    val rowInset: Int,
) {
    fun bounds(measuredSize: IntSize): IntRect {
        val anchor = source ?: return IntRect(safeBounds.topLeft, measuredSize)
        // Use the production menu geometry: the source's center attaches to the nearest
        // row/icon column, with the same upwards choice and safety clamp as the reference.
        val target = referenceCardMorphTarget(anchor,
            Rect(safeBounds.left.toFloat(), safeBounds.top.toFloat(),
                safeBounds.right.toFloat(), safeBounds.bottom.toFloat()),
            measuredSize.width.toFloat(), measuredSize.height.toFloat(),
            iconInset = iconInset.toFloat(), rowInset = rowInset.toFloat()).target
        return IntRect(target.left.roundToInt(), target.top.roundToInt(),
            target.right.roundToInt(), target.bottom.roundToInt())
    }
}

/** A source selects the attached edge; its size and position never shrink the card budget. */
internal fun homeAccountsLayoutPlan(
    viewport: IntSize,
    safeBounds: IntRect,
    preferredWidth: Int,
    iconInset: Int,
    rowInset: Int,
    source: Rect?,
): HomeAccountsLayoutPlan {
    val validSource = source?.takeIf {
        it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() &&
            it.width > 0f && it.height > 0f &&
            it.overlaps(Rect(0f, 0f, viewport.width.toFloat(), viewport.height.toFloat()))
    }
    val width = preferredWidth.coerceIn(1, safeBounds.width)
    return HomeAccountsLayoutPlan(
        Constraints(minWidth = width, maxWidth = width, minHeight = 0, maxHeight = safeBounds.height),
        safeBounds, validSource, iconInset, rowInset,
    )
}

/** Fit the real account content, then attach it to the actual control inside safe display bounds. */
@Composable
internal fun HomeAccountsPlacement(
    anchor: () -> SurfaceAnchor?,
    horizontalPadding: Dp,
    modifier: Modifier = Modifier,
    onPlaced: (Rect) -> Unit = {},
    placeContent: () -> Boolean = { true },
    content: @Composable () -> Unit,
) {
    val safeInsets = WindowInsets.safeDrawing.union(WindowInsets.ime)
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
        val horizontalEdge = horizontalPadding.roundToPx()
        val verticalEdge = 12.dp.roundToPx()
        val iconInset = 28.dp.roundToPx()
        val rowInset = (6.dp + 44.dp / 2).roundToPx()
        val safeLeft = (safeInsets.getLeft(this, layoutDirection) + horizontalEdge).coerceIn(0, width - 1)
        val safeRight = (width - safeInsets.getRight(this, layoutDirection) - horizontalEdge)
            .coerceIn(safeLeft + 1, width)
        val safeTop = (safeInsets.getTop(this) + verticalEdge).coerceIn(0, height - 1)
        val safeBottom = (height - safeInsets.getBottom(this) - verticalEdge).coerceIn(safeTop + 1, height)
        val source = screenOrigin?.let { origin -> anchor()?.bounds?.translate(-origin) }
        val plan = homeAccountsLayoutPlan(IntSize(width, height),
            IntRect(safeLeft, safeTop, safeRight, safeBottom), safeRight - safeLeft,
            iconInset, rowInset, source)
        // Expanded content keeps the whole viewport and scrolls when necessary; the small
        // remaining space above a source or below the IME is never its measurement budget.
        val card = measurables.single().measure(plan.constraints)
        val destination = plan.bounds(IntSize(card.width, card.height))
        screenOrigin?.let { origin ->
            // This parent has no motion layer. Do not read transformed child coordinates
            // back into the endpoint of the same button-to-card animation.
            onPlaced(Rect(origin + Offset(destination.left.toFloat(), destination.top.toFloat()),
                Size(card.width.toFloat(), card.height.toFloat())))
        }
        layout(width, height) { if (placeContent()) card.place(destination.left, destination.top) }
    }
}
