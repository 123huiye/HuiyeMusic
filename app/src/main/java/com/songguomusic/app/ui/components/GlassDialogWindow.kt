package com.songguomusic.app.ui.components

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.cardBackPreviewProgress
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class GlassInPlaceBackGesture(
    val onStarted: () -> Unit,
    val onProgressed: (Float) -> Unit,
    val onCancelled: () -> Unit,
    val onCommitted: (() -> Unit)? = null,
)

/** Dialog-window Back shares the panel timeline; the IME retains platform Back priority. */
@Composable
internal fun GlassDialogWindow(panel: GlassPanelMotion, enabled: Boolean = true,
    inPlaceBack: Boolean = false, inPlaceGesture: GlassInPlaceBackGesture? = null, onDismiss: () -> Unit) {
    GlassDialogWindow(panel, enabled, inPlaceBack, fillDisplayBounds = false,
        inPlaceGesture = inPlaceGesture, onDismiss = onDismiss)
}

@Composable
internal fun GlassDialogWindow(panel: GlassPanelMotion, enabled: Boolean = true,
    inPlaceBack: Boolean = false, fillDisplayBounds: Boolean,
    inPlaceGesture: GlassInPlaceBackGesture? = null,
    childOwnsNextBack: (() -> Boolean)? = null,
    onInPlaceBack: (() -> Unit)? = null,
    onDismiss: () -> Unit) {
    val view = LocalView.current
    val motion = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    val latestMotion by rememberUpdatedState(motion)
    val lease = remember(panel) { GlassDialogBackLease() }
    val resolveTarget by rememberUpdatedState<() -> GlassDialogBackTarget?>({
        if (!enabled || panel.closing) null
        else if (inPlaceBack && childOwnsNextBack?.invoke() != false) {
            val child = inPlaceGesture
            val directBack = onInPlaceBack ?: onDismiss
            GlassDialogBackTarget(
                onStarted = { child?.onStarted?.invoke() },
                onProgressed = { child?.onProgressed?.invoke(it) },
                onCancelled = { child?.onCancelled?.invoke() },
                onCommitted = child?.onCommitted ?: directBack,
                onCommitWithoutPreview = directBack,
            )
        } else {
            // Capture the parent exit independently from the child's mutable routing.
            val parentDismiss = onDismiss
            GlassDialogBackTarget(
                onStarted = {
                    panel.parentBackGestureActive = true
                    job?.cancel()
                    panel.beginPreview()
                },
                onProgressed = {
                    if (latestMotion.animationsEnabled) panel.preview(cardBackPreviewProgress(it))
                },
                onCancelled = {
                    panel.parentBackGestureActive = false
                    job?.cancel()
                    job = scope.launch { panel.cancelPreview(latestMotion) }
                },
                onCommitted = {
                    panel.parentBackGestureActive = false
                    job?.cancel()
                    if (panel.usesSpringBack) panel.dismissFromCompletedBack(parentDismiss)
                    else job = scope.launch { panel.commitPreview(parentDismiss) }
                },
                onCommitWithoutPreview = {
                    panel.parentBackGestureActive = false
                    job?.cancel()
                    if (panel.usesSpringBack) panel.dismissFromCompletedBack(parentDismiss) else parentDismiss()
                },
            )
        }
    })
    DisposableEffect(lease) {
        onDispose {
            lease.dispose()
            panel.parentBackGestureActive = false
        }
    }
    if (!panel.closing || !panel.canReopen) {
        ModalSheetBackInterceptor(
            onBack = { lease.commit { resolveTarget() } },
            onStarted = { lease.start { resolveTarget() } },
            onProgressed = lease::progress,
            onCancelled = lease::cancel,
        )
    }
    // Window geometry and bar policy are static for this mount. Reapplying them
    // during an in-place detail transition can trigger an unnecessary window relayout.
    val window = (view.parent as? DialogWindowProvider)?.window
    // Native Dialogs stay mounted for the outgoing drawing. Once a close is
    // committed they must no longer own the next touch or window focus.
    DisposableEffect(window, panel.closing, panel.canReopen) {
        if (window == null || !panel.closing || !panel.canReopen) {
            onDispose { }
        } else {
            val imeVisible = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            val flags = android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                (if (imeVisible) android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM else 0)
            val added = flags and window.attributes.flags.inv()
            if (added != 0) window.addFlags(added)
            onDispose { if (added != 0 && !panel.closing) window.clearFlags(added) }
        }
    }
    DisposableEffect(window, fillDisplayBounds) {
        window?.apply {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            statusBarColor = android.graphics.Color.TRANSPARENT
            navigationBarColor = android.graphics.Color.TRANSPARENT
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                isStatusBarContrastEnforced = false; isNavigationBarContrastEnforced = false
            }
            androidx.core.view.WindowCompat.getInsetsController(this, view).apply {
                isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) attributes = attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (android.os.Build.VERSION.SDK_INT >= 30) attributes = attributes.apply { setFitInsetsTypes(0) }
            val height = if (fillDisplayBounds) {
                if (android.os.Build.VERSION.SDK_INT >= 30) windowManager.currentWindowMetrics.bounds.height()
                else android.util.DisplayMetrics().also {
                    @Suppress("DEPRECATION")
                    windowManager.defaultDisplay.getRealMetrics(it)
                }.heightPixels
            } else android.view.WindowManager.LayoutParams.MATCH_PARENT
            // Some devices measure a Dialog against appBounds, then center it below the
            // status bar even with fitInsetsTypes=0. Use physical display height for this menu.
            setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, height)
            setDimAmount(0f)
            setWindowAnimations(0)
        }
        onDispose { }
    }
}
