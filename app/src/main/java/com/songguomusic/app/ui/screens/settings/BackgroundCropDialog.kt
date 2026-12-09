package com.songguomusic.app.ui.screens.settings

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.followDisplayRefreshRate
import androidx.core.view.WindowCompat
import com.songguomusic.app.data.prefs.*
import com.songguomusic.app.ui.components.LocalCustomPageBackgroundFrameAspectRatio
import com.songguomusic.app.ui.components.GlassBackgroundSurface
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalPagerTapRecovery
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.roundToInt

/** A real full-screen editing window. Only the caller may commit or discard its owned draft. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BackgroundCropDialog(
    draft: BackgroundImageDraft,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (BackgroundCropRect) -> Unit,
    feedback: String = "",
) {
    // Capture the actual Main background ratio before entering the Dialog's own window.
    val configuration = LocalConfiguration.current
    val pageAspect = LocalCustomPageBackgroundFrameAspectRatio.current?.takeIf { it.isFinite() && it > 0f }
        ?: (configuration.screenWidthDp.toFloat().coerceAtLeast(1f) /
            configuration.screenHeightDp.toFloat().coerceAtLeast(1f))
    val sourceAspect = draft.bitmap.width.toFloat() / draft.bitmap.height.toFloat()
    val bitmap = remember(draft.bitmap) { draft.bitmap.asImageBitmap() }
    // Extend the image's edge pixels into the small area outside the Main-ratio frame.
    // Inside that frame this samples exactly the same pixels as the saved crop.
    val photoBrush = remember(bitmap) { ShaderBrush(ImageShader(bitmap, TileMode.Clamp, TileMode.Clamp)) }
    val motion = LocalSongMotion.current
    var viewport by remember(draft.bitmap) { mutableStateOf(IntSize.Zero) }
    var pose by remember(draft.bitmap, pageAspect, draft.initialCrop) {
        mutableStateOf(backgroundCropPoseFromRect(draft.initialCrop, sourceAspect, pageAspect))
    }
    val currentBusy by rememberUpdatedState(busy)
    val dismiss by rememberUpdatedState(onDismiss)
    val confirm by rememberUpdatedState(onConfirm)
    val frame = backgroundCropFrame(Size(viewport.width.toFloat(), viewport.height.toFloat()), pageAspect)
    val frameReady = frame.width > 0f && frame.height > 0f
    val frameAspect = if (frameReady) frame.width / frame.height else pageAspect

    fun zoomBy(amount: Float): Boolean {
        if (currentBusy || !frameReady) return false
        pose = setBackgroundCropZoom(pose, sourceAspect, frameAspect, pose.zoom + amount)
        return true
    }
    fun panBy(x: Float, y: Float): Boolean {
        if (currentBusy || !frameReady) return false
        pose = transformBackgroundCrop(pose, sourceAspect, frameAspect, 1f, x, y)
        return true
    }

    CompositionLocalProvider(LocalPagerTapRecovery provides null) {
        Dialog(onDismissRequest = { if (!currentBusy) dismiss() }, properties = DialogProperties(
            usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            dismissOnBackPress = !busy, dismissOnClickOutside = false,
        )) {
            FollowDisplayRefreshRate()
            ConfigureBackgroundCropWindow()
            GlassBackgroundSurface(Modifier.fillMaxSize().followDisplayRefreshRate()
                .semantics { testTagsAsResourceId = true }.testTag("background_crop_dialog"),
                background = Modifier.background(Color.Black), backgroundContent = {
                Canvas(Modifier.fillMaxSize().onSizeChanged { viewport = it }
                    .testTag("background_crop_frame")
                    .semantics {
                        contentDescription = "背景裁剪区域，拖动调整位置，双指缩放"
                        stateDescription = "缩放 ${(pose.zoom * 10f).roundToInt() / 10f}倍"
                        if (busy) disabled() else customActions = listOf(
                            CustomAccessibilityAction("放大") { zoomBy(.25f) },
                            CustomAccessibilityAction("缩小") { zoomBy(-.25f) },
                            CustomAccessibilityAction("向左调整") { panBy(-.06f, 0f) },
                            CustomAccessibilityAction("向右调整") { panBy(.06f, 0f) },
                            CustomAccessibilityAction("向上调整") { panBy(0f, -.06f) },
                            CustomAccessibilityAction("向下调整") { panBy(0f, .06f) },
                            CustomAccessibilityAction("居中复位") {
                                if (currentBusy) false else { pose = BackgroundCropPose(); true }
                            },
                        )
                    }
                    .pointerInput(draft.bitmap, pageAspect, busy) {
                        if (!busy) detectTransformGestures { centroid, pan, zoom, _ ->
                            val actualFrame = backgroundCropFrame(Size(size.width.toFloat(), size.height.toFloat()), pageAspect)
                            if (!currentBusy && actualFrame.width > 0f && actualFrame.height > 0f) {
                                pose = transformBackgroundCrop(pose, sourceAspect, actualFrame.width / actualFrame.height,
                                    zoomChange = zoom, panX = pan.x / actualFrame.width, panY = pan.y / actualFrame.height,
                                    centroidX = ((centroid.x - actualFrame.left) / actualFrame.width).coerceIn(0f, 1f),
                                    centroidY = ((centroid.y - actualFrame.top) / actualFrame.height).coerceIn(0f, 1f))
                            }
                        }
                    }) {
                    val actualFrame = backgroundCropFrame(size, pageAspect)
                    if (actualFrame.width > 0f && actualFrame.height > 0f) {
                        val crop = backgroundCoverCrop(sourceAspect, actualFrame.width / actualFrame.height, pose)
                        val scale = actualFrame.width / (bitmap.width * (crop.right - crop.left))
                        // One image extends behind the overlay chrome. The selected pixels
                        // occupy the same Main-ratio rectangle used by confirm and gestures.
                        clipRect {
                            withTransform({
                                translate(actualFrame.left - crop.left * bitmap.width * scale,
                                    actualFrame.top - crop.top * bitmap.height * scale)
                                scale(scale, scale, pivot = Offset.Zero)
                            }) {
                                drawRect(photoBrush,
                                    topLeft = Offset(crop.left * bitmap.width - actualFrame.left / scale,
                                        crop.top * bitmap.height - actualFrame.top / scale),
                                    size = Size(size.width / scale, size.height / scale))
                            }
                        }
                        val shade = Color.Black.copy(alpha = .16f)
                        if (actualFrame.top > 0f) drawRect(shade, Offset.Zero, Size(size.width, actualFrame.top))
                        if (actualFrame.bottom < size.height) drawRect(shade, Offset(0f, actualFrame.bottom),
                            Size(size.width, size.height - actualFrame.bottom))
                        if (actualFrame.left > 0f) drawRect(shade, Offset(0f, actualFrame.top),
                            Size(actualFrame.left, actualFrame.height))
                        if (actualFrame.right < size.width) drawRect(shade, Offset(actualFrame.right, actualFrame.top),
                            Size(size.width - actualFrame.right, actualFrame.height))
                        clipRect(actualFrame.left, actualFrame.top, actualFrame.right, actualFrame.bottom) {
                            val grid = Color.White.copy(alpha = .22f)
                            for (division in 1..2) {
                                val x = actualFrame.left + actualFrame.width * division / 3f
                                val y = actualFrame.top + actualFrame.height * division / 3f
                                drawLine(grid, Offset(x, actualFrame.top), Offset(x, actualFrame.bottom), 1.dp.toPx())
                                drawLine(grid, Offset(actualFrame.left, y), Offset(actualFrame.right, y), 1.dp.toPx())
                            }
                        }
                    }
                }
            }) {
                // Capture only the photograph. These sibling controls cannot enter their own
                // backdrop or inherit the settings page's optical source across windows.
                ProvideSongChromePlaybackMaterial(source = LocalGlassBackgroundBackdrop.current,
                    dark = true, reducedMotion = !motion.spatialMotionEnabled) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.fillMaxWidth().align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        CropGlassButton(onClick = { if (!currentBusy) dismiss() }, enabled = !busy,
                            modifier = Modifier.size(48.dp).testTag("background_crop_cancel")) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回，放弃本次裁剪", Modifier.size(26.dp))
                        }
                        CropGlassButton(onClick = {
                            if (!currentBusy && frameReady) {
                                val crop = backgroundCoverCrop(sourceAspect, frameAspect, pose)
                                if (crop.valid()) confirm(crop)
                            }
                        }, enabled = !busy && frameReady,
                            modifier = Modifier.size(48.dp).testTag("background_crop_confirm")
                                .semantics { contentDescription = if (busy) "正在保存背景" else "确定，使用裁剪后的背景" }) {
                            if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
                            else Icon(Icons.Filled.Check, null, Modifier.size(28.dp))
                        }
                    }
                }
                }
                if (feedback.isNotBlank()) Text(feedback,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp)
                        .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(12.dp)).padding(14.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }.testTag("background_crop_feedback"),
                    color = Color.White, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** One photograph-backed optical surface per action; glyph and touch target stay unfiltered. */
@Composable
private fun CropGlassButton(onClick: () -> Unit, enabled: Boolean,
    modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().then(if (Build.VERSION.SDK_INT >= 31)
            Modifier.songChromePlaybackMaterial(CircleShape)
            else Modifier.clearLiquidGlass(CircleShape, role = GlassRenderRole.CONTROL)).clip(CircleShape))
        GlassIconButton(onClick = onClick, modifier = modifier, enabled = enabled, trackSource = false,
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White,
                disabledContentColor = Color.White.copy(alpha = .38f)), content = content)
    }
}

/** Fit the Main background's ratio without letting system-bar padding change its selected pixels. */
private fun backgroundCropFrame(viewport: Size, aspect: Float): Rect {
    if (viewport.width <= 0f || viewport.height <= 0f) return Rect.Zero
    val width = minOf(viewport.width, viewport.height * aspect)
    val height = width / aspect
    val left = (viewport.width - width) / 2f
    val top = (viewport.height - height) / 2f
    return Rect(left, top, left + width, top + height)
}

/** Only this Dialog's own window changes; the underlying settings/Activity window is untouched. */
@Composable
private fun ConfigureBackgroundCropWindow() {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    DisposableEffect(window, view) {
        window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0f)
            statusBarColor = android.graphics.Color.TRANSPARENT
            navigationBarColor = android.graphics.Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= 29) {
                isStatusBarContrastEnforced = false
                isNavigationBarContrastEnforced = false
            }
            WindowCompat.setDecorFitsSystemWindows(this, false)
            if (Build.VERSION.SDK_INT >= 28) attributes = attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= 30) attributes = attributes.apply { setFitInsetsTypes(0) }
            // Some devices still center a MATCH_PARENT Dialog inside appBounds. Use the
            // real display height just as the existing full-display glass windows do.
            val displayHeight = if (Build.VERSION.SDK_INT >= 30) windowManager.currentWindowMetrics.bounds.height()
                else android.util.DisplayMetrics().also {
                    @Suppress("DEPRECATION")
                    windowManager.defaultDisplay.getRealMetrics(it)
                }.heightPixels
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, displayHeight)
            WindowCompat.getInsetsController(this, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
        onDispose { /* The owned Dialog window is removed with its composition. */ }
    }
}
