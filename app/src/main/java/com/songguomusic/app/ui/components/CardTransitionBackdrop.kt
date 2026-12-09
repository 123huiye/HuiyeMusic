package com.songguomusic.app.ui.components

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt

/** Thirty-one nonzero radii per density; zero stays on the unfiltered path. */
private class CardBackdropBlurCache(private val density: Float) {
    private val effects = arrayOfNulls<RenderEffect>(32)
    private val attempted = BooleanArray(32)

    fun effect(amount: Float): RenderEffect? {
        if (Build.VERSION.SDK_INT < 31 || !density.isFinite() || density <= 0f) return null
        val level = (amount.coerceIn(0f, 1f) * 31f).roundToInt()
        if (level == 0) return null
        if (!attempted[level]) {
            attempted[level] = true
            val radius = 6f * density * level / 31f
            effects[level] = runCatching {
                android.graphics.RenderEffect.createBlurEffect(radius, radius,
                    android.graphics.Shader.TileMode.CLAMP).asComposeRenderEffect()
            }.getOrNull()
        }
        return effects[level]
    }
}

private fun cardBackdropAmount(progress: Float): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    return p * p * (3f - 2f * p)
}

/**
 * Replays the isolated body sibling behind a travelling card. The caller keeps its dim, card and
 * foreground above this node, outside the blur. This consumer never records into or filters the
 * producer, and has no clock, shader, CPU bitmap or additional background capture.
 */
@Composable
internal fun CardTransitionBackdrop(progress: () -> Float, modifier: Modifier = Modifier) {
    val source = LocalGlassBackgroundBackdrop.current
    // Unsupported devices retain the caller's existing dim-only treatment.
    if (Build.VERSION.SDK_INT < 31 || source == null) return

    val density = LocalDensity.current.density
    val blur = remember(density) { CardBackdropBlurCache(density) }
    val mappingCache = remember(source) { MenuBackdropMappingCache() }
    val externalDrawSignal = rememberDemoExternalDrawSignal(source)
    val transformObserver = LocalGlassTransformObserver.current
    var coordinates by remember(source) { mutableStateOf<LayoutCoordinates?>(null) }
    var consumerGeometry by remember(source) { mutableStateOf<MenuBackdropBasis?>(null) }

    Box(modifier.onGloballyPositioned {
        coordinates = it
        consumerGeometry = it.liveMenuBasis(consumerGeometry)
    }.graphicsLayer {
        transformObserver?.invoke()
        val amount = cardBackdropAmount(progress())
        // Subscribe this consumer to both real content replacement and source recovery/placement.
        // A missing or discarded producer must leave transparent pixels, rather than old content.
        val recorded = source.contentSignal
        val externalSignal = externalDrawSignal.value
        val sourceGeometry = source.geometrySignal
        val targetGeometry = consumerGeometry
        val mapping = mappingCache.read(source.coordinates, coordinates, 0f)
        val ready = recorded > 0L && externalSignal >= 0L && sourceGeometry != null && targetGeometry != null &&
            mapping != null && !source.layer.isReleased
        alpha = if (ready) amount else 0f
        renderEffect = if (ready && amount > 0f) blur.effect(amount) else null
        clip = true
    }.drawWithContent {
        transformObserver?.invoke()
        val amount = cardBackdropAmount(progress())
        val recorded = source.contentSignal
        val externalSignal = externalDrawSignal.value
        val sourceGeometry = source.geometrySignal
        val targetGeometry = consumerGeometry
        // Always sample live coordinates; reuse arithmetic/storage only when all
        // four sampled points still describe the same valid affine transform.
        val liveMapping = mappingCache.read(source.coordinates, coordinates, 0f)
        val mapping = if (amount > 0f && recorded > 0L && externalSignal >= 0L && sourceGeometry != null &&
            targetGeometry != null) liveMapping else null
        if (mapping != null && !source.layer.isReleased) {
            // Use the full live affine basis; translated/scaled parents and separate windows
            // cannot be mapped correctly by subtracting their origins alone.
            clipRect {
                withTransform({ transform(mapping.cachedMatrix()) }) { drawLayer(source.layer) }
            }
        }
    })
}
