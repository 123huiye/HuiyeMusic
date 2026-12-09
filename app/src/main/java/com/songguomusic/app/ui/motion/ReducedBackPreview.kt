package com.songguomusic.app.ui.motion

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.*
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner

internal fun reducedBackProgress(progress: Float): Float = .5f * limitedBackPreviewProgress(progress)

/** Direct through the first quarter, then eases out to a maximum preview of one half. */
internal fun limitedBackPreviewProgress(progress: Float): Float {
    if (!progress.isFinite()) return 0f
    val position = progress.coerceIn(0f, 1f)
    if (position <= .25f) return position
    val remaining = (1f - position) / .75f
    return .5f - .25f * remaining * remaining * remaining
}

/** Cards start their return path but keep most of their body visible until release. */
internal fun cardBackPreviewProgress(progress: Float, fromReducedBridge: Boolean = false): Float {
    if (!progress.isFinite()) return 0f
    val fraction = if (fromReducedBridge) progress.coerceIn(0f, .25f) / .25f
        else limitedBackPreviewProgress(progress) / .5f
    return .12f * fraction
}

/**
 * Bounded rubber-band preview for interactive vertical pull-down on L5 modal sheets.
 * Responsive near rest, then smoothly tightens toward [maxPreview] so the sheet signals
 * return intent without travelling all the way across the screen before finger release.
 */
internal fun sheetPullPreviewProgress(
    dragPx: Float,
    thresholdPx: Float,
    maxPreview: Float = com.songguomusic.app.ui.glass.UiLayerSpec.SheetPullPreviewMax,
): Float {
    if (!dragPx.isFinite() || dragPx <= 0f) return 0f
    val scale = (thresholdPx * com.songguomusic.app.ui.glass.UiLayerSpec.SheetPullPreviewResistanceRatio)
        .coerceAtLeast(1f)
    val ratio = dragPx / scale
    return (maxPreview * (ratio / (1f + ratio))).coerceIn(0f, maxPreview)
}

/**
 * Bounded rubber-band preview for interactive downward pull-to-dismiss on the Full Player.
 * Keeps the player anchored in a restrained return preview instead of following across 100% height.
 */
internal fun playerPullPreviewProgress(
    dragPx: Float,
    travelPx: Float,
    maxPreview: Float = com.songguomusic.app.ui.glass.UiLayerSpec.PlayerPullPreviewMax,
): Float {
    if (!dragPx.isFinite() || dragPx <= 0f) return 0f
    val dismissThreshold = (travelPx * com.songguomusic.app.ui.glass.UiLayerSpec.PlayerPullDismissThresholdFraction)
        .coerceAtLeast(1f)
    val scale = (dismissThreshold * com.songguomusic.app.ui.glass.UiLayerSpec.PlayerPullPreviewResistanceRatio)
        .coerceAtLeast(1f)
    val ratio = dragPx / scale
    return (maxPreview * (ratio / (1f + ratio))).coerceIn(0f, maxPreview)
}

/** NavHost keeps its own stack, cancellation and commit; only preview progress is attenuated. */
internal class PageBackGesture {
    var dragging by mutableStateOf(false)
        internal set
}
internal val LocalPageBackGesture = staticCompositionLocalOf { PageBackGesture() }

internal class ReducedBackOwner(override val lifecycle: Lifecycle, val gesture: PageBackGesture) :
    OnBackPressedCallback(false), OnBackPressedDispatcherOwner, NavigationEventDispatcherOwner {
    private var legacyCallbacksEnabled = false
    private var navigationHandlersEnabled = false
    private var gestureUsesNavigationEvents = false
    override val onBackPressedDispatcher = OnBackPressedDispatcher(null, Consumer {
        legacyCallbacksEnabled = it
        updateEnabled()
    })
    private val navigationInput = object : NavigationEventInput() {
        override fun onHasEnabledHandlersChanged(hasEnabledHandlers: Boolean) {
            navigationHandlersEnabled = hasEnabledHandlers
            updateEnabled()
        }
        fun started(event: NavigationEvent) = dispatchOnBackStarted(event)
        fun progressed(event: NavigationEvent) = dispatchOnBackProgressed(event)
        fun cancelled() = dispatchOnBackCancelled()
        fun completed() = dispatchOnBackCompleted()
    }
    override val navigationEventDispatcher = NavigationEventDispatcher().apply {
        addInput(navigationInput)
    }
    private fun updateEnabled() {
        isEnabled = legacyCallbacksEnabled || navigationHandlersEnabled
    }
    private fun BackEventCompat.reduced() = BackEventCompat(
        touchX, touchY, reducedBackProgress(progress), swipeEdge, frameTimeMillis,
    )
    private fun BackEventCompat.navigationEvent() = NavigationEvent(
        swipeEdge = swipeEdge, progress = reducedBackProgress(progress),
        touchX = touchX, touchY = touchY, frameTimeMillis = frameTimeMillis,
    )
    override fun handleOnBackStarted(backEvent: BackEventCompat) {
        gesture.dragging = true
        gestureUsesNavigationEvents = navigationHandlersEnabled
        if (gestureUsesNavigationEvents) navigationInput.started(backEvent.navigationEvent())
        else onBackPressedDispatcher.dispatchOnBackStarted(backEvent.reduced())
    }
    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
        if (gestureUsesNavigationEvents) navigationInput.progressed(backEvent.navigationEvent())
        else onBackPressedDispatcher.dispatchOnBackProgressed(backEvent.reduced())
    }
    override fun handleOnBackCancelled() {
        gesture.dragging = false
        if (gestureUsesNavigationEvents) navigationInput.cancelled()
        else onBackPressedDispatcher.dispatchOnBackCancelled()
        gestureUsesNavigationEvents = false
    }
    override fun handleOnBackPressed() {
        val useNavigationEvents = if (gesture.dragging) gestureUsesNavigationEvents else navigationHandlersEnabled
        gesture.dragging = false
        gestureUsesNavigationEvents = false
        if (useNavigationEvents) navigationInput.completed() else onBackPressedDispatcher.onBackPressed()
    }
    fun dispose() {
        remove()
        navigationEventDispatcher.dispose()
        gesture.dragging = false
    }
}

@Composable
internal fun ReducedBackPreview(content: @Composable () -> Unit) {
    val parent = LocalOnBackPressedDispatcherOwner.current ?: return content()
    val bridge = remember(parent) { ReducedBackOwner(parent.lifecycle, PageBackGesture()) }
    DisposableEffect(parent, bridge) {
        parent.onBackPressedDispatcher.addCallback(parent, bridge)
        onDispose { bridge.dispose() }
    }
    CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides bridge,
        // New NavHost/BackHandler read this owner first. Both APIs must use the
        // same reduced input path, rather than finding the Activity through the View tree.
        LocalNavigationEventDispatcherOwner provides bridge,
        LocalPageBackGesture provides bridge.gesture, content = content)
}
