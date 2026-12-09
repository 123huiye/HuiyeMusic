package com.songguomusic.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.IdentityHashMap

internal const val GlassDialogSiblingOverlayTag = "qq_same_window_overlay"

/** Back alone may use this Window. Window sizing/bar policy still resolves its real provider. */
internal val LocalModalSheetBackWindow = staticCompositionLocalOf<Window?> { null }

/** One live parent Window; no composition locals or sampled pixels are retained here. */
internal class GlassDialogSiblingOverlayHost(
    val window: Window,
    val decorView: ViewGroup,
    val parentContentView: ViewGroup,
    val ownerView: View,
) {
    fun canAttach(): Boolean {
        val lifecycleOwner = ownerView.findViewTreeLifecycleOwner()
        return window.decorView === decorView && decorView.isAttachedToWindow &&
            parentContentView.isAttachedToWindow && ownerView.isAttachedToWindow &&
            parentContentView.rootView === decorView && ownerView.rootView === decorView &&
            lifecycleOwner != null && lifecycleOwner.lifecycle.currentState != Lifecycle.State.DESTROYED &&
            ownerView.findViewTreeViewModelStoreOwner() != null &&
            ownerView.findViewTreeSavedStateRegistryOwner() != null
    }
}

/** Resolve a real host from the parent's content, never from an inherited Back override. */
@Composable
internal fun rememberGlassDialogSiblingOverlayHost(): GlassDialogSiblingOverlayHost? {
    val view = LocalView.current
    return remember(view) {
        val parent = view.parent as? ViewGroup
        val dialogWindow = (parent as? DialogWindowProvider)?.window
        val window = dialogWindow ?: view.context.siblingOverlayActivityWindow()
            ?.takeIf { view.rootView === it.decorView }
        val decor = window?.decorView as? ViewGroup
        if (parent != null && window != null && decor != null) {
            GlassDialogSiblingOverlayHost(window, decor, parent, view)
        } else null
    }
}

private fun Context.siblingOverlayActivityWindow(): Window? {
    var candidate = this
    repeat(16) {
        if (candidate is Activity) return (candidate as Activity).window
        val base = (candidate as? ContextWrapper)?.baseContext ?: return null
        if (base === candidate) return null
        candidate = base
    }
    return null
}

/** A retiring drawing keeps its ViewRoot, but gives a new native DOWN to the real sibling below. */
private class GlassDialogSiblingOverlayFrame(
    context: Context,
    private val retiringInput: () -> Boolean,
) : FrameLayout(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (retiringInput()) false else super.dispatchTouchEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        if (retiringInput()) false else super.dispatchGenericMotionEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (retiringInput()) return false
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean {
        if (retiringInput()) return false
        super.performClick()
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (retiringInput()) return false
        super.onGenericMotionEvent(event)
        return true
    }
}

private fun View.isInsideSiblingOverlay(ancestor: View): Boolean {
    var candidate: View? = this
    while (candidate != null) {
        if (candidate === ancestor) return true
        candidate = candidate.parent as? View
    }
    return false
}

/** Restore a parent's original policy only after its last active modal releases it. */
private class GlassDialogSiblingParentPolicy(private val parent: ViewGroup) {
    private var modal = false
    private var accessibility = parent.importantForAccessibility
    private var focusability = parent.descendantFocusability

    fun apply(active: Boolean) {
        if (active) {
            if (!modal) {
                accessibility = parent.importantForAccessibility
                focusability = parent.descendantFocusability
                modal = true
            }
            parent.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            parent.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        } else if (modal) {
            modal = false
            // Another owner outside this lease table may have changed a field meanwhile.
            if (parent.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                parent.importantForAccessibility = accessibility
            if (parent.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS)
                parent.descendantFocusability = focusability
        }
    }
}

/** Native views only, bounded by the overlays currently mounted in this Decor. */
private class GlassDialogSiblingDecorPolicy(val decor: ViewGroup, private val window: Window) {
    private val leases = mutableListOf<GlassDialogSiblingOverlayLease>()
    private val parents = IdentityHashMap<ViewGroup, GlassDialogSiblingParentPolicy>()
    private var restoreFocus: View? = decor.findFocus()
    private var restoreOwner: View? = null
    private var restoreSoftInputAdjust: Int? = null
    private var appliedSoftInputAdjust: Int? = null
    private var softInputFocusObserver: android.view.ViewTreeObserver? = null
    private val softInputFocusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
        if (hasFocus) {
            val requested = leases.lastOrNull { it.softInputAdjustMode != null }?.softInputAdjustMode
            val current = window.attributes.softInputMode
            val mask = android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
            // On return from another app the server can fall back to PAN while
            // this Window's client-side attributes still say RESIZE. Reassert
            // only the adjustment we still own; leave a newer external mode alone.
            if (requested != null && requested == appliedSoftInputAdjust && (current and mask) == requested)
                window.setSoftInputMode(current)
        }
    }
    val isEmpty: Boolean get() = leases.isEmpty()

    fun acquire(host: GlassDialogSiblingOverlayHost, frame: GlassDialogSiblingOverlayFrame,
        composeView: ComposeView, softInputAdjustMode: Int?): GlassDialogSiblingOverlayLease {
        val lease = GlassDialogSiblingOverlayLease(this, host, frame, composeView, decor.findFocus(), softInputAdjustMode)
        leases += lease
        parents.getOrPut(host.parentContentView) { GlassDialogSiblingParentPolicy(host.parentContentView) }
        updateSoftInputAdjustment()
        return lease
    }

    private fun syncSoftInputFocusObserver(needed: Boolean) {
        val observer = softInputFocusObserver
        if (!needed || observer?.isAlive == false) {
            if (observer?.isAlive == true) observer.removeOnWindowFocusChangeListener(softInputFocusListener)
            softInputFocusObserver = null
        }
        if (needed && softInputFocusObserver == null) {
            decor.viewTreeObserver.also {
                it.addOnWindowFocusChangeListener(softInputFocusListener)
                softInputFocusObserver = it
            }
        }
    }

    /** Mounted requesters own this policy through retirement, independently of pointer input. */
    fun updateSoftInputAdjustment() {
        val requested = leases.lastOrNull { it.softInputAdjustMode != null }?.softInputAdjustMode
        syncSoftInputFocusObserver(requested != null)
        if (requested == appliedSoftInputAdjust) return
        val mask = android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        val current = window.attributes.softInputMode
        val currentAdjust = current and mask
        if (appliedSoftInputAdjust != null && currentAdjust != appliedSoftInputAdjust) {
            // The Window has a newer external owner. Nested cleanup must not
            // apply another old request or later restore this lease's baseline.
            restoreSoftInputAdjust = null
            appliedSoftInputAdjust = requested
            return
        }
        if (requested != null) {
            val firstRequester = appliedSoftInputAdjust == null
            if (firstRequester) restoreSoftInputAdjust = currentAdjust
            val next = (current and mask.inv()) or requested
            // setSoftInputMode(0) clears Window's internal explicit-mode flag without
            // clearing its attribute. A new owner must reassert even when the bits
            // already match, otherwise the theme can replace them on resume.
            if (firstRequester || next != current) window.setSoftInputMode(next)
        } else {
            val restore = restoreSoftInputAdjust
            // A newer policy outside this table must survive an old overlay's cleanup.
            if (restore != null && currentAdjust == appliedSoftInputAdjust) {
                val next = (current and mask.inv()) or restore
                if (next != current) {
                    // Passing zero to setSoftInputMode clears Window's explicit
                    // override but leaves its existing attribute bits in place.
                    // Restore those bits as well before releasing the override.
                    if (next == android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED) {
                        window.attributes = window.attributes.apply { softInputMode = next }
                    }
                    window.setSoftInputMode(next)
                }
            }
            restoreSoftInputAdjust = null
        }
        appliedSoftInputAdjust = requested
    }

    private fun valid(view: View?): Boolean = view != null && view.isAttachedToWindow && view.rootView === decor

    private fun outsideOverlays(view: View?): Boolean = valid(view) &&
        leases.none { view!!.isInsideSiblingOverlay(it.frame) }

    fun update(lease: GlassDialogSiblingOverlayLease, retiring: Boolean, removing: Boolean = false) {
        val active = !retiring && !removing
        if (!removing && lease.initialized && lease.active == active) return
        val hadActive = leases.any { it.active }
        val focusBeforeChange = decor.findFocus()
        if (active && !hadActive) {
            restoreFocus = when {
                outsideOverlays(focusBeforeChange) -> focusBeforeChange
                outsideOverlays(lease.previousFocus) -> lease.previousFocus
                outsideOverlays(restoreFocus) -> restoreFocus
                else -> null
            }
            restoreOwner = if (outsideOverlays(lease.host.ownerView)) lease.host.ownerView
                else restoreOwner?.takeIf { outsideOverlays(it) }
        }
        lease.initialized = true
        lease.active = active
        lease.frame.apply {
            isClickable = active
            isFocusableInTouchMode = active
            isFocusable = active
            descendantFocusability = if (active) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = if (active) View.IMPORTANT_FOR_ACCESSIBILITY_NO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (!active) clearFocus()
        }
        if (removing) {
            leases.remove(lease)
            updateSoftInputAdjustment()
        }
        val iterator = parents.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            entry.value.apply(leases.any { it.active && it.host.parentContentView === entry.key })
            if (leases.none { it.host.parentContentView === entry.key }) iterator.remove()
        }
        // A nested modal may have saved an active frame as its parent. Releasing that
        // child must not restore the old parent's children after that parent retired.
        for (candidate in leases) {
            if (!candidate.active) {
                candidate.frame.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                candidate.frame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        }
        if (!decor.hasWindowFocus()) return
        var top: GlassDialogSiblingOverlayLease? = null
        var topIndex = -1
        for (candidate in leases) {
            if (!candidate.active || !candidate.frame.isAttachedToWindow) continue
            val index = decor.indexOfChild(candidate.frame)
            if (index > topIndex) { top = candidate; topIndex = index }
        }
        val topModal = top
        if (topModal != null) {
            if (decor.findFocus()?.isInsideSiblingOverlay(topModal.frame) != true) {
                val previous = lease.previousFocus?.takeIf { valid(it) && it.isInsideSiblingOverlay(topModal.frame) }
                if (previous?.requestFocus() != true) topModal.composeView.requestFocus()
            }
        } else if (hadActive) {
            // Retiring cleanup later is inert: only the active -> non-modal edge restores focus.
            if (!removing && outsideOverlays(focusBeforeChange)) return
            val previous = restoreFocus?.takeIf { outsideOverlays(it) }
            if (previous?.requestFocus() != true)
                restoreOwner?.takeIf { outsideOverlays(it) }?.requestFocus()
        }
    }
}

private class GlassDialogSiblingOverlayLease(
    val policy: GlassDialogSiblingDecorPolicy,
    val host: GlassDialogSiblingOverlayHost,
    val frame: GlassDialogSiblingOverlayFrame,
    val composeView: ComposeView,
    val previousFocus: View?,
    softInputAdjustMode: Int?,
) {
    var initialized = false
    var active = false
    private var disposed = false
    var softInputAdjustMode: Int? = softInputAdjustMode?.and(android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
        private set

    fun updateSoftInputAdjustMode(mode: Int?) {
        val adjust = mode?.and(android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
        if (disposed || softInputAdjustMode == adjust) return
        softInputAdjustMode = adjust
        policy.updateSoftInputAdjustment()
    }

    fun setRetiring(retiring: Boolean) {
        if (!disposed) policy.update(this, retiring)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        policy.update(this, retiring = true, removing = true)
        GlassDialogSiblingOverlayPolicies.release(policy)
    }
}

private object GlassDialogSiblingOverlayPolicies {
    private val policies = IdentityHashMap<ViewGroup, GlassDialogSiblingDecorPolicy>()

    fun acquire(host: GlassDialogSiblingOverlayHost, frame: GlassDialogSiblingOverlayFrame,
        composeView: ComposeView, softInputAdjustMode: Int?): GlassDialogSiblingOverlayLease =
        policies.getOrPut(host.decorView) { GlassDialogSiblingDecorPolicy(host.decorView, host.window) }
            .acquire(host, frame, composeView, softInputAdjustMode)

    fun release(policy: GlassDialogSiblingDecorPolicy) {
        if (policy.isEmpty && policies[policy.decor] === policy) policies.remove(policy.decor)
    }
}

/**
 * An opt-in modal sibling in the existing ViewRoot. This is outside all Compose captures;
 * the original caller's composition context still supplies its material, source and ViewModels.
 */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun GlassDialogSiblingOverlay(
    host: GlassDialogSiblingOverlayHost,
    onHostLost: () -> Unit,
    overlayTag: String = GlassDialogSiblingOverlayTag,
    retiringInput: (() -> Boolean)? = null,
    softInputAdjustMode: Int? = null,
    content: @Composable () -> Unit,
) {
    val parentContext = rememberCompositionContext()
    val currentContent by rememberUpdatedState(content)
    val currentHostLost by rememberUpdatedState(onHostLost)
    val currentRetiringInput by rememberUpdatedState(retiringInput)
    // Observe the lambda's snapshot reads for focus/accessibility; native dispatch reads it live too.
    val retiring = retiringInput?.invoke() == true
    val currentLease = remember { arrayOfNulls<GlassDialogSiblingOverlayLease>(1) }
    SideEffect {
        currentLease[0]?.updateSoftInputAdjustMode(softInputAdjustMode)
        currentLease[0]?.setRetiring(retiring)
    }
    DisposableEffect(host, parentContext, overlayTag) {
        if (!host.canAttach()) {
            currentHostLost()
            onDispose { }
        } else {
            val parent = host.parentContentView
            val lifecycleOwner = checkNotNull(host.ownerView.findViewTreeLifecycleOwner())
            val viewModelOwner = checkNotNull(host.ownerView.findViewTreeViewModelStoreOwner())
            val savedStateOwner = checkNotNull(host.ownerView.findViewTreeSavedStateRegistryOwner())
            val mainHandler = Handler(Looper.getMainLooper())
            val frame = GlassDialogSiblingOverlayFrame(host.ownerView.context) {
                currentRetiringInput?.invoke() == true
            }.apply {
                id = View.generateViewId()
                tag = overlayTag
                layoutDirection = host.ownerView.layoutDirection
                clipChildren = false
                clipToPadding = false
                isClickable = true
                isFocusableInTouchMode = true
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setViewTreeLifecycleOwner(lifecycleOwner)
                setViewTreeViewModelStoreOwner(viewModelOwner)
                setViewTreeSavedStateRegistryOwner(savedStateOwner)
            }
            val composeView = ComposeView(host.ownerView.context).apply {
                id = View.generateViewId()
                tag = "$overlayTag:compose"
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                setViewTreeLifecycleOwner(lifecycleOwner)
                setViewTreeViewModelStoreOwner(viewModelOwner)
                setViewTreeSavedStateRegistryOwner(savedStateOwner)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
                setParentCompositionContext(parentContext)
                setContent {
                    CompositionLocalProvider(LocalModalSheetBackWindow provides host.window) {
                        Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }
                            .testTag(overlayTag)) {
                            currentContent()
                        }
                    }
                }
            }
            frame.addView(composeView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val lease = GlassDialogSiblingOverlayPolicies.acquire(host, frame, composeView, softInputAdjustMode)
            currentLease[0] = lease
            var cleaned = false
            lateinit var cleanup: () -> Unit
            val hostDetached = Runnable {
                if (!cleaned) {
                    cleanup()
                    currentHostLost()
                }
            }
            val attachment = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) {
                    // Do not mutate Decor's child list while ViewRoot is walking its detach tree.
                    mainHandler.post(hostDetached)
                }
            }
            cleanup = {
                if (!cleaned) {
                    cleaned = true
                    if (currentLease[0] === lease) currentLease[0] = null
                    mainHandler.removeCallbacks(hostDetached)
                    parent.removeOnAttachStateChangeListener(attachment)
                    try {
                        composeView.disposeComposition()
                    } finally {
                        try {
                            (frame.parent as? ViewGroup)?.removeView(frame)
                        } finally {
                            lease.dispose()
                        }
                    }
                }
            }
            try {
                parent.addOnAttachStateChangeListener(attachment)
                host.decorView.addView(frame, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                lease.setRetiring(currentRetiringInput?.invoke() == true)
            } catch (failure: Throwable) {
                cleanup()
                throw failure
            }
            onDispose { cleanup() }
        }
    }
}
