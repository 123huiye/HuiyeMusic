package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.motion.rootPagerAwareClickable as clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.delay
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlin.math.sin
import kotlin.random.Random

private const val IMMERSIVE_ENTRY_FRAME_INTERVAL_MS = 28L

/** Draw-only moonlight and staggered stars. No image decoding, GPU surface or whole-page frame updates. */
@Composable
internal fun ImmersiveEntryCard(color: Color, active: Boolean, onClick: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var visible by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val durationScale = LocalSongMotion.current.manualDurationScale
    val motion = LocalSongMotion.current.spatialMotionEnabled && com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current
    val phase = remember { mutableFloatStateOf(0f) }
    // A focused modal owns the user's attention. Keep this decorative phase in place
    // instead of redrawing the real body and every glass window behind that modal.
    // Real backdrop notifications and all interactive/player clocks stay independent.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(active, resumed, visible, motion, durationScale, windowFocused) {
        if (active && resumed && visible && motion && windowFocused) {
            var last = withFrameNanos { it }
            while (true) {
                delay(IMMERSIVE_ENTRY_FRAME_INTERVAL_MS)
                withFrameNanos { now ->
                    val elapsed = now - last
                    if (elapsed > 0L) {
                        phase.floatValue = (phase.floatValue +
                            (elapsed / 1_000_000_000f).coerceAtMost(.1f) * .55f / durationScale.coerceAtLeast(.01f)) % 6.2831853f
                    }
                    last = now
                }
            }
        }
    }
    val points = remember { Random(37).let { random -> List(68) { Offset(random.nextFloat(), random.nextFloat()) } } }
    val shape = RoundedCornerShape(22.dp)
    Box(Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding)
        .height(72.dp).surfaceReturnTarget("immersive:home", cornerRadius = 22.dp).clearLiquidGlass(shape, role = GlassRenderRole.CONTENT)
        .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
        .clickable(onClick = onClick).testTag("home_immersive_entry")) {
        // Keep fixed native paths across phase ticks; only the sampled light changes.
        Box(Modifier.matchParentSize().graphicsLayer().drawWithCache {
            val geometry = ImmersiveEntryGeometry(size, this, points)
            onDrawBehind {
                drawImmersiveEntryDecoration(geometry, color, phase.floatValue)
            }
        })
        Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("沉浸·Enjoy", color = ClearGlassInk, fontSize = 20.sp,
                fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(22.dp).drawWithCache {
                val ink = ClearGlassInk.copy(alpha = .80f)
                val arrow = Path().apply {
                    moveTo(size.width * .35f, size.height * .24f)
                    lineTo(size.width * .61f, size.height * .50f)
                    lineTo(size.width * .35f, size.height * .76f)
                }
                val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind { drawPath(arrow, ink, style = stroke) }
            })
        }
    }
}

/** Fixed scene geometry. A phase change never reconstructs these native paths. */
internal class ImmersiveEntryGeometry(size: Size, density: Density, points: List<Offset>) {
    internal val moon = Offset(size.width * .77f, size.height * .46f)
    internal val radius = with(density) { 17.dp.toPx() }
    internal val pearl = Color(0xFFFFF2D3)
    internal val crescent: Path
    internal val crescentBrush: Brush
    internal val stars: List<ImmersiveEntryStar>
    private var moonGlowTint: Color? = null
    // 0.035 alpha span spans ~9 distinct 8-bit values; 11 bounded buckets cover full visual fidelity without leaking.
    private val moonGlows = arrayOfNulls<Brush>(11)

    init {
        // Keep the original arithmetic and path order, including the real transparent cutout.
        val disk = Path().apply { addOval(Rect(moon - Offset(radius, radius), moon + Offset(radius, radius))) }
        val cutCenter = moon + Offset(radius * .48f, -radius * .26f)
        val cutRadius = radius * .94f
        val cut = Path().apply { addOval(Rect(cutCenter - Offset(cutRadius, cutRadius), cutCenter + Offset(cutRadius, cutRadius))) }
        crescent = Path.combine(PathOperation.Difference, disk, cut)
        crescentBrush = Brush.linearGradient(listOf(Color.White.copy(alpha = .94f),
            pearl.copy(alpha = .75f), pearl.copy(alpha = .42f)),
            start = moon - Offset(radius, radius), end = moon + Offset(radius, radius))
        stars = points.mapIndexedNotNull { index, point ->
            val center = Offset(size.width * (.025f + point.x * .95f),
                size.height * (.12f + point.y * .76f))
            if ((center - moon).getDistance() < radius * 1.35f) return@mapIndexedNotNull null
            val beneathTitle = point.x < .59f && point.y in .26f.. .74f
            val starSize = with(density) {
                (if (index % 5 == 0) 2.5f else .55f + index % 3 * .22f).dp.toPx()
            }
            val tint = if (index % 3 == 0) pearl else Color(0xFFE9F5FF)
            val glint = if (index % 5 == 0) Path().apply {
                moveTo(center.x, center.y - starSize * 1.5f)
                quadraticTo(center.x + starSize * .23f, center.y - starSize * .23f, center.x + starSize, center.y)
                quadraticTo(center.x + starSize * .23f, center.y + starSize * .23f, center.x, center.y + starSize * 1.5f)
                quadraticTo(center.x - starSize * .23f, center.y + starSize * .23f, center.x - starSize, center.y)
                quadraticTo(center.x - starSize * .23f, center.y - starSize * .23f, center.x, center.y - starSize * 1.5f)
                close()
            } else null
            ImmersiveEntryStar(index, center, beneathTitle, starSize, tint, glint)
        }
    }

    internal fun moonGlow(color: Color, breath: Float): Brush {
        val outer = color.copy(alpha = .035f)
        if (moonGlowTint != outer) {
            moonGlowTint = outer
            moonGlows.fill(null)
        }
        val clamped = if (breath.isFinite()) breath.coerceIn(0f, 1f) else 0f
        val bucket = kotlin.math.round(clamped * 10f).toInt().coerceIn(0, 10)
        return moonGlows[bucket] ?: run {
            val inner = pearl.copy(alpha = .07f + .035f * (bucket / 10f))
            Brush.radialGradient(listOf(inner, outer, Color.Transparent), center = moon, radius = radius * 3.8f)
                .also { moonGlows[bucket] = it }
        }
    }
}

internal data class ImmersiveEntryStar(
    val index: Int,
    val center: Offset,
    val beneathTitle: Boolean,
    val size: Float,
    val tint: Color,
    val glint: Path?,
) {
    private val glowBrushes by lazy(LazyThreadSafetyMode.NONE) { mutableMapOf<Color, Brush>() }

    internal fun glow(alpha: Float): Brush {
        // Each tint is sRGB, so the original Color.copy alpha byte naturally bounds the cache.
        val inner = tint.copy(alpha = alpha)
        return glowBrushes.getOrPut(inner) {
            Brush.radialGradient(listOf(inner, Color.Transparent), center, size * 4f)
        }
    }
}

/** Dynamic light uses exactly the former phase, colours and alpha arithmetic. */
internal fun DrawScope.drawImmersiveEntryDecoration(geometry: ImmersiveEntryGeometry, color: Color, time: Float) {
    val moon = geometry.moon
    val radius = geometry.radius
    val breath = .5f + .5f * sin(time)
    drawCircle(geometry.moonGlow(color, breath),
        radius = radius * 3.8f, center = moon)
    rotate(-12f, moon) {
        drawPath(geometry.crescent, geometry.crescentBrush)
    }
    for (star in geometry.stars) {
        val index = star.index
        val center = star.center
        val wave = .5f + .5f * sin(time * (1 + index % 3) + index * 2.39996f)
        val twinkle = wave * wave * wave
        val alpha = (.18f + .62f * twinkle) * if (star.beneathTitle) .34f else 1f
        val starSize = star.size
        val tint = star.tint
        if (star.glint != null) {
            drawCircle(star.glow(alpha * .25f), starSize * 4f, center)
            drawPath(star.glint, tint.copy(alpha = alpha))
        } else drawCircle(tint.copy(alpha = alpha), starSize, center)
    }
}
