package com.songguomusic.app.ui.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.songguomusic.app.ui.components.ButtonGlassPose

/**
 * Record the complete control, including its glass, once. Every return key shares
 * this same visual; a child icon must not install another source observer.
 * Pointer observation never consumes the click or changes the control's hit box.
 */
@Composable
internal fun Modifier.surfaceControlSource(
    visual: SurfaceVisual,
    keys: List<String>,
    cornerRadius: Dp,
    foregroundOnly: Boolean = false,
    embeddedIcon: Boolean = false,
): Modifier {
    val source = LocalSurfaceSource.current
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val radius = with(LocalDensity.current) { cornerRadius.toPx() }
    val targets = remember(keys) { keys.distinct().map { it to Any() } }
    fun controlAnchor() = coordinates[0]?.visibleSurfaceAnchor(radius)
        ?.copy(visual = visual, embeddedIcon = embeddedIcon)
    DisposableEffect(source, visual, targets, radius, embeddedIcon) {
        for ((key, token) in targets) {
            source.registerAnchorTarget(token, key, ::controlAnchor)
        }
        onDispose { for ((_, token) in targets) source.unregisterReturnTarget(token) }
    }
    return onGloballyPositioned { coordinates[0] = it }
        .recordSurfaceVisual(visual, foregroundOnly)
        .pointerInput(source, visual, radius, embeddedIcon) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                        if (visual.recordOnDemand) visual.captureArmed = true
                        controlAnchor()?.let { anchor ->
                            source.recordAnchor(anchor, ::controlAnchor)
                        }
                    }
                }
            }
        }
}

/**
 * Keep one live glass shell while only the source glyph retires inside it.
 * The caller translates its final-size canvas to the live shell's center, so
 * native source pixels are offset back to their original screen-space center.
 * Once its destination is ready, the complete source remains concealed until
 * this consumer releases it, also at p=1: translucent glass must not reveal an
 * old button underneath the card. Preparation alone never retires the source.
 */
@Composable
internal fun Modifier.referenceCardSourceIdentity(
    progress: () -> Float,
    anchor: () -> SurfaceAnchor?,
    liveBounds: () -> Rect?,
    destination: () -> Rect?,
    returnHandoff: SourceReturnHandoff? = null,
    ready: () -> Boolean = { true },
    sampledPose: (() -> ButtonGlassPose?)? = null,
    blendCompleteSource: Boolean = false,
): Modifier {
    val currentProgress by rememberUpdatedState(progress)
    val currentReady by rememberUpdatedState(ready)
    val currentAnchor by rememberUpdatedState(anchor)
    val currentLiveBounds by rememberUpdatedState(liveBounds)
    val currentDestination by rememberUpdatedState(destination)
    val currentSampledPose by rememberUpdatedState(sampledPose)
    val sourceVisual = remember {
        derivedStateOf(referentialEqualityPolicy()) { currentAnchor()?.visual }
    }.value
    val token = remember { Any() }
    DisposableEffect(sourceVisual, returnHandoff) {
        val visual = sourceVisual
        val conceal = {
            if (visual?.available == true) visual.consumers[token] = {
                surfaceSourceConsumerProgress(currentProgress(), currentReady())
            }
            Unit
        }
        conceal()
        if (visual != null) returnHandoff?.bind(token,
            release = {
                val painted = visual.awaitVisibleDraw(token)
                visual.consumers.remove(token)
                // A child may already own the same source; it keeps the original concealed.
                if (!visual.available || visual.replaced()) {
                    visual.cancelVisibleDraw(token, painted)
                    SourceReturnReceipt(null)
                } else SourceReturnReceipt(painted) { visual.cancelVisibleDraw(token, painted) }
            }, conceal = conceal)
        onDispose {
            returnHandoff?.unbind(token)
            visual?.cancelVisibleDraw(token)
            visual?.consumers?.remove(token)
        }
    }
    val imagePaint = remember { Paint() }
    val groupPaint = remember { Paint() }
    val lobePath = remember { Path() }
    return drawWithContent {
        if (!currentReady()) {
            drawContent()
            return@drawWithContent
        }
        val value = currentProgress()
        val p = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        val footprint = currentAnchor()
        val fullSource = footprint?.visual?.takeIf { it.hasRecordedPixels() }
        val foreground = if (blendCompleteSource) null else
            fullSource?.foreground?.takeIf { it.hasRecordedPixels() }
        val live = currentLiveBounds()?.takeIf { it.validIdentityBounds() }
            ?: currentDestination()?.takeIf { it.validIdentityBounds() }
        val sample = currentSampledPose?.invoke()
        val iconAlpha = sample?.accountGlyphAlpha?.takeIf { foreground != null }?.coerceIn(0f, 1f)
            ?: referenceCardSourceIconAlpha(p)
        if (footprint == null || fullSource == null || live == null || iconAlpha <= 0f) {
            drawContent()
            return@drawWithContent
        }

        val sourceCenter = center + footprint.center - live.center
        val lobe = sample?.accountFusion
        if (foreground != null && lobe != null) {
            drawContent()
            val radius = lobe.sourceRadius
            if (radius <= 0f) return@drawWithContent
            val iconCenter = center + lobe.sourceCenter - live.center
            val half = Offset(radius, radius)
            val glyphBounds = Rect(iconCenter - half, iconCenter + half)
            val iconScale = radius / (footprint.bounds.size.minDimension / 2f).coerceAtLeast(1f)
            lobePath.reset()
            lobePath.addOval(glyphBounds)
            imagePaint.alpha = iconAlpha
            imagePaint.blendMode = BlendMode.SrcOver
            clipPath(lobePath) {
                drawContext.canvas.saveLayer(glyphBounds, imagePaint)
                this@drawWithContent.drawNativeIdentity(foreground, iconCenter,
                    iconScale * footprint.bounds.width / fullSource.layer.size.width,
                    iconScale * footprint.bounds.height / fullSource.layer.size.height)
                drawContext.canvas.restore()
            }
            return@drawWithContent
        }
        // A retained More menu can be taller than its destination picker. Its
        // native identity and the moving glass shell may therefore extend beyond
        // the picker's final measured canvas. Bound the intermediate layer to
        // their actual union, rather than cutting the source to the picker size.
        // Ordinary button/row sources keep their original allocation and behavior.
        val canvasBounds = if (fullSource.recordedVisualSize != null) {
            val identity = foreground ?: fullSource
            val identityCenter = if (foreground != null) sourceCenter else sourceCenter - fullSource.recordedVisualOffset
            val halfWidth = identity.layer.size.width / 2f
            val halfHeight = identity.layer.size.height / 2f
            Rect(
                minOf(0f, identityCenter.x - halfWidth, center.x - live.width / 2f),
                minOf(0f, identityCenter.y - halfHeight, center.y - live.height / 2f),
                maxOf(size.width, identityCenter.x + halfWidth, center.x + live.width / 2f),
                maxOf(size.height, identityCenter.y + halfHeight, center.y + live.height / 2f),
            )
        } else Rect(Offset.Zero, size)
        if (foreground != null) {
            // The material is already the real moving shell. Overlay only the native
            // glyph; replaying the source's background here would stack two glasses.
            drawContent()
            imagePaint.alpha = iconAlpha
            imagePaint.blendMode = BlendMode.SrcOver
            drawContext.canvas.saveLayer(canvasBounds, imagePaint)
            val isRecordedMovingCard = fullSource.recordedVisualSize != null
            drawNativeIdentity(foreground, sourceCenter,
                if (isRecordedMovingCard) 1f else footprint.bounds.width / fullSource.layer.size.width,
                if (isRecordedMovingCard) 1f else footprint.bounds.height / fullSource.layer.size.height)
            drawContext.canvas.restore()
        } else if (blendCompleteSource && iconAlpha >= 1f) {
            // Match the opener's actual material and text exactly before returning ownership.
            drawNativeIdentity(fullSource, sourceCenter - fullSource.recordedVisualOffset)
        } else {
            // A full recording already contains both the glass and the glyph.
            // Mix the two premultiplied images in isolation, never SrcOver two
            // translucent shells (which darkens their overlap at the handoff).
            drawContext.canvas.saveLayer(canvasBounds, groupPaint)
            imagePaint.alpha = 1f - iconAlpha
            imagePaint.blendMode = BlendMode.SrcOver
            drawContext.canvas.saveLayer(canvasBounds, imagePaint)
            drawContent()
            drawContext.canvas.restore()
            imagePaint.alpha = iconAlpha
            imagePaint.blendMode = BlendMode.Plus
            drawContext.canvas.saveLayer(canvasBounds, imagePaint)
            drawNativeIdentity(fullSource, sourceCenter - fullSource.recordedVisualOffset)
            drawContext.canvas.restore()
            drawContext.canvas.restore()
        }
    }.graphicsLayer()
}

private fun SurfaceVisual.hasRecordedPixels(): Boolean =
    available && !layer.isReleased && layer.size.width > 0 && layer.size.height > 0

private fun Rect.validIdentityBounds(): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() && width > 0f && height > 0f

private fun ContentDrawScope.drawNativeIdentity(visual: SurfaceVisual, at: Offset,
    screenScaleX: Float = 1f, screenScaleY: Float = 1f) {
    val sourceSize = visual.layer.size
    // A scroll-linked control can be captured before its outer transform has
    // settled. Preserve that captured screen size, not its local recording size.
    scale(screenScaleX, screenScaleY, pivot = at) {
        translate(at.x - sourceSize.width / 2f, at.y - sourceSize.height / 2f) {
            drawLayer(visual.layer)
        }
    }
}
