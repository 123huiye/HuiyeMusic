package com.songguomusic.app.ui.motion

import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable as foundationClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role

/**
 * Records the finger in a fixed Root coordinate space. Pager still owns its drag and fling;
 * this only authorizes the actual hit target to recover a short tap whose down it consumed.
 * All methods run on the UI thread. The policy itself has no Compose or coroutine dependency.
 */
internal class PagerTapRecoveryController {
    private class Gesture(
        val id: Long,
        val pointerId: Long,
        val downTimeMillis: Long,
        val downX: Float,
        val downY: Float,
        val touchSlopSquared: Double,
        val longPressTimeoutMillis: Long,
        val eligible: Boolean,
        val homeDragTouchAtDown: Boolean,
    ) {
        var latestTimeMillis = downTimeMillis
        var upTimeMillis: Long? = null
        var maximumDistanceSquared = 0.0
        var crossedHorizontalTouchSlop = false
        var cancelled = false
        var candidate: Any? = null
        var candidateEnabled = false
        var nativeHandled = false
        var committed = false
    }

    private var nextId = 0L
    private var gesture: Gesture? = null

    /** Includes ordinary native gestures so a later DOWN also invalidates delayed native work. */
    val currentGestureId: Long?
        get() = gesture?.takeUnless { it.cancelled }?.id

    // Root's Initial pointer pass and the first Pager slot read run on the same UI thread.
    val hasSynchronousHorizontalTouch: Boolean
        get() = gesture?.let {
            !it.cancelled && it.upTimeMillis == null && it.crossedHorizontalTouchSlop
        } == true

    fun beginGesture(
        pointerId: Long,
        downTimeMillis: Long,
        x: Float,
        y: Float,
        touchSlop: Float,
        longPressTimeoutMillis: Long,
        pagerBusy: Boolean,
        allowed: Boolean,
        downConsumed: Boolean,
        isTouch: Boolean = true,
    ): Long {
        val valid = downTimeMillis >= 0L && x.isFinite() && y.isFinite() &&
            touchSlop.isFinite() && touchSlop >= 0f && longPressTimeoutMillis > 0L
        val id = ++nextId
        gesture = Gesture(
            id, pointerId, downTimeMillis, x, y,
            touchSlop.toDouble() * touchSlop.toDouble(), longPressTimeoutMillis,
            eligible = valid && pagerBusy && allowed && !downConsumed && isTouch,
            homeDragTouchAtDown = valid && !pagerBusy && allowed && !downConsumed && isTouch,
        ).also { it.cancelled = !valid }
        return id
    }

    /** The leaf must match the exact original down, not just a still-current pointer number. */
    fun gestureForDown(pointerId: Long, downTimeMillis: Long): Long? = gesture?.takeIf {
        it.eligible && !it.cancelled && !it.nativeHandled && !it.committed &&
            it.upTimeMillis == null && it.pointerId == pointerId && it.downTimeMillis == downTimeMillis
    }?.id

    fun observe(
        pointerId: Long,
        uptimeMillis: Long,
        x: Float,
        y: Float,
        pressed: Boolean,
        pointerCount: Int,
        allowed: Boolean = true,
    ) {
        val current = gesture ?: return
        if (current.cancelled) return
        if (!allowed || current.upTimeMillis != null || pointerId != current.pointerId ||
            uptimeMillis < current.latestTimeMillis || !x.isFinite() || !y.isFinite() ||
            pointerCount != if (pressed) 1 else 0
        ) {
            current.cancelled = true
            return
        }
        val dx = x.toDouble() - current.downX.toDouble()
        val dy = y.toDouble() - current.downY.toDouble()
        current.maximumDistanceSquared = maxOf(current.maximumDistanceSquared, dx * dx + dy * dy)
        current.latestTimeMillis = uptimeMillis
        if (!pressed) current.upTimeMillis = uptimeMillis
        if (pressed && current.homeDragTouchAtDown && !current.crossedHorizontalTouchSlop &&
            dx * dx > current.touchSlopSquared && kotlin.math.abs(dx) > kotlin.math.abs(dy)
        ) {
            current.crossedHorizontalTouchSlop = true
        }
    }

    /** Initial dispatch visits parents first, so the deepest hit target claims last. */
    fun claimCandidate(
        gestureId: Long,
        pointerId: Long,
        downTimeMillis: Long,
        candidate: Any,
        enabled: Boolean,
        downConsumed: Boolean,
    ): Boolean {
        if (!downConsumed || gestureForDown(pointerId, downTimeMillis) != gestureId) return false
        val current = gesture ?: return false
        current.candidate = candidate
        // A disabled nested control still blocks its parent's recovery.
        current.candidateEnabled = enabled
        return true
    }

    fun isWinningCandidate(gestureId: Long, candidate: Any): Boolean = gesture?.let {
        it.id == gestureId && !it.cancelled && !it.nativeHandled && it.candidate === candidate
    } == true

    /** Cancel fallback press feedback on the first disqualifying motion/time observation. */
    fun isTapEligible(gestureId: Long): Boolean = gesture?.let {
        it.id == gestureId && it.eligible && !it.cancelled && !it.nativeHandled && !it.committed &&
            it.maximumDistanceSquared <= it.touchSlopSquared &&
            it.latestTimeMillis - it.downTimeMillis < it.longPressTimeoutMillis
    } == true

    fun commit(
        gestureId: Long,
        candidate: Any,
        pointerId: Long,
        upTimeMillis: Long,
        upConsumed: Boolean,
        enabled: Boolean,
        allowed: Boolean,
    ): Boolean {
        val current = gesture ?: return false
        if (!isWinningCandidate(gestureId, candidate) || current.committed ||
            !current.eligible || !current.candidateEnabled || !enabled || !allowed || upConsumed ||
            current.pointerId != pointerId || current.upTimeMillis != upTimeMillis ||
            upTimeMillis < current.downTimeMillis ||
            upTimeMillis - current.downTimeMillis >= current.longPressTimeoutMillis ||
            current.maximumDistanceSquared > current.touchSlopSquared
        ) return false
        current.committed = true
        return true
    }

    fun markNativeHandled() {
        gesture?.nativeHandled = true
    }

    fun isCurrentGesture(gestureId: Long): Boolean = gesture?.let {
        it.id == gestureId && !it.cancelled
    } == true

    /** Also guards the callback after the Root dispatcher's short page alignment. */
    fun isRecoveryDispatchAllowed(gestureId: Long, candidate: Any): Boolean = gesture?.let {
        it.id == gestureId && !it.cancelled && !it.nativeHandled && it.committed &&
            it.candidateEnabled && it.candidate === candidate
    } == true

    fun cancelGesture(gestureId: Long? = null) {
        gesture?.takeIf { gestureId == null || it.id == gestureId }?.cancelled = true
    }

    fun withdrawCandidate(gestureId: Long, candidate: Any) {
        gesture?.takeIf { it.id == gestureId && it.candidate === candidate }?.cancelled = true
    }
}

internal class PagerTapRecoveryContext(
    val controller: PagerTapRecoveryController,
    val page: Int,
    val allowed: () -> Boolean,
    val dispatch: (gestureId: Long?, page: Int, action: () -> Unit) -> Unit,
)

/** Static locals retain their entire subtree when this per-owner identity stays stable. */
@Composable
internal fun rememberPagerTapRecoveryContext(
    controller: PagerTapRecoveryController,
    page: Int,
    owner: Any?,
    allowed: () -> Boolean,
    dispatch: (gestureId: Long?, page: Int, action: () -> Unit) -> Unit,
): PagerTapRecoveryContext = androidx.compose.runtime.key(controller, page, owner) {
    // Keep callback cells inside the owner key: an obsolete context must never
    // adopt a different owner's dispatch closure after a navigation replacement.
    val currentAllowed by rememberUpdatedState(allowed)
    val currentDispatch by rememberUpdatedState(dispatch)
    remember {
        PagerTapRecoveryContext(controller, page,
            allowed = { currentAllowed() },
            dispatch = { gestureId, targetPage, action -> currentDispatch(gestureId, targetPage, action) })
    }
}

/** Provide only inside the real Root pages; modal contents explicitly provide null. */
internal val LocalPagerTapRecovery = staticCompositionLocalOf<PagerTapRecoveryContext?> { null }

/**
 * Attach after the Root's input shield and before HorizontalPager's Scrollable, on an ancestor
 * whose coordinates do not move with a page. Busy is sampled before native immediate drag.
 */
@Composable
internal fun Modifier.observePagerTapRecovery(
    controller: PagerTapRecoveryController,
    pagerBusy: () -> Boolean,
    allowed: () -> Boolean,
    onUserInput: (Boolean) -> Unit = {},
): Modifier {
    val currentBusy by rememberUpdatedState(pagerBusy)
    val currentAllowed by rememberUpdatedState(allowed)
    val currentOnUserInput by rememberUpdatedState(onUserInput)
    return pointerInput(controller) {
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val busyAtDown = currentBusy()
                if (currentAllowed() && !down.isConsumed && down.type == PointerType.Touch) {
                    currentOnUserInput(busyAtDown)
                }
                val id = controller.beginGesture(
                    pointerId = down.id.value,
                    downTimeMillis = down.uptimeMillis,
                    x = down.position.x,
                    y = down.position.y,
                    touchSlop = viewConfiguration.touchSlop,
                    longPressTimeoutMillis = viewConfiguration.longPressTimeoutMillis,
                    pagerBusy = busyAtDown,
                    allowed = currentAllowed(),
                    downConsumed = down.isConsumed,
                    isTouch = down.type == PointerType.Touch,
                )
                controller.observe(
                    down.id.value, down.uptimeMillis, down.position.x, down.position.y,
                    pressed = true, pointerCount = currentEvent.changes.count { it.pressed },
                    allowed = currentAllowed(),
                )
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    if (change == null) {
                        controller.cancelGesture(id)
                    } else {
                        controller.observe(
                            change.id.value, change.uptimeMillis, change.position.x, change.position.y,
                            change.pressed, event.changes.count { it.pressed }, currentAllowed(),
                        )
                    }
                    // Keep the UP token: Final visits this ancestor before the actual leaf.
                } while (event.changes.any { it.pressed })
            }
        } finally {
            controller.cancelGesture()
        }
    }
}

internal class PagerTapTarget(
    val modifier: Modifier,
    val onClick: () -> Unit,
    val interactionSource: MutableInteractionSource?,
)

/** Adds no clickable/semantics node; suitable for an existing Material IconButton. */
@Composable
internal fun rememberPagerTapTarget(
    onClick: () -> Unit,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
): PagerTapTarget {
    val context = LocalPagerTapRecovery.current
        ?: return PagerTapTarget(Modifier, onClick, interactionSource)
    val controller = context.controller
    val candidate = remember(controller, context.page) { Any() }
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val currentContext by rememberUpdatedState(context)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentSource by rememberUpdatedState(source)
    DisposableEffect(controller, candidate) {
        onDispose {
            controller.currentGestureId?.let { controller.withdrawCandidate(it, candidate) }
        }
    }
    val nativeOnClick = remember(controller, candidate) {
        {
            controller.markNativeHandled()
            val owner = currentContext
            owner.dispatch(null, owner.page, currentOnClick)
        }
    }
    val observer = Modifier.pointerInput(controller, candidate) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val gestureId = controller.gestureForDown(down.id.value, down.uptimeMillis)
                ?: return@awaitEachGesture
            if (!controller.claimCandidate(
                    gestureId, down.id.value, down.uptimeMillis, candidate,
                    currentEnabled, downConsumed = down.isConsumed,
                )
            ) return@awaitEachGesture
            var press: PressInteraction.Press? = null
            var pressSource: MutableInteractionSource? = null
            var sawUp = false
            try {
                // All descendants have now claimed in Initial. Only the winner shows feedback.
                awaitPointerEvent(PointerEventPass.Main)
                if (controller.isTapEligible(gestureId) && controller.isWinningCandidate(gestureId, candidate) &&
                    currentEnabled && currentContext.allowed()
                ) {
                    val interaction = PressInteraction.Press(down.position)
                    val feedbackSource = currentSource
                    if (feedbackSource.tryEmit(interaction)) {
                        press = interaction
                        pressSource = feedbackSource
                    }
                }
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.changedToUpIgnoreConsumed()) {
                        sawUp = true
                        val owner = currentContext
                        val committed = controller.commit(
                            gestureId, candidate, change.id.value, change.uptimeMillis,
                            upConsumed = change.isConsumed,
                            enabled = currentEnabled,
                            allowed = owner.allowed(),
                        )
                        if (committed) {
                            press?.let { pressSource?.tryEmit(PressInteraction.Release(it)) }
                            press = null
                            val action = currentOnClick
                            owner.dispatch(gestureId, owner.page) {
                                val latestOwner = currentContext
                                if (controller.isRecoveryDispatchAllowed(gestureId, candidate) &&
                                    currentEnabled && latestOwner.controller === controller &&
                                    latestOwner.page == owner.page && latestOwner.allowed()
                                ) action()
                            }
                        }
                        break
                    }
                    if (!controller.isTapEligible(gestureId) ||
                        event.changes.count { it.pressed } != 1
                    ) break
                }
            } finally {
                press?.let { pressSource?.tryEmit(PressInteraction.Cancel(it)) }
                if (!sawUp) controller.withdrawCandidate(gestureId, candidate)
            }
        }
    }
    return PagerTapTarget(observer, nativeOnClick, source)
}

/** Preserve Foundation's normal path exactly when no Root recovery context is present. */
@Composable
internal fun Modifier.rootPagerAwareClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier {
    if (LocalPagerTapRecovery.current == null) {
        return foundationClickable(enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = onClick)
    }
    val source = remember { MutableInteractionSource() }
    val target = rememberPagerTapTarget(onClick, enabled, source)
    return then(target.modifier).foundationClickable(
        interactionSource = source, indication = LocalIndication.current,
        enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = target.onClick,
    )
}

@Composable
internal fun Modifier.rootPagerAwareClickable(
    interactionSource: MutableInteractionSource?,
    indication: Indication?,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier {
    if (LocalPagerTapRecovery.current == null) {
        return foundationClickable(
            interactionSource = interactionSource, indication = indication,
            enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = onClick,
        )
    }
    val target = rememberPagerTapTarget(onClick, enabled, interactionSource)
    return then(target.modifier).foundationClickable(
        interactionSource = target.interactionSource, indication = indication,
        enabled = enabled, onClickLabel = onClickLabel, role = role, onClick = target.onClick,
    )
}
