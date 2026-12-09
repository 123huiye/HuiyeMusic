/*
 * Fresh scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See LICENSE-APACHE-2.0.txt and NOTICE.txt here. Only SONG chrome consumes this core.
 */
package com.songguomusic.app.ui.components.chrome

import android.graphics.BitmapShader
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.kyant.backdrop.Backdrop

internal enum class ChromeAppearancePolicy { AdaptiveChrome, FixedAppearance }

/**
 * One appearance per real glass surface. API34+ consumers share one completed
 * immutable GPU state row. API33 retains spatial palette sampling; older and
 * Efficient/fixed-menu callers keep their explicit foreground.
 */
internal class ChromeAppearance internal constructor(
    internal val source: Backdrop,
    internal val quality: SongChromeQuality,
    internal val dark: Boolean,
    val policy: ChromeAppearancePolicy,
    internal val sceneClock: ChromeSceneClock?,
) : Backdrop {
    internal var palette: GraphicsLayer? = null
    internal var palettePixels by mutableStateOf( ChromeAnalysisPixels(16, 16))
    internal var ready by mutableStateOf(false)
    private var historyRow by mutableIntStateOf(-1)
    private var historyRowGeneration = -1
    private var inkOptics: SharedStateInkOptics? = null

    override val isCoordinatesDependent: Boolean = false
    val backdrop: Backdrop get() = this

    /** Data texture. Bind with RuntimeShader.setInputBuffer, not color input. */
    val stateShaderSnapshot: BitmapShader? get() = validSnapshot()?.shader
    val stateGeneration: Long get() = validSnapshot()?.generation ?: 0L
    val stateRow: Int get() = historyRow

    private fun validSnapshot(): ChromeStateSnapshot? {
        val snapshot = sceneClock?.snapshot ?: return null
        val row = historyRow
        return snapshot.takeIf { row in it.rowGenerations.indices && it.rowGenerations[row] == historyRowGeneration }
    }

    @RequiresApi(34)
    internal fun registerHistory() {
        val clock = sceneClock ?: return
        if (clock.closed || clock.temporalUnavailable || historyRow >= 0) return
        val atlas = clock.atlas ?: try {
            ChromeHistoryAtlas(clock).also { clock.atlas = it }
        } catch (failure: RuntimeException) {
            clock.temporalUnavailable = true
            android.util.Log.e("SongChromeHistory", "Temporal initialization unavailable; spatial fallback", failure)
            return
        }
        val registration = atlas.register(this) ?: return
        historyRow = registration.first
        historyRowGeneration = registration.second
    }

    internal fun unregisterHistory() {
        if (Build.VERSION.SDK_INT >= 34) sceneClock?.atlas?.unregister(historyRow, this)
        historyRow = -1
        historyRowGeneration = -1
    }

    @RequiresApi(34)
    internal fun enqueueHistory(layer: GraphicsLayer, pixels: ChromeAnalysisPixels, revision: Long) {
        if (historyRow < 0) return
        sceneClock?.atlas?.enqueue(historyRow, this,
            ChromeAnalysisInput(layer, pixels, dark, quality == SongChromeQuality.High, historyRowGeneration), revision)
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val snapshot = validSnapshot()
        if (Build.VERSION.SDK_INT >= 34 && snapshot != null) {
            val optics = inkOptics ?: SharedStateInkOptics().also { inkOptics = it }
            drawRect(optics.brush(snapshot, historyRow))
            return
        }
        val layer = palette
        if (!ready || layer == null) {
            drawRect(if (dark) Color(0xFFFBFBFB) else Color(0xFF111111))
            return
        }
        scale(size.width / palettePixels.width, size.height / palettePixels.height, Offset.Zero) { drawLayer(layer) }
    }
}

@Composable
internal fun rememberChromeAppearance(
    backdrop: Backdrop,
    quality: SongChromeQuality,
    dark: Boolean,
    policy: ChromeAppearancePolicy = ChromeAppearancePolicy.AdaptiveChrome,
    sceneClock: ChromeSceneClock? = LocalChromeSceneClock.current,
): ChromeAppearance = remember(backdrop, quality, dark, policy, sceneClock) {
    ChromeAppearance(backdrop, quality, dark, policy, sceneClock)
}

/**
 * Draw the empty surface first, then record its source into a bounded aspect
 * bucket. The source must contain no glyph/material which reads this state.
 * A raw-page + raw-gradient combination is valid; protected output is not.
 */
internal fun Modifier.chromeAppearance(
    appearance: ChromeAppearance,
    opticalSize: (() -> Size)? = null,
): Modifier = if (Build.VERSION.SDK_INT < 33 || appearance.quality == SongChromeQuality.Efficient ||
    appearance.policy == ChromeAppearancePolicy.FixedAppearance) this
else then(GlassAppearanceElement(appearance, opticalSize))

private data class GlassAppearanceElement(
    val appearance: ChromeAppearance,
    val opticalSize: (() -> Size)?,
) : ModifierNodeElement<GlassAppearanceNode>() {
    override fun create() = GlassAppearanceNode(appearance, opticalSize)
    override fun update(node: GlassAppearanceNode) = node.update(appearance, opticalSize)
    override fun InspectorInfo.inspectableProperties() { name = "chromeAppearance" }
}

private class GlassAppearanceNode(
    private var appearance: ChromeAppearance,
    private var opticalSize: (() -> Size)?,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var coordinates: LayoutCoordinates? = null
    private var previousOrigin = Offset.Unspecified
    private var previousLayoutSize = IntSize.Zero
    private var lastApi33SampleNanos = 0L
    private var prefilter: GraphicsLayer? = null
    private var scene: GraphicsLayer? = null
    private var palette: GraphicsLayer? = null
    private var optics: SpatialGlassPaletteOptics? = null

    override fun onAttach() {
        if (Build.VERSION.SDK_INT < 33) return
        val context = requireGraphicsContext()
        prefilter = context.createGraphicsLayer().apply { clip = true; compositingStrategy = CompositingStrategy.Offscreen }
        scene = context.createGraphicsLayer().apply { clip = true; compositingStrategy = CompositingStrategy.Offscreen }
        palette = context.createGraphicsLayer().apply { clip = true; compositingStrategy = CompositingStrategy.Offscreen }
        optics = SpatialGlassPaletteOptics(appearance)
        appearance.palette = palette
        appearance.ready = false
        lastApi33SampleNanos = 0L
        if (Build.VERSION.SDK_INT >= 34) appearance.registerHistory()
    }

    fun update(appearance: ChromeAppearance, opticalSize: (() -> Size)?) {
        if (this.appearance !== appearance) {
            this.appearance.unregisterHistory()
            this.appearance.palette = null
            this.appearance.ready = false
            this.appearance = appearance
            lastApi33SampleNanos = 0L
            if (Build.VERSION.SDK_INT >= 33 && isAttached) {
                optics = SpatialGlassPaletteOptics(appearance)
                appearance.palette = palette
                if (Build.VERSION.SDK_INT >= 34) appearance.registerHistory()
            }
        }
        this.opticalSize = opticalSize
        invalidateDraw()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        val origin = coordinates.positionInRoot()
        if (origin != previousOrigin || coordinates.size != previousLayoutSize) {
            previousOrigin = origin
            previousLayoutSize = coordinates.size
            appearance.sceneClock?.notifyContentChanged()
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        // Observe scene revision in draw, never composition. Snapshot publication
        // may redraw consumers but does not tick/reset the scene clock.
        val revision = appearance.sceneClock?.revision ?: 0L
        drawContent()
        val filtered = prefilter ?: return
        val input = scene ?: return
        val output = palette ?: return
        val effect = optics ?: return
        val surfaceCoordinates = coordinates?.takeIf { it.isAttached } ?: return
        val live = opticalSize?.invoke() ?: size
        if ((appearance.source as? ChromeReadySource)?.isReady(surfaceCoordinates) == false) return
        if (!live.width.isFinite() || !live.height.isFinite() || live.width <= 0f || live.height <= 0f) return
        // A completed-state redraw must not re-record the scene at UI refresh
        // rate. The batch cadence and in-flight fence own analysis work.
        if (Build.VERSION.SDK_INT >= 34 && appearance.ready) {
            val clock = appearance.sceneClock
            if (clock?.atlas?.shouldRecordInput(clock.frameTimeNanos) == false) return
        } else if (Build.VERSION.SDK_INT == 33 && appearance.ready) {
            val nowNanos = System.nanoTime()
            if (nowNanos - lastApi33SampleNanos in 0L until API33_SAMPLE_INTERVAL_NANOS) return
        }
        val pixels = ChromeHistoryPolicy.analysisSize(live.width, live.height, appearance.quality == SongChromeQuality.High)
        val extent = IntSize(pixels.width, pixels.height)
        val prefilterExtent = IntSize(pixels.width * 2, pixels.height * 2)
        // Bounded 2x prefilter (at most 96px on either axis), then downsample.
        // One physical cutoff is mapped onto the prefilter's two axes.
        filtered.renderEffect = effect.lowPass(4f * density * prefilterExtent.width / live.width, 4f * density * prefilterExtent.height / live.height)
        val source = appearance.source
        filtered.record(prefilterExtent) {
            val recordedScope = this
            scale(prefilterExtent.width / live.width, prefilterExtent.height / live.height, Offset.Zero) {
                with(source) {
                    with(recordedScope) { drawBackdrop(density = this@draw, coordinates = surfaceCoordinates) }
                }
            }
        }
        input.record(extent) {
            scale(.5f, .5f, Offset.Zero) { drawLayer(filtered) }
        }
        output.renderEffect = effect.palette(pixels)
        output.record(extent) { drawLayer(input) }
        appearance.palettePixels = pixels
        appearance.ready = true
        if (Build.VERSION.SDK_INT == 33) lastApi33SampleNanos = System.nanoTime()
        if (Build.VERSION.SDK_INT >= 34) appearance.enqueueHistory(input, pixels, revision)
    }

    override fun onDetach() {
        appearance.unregisterHistory()
        appearance.palette = null
        appearance.ready = false
        val context = requireGraphicsContext()
        prefilter?.let(context::releaseGraphicsLayer)
        scene?.let(context::releaseGraphicsLayer)
        palette?.let(context::releaseGraphicsLayer)
        prefilter = null
        scene = null
        palette = null
        optics = null
        coordinates = null
        previousOrigin = Offset.Unspecified
        previousLayoutSize = IntSize.Zero
        lastApi33SampleNanos = 0L
    }
}

private const val API33_SAMPLE_INTERVAL_NANOS = 33_000_000L

@RequiresApi(33)
private class SpatialGlassPaletteOptics(appearance: ChromeAppearance) {
    private val shader = RuntimeShader(GlassSpatialPaletteShader).apply {
        setFloatUniform("fallbackDark", if (appearance.dark) 1f else 0f)
        setFloatUniform("highSampling", if (appearance.quality == SongChromeQuality.High) 1f else 0f)
    }
    private var size: ChromeAnalysisPixels? = null
    private var paletteEffect: androidx.compose.ui.graphics.RenderEffect? = null
    private var blurX = -1f
    private var blurY = -1f
    private var blurEffect: androidx.compose.ui.graphics.RenderEffect? = null

    fun lowPass(x: Float, y: Float): androidx.compose.ui.graphics.RenderEffect {
        if (blurEffect == null || x != blurX || y != blurY) {
            blurEffect = RenderEffect.createBlurEffect(x.coerceAtLeast(.01f), y.coerceAtLeast(.01f), Shader.TileMode.CLAMP).asComposeRenderEffect()
            blurX = x
            blurY = y
        }
        return checkNotNull(blurEffect)
    }

    fun palette(pixels: ChromeAnalysisPixels): androidx.compose.ui.graphics.RenderEffect {
        if (size != pixels || paletteEffect == null) {
            shader.setFloatUniform("sampleSize", pixels.width.toFloat(), pixels.height.toFloat())
            paletteEffect = RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
            size = pixels
        }
        return checkNotNull(paletteEffect)
    }
}

@RequiresApi(33)
private class SharedStateInkOptics {
    private val shader = RuntimeShader(GlassSharedInkShader)
    private val brush = ShaderBrush(shader)
    private var generation = -1L
    private var row = -1

    fun brush(snapshot: ChromeStateSnapshot, row: Int): ShaderBrush {
        if (generation != snapshot.generation || this.row != row) {
            shader.setInputBuffer("appearanceState", snapshot.shader)
            shader.setFloatUniform("stateRow", row.toFloat())
            generation = snapshot.generation
            this.row = row
        }
        return brush
    }
}

private const val GlassSpatialPaletteShader = """
uniform shader content;
uniform float2 sampleSize;
uniform float fallbackDark;
uniform float highSampling;
""" + ChromeAppearanceSamplingShader + """
half4 main(float2 coord) {
    float luminance = glassMeanLuminance(float2(0.), sampleSize, highSampling, fallbackDark);
    return half4(half3(mix(.045, .985, glassInkWhite(luminance))), 1.);
}
"""

private const val GlassSharedInkShader = """
uniform shader appearanceState;
uniform float stateRow;
half4 main(float2 coord) {
    float progress = float(appearanceState.eval(float2(1.5, stateRow + .5)).r);
    float whiteInk = clamp(progress, 0., 1.);
    return half4(half3(mix(.045, .985, whiteInk)), 1.);
}
"""
