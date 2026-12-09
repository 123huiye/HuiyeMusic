package com.songguomusic.app.ui.components

import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import com.songguomusic.app.ui.glass.*

internal enum class DemoProgressiveDomain { PAGE_EDGES, MINIPLAYER_REFERENCE }

/** Per-owner compile-once slots, including failures; domains never share mutable uniforms. */
internal class DemoProgressivePrograms<T : Any>(private val compile: (String) -> T) {
    private val programs = mutableMapOf<DemoProgressiveDomain, List<T>?>()

    fun get(domain: DemoProgressiveDomain): List<T>? {
        if (programs.containsKey(domain)) return programs[domain]
        return runCatching {
            List(MiniPlayerProgressiveMaterial.Levels) { compile(DemoProgressiveEffectCache.sourceFor(domain)) }
        }.getOrNull().also { programs[domain] = it }
    }
}

/** Reference's seven partition-of-unity levels; page behavior remains the default. */
internal class DemoProgressiveEffectCache(
    private val domain: DemoProgressiveDomain = DemoProgressiveDomain.PAGE_EDGES,
) {
    private val programs = DemoProgressivePrograms<Any> { android.graphics.RuntimeShader(it) }
    private var key: List<Any>? = null
    private var cached: RenderEffect? = null
    private var cachedNative: android.graphics.RenderEffect? = null

    /** Reuse the very same prepared graph when this is a prefilter of another optical effect. */
    fun nativeEffect(size: Size, inset: Int, density: Float, p: GlassParameters,
        topEnabled: Boolean, bottomEnabled: Boolean): android.graphics.RenderEffect? {
        if (effect(size, inset, density, p, topEnabled, bottomEnabled) == null) return null
        return cachedNative
    }

    fun effect(size: Size, inset: Int, density: Float, p: GlassParameters,
        topEnabled: Boolean, bottomEnabled: Boolean): RenderEffect? {
        val miniPlayer = domain == DemoProgressiveDomain.MINIPLAYER_REFERENCE
        val blurDp = if (miniPlayer) MiniPlayerProgressiveMaterial.MaxBlurDp else p.progressiveBlurDp
        val edgeDp = if (miniPlayer) MiniPlayerProgressiveMaterial.EdgeBandDp else p.progressiveHeightDp
        val top = !miniPlayer && topEnabled
        val bottom = miniPlayer || bottomEnabled
        if (Build.VERSION.SDK_INT < 31 || blurDp <= 0f || edgeDp <= 0f || (!top && !bottom)) return null
        val next = listOf(domain, size, inset, density, blurDp, edgeDp, top, bottom)
        if (key == next) return cached
        key = next
        cachedNative = null
        if (Build.VERSION.SDK_INT < 33) {
            // Earlier GPU blur has no AGSL variable mask; use the explicit translucent fallback.
            return null.also { cached = it }
        }
        val native = runCatching {
            val preparedPrograms = programs.get(domain) ?: return@runCatching null
            var combined: android.graphics.RenderEffect? = null
            preparedPrograms.forEachIndexed { level, shaderObject ->
                val shader = shaderObject as android.graphics.RuntimeShader
                shader.setFloatUniform("resolution", size.width, size.height)
                shader.setFloatUniform("origin", inset.toFloat(), inset.toFloat())
                if (!miniPlayer) {
                    shader.setFloatUniform("edgeSize", (edgeDp * density).coerceIn(.001f, size.height / 2))
                    shader.setFloatUniform("topEnabled", if (top) 1f else 0f)
                    shader.setFloatUniform("bottomEnabled", if (bottom) 1f else 0f)
                }
                shader.setFloatUniform("level", level.toFloat())
                var filter = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
                if (level > 0) {
                    val sigma = if (miniPlayer) MiniPlayerProgressiveMaterial.levelBlurDp(level) * density
                        else blurDp * density * (level / 6f) * (level / 6f)
                    filter = android.graphics.RenderEffect.createChainEffect(filter, android.graphics.RenderEffect.createBlurEffect(
                        sigma, sigma, android.graphics.Shader.TileMode.CLAMP))
                }
                combined = if (combined == null) filter else android.graphics.RenderEffect.createBlendModeEffect(
                    checkNotNull(combined), filter, android.graphics.BlendMode.PLUS)
            }
            combined
        }.getOrNull()
        cachedNative = native
        cached = runCatching { native?.asComposeRenderEffect() }.getOrNull()
        if (cached == null) cachedNative = null
        return cached
    }

    internal companion object {
        fun sourceFor(domain: DemoProgressiveDomain): String = when (domain) {
            DemoProgressiveDomain.PAGE_EDGES -> Mask
            DemoProgressiveDomain.MINIPLAYER_REFERENCE -> MiniPlayerMask
        }

        // The original page shader remains byte-for-byte unchanged.
        const val Mask = """
            uniform shader content;
            uniform float2 resolution;
            uniform float2 origin;
            uniform float edgeSize;
            uniform float topEnabled;
            uniform float bottomEnabled;
            uniform float level;
            half4 main(float2 xy) {
                float2 p = xy - origin;
                float t = max(topEnabled * clamp(1.0-p.y/edgeSize,0.0,1.0),
                    bottomEnabled * clamp((p.y-resolution.y+edgeSize)/edgeSize,0.0,1.0));
                float depth = t*t*(3.0-2.0*t);
                float weight = max(0.0,1.0-abs(depth*6.0-level));
                return content.eval(xy)*half(weight);
            }
        """

        private val MiniPlayerMask = """
            uniform shader content;
            uniform float2 resolution;
            uniform float2 origin;
            uniform float level;
            half4 main(float2 xy) {
                float localY = xy.y - origin.y;
                float t = clamp(1.0 - (${MiniPlayerProgressiveMaterial.GapDp}
                    + ${MiniPlayerProgressiveMaterial.ReferenceHeightDp}
                    - ${MiniPlayerProgressiveMaterial.ReferenceHeightDp} * localY / max(resolution.y, 0.001))
                    / ${MiniPlayerProgressiveMaterial.EdgeBandDp}, 0.0, 1.0);
                float depth = t*t*(3.0-2.0*t);
                float weight = max(0.0,1.0-abs(depth*6.0-level));
                return content.eval(xy)*half(weight);
            }
        """
    }
}
