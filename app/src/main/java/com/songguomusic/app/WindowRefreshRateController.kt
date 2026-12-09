package com.songguomusic.app

import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.WeakHashMap
import kotlin.math.abs

internal data class DisplayRefreshMode(
    val id: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

internal fun selectDisplayRefreshMode(
    current: DisplayRefreshMode,
    supportedModes: List<DisplayRefreshMode>,
): DisplayRefreshMode {
    var selected = current
    for (mode in supportedModes) {
        if (mode.width == current.width && mode.height == current.height &&
            mode.refreshRate.isFinite() && mode.refreshRate > 0f &&
            (!selected.refreshRate.isFinite() || selected.refreshRate <= 0f ||
                mode.refreshRate > selected.refreshRate)) {
            selected = mode
        }
    }
    return selected
}

private fun Display.highestRefreshMode(): DisplayRefreshMode {
    val current = mode
    return selectDisplayRefreshMode(
        DisplayRefreshMode(current.modeId, current.physicalWidth, current.physicalHeight, current.refreshRate),
        supportedModes.map { mode ->
            DisplayRefreshMode(mode.modeId, mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
        },
    )
}

/** Active motion leases belong to their real drawing View and its native children. */
private object MotionRefreshRateRequests {
    private val owners = WeakHashMap<View, MutableSet<Any>>()
    private val controllers = mutableSetOf<WindowRefreshRateController>()

    fun register(controller: WindowRefreshRateController) { controllers.add(controller) }
    fun unregister(controller: WindowRefreshRateController) { controllers.remove(controller) }

    fun update(view: View, token: Any, active: Boolean) {
        val changed = if (active) owners.getOrPut(view) { mutableSetOf() }.add(token)
        else owners[view]?.let { tokens ->
            val removed = tokens.remove(token)
            if (tokens.isEmpty()) owners.remove(view)
            removed
        } ?: false
        if (changed) controllers.forEach { it.refreshMotionViewRates(view) }
    }

    fun contains(view: View): Boolean {
        var owner: View? = view
        while (owner != null) {
            if (owners[owner]?.isNotEmpty() == true) return true
            owner = owner.parent as? View
        }
        return false
    }

    fun owns(view: View): Boolean = owners[view]?.isNotEmpty() == true
}

internal fun requestMotionHighRefreshRate(view: View, token: Any, active: Boolean) {
    if (Build.VERSION.SDK_INT >= 35) MotionRefreshRateRequests.update(view, token, active)
}

/** A visible app window requests its display's highest rate at the current resolution. */
internal class WindowRefreshRateController private constructor(
    private val window: Window?,
    private val decor: View,
) {
    constructor(window: Window) : this(window, window.decorView)
    constructor(rootView: View) : this(null, rootView)

    private val windowManager = window?.windowManager ?: decor.context.getSystemService(WindowManager::class.java)
    private val displayManager = decor.context.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private class ViewRateOverride(
        val originalRate: Float,
        val originalWebViewRate: Float?,
        var appliedRate: Float,
        var appliedWebViewRate: Float?,
    )
    private val originalViewRates = WeakHashMap<View, ViewRateOverride>()
    private var active = false
    private var displayId = Display.INVALID_DISPLAY
    private var originalWindowRate = 0f
    private var originalWindowMode = 0
    private var appliedWindowRate = 0f
    private var appliedWindowMode = 0
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == this@WindowRefreshRateController.displayId) refresh()
        }
    }
    private var viewRateRefreshPosted = false
    private val applyPostedViewRates = Runnable {
        viewRateRefreshPosted = false
        if (active) {
            if (decor.display?.displayId != displayId) updateWindowRate()
            updateViewRates(decor)
        }
    }
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (active && !viewRateRefreshPosted) {
            viewRateRefreshPosted = true
            handler.post(applyPostedViewRates)
        }
    }
    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (focused && !viewRateRefreshPosted) {
            viewRateRefreshPosted = true
            handler.post(applyPostedViewRates)
        }
    }

    fun start() {
        if (active) return
        val attributes = windowAttributes() ?: return
        active = true
        originalWindowRate = attributes.preferredRefreshRate
        originalWindowMode = attributes.preferredDisplayModeId
        MotionRefreshRateRequests.register(this)
        displayManager?.registerDisplayListener(displayListener, handler)
        decor.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        decor.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        refresh()
    }

    fun stop() {
        if (!active) return
        active = false
        viewRateRefreshPosted = false
        handler.removeCallbacks(applyPostedViewRates)
        MotionRefreshRateRequests.unregister(this)
        displayManager?.unregisterDisplayListener(displayListener)
        decor.viewTreeObserver.takeIf { it.isAlive }?.apply {
            removeOnGlobalLayoutListener(layoutListener)
            removeOnWindowFocusChangeListener(focusListener)
        }
        val attributes = windowAttributes()
        if (attributes != null && attributes.preferredDisplayModeId == appliedWindowMode &&
            abs(attributes.preferredRefreshRate - appliedWindowRate) < .01f) {
            attributes.preferredRefreshRate = originalWindowRate
            attributes.preferredDisplayModeId = originalWindowMode
            applyWindowAttributes(attributes)
        }
        if (Build.VERSION.SDK_INT >= 35) {
            for ((view, rates) in originalViewRates) {
                // An attached View moved to another window now belongs to that
                // window's controller. Its earlier owner only drops the receipt.
                if (view.isAttachedToWindow && view.rootView !== decor.rootView) continue
                if (view is RendererWebView &&
                    view.highRefreshRateOverride == rates.appliedWebViewRate) {
                    view.highRefreshRateOverride = rates.originalWebViewRate ?: 0f
                }
                if (view.requestedFrameRate.compareTo(rates.appliedRate) == 0) {
                    view.requestedFrameRate = rates.originalRate
                }
            }
        }
        originalViewRates.clear()
        displayId = Display.INVALID_DISPLAY
    }

    fun refresh() {
        if (!active) return
        updateWindowRate()
        updateViewRates(decor)
    }

    internal fun refreshMotionViewRates(owner: View) {
        if (active && (owner.rootView === decor.rootView ||
                (!owner.isAttachedToWindow && originalViewRates.containsKey(owner))))
            updateViewRates(owner)
    }

    private fun updateWindowRate() {
        @Suppress("DEPRECATION")
        val display = decor.display ?: windowManager.defaultDisplay
        displayId = display.displayId
        val selected = display.highestRefreshMode()
        if (!selected.refreshRate.isFinite() || selected.refreshRate <= 0f) return
        // API 34+ treats this as a refresh-only, seamless Surface frame-rate vote.
        // Earlier versions apply preferredRefreshRate to the default resolution, so
        // select a supported mode with the current physical dimensions on those OSes.
        appliedWindowRate = selected.refreshRate
        appliedWindowMode = if (Build.VERSION.SDK_INT >= 34) 0 else selected.id
        val attributes = windowAttributes() ?: return
        if (attributes.preferredDisplayModeId != appliedWindowMode ||
            abs(attributes.preferredRefreshRate - appliedWindowRate) >= .01f) {
            attributes.preferredRefreshRate = appliedWindowRate
            attributes.preferredDisplayModeId = appliedWindowMode
            applyWindowAttributes(attributes)
        }
    }

    private fun windowAttributes(): WindowManager.LayoutParams? =
        window?.attributes ?: (decor.layoutParams as? WindowManager.LayoutParams)

    private fun applyWindowAttributes(attributes: WindowManager.LayoutParams) {
        if (window != null) window.attributes = attributes
        else if (decor.isAttachedToWindow) windowManager.updateViewLayout(decor, attributes)
    }

    private fun updateViewRates(view: View, movingParent: Boolean = MotionRefreshRateRequests.contains(view)) {
        if (Build.VERSION.SDK_INT < 35 || appliedWindowRate <= 0f) return
        // ARR votes belong to the Views that draw. A ViewGroup's vote does not
        // propagate to Compose, WebView or TextureView children added later.
        val previous = view.requestedFrameRate
        val moving = movingParent || MotionRefreshRateRequests.owns(view)
        val requested = if (moving) View.REQUESTED_FRAME_RATE_CATEGORY_HIGH else appliedWindowRate
        val renderer = view as? RendererWebView
        val webViewRate = renderer?.let { if (moving) 0f else appliedWindowRate }
        val rates = originalViewRates.getOrPut(view) {
            ViewRateOverride(previous, renderer?.highRefreshRateOverride, requested, webViewRate)
        }
        rates.appliedRate = requested
        rates.appliedWebViewRate = webViewRate
        if (view is RendererWebView) {
            // Chromium's own High vote stays a category for this motion lease.
            view.highRefreshRateOverride = webViewRate ?: 0f
        }
        if (!previous.isFinite() || abs(previous - requested) >= .01f) {
            view.requestedFrameRate = requested
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) updateViewRates(view.getChildAt(index), moving)
        }
    }
}

/** Compose aggregates these votes while drawing, then resets them for the next frame. */
internal fun Modifier.followDisplayRefreshRate(): Modifier {
    if (Build.VERSION.SDK_INT < 35) return this
    return composed {
        val view = LocalView.current
        var refreshRate by remember(view) { mutableFloatStateOf(view.highestRefreshRate()) }
        DisposableEffect(view) {
            val displayManager = view.context.getSystemService(DisplayManager::class.java)
            var displayId = view.display?.displayId ?: Display.DEFAULT_DISPLAY
            fun update() {
                displayId = view.display?.displayId ?: Display.DEFAULT_DISPLAY
                refreshRate = view.highestRefreshRate()
            }
            val displayListener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = update()
                override fun onDisplayRemoved(displayId: Int) = update()
                override fun onDisplayChanged(displayId: Int) {
                    if (displayId == (view.display?.displayId ?: Display.DEFAULT_DISPLAY)) update()
                }
            }
            val attachment = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = update()
                override fun onViewDetachedFromWindow(view: View) = Unit
            }
            val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
                if ((view.display?.displayId ?: Display.DEFAULT_DISPLAY) != displayId) update()
            }
            displayManager?.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
            view.addOnAttachStateChangeListener(attachment)
            view.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
            update()
            onDispose {
                view.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layoutListener)
                view.removeOnAttachStateChangeListener(attachment)
                displayManager?.unregisterDisplayListener(displayListener)
            }
        }
        Modifier.preferredFrameRate(refreshRate)
    }
}

private fun View.highestRefreshRate(): Float {
    val targetDisplay = display ?: context.getSystemService(DisplayManager::class.java)
        ?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 0f
    return targetDisplay.highestRefreshMode().refreshRate.takeIf { it.isFinite() && it > 0f } ?: 0f
}

/** Install once inside each real Dialog or Popup content root. */
@Composable
internal fun FollowDisplayRefreshRate() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    val root = window?.decorView ?: view.rootView
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(root, window, lifecycleOwner) {
        val controller = if (window != null) WindowRefreshRateController(window)
            else WindowRefreshRateController(root)
        fun reconcile() {
            if (root.isAttachedToWindow &&
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                controller.start()
            } else controller.stop()
        }
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = reconcile()
            override fun onViewDetachedFromWindow(view: View) = controller.stop()
        }
        val observer = LifecycleEventObserver { _, _ -> reconcile() }
        root.addOnAttachStateChangeListener(attachment)
        lifecycleOwner.lifecycle.addObserver(observer)
        reconcile()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            root.removeOnAttachStateChangeListener(attachment)
            controller.stop()
        }
    }
}
