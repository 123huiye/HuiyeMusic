package com.songguomusic.app.ui.glass

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class GlassTabItem(val label: String, val glyph: SoftLiquidGlyph)

/** Drawing semantics only. Roles never enter the saved tuning document or its overrides. */
internal enum class GlassRenderRole { LEGACY, CONTROL, CONTENT, LIFTED }

/** Attenuates fixed lighting terms without replacing any user-controlled material parameter. */
internal data class GlassLightProfile(
    val specularGain: Float,
    val diffuseGain: Float,
    val outlineGain: Float,
    val shadowGain: Float,
)

private val LegacyLight = GlassLightProfile(1f, 1f, 1f, 1f)
private val ControlLight = GlassLightProfile(.96f, .82f, .90f, .90f)
private val ContentLight = GlassLightProfile(.62f, .42f, .62f, .55f)

/** Reuses immutable profiles; unchanged and temporarily lifted carriers retain incumbent optics. */
internal fun glassLightProfile(role: GlassRenderRole): GlassLightProfile = when (role) {
    GlassRenderRole.LEGACY, GlassRenderRole.LIFTED -> LegacyLight
    GlassRenderRole.CONTROL -> ControlLight
    GlassRenderRole.CONTENT -> ContentLight
}

/**
 * App adaptation of the reference's raw response/bounce controls. The original preset remains
 * unchanged; every value still adjusts the live response, while ordinary controls settle with
 * less release travel. A response token is not the full time needed to reach the resting threshold.
 */
internal fun appGlassResponseSeconds(responseSeconds: Float, release: Boolean = false): Float =
    ((responseSeconds.takeIf { it.isFinite() } ?: .24f).coerceIn(.05f, 3f) *
        if (release) .55f else .75f).coerceAtLeast(.05f)

internal fun appGlassBounce(bounce: Float): Float =
    (bounce.takeIf { it.isFinite() } ?: 0f).coerceIn(-.5f, .85f) * .15f

internal fun appGlassDampingRatio(bounce: Float): Float {
    val softened = appGlassBounce(bounce)
    return if (softened >= 0f) 1f - softened else 1f / (1f + softened)
}

/** Continuous material response; a quick release never schedules a second delayed tap pulse. */
internal class AppGlassControlEnvelope(transitionMillis: Double = 200.0) {
    private val spring = LiquidGlassSpring(0f, .15, 0.0)
    private var durationMillis = 200.0
    val value: Float get() = spring.value.coerceIn(0f, 1f)
    val velocity: Float get() = spring.velocity
    val active: Boolean get() = spring.active

    init { configure(transitionMillis) }

    fun configure(transitionMillis: Double) {
        require(transitionMillis.isFinite())
        durationMillis = transitionMillis.coerceIn(0.0, 600.0)
        if (durationMillis == 0.0) spring.jump(spring.target)
        else spring.configure((durationMillis / 1000.0 * .75).coerceAtLeast(.05), 0.0)
    }

    fun hold(held: Boolean) {
        val target = if (held) 1f else 0f
        if (durationMillis == 0.0) spring.jump(target) else spring.target = target
    }

    fun jump(progress: Float) = spring.jump(progress.coerceIn(0f, 1f))
    fun step(seconds: Double) = spring.step(seconds)
}

/**
 * Reuse completed read-only geometry across equal shape owners. Owner-local16-entry caches
 * retain their values independently; these two extra tiers retain at most64 values each.
 * Keys keep the original Float values: no rounding, density conversion or size quantization.
 */
internal object DemoContinuousShapePool {
    private data class GeometryKey(val width: Float, val height: Float, val radius: Float, val smoothing: Float)
    private data class OutlineKey(val widthPx: Float, val heightPx: Float, val density: Float,
        val radius: Float, val smoothing: Float)

    private class Entries<K, V> : LinkedHashMap<K, V>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > 64
    }

    private val geometryLock = Any()
    private val outlineLock = Any()
    private val geometries = Entries<GeometryKey, SmoothShape.Geometry>()
    private val outlines = Entries<OutlineKey, Outline>()

    fun geometry(width: Float, height: Float, radius: Float, smoothing: Float,
        create: () -> SmoothShape.Geometry): SmoothShape.Geometry {
        val key = GeometryKey(width, height, radius, smoothing)
        synchronized(geometryLock) { geometries[key]?.let { return it } }
        // Never hold a shared lock while constructing geometry/Paths or calling an owner.
        // Parallel misses may do duplicate cold construction, then publish one complete value.
        val prepared = create()
        return synchronized(geometryLock) {
            geometries[key] ?: prepared.also { geometries[key] = it }
        }
    }

    fun outline(widthPx: Float, heightPx: Float, density: Float, radius: Float, smoothing: Float,
        create: () -> Outline): Outline {
        val key = OutlineKey(widthPx, heightPx, density, radius, smoothing)
        synchronized(outlineLock) { outlines[key]?.let { return it } }
        val prepared = create()
        return synchronized(outlineLock) {
            outlines[key] ?: prepared.also { outlines[key] = it }
        }
    }
}

internal fun demoGlassPressGrowth(parameters: GlassParameters, widthDp: Float, heightDp: Float): Float =
    minOf((parameters.pressScale - 1f).coerceAtLeast(0f),
        parameters.pressGrowthDp / maxOf(widthDp, heightDp).coerceAtLeast(1f))

internal fun demoGlassSpringSpec(parameters: GlassParameters, enabled: Boolean,
    release: Boolean = false, animationSpeed: Float = 1f): FiniteAnimationSpec<Float> {
    val motion = SongMotionScheme(systemDurationScale = if (enabled) 1f else 0f,
        animationSpeed = animationSpeed)
    if (!motion.animationsEnabled) return snap()
    val response = if (release) parameters.releaseResponseSeconds else parameters.springResponseSeconds
    val bounce = if (release) parameters.releaseBounce else parameters.springBounce
    val damping = appGlassDampingRatio(bounce)
    return spring(dampingRatio = damping,
        stiffness = motion.springStiffness(((2 * PI / appGlassResponseSeconds(response, release)).let { it * it }).toFloat()),
        visibilityThreshold = .0005f)
}

/** A continuous App material response. Reference short-tap samples remain in LiquidGlassMotion. */
@Composable
internal fun rememberDemoControlEnvelope(held: Boolean, parameters: GlassParameters): Float {
    val motion = LocalSongMotion.current
    val envelope = remember { AppGlassControlEnvelope(parameters.controlTransitionMs.toDouble()) }
    var value by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(held, parameters.controlTransitionMs, motion) {
        envelope.configure(parameters.controlTransitionMs.toDouble())
        if (!motion.animationsEnabled) {
            envelope.jump(if (held) 1f else 0f)
            value = envelope.value
        } else {
            envelope.hold(held)
            var previous = withFrameNanos { it }
            while (envelope.active) {
                val next = withFrameNanos { it }
                envelope.step(((next - previous) / 1_000_000_000.0 / motion.manualDurationScale).coerceIn(0.0, .1))
                previous = next
                value = envelope.value
            }
            value = envelope.value
        }
    }
    return value.coerceIn(0f, 1f)
}

/**
 * Closed-form spring adapted from the reference Android Demo's GlassSpring.java and
 * Glass HQ spring.ts (MIT, Copyright (c) 2026 Glass HQ). The full notice is packaged
 * in assets/licenses/Glass-HQ-liquid-glass-MIT.txt. No Android or animation-clock dependency.
 */
class LiquidGlassSpring(initialValue: Float, responseSeconds: Double = .24, bounce: Double = .2) {
    var value: Float = initialValue
        private set
    var target: Float = initialValue
        set(next) { require(next.isFinite()) { "Spring target must be finite" }; field = next }
    var velocity: Float = 0f
        private set
    private var omega = 0.0
    private var zeta = 1.0

    init { require(initialValue.isFinite()); configure(responseSeconds, bounce) }

    /** Defensively bound the math even when a caller bypasses the validated configuration. */
    fun configure(responseSeconds: Double, bounce: Double) {
        require(responseSeconds.isFinite() && bounce.isFinite()) { "Spring parameters must be finite" }
        omega = 2 * PI / responseSeconds.coerceIn(.05, 3.0)
        val boundedBounce = bounce.coerceIn(-.5, .85)
        zeta = if (boundedBounce >= 0) 1 - boundedBounce else 1 / (1 + boundedBounce)
    }

    fun jump(next: Float) { require(next.isFinite()); value = next; target = next; velocity = 0f }
    val active: Boolean get() = value != target || velocity != 0f

    fun step(dtSeconds: Double) {
        require(dtSeconds.isFinite() && dtSeconds >= 0) { "Elapsed seconds must be finite and nonnegative" }
        if (!active || dtSeconds == 0.0) return
        // No bounded spring can retain meaningful displacement after this delay;
        // avoid sin(infinity) for extreme but finite caller clocks.
        if (dtSeconds >= 60.0) { jump(target); return }
        val x0 = value.toDouble() - target.toDouble()
        val v0 = velocity.toDouble()
        val x: Double
        val v: Double
        if (zeta < 1) {
            val wd = omega * sqrt(1 - zeta * zeta)
            val decay = exp(-zeta * omega * dtSeconds)
            val b = (v0 + zeta * omega * x0) / wd
            val c = cos(wd * dtSeconds)
            val s = sin(wd * dtSeconds)
            x = decay * (x0 * c + b * s)
            v = decay * ((b * wd - zeta * omega * x0) * c - (x0 * wd + zeta * omega * b) * s)
        } else {
            // Preserve the Demo's critically damped tracking branch at bounce zero.
            val decay = exp(-omega * dtSeconds)
            val b = v0 + omega * x0
            x = decay * (x0 + b * dtSeconds)
            v = decay * (b - omega * (x0 + b * dtSeconds))
        }
        val scale = max(1.0, max(abs(target.toDouble()), abs(x0)))
        if (abs(x) < .0001 * scale && abs(v) < .001 * scale) {
            value = target; velocity = 0f
        } else {
            value = (target + x).toFloat(); velocity = v.toFloat()
        }
    }
}

/** Visible clip and AGSL use the same Lisse quadrant; only geometry is cached. */
internal class DemoContinuousShape(val radiusDp: Float, val smoothing: Float) : Shape {
    private data class Key(val width: Float, val height: Float)
    private val geometryCache = object : LinkedHashMap<Key, SmoothShape.Geometry>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, SmoothShape.Geometry>?) = size > 16
    }
    private var firstGeometryKey: Key? = null
    private data class OutlineKey(val widthPx: Float, val heightPx: Float, val density: Float)
    private val outlineCache = object : LinkedHashMap<OutlineKey, Outline>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<OutlineKey, Outline>?) = size > 16
    }
    private var firstOutlineKey: OutlineKey? = null

    @Synchronized fun geometry(widthDp: Float, heightDp: Float): SmoothShape.Geometry {
        val key = Key(widthDp, heightDp)
        return geometryCache.getOrPut(key) {
            // Share a newly mounted owner's first profile. Changing animation sizes keep
            // their original owner-local factories instead of churning the shared LRU.
            val value = if (firstGeometryKey == null || firstGeometryKey == key)
                DemoContinuousShapePool.geometry(widthDp, heightDp, radiusDp, smoothing) {
                    SmoothShape.create(widthDp.coerceAtLeast(.001f), heightDp.coerceAtLeast(.001f), radiusDp, smoothing)
                }
            else SmoothShape.create(widthDp.coerceAtLeast(.001f), heightDp.coerceAtLeast(.001f), radiusDp, smoothing)
            // An exception does not consume the first successful profile.
            if (firstGeometryKey == null) firstGeometryKey = key
            value
        }
    }

    @Synchronized override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        if (size.width <= 0f || size.height <= 0f) return Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
        val key = OutlineKey(size.width, size.height, density.density)
        outlineCache[key]?.let { return it }
        val w = size.width / density.density
        val h = size.height / density.density
        val geometry = geometry(w, h)
        val segments = geometry.segments
        fun x(index: Int): Float = if (index == 0) segments[0] else segments[(index - 1) * 4 + 2]
        fun y(index: Int): Float = if (index == 0) segments[1] else segments[(index - 1) * 4 + 3]
        fun create() = Outline.Generic(Path().apply {
            fun point(x: Float, y: Float) = lineTo(x * density.density, y * density.density)
            // Same vertices, multiplication and quadrant order; only temporary lists disappear.
            moveTo(x(0) * density.density, y(0) * density.density)
            for (index in 1..geometry.count) point(x(index), y(index))
            for (index in geometry.count downTo 0) point(x(index), h - y(index))
            for (index in 0..geometry.count) point(w - x(index), h - y(index))
            for (index in geometry.count downTo 0) point(w - x(index), y(index))
            close()
        })
        val outline = if (firstOutlineKey == null || firstOutlineKey == key)
            DemoContinuousShapePool.outline(size.width, size.height, density.density, radiusDp, smoothing) { create() }
        else create()
        if (firstOutlineKey == null) firstOutlineKey = key
        outlineCache[key] = outline
        return outline
    }
}

@Composable
internal fun rememberDemoGlassShape(radiusDp: Float, smoothing: Float): Shape =
    remember(radiusDp, smoothing) { DemoContinuousShape(radiusDp, smoothing) }

internal fun demoGlassSamplingInsetDp(parameters: GlassParameters): Float {
    val sigma = if (parameters.material == GlassMaterial.REGULAR)
        maxOf(parameters.blurDp, if (parameters.extraBlurMix > 0f) parameters.extraBlurDp else 0f) else 0f
    return parameters.refractionDp.coerceAtLeast(0f) + 3f * sigma.coerceAtLeast(0f) + 4f
}
