/*
 * Adapted from Glass Island Android demo 1.4.0, GlassPopoverContent.kt (Apache-2.0).
 * See chrome/LICENSE-APACHE-2.0.txt and chrome/NOTICE.txt.
 */
package com.songguomusic.app.ui.components

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import com.songguomusic.app.ui.components.chrome.ChromeOpticalFieldShader
import com.songguomusic.app.ui.motion.referenceCardOpticalBevelDp
import com.songguomusic.app.ui.motion.referenceCardOpticalBulge
import com.songguomusic.app.ui.motion.referenceCardOpticalMagnification
import com.songguomusic.app.ui.motion.referenceCardOpticalThickness
import kotlin.math.min

/**
 * Transient foreground plane of the reference card's live optical surface.
 * The owner supplies its existing progress and the final content's top-left in
 * live-surface coordinates. No text scaling, separate clock or blur effect is added.
 * At either settled endpoint the original, unfiltered glyph layer is used.
 */
internal class ReferenceCardContentOptics {
    // Keep API 33 platform types in the guarded renderer, including field signatures.
    private var renderer: Any? = null
    private var unavailable = false
    private var lastSize = Size.Unspecified
    private var lastRadius = Float.NaN
    private var lastOffset = Offset.Unspecified
    private var lastProgress = Float.NaN
    private var lastDensity = Float.NaN
    private var lastEffect: RenderEffect? = null

    fun effect(
        liveSize: Size,
        radius: Float,
        contentOffset: Offset,
        p: Float,
        density: Float,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < 33 || unavailable ||
            !p.isFinite() || !density.isFinite() || density <= 0f ||
            !liveSize.width.isFinite() || !liveSize.height.isFinite() ||
            liveSize.width <= 0f || liveSize.height <= 0f ||
            !radius.isFinite() || !contentOffset.x.isFinite() || !contentOffset.y.isFinite()
        ) return null
        val progress = p.coerceIn(0f, 1f)
        val bulge = referenceCardOpticalBulge(progress)
        // Avoid doubling full-screen offscreen shader passes on giant scrolling sheets (e.g.
        // 92%-height Comments sheet) under thermal load; compact menus/cards retain the lens.
        if (bulge <= .0001f || liveSize.width * liveSize.height > 1_400_000f) return null
        val boundedRadius = radius.coerceIn(0f, liveSize.minDimension / 2f)
        val cached = lastEffect
        if (cached != null && liveSize == lastSize && boundedRadius == lastRadius &&
            contentOffset == lastOffset && progress == lastProgress && density == lastDensity
        ) return cached

        return runCatching {
            val activeRenderer = (renderer as? Api33Renderer)
                ?: Api33Renderer().also { renderer = it }
            activeRenderer.effect(liveSize, boundedRadius, contentOffset, progress, density, bulge)
        }.onSuccess {
            lastSize = liveSize
            lastRadius = boundedRadius
            lastOffset = contentOffset
            lastProgress = progress
            lastDensity = density
            lastEffect = it
        }.getOrElse {
            // A rejected shader/filter falls back to sharp content; never compile on every frame.
            unavailable = true
            renderer = null
            lastEffect = null
            null
        }
    }

    @RequiresApi(33)
    private class Api33Renderer {
        fun effect(
            liveSize: Size,
            radius: Float,
            offset: Offset,
            progress: Float,
            density: Float,
            bulge: Float,
        ): RenderEffect {
            val shader = sharedContentShader()
            val weight = referenceCardOpticalThickness(progress)
            shader.setFloatUniform("fieldSize", liveSize.width, liveSize.height)
            shader.setFloatUniform("fieldRadii", radius, radius, radius, radius)
            shader.setFloatUniform("fieldBevel", min(referenceCardOpticalBevelDp(progress) * weight * density,
                liveSize.minDimension * .48f))
            shader.setFloatUniform("fieldRefraction", min(18f * weight * density,
                liveSize.minDimension * .84f))
            shader.setFloatUniform("fieldMagnification", referenceCardOpticalMagnification(progress) * weight)
            shader.setFloatUniform("fieldBulge", bulge)
            shader.setFloatUniform("contentOffset", offset.x, offset.y)
            shader.setFloatUniform("frontDepth", bulge)
            // Five bounded shader taps share the same optical envelope. No platform
            // blur-kernel effect, extra layer or independent filter animation is created.
            shader.setFloatUniform("blurRadius", 1.25f * density * bulge)
            // RenderEffect snapshots uniforms synchronously on the Main thread, so sharing
            // one compiled RuntimeShader across opens avoids per-open AGSL compilation.
            return android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
                .asComposeRenderEffect()
        }
    }

    private companion object {
        // Main-thread-confined shared RuntimeShader so reopening menus/sheets compiles zero AGSL.
        private var cachedShader: Any? = null

        @RequiresApi(33)
        fun sharedContentShader(): android.graphics.RuntimeShader =
            (cachedShader as? android.graphics.RuntimeShader)
                ?: android.graphics.RuntimeShader(ContentShader).also { cachedShader = it }

        const val ContentShader = ChromeOpticalFieldShader + """
uniform shader content;
uniform float2 contentOffset;
uniform float frontDepth;
uniform float blurRadius;

half4 main(float2 coord) {
    float2 local = coord + contentOffset;
    float4 field = glassField(local);
    float2 sourcePoint = glassRay(local, field, frontDepth) - contentOffset;
    float2 dx = float2(blurRadius, 0.);
    float2 dy = float2(0., blurRadius);
    return content.eval(sourcePoint) * .40
        + (content.eval(sourcePoint + dx) + content.eval(sourcePoint - dx)
        + content.eval(sourcePoint + dy) + content.eval(sourcePoint - dy)) * .15;
}
"""
    }
}
