package com.songguomusic.app.ui.components

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil

/** Parameters are SONG's conservative defaults, not Apple's shader coefficients. */
internal object PlayerMenuGlassOptics {
    const val CornerDp = 20f
    const val BlurDp = 8f
    const val EdgeDp = 6f
    const val RefractionDp = 1.25f
    const val BodyAlpha = .66f
    const val Transmission = .93f
    const val TransmissionPeakLinear = .13f
    const val TintAlpha = .022f
    const val SheenAlpha = .018f
    const val RimAlpha = .30f
    const val DarkRimAlpha = .32f

    // AGSL coordinates are local pixels in the overscanned input, with top-left origin.
    const val EdgeShader = """
        uniform shader image;
        uniform float2 panelSize;
        uniform float2 bufferSize;
        uniform float inset;
        uniform float radius;
        uniform float edgeWidth;
        uniform float strength;
        half4 main(float2 xy) {
            float2 p = xy - float2(inset) - panelSize * 0.5;
            float2 q = abs(p) - (panelSize * 0.5 - float2(radius));
            float2 outside = max(q, float2(0.0));
            float d = length(outside) + min(max(q.x, q.y), 0.0) - radius;
            float band = 1.0 - smoothstep(0.0, edgeWidth, max(-d, 0.0));
            float2 n;
            if (length(outside) > 0.001) n = normalize(outside) * sign(p);
            else n = q.x > q.y ? float2(sign(p.x), 0.0) : float2(0.0, sign(p.y));
            float2 sampleAt = xy + n * strength * band * (0.35 + 0.65 * band);
            half4 sample = image.eval(clamp(sampleAt, float2(0.5), bufferSize - float2(0.5)));
            // Preserve the actual premultiplied source colour and alpha after refraction.
            return sample;
        }
    """
}

/** Screen-space basis sampled from live LayoutCoordinates; supports affine 2D transforms. */
internal data class MenuBackdropBasis(val origin: Offset, val x: Offset, val y: Offset) {
    val determinant: Float get() = x.x * y.y - x.y * y.x
    fun valid(): Boolean {
        val det = determinant
        return origin.x.isFinite() && origin.y.isFinite() && x.x.isFinite() && x.y.isFinite() &&
            y.x.isFinite() && y.y.isFinite() && det.isFinite() && abs(det) > .0001f
    }
}

internal data class MenuBackdropAffine(
    val xx: Float, val xy: Float, val yx: Float, val yy: Float, val tx: Float, val ty: Float,
) {
    private var readOnlyMatrixValues: FloatArray? = null
    fun map(p: Offset) = Offset(xx * p.x + xy * p.y + tx, yx * p.x + yy * p.y + ty)
    fun matrix() = Matrix().apply {
        this[0, 0] = xx; this[0, 1] = yx
        this[1, 0] = xy; this[1, 1] = yy
        this[3, 0] = tx; this[3, 1] = ty
    }

    /** Borrow for concat only. Each immutable affine owns its array, including retained replays. */
    fun cachedMatrix(): Matrix {
        readOnlyMatrixValues?.let { return Matrix(it) }
        return matrix().also { readOnlyMatrixValues = it.values }
    }

    /**
     * Suppress sub-pixel IEEE-754 scale-cancellation drift when both producer and lens animate
     * under the same ancestor scale/translate (e.g. card-to-page open), without delaying real moves.
     */
    fun visuallyMatches(other: MenuBackdropAffine?): Boolean = other != null &&
        abs(xx - other.xx) <= 1e-4f && abs(xy - other.xy) <= 1e-4f &&
        abs(yx - other.yx) <= 1e-4f && abs(yy - other.yy) <= 1e-4f &&
        abs(tx - other.tx) <= 0.05f && abs(ty - other.ty) <= 0.05f
}

/** Source local -> screen -> panel local -> overscan buffer. Invalid transforms use stable fill. */
internal fun menuBackdropAffine(source: MenuBackdropBasis, panel: MenuBackdropBasis, inset: Float): MenuBackdropAffine? {
    if (!source.valid() || !panel.valid() || !inset.isFinite()) return null
    val det = panel.determinant
    fun inverse(v: Offset) = Offset((panel.y.y * v.x - panel.y.x * v.y) / det,
        (-panel.x.y * v.x + panel.x.x * v.y) / det)
    val x = inverse(source.x); val y = inverse(source.y)
    val t = inverse(source.origin - panel.origin) + Offset(inset, inset)
    // Finite coordinates can still overflow during products, subtraction or division.
    return if (x.x.isFinite() && x.y.isFinite() && y.x.isFinite() && y.y.isFinite() &&
        t.x.isFinite() && t.y.isFinite()) MenuBackdropAffine(x.x, y.x, x.y, y.y, t.x, t.y)
    else null
}

internal fun LayoutCoordinates.liveMenuBasis(previous: MenuBackdropBasis? = null): MenuBackdropBasis? {
    if (!isAttached) return null
    return runCatching {
        val o = localToScreen(Offset.Zero)
        // A larger basis avoids precision loss when screen origins are far from zero.
        val span = 64f
        val x = (localToScreen(Offset(span, 0f)) - o) / span
        val y = (localToScreen(Offset(0f, span)) - o) / span
        val result = if (previous != null && previous.origin == o && previous.x == x && previous.y == y)
            previous else MenuBackdropBasis(o, x, y)
        // Perspective transforms are not silently approximated as affine.
        val far = Offset(size.width.toFloat(), size.height.toFloat())
        val predicted = o + x * far.x + y * far.y
        if (!result.valid() || (localToScreen(far) - predicted).getDistance() > 1.5f) null else result
    }.getOrNull()
}

private data class MenuGlassEffect(val effect: RenderEffect?, val refracted: Boolean)

/** A background contributes no intrinsic menu width/height; only its foreground does. */
private data class MenuGlassOverscan(val inset: Int) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): androidx.compose.ui.layout.MeasureResult {
        if (!constraints.hasBoundedWidth || !constraints.hasBoundedHeight) {
            val child = measurable.measure(constraints)
            return layout(child.width, child.height) { child.place(0, 0) }
        }
        val width = constraints.maxWidth; val height = constraints.maxHeight
        val child = measurable.measure(Constraints.fixed(width + inset * 2, height + inset * 2))
        return layout(width, height) { child.place(-inset, -inset) }
    }
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = 0
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = 0
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
}

private var sharedPlayerMenuEdgeShader: Any? = null

private fun menuGlassEffect(size: IntSize, density: Float, inset: Int, mode: PlayerMenuMaterialMode): MenuGlassEffect {
    if (Build.VERSION.SDK_INT < 31 || size.width <= 0 || size.height <= 0 || mode == PlayerMenuMaterialMode.OFF)
        return MenuGlassEffect(null, false)
    val blurRadiusPx = PlayerMenuGlassOptics.BlurDp * density
    val blur: android.graphics.RenderEffect = BackdropBlurEffects.effect(blurRadiusPx)?.asAndroidRenderEffect() ?: runCatching {
        android.graphics.RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, android.graphics.Shader.TileMode.CLAMP)
    }.getOrNull() ?: return MenuGlassEffect(null, false)
    if (Build.VERSION.SDK_INT < 33 || mode != PlayerMenuMaterialMode.LIGHT_REFRACTION)
        return MenuGlassEffect(blur.asComposeRenderEffect(), false)
    // Constructor, uniform binding and effect construction all have the same basic fallback.
    val lens = runCatching {
        val shader = (sharedPlayerMenuEdgeShader as? android.graphics.RuntimeShader)
            ?: android.graphics.RuntimeShader(PlayerMenuGlassOptics.EdgeShader).also { sharedPlayerMenuEdgeShader = it }
        shader.setFloatUniform("panelSize", size.width.toFloat(), size.height.toFloat())
        shader.setFloatUniform("bufferSize", (size.width + inset * 2).toFloat(), (size.height + inset * 2).toFloat())
        shader.setFloatUniform("inset", inset.toFloat())
        shader.setFloatUniform("radius", minOf(PlayerMenuGlassOptics.CornerDp * density, size.width / 2f, size.height / 2f))
        shader.setFloatUniform("edgeWidth", PlayerMenuGlassOptics.EdgeDp * density)
        shader.setFloatUniform("strength", PlayerMenuGlassOptics.RefractionDp * density)
        android.graphics.RenderEffect.createChainEffect(
            android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "image"), blur).asComposeRenderEffect()
    }.getOrNull()
    return MenuGlassEffect(lens ?: blur.asComposeRenderEffect(), lens != null)
}

/** Background only. The caller draws menu text/icons afterwards, outside this effect node. */
@Composable
internal fun PlayerMenuGlassCarrier(
    modifier: Modifier = Modifier,
    mode: PlayerMenuMaterialMode = PlayerMenuMaterialMode.LIGHT_REFRACTION,
    tint: Color = LocalCoverAmbient.current ?: Color.Transparent,
) {
    val density = LocalDensity.current.density
    val backdrop = LocalCoverBackdrop.current
    val reveal = LocalGlassReveal.current
    val panelGeometry = remember { GlassGeometryObservation() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Three blur radii plus maximum edge displacement; draw-only, no larger hit target/layout.
    val inset = ceil((PlayerMenuGlassOptics.BlurDp * 3f + PlayerMenuGlassOptics.RefractionDp + 1f) * density).toInt()
    val usableInput = mode != PlayerMenuMaterialMode.OFF && Build.VERSION.SDK_INT >= 31 && backdrop != null
    val effect = remember(size, density, inset, mode, usableInput) {
        if (usableInput) menuGlassEffect(size, density, inset, mode) else MenuGlassEffect(null, false)
    }
    val shape = RoundedCornerShape(PlayerMenuGlassOptics.CornerDp.dp)
    val overscan = remember(inset) { MenuGlassOverscan(inset) }
    val mappingCache = remember { MenuBackdropMappingCache() }
    Box(modifier.onSizeChanged { size = it }.observeGlassGeometry(panelGeometry).clip(shape)) {
        // Source replay is independent of filter support; absent source stays transparent.
        if (backdrop != null) {
            Box(Modifier.matchParentSize()
                .then(if (effect.effect != null) overscan else Modifier)
                .graphicsLayer { renderEffect = effect.effect }
                .drawWithContent {
                    // Existing menu animation invalidates this display list as its parent moves.
                    // Source placement changes do likewise; no independent timer or bitmap readback.
                    val progress = reveal?.invoke() ?: 1f
                    val sourceSignal = backdrop.geometrySignal
                    val recorded = backdrop.contentSignal
                    val panelSignal = panelGeometry.basis
                    val liveMapping = mappingCache.read(backdrop.coordinates, panelGeometry.coordinates,
                        if (effect.effect != null) inset.toFloat() else 0f)
                    val mapping = if (progress.isFinite() && sourceSignal != null && recorded > 0L && panelSignal != null)
                        liveMapping else null
                    if (mapping != null && backdrop != null && !backdrop.layer.isReleased) {
                        withTransform({ transform(mapping.cachedMatrix()) }) { drawLayer(backdrop.layer) }
                    }
                })
        }
        Box(Modifier.matchParentSize().drawWithCache {
            val radius = minOf(PlayerMenuGlassOptics.CornerDp.dp.toPx(), size.width / 2f, size.height / 2f)
            val tintAmount = glassChromaticTintAmount(tint, PlayerMenuGlassOptics.TintAlpha)
            val edge = Brush.linearGradient(listOf(Color.White.copy(alpha = PlayerMenuGlassOptics.RimAlpha),
                Color.White.copy(alpha = .06f), Color.Black.copy(alpha = PlayerMenuGlassOptics.DarkRimAlpha)),
                Offset.Zero, Offset(size.width.toFloat(), size.height.toFloat()))
            val stroke = .8.dp.toPx()
            onDrawBehind {
                val recorded = backdrop?.contentSignal ?: 0L
                val panelSignal = panelGeometry.basis
                val mapping = if (panelSignal != null)
                    mappingCache.read(backdrop?.coordinates, panelGeometry.coordinates, 0f) else null
                if (recorded > 0L && backdrop != null && !backdrop.layer.isReleased && mapping != null && tintAmount > 0f)
                    drawRect(tint.copy(alpha = tint.alpha * tintAmount))
                drawRoundRect(edge, topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius((radius - stroke / 2f).coerceAtLeast(0f)), style = Stroke(stroke))
            }
        })
    }
}
