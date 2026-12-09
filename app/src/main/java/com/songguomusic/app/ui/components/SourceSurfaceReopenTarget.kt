package com.songguomusic.app.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntRect
import com.songguomusic.app.ui.motion.SurfaceAnchor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Screen-space inputs; returns permitted opener pixels in host-local coordinates.
 * Null card bounds are unknown and fail closed. A measured valid empty card has no painted
 * obstruction. A declared shared reopen owner keeps its clipped source footprint stable.
 * Inward rounding prevents a fractional boundary from gaining a hit pixel. */
internal fun sourceSurfaceReopenRegions(
    sourceBounds: Rect?,
    movingCardBounds: Rect?,
    hostBounds: Rect?,
    sourceVisibleBounds: Rect? = null,
    sharedReopenOwner: Boolean = false,
): List<IntRect> {
    if (sourceBounds == null || !sourceBounds.reopenRectValid() ||
        hostBounds == null || !hostBounds.reopenRectValid() ||
        movingCardBounds == null || !movingCardBounds.reopenRectValid(allowEmpty = true)) return emptyList()
    if (sourceVisibleBounds != null && !sourceVisibleBounds.reopenRectValid()) return emptyList()
    val visibleSource = if (sourceVisibleBounds == null) sourceBounds
        else reopenIntersection(sourceBounds, sourceVisibleBounds) ?: return emptyList()
    val clipped = reopenIntersection(visibleSource, hostBounds) ?: return emptyList()
    // Only an explicit same-action owner may bridge the moving card/source boundary.
    // The source, visibility, host and measured card validity checks above still apply.
    val covered = if (sharedReopenOwner || movingCardBounds.width == 0f || movingCardBounds.height == 0f) null
        else reopenIntersection(clipped, movingCardBounds)
    val pieces = if (covered == null) listOf(clipped) else listOf(
        Rect(clipped.left, clipped.top, clipped.right, covered.top),
        Rect(clipped.left, covered.bottom, clipped.right, clipped.bottom),
        Rect(clipped.left, covered.top, covered.left, covered.bottom),
        Rect(covered.right, covered.top, clipped.right, covered.bottom),
    )
    return pieces.mapNotNull { piece ->
        val local = piece.translate(-hostBounds.topLeft)
        val result = IntRect(ceil(local.left).toInt(), ceil(local.top).toInt(),
            floor(local.right).toInt(), floor(local.bottom).toInt())
        result.takeIf { it.width > 0 && it.height > 0 }
    }
}

/** Recheck the actual DOWN screen coordinate against the latest live, clipped geometry. */
internal fun sourceSurfaceReopenHit(pointInScreen: Offset, regions: List<IntRect>, hostBounds: Rect?): Boolean {
    if (!pointInScreen.x.isFinite() || !pointInScreen.y.isFinite() ||
        hostBounds == null || !hostBounds.reopenRectValid() || !hostBounds.contains(pointInScreen)) return false
    val local = pointInScreen - hostBounds.topLeft
    return regions.any { local.x >= it.left && local.x < it.right && local.y >= it.top && local.y < it.bottom }
}

private fun Rect.reopenRectValid(allowEmpty: Boolean = false): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        width.isFinite() && height.isFinite() &&
        if (allowEmpty) width >= 0f && height >= 0f else width > 0f && height > 0f

private fun reopenIntersection(a: Rect, b: Rect): Rect? =
    Rect(max(a.left, b.left), max(a.top, b.top), min(a.right, b.right), min(a.bottom, b.bottom))
        .takeIf { it.width > 0f && it.height > 0f }

/** Re-entry for a coexisting, still-visible source control while its card is closing.
 * Place after the modal's existing scrim/card. This draws nothing and adds no full-window
 * pointer node: all other pixels retain the modal's original shielding. Card bounds must
 * describe current painted screen bounds, not its static destination or layout rectangle. */
@Composable
internal fun SourceSurfaceReopenTarget(
    enabled: Boolean,
    sourceAnchor: () -> SurfaceAnchor?,
    movingCardBounds: () -> Rect?,
    onReopen: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    testTag: String = "source_surface_reopen_target",
    sharedReopenOwner: Boolean = false,
    keyboardSelectable: Boolean = false,
) {
    var hostBounds by remember { mutableStateOf<Rect?>(null) }
    val hostCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentSource by rememberUpdatedState(sourceAnchor)
    val currentCard by rememberUpdatedState(movingCardBounds)
    val currentSharedReopenOwner by rememberUpdatedState(sharedReopenOwner)
    val currentReopen by rememberUpdatedState(onReopen)
    val anchor = if (enabled) sourceAnchor() else null
    val regions = if (enabled) sourceSurfaceReopenRegions(anchor?.bounds, movingCardBounds(),
        hostBounds, anchor?.visibleBounds, sharedReopenOwner) else emptyList()
    val tryReopen: (Offset?) -> Boolean = { point ->
        val liveHost = reopenHostBounds(hostCoordinates[0])
        val liveSource = currentSource()
        val liveRegions = if (currentEnabled) sourceSurfaceReopenRegions(liveSource?.bounds,
            currentCard(), liveHost, liveSource?.visibleBounds, currentSharedReopenOwner) else emptyList()
        val allowed = if (point == null) liveRegions.isNotEmpty()
            else sourceSurfaceReopenHit(point, liveRegions, liveHost)
        if (allowed) currentReopen()
        allowed
    }
    val inheritedConfiguration = LocalViewConfiguration.current
    val exactBoundsConfiguration = remember(inheritedConfiguration) {
        object : ViewConfiguration by inheritedConfiguration {
            override val minimumTouchTargetSize: DpSize = DpSize.Zero
        }
    }
    // A thin exposed strip must not expand to48dp across the moving card or other controls.
    CompositionLocalProvider(LocalViewConfiguration provides exactBoundsConfiguration) {
        Layout(modifier = modifier.fillMaxSize().onGloballyPositioned { coordinates ->
            hostCoordinates[0] = coordinates
            val next = reopenHostBounds(coordinates)
            if (hostBounds != next) hostBounds = next
        }, content = {
            regions.forEachIndexed { index, _ ->
                key(index) {
                    SourceSurfaceReopenPiece(testTag, contentDescription, exposeSemantics = index == 0,
                        keyboardSelectable = keyboardSelectable, tryReopen = tryReopen)
                }
            }
        }) { measurables, constraints ->
            val width = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
            val height = if (constraints.hasBoundedHeight) constraints.maxHeight else constraints.minHeight
            val placeables = measurables.mapIndexed { index, measurable ->
                val region = regions[index]
                measurable.measure(Constraints.fixed(region.width, region.height))
            }
            layout(width, height) {
                placeables.forEachIndexed { index, placeable ->
                    val region = regions[index]
                    placeable.place(region.left, region.top)
                }
            }
        }
    }
}

@Composable
private fun SourceSurfaceReopenPiece(
    testTag: String,
    description: String,
    exposeSemantics: Boolean,
    keyboardSelectable: Boolean,
    tryReopen: (Offset?) -> Boolean,
) {
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val currentTryReopen by rememberUpdatedState(tryReopen)
    val semantics = if (exposeSemantics) Modifier.testTag(testTag).semantics {
        contentDescription = description
        role = Role.Button
        onClick { currentTryReopen(null) }
    } else Modifier.clearAndSetSemantics { }
    // Re-grab on the legal Main-pass DOWN before a closing completion can dispose this
    // target. The only hit nodes are these measured pieces, with no Initial-pass handler.
    Box(Modifier.clipToBounds().onGloballyPositioned { coordinates[0] = it }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                val screen = runCatching {
                    coordinates[0]?.takeIf { it.isAttached }?.localToScreen(down.position)
                }.getOrNull()
                if (screen == null || !currentTryReopen(screen)) return@awaitEachGesture
                // Synchronous reopen cancels the old completion. Never repeat it on UP.
                down.consume()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }.then(if (keyboardSelectable) Modifier.onKeyEvent { event ->
            val activation = event.key == Key.Enter || event.key == Key.NumPadEnter ||
                event.key == Key.DirectionCenter || event.key == Key.Spacebar
            if (activation) {
                if (event.type == KeyEventType.KeyUp) currentTryReopen(null)
                true
            } else false
        }.focusable() else Modifier).then(semantics))
}

/** This host is an untransformed modal viewport; reject unexpected scale/rotation rather
 * than subtracting a guessed status-bar inset or mapping a transformed rectangle wrongly. */
private fun reopenHostBounds(coordinates: LayoutCoordinates?): Rect? {
    if (coordinates == null || !coordinates.isAttached || coordinates.size.width <= 0 || coordinates.size.height <= 0) return null
    return runCatching {
        val origin = coordinates.localToScreen(Offset.Zero)
        val x = coordinates.localToScreen(Offset(coordinates.size.width.toFloat(), 0f)) - origin
        val y = coordinates.localToScreen(Offset(0f, coordinates.size.height.toFloat())) - origin
        if (!origin.x.isFinite() || !origin.y.isFinite() || !x.x.isFinite() || !x.y.isFinite() ||
            !y.x.isFinite() || !y.y.isFinite() || abs(x.x - coordinates.size.width) > .5f ||
            abs(x.y) > .5f || abs(y.x) > .5f || abs(y.y - coordinates.size.height) > .5f) null
        else Rect(origin, Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
    }.getOrNull()
}
