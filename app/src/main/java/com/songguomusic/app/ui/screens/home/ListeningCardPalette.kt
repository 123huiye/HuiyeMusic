package com.songguomusic.app.ui.screens.home

import androidx.compose.animation.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.CreamBackground
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 首页聆听卡片使用的封面联动色。
 *
 * 输入色直接来自 AppRoot 已经生成的 playbackGlassColor，因此这里只做轻量颜色计算，
 * 不再次读取、下载或解码封面。所有输出色均保持不透明，透明度由具体 UI 层按用途控制。
 */
@Immutable
data class ListeningCardPalette(
    val backgroundStart: Color,
    val backgroundMiddle: Color,
    val backgroundEnd: Color,
    val accent: Color,
    val accentMuted: Color,
    val comparisonTrack: Color,
    val comparisonMarker: Color,
    val todayOutline: Color,
    val listeningLevels: List<Color>,
) {
    val backgroundColors: List<Color>
        get() = listOf(backgroundStart, backgroundMiddle, backgroundEnd)
}

/**
 * 把播放条的深色封面色转成“被当前歌曲轻微染色”的浅色 editorial 配色。
 *
 * - 背景先压低饱和度、提高明度，再与米白/灰棕/灰绿底色混合；
 * - accent 保留封面色相，但限制饱和度和亮度，避免高饱和色块；
 * - 无色、无效或极暗输入会稳定落到暖灰绿色，不产生闪烁或随机颜色。
 */
fun deriveListeningCardPalette(playbackGlassColor: Color): ListeningCardPalette {
    val source = playbackGlassColor.takeIf(::isUsableColor) ?: FallbackPlaybackColor
    val sourceHsv = source.toHsv()
    val isNeutral = sourceHsv.saturation < 0.08f || sourceHsv.value < 0.06f
    val hue = if (isNeutral) NeutralFallbackHue else sourceHsv.hue
    val sourceSaturation = if (isNeutral) 0.16f else sourceHsv.saturation

    // 背景需要能感知切歌后的色相变化，同时始终维持米白、低饱和和深色文字可读性。
    val backgroundSaturation = (sourceSaturation * 0.42f).coerceIn(0.10f, 0.24f)
    val tintedStart = hsvColor(hue, backgroundSaturation * 0.82f, 0.96f)
    val tintedMiddle = hsvColor(shiftHue(hue, 7f), backgroundSaturation, 0.93f)
    val tintedEnd = hsvColor(shiftHue(hue, -9f), backgroundSaturation * 0.90f, 0.90f)

    val backgroundStart = lerp(WarmPaper, tintedStart, 0.46f)
    val backgroundMiddle = lerp(SoftClayPaper, tintedMiddle, 0.48f)
    val backgroundEnd = lerp(SoftSagePaper, tintedEnd, 0.52f)

    val accentSource = hsvColor(
        hue = hue,
        saturation = (sourceSaturation * 0.82f).coerceIn(0.24f, 0.46f),
        value = if (isNeutral) 0.54f else 0.60f,
    )
    val accent = lerp(accentSource, EditorialGrayGreen, 0.10f)
    val accentMuted = lerp(backgroundMiddle, accent, 0.38f)
    val comparisonTrack = lerp(backgroundStart, accent, 0.13f)
    val comparisonMarker = lerp(accent, EditorialBrown, 0.16f)
    val todayOutline = lerp(accent, EditorialBrown, 0.10f)

    return ListeningCardPalette(
        backgroundStart = backgroundStart,
        backgroundMiddle = backgroundMiddle,
        backgroundEnd = backgroundEnd,
        accent = accent,
        accentMuted = accentMuted,
        comparisonTrack = comparisonTrack,
        comparisonMarker = comparisonMarker,
        todayOutline = todayOutline,
        listeningLevels = listOf(
            lerp(backgroundMiddle, accent, 0.16f),
            lerp(backgroundMiddle, accent, 0.29f),
            lerp(backgroundMiddle, accent, 0.45f),
            lerp(backgroundMiddle, accent, 0.64f),
        ),
    )
}

/** Muted smoke-tinted glass for the journal, library and playlist surfaces, not global app chrome. */
internal fun deriveCollectionGlassPalette(playbackGlassColor: Color): ListeningCardPalette {
    val original = deriveListeningCardPalette(playbackGlassColor)
    // Give the glass a visible body before adding edge highlights, using one cover hue throughout.
    val middle = lerp(original.backgroundMiddle, original.accent, 0.20f)
    val start = lerp(middle, CreamBackground, 0.13f)
    val end = lerp(middle, original.accent, 0.035f)
    val accent = lerp(original.accent, Color(0xFF353B37), 0.10f)
    return original.copy(
        backgroundStart = start,
        backgroundMiddle = middle,
        backgroundEnd = end,
        accent = accent,
        accentMuted = lerp(middle, accent, 0.26f),
        comparisonTrack = lerp(middle, accent, 0.16f),
        comparisonMarker = lerp(accent, EditorialBrown, 0.12f),
        todayOutline = accent,
        listeningLevels = listOf(0.14f, 0.25f, 0.38f, 0.50f).map {
            lerp(middle, accent, it)
        },
    )
}

private val FallbackPlaybackColor = Color(0xFF33573E)
private val WarmPaper = Color(0xFFF5EFE4)
private val SoftClayPaper = Color(0xFFECE4D8)
private val SoftSagePaper = Color(0xFFE5EAE0)
private val EditorialGrayGreen = Color(0xFF6F7F70)
private val EditorialBrown = Color(0xFF75665B)
private const val NeutralFallbackHue = 104f

private data class HsvColor(
    val hue: Float,
    val saturation: Float,
    val value: Float,
)

private fun isUsableColor(color: Color): Boolean =
    color != Color.Unspecified &&
        color.alpha.isFinite() && color.alpha > 0.01f &&
        color.red.isFinite() && color.green.isFinite() && color.blue.isFinite()

private fun Color.toHsv(): HsvColor {
    val r = red.coerceIn(0f, 1f)
    val g = green.coerceIn(0f, 1f)
    val b = blue.coerceIn(0f, 1f)
    val maximum = max(r, max(g, b))
    val minimum = min(r, min(g, b))
    val delta = maximum - minimum

    val hue = when {
        delta < 0.0001f -> 0f
        abs(maximum - r) < 0.0001f -> 60f * (((g - b) / delta) % 6f)
        abs(maximum - g) < 0.0001f -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let(::normalizeHue)

    return HsvColor(
        hue = hue,
        saturation = if (maximum < 0.0001f) 0f else delta / maximum,
        value = maximum,
    )
}

private fun hsvColor(hue: Float, saturation: Float, value: Float): Color {
    val normalizedHue = normalizeHue(hue)
    val safeSaturation = saturation.coerceIn(0f, 1f)
    val safeValue = value.coerceIn(0f, 1f)
    val chroma = safeValue * safeSaturation
    val section = normalizedHue / 60f
    val x = chroma * (1f - abs((section % 2f) - 1f))
    val (r1, g1, b1) = when {
        section < 1f -> Triple(chroma, x, 0f)
        section < 2f -> Triple(x, chroma, 0f)
        section < 3f -> Triple(0f, chroma, x)
        section < 4f -> Triple(0f, x, chroma)
        section < 5f -> Triple(x, 0f, chroma)
        else -> Triple(chroma, 0f, x)
    }
    val match = safeValue - chroma
    return Color(r1 + match, g1 + match, b1 + match)
}

private fun shiftHue(hue: Float, degrees: Float): Float = normalizeHue(hue + degrees)

private fun normalizeHue(hue: Float): Float = ((hue % 360f) + 360f) % 360f

/** Light chart marks over dark ambient glass, scoped to Home and Music Library. */
internal fun deriveAmbientCollectionPalette(color: Color): ListeningCardPalette {
    val original = deriveCollectionGlassPalette(color)
    val hue = com.songguomusic.app.ui.components.coverAmbientHue(color)
    val base = com.songguomusic.app.ui.components.coverAmbientBase(hue)
    val accent = lerp(hue, Color.White, .66f)
    return original.copy(
        backgroundStart = base, backgroundMiddle = base, backgroundEnd = base,
        accent = accent, accentMuted = accent.copy(alpha = .45f),
        comparisonTrack = Color.White.copy(alpha = .16f), comparisonMarker = accent,
        todayOutline = accent, listeningLevels = listOf(.12f, .20f, .29f, .38f).map { lerp(base, accent, it) },
    )
}

internal fun lerpListeningCardPalette(
    start: ListeningCardPalette,
    stop: ListeningCardPalette,
    fraction: Float,
): ListeningCardPalette {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0f) return start
    if (t >= 1f) return stop
    val levelCount = maxOf(start.listeningLevels.size, stop.listeningLevels.size)
    return ListeningCardPalette(
        backgroundStart = lerp(start.backgroundStart, stop.backgroundStart, t),
        backgroundMiddle = lerp(start.backgroundMiddle, stop.backgroundMiddle, t),
        backgroundEnd = lerp(start.backgroundEnd, stop.backgroundEnd, t),
        accent = lerp(start.accent, stop.accent, t),
        accentMuted = lerp(start.accentMuted, stop.accentMuted, t),
        comparisonTrack = lerp(start.comparisonTrack, stop.comparisonTrack, t),
        comparisonMarker = lerp(start.comparisonMarker, stop.comparisonMarker, t),
        todayOutline = lerp(start.todayOutline, stop.todayOutline, t),
        listeningLevels = List(levelCount) { index ->
            lerp(
                start.listeningLevels.getOrElse(index) { Color.Transparent },
                stop.listeningLevels.getOrElse(index) { Color.Transparent },
                t,
            )
        },
    )
}

@Composable
internal fun animateListeningCardPalette(
    target: ListeningCardPalette,
    animate: Boolean = true,
): ListeningCardPalette {
    val motion = LocalSongMotion.current
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    // Drive all 12 palette channels from a single Color Animatable's linear alpha channel so
    // motion.color() applies identically without spawning 12 independent animation coroutines.
    val progress = remember { Animatable(Color(0f, 0f, 0f, 1f)) }
    val currentMotion by rememberUpdatedState(motion)
    val shouldAnimate = animate && motion.animationsEnabled
    LaunchedEffect(target, shouldAnimate) {
        if (!shouldAnimate) {
            from = target
            to = target
            if (progress.value.alpha != 1f) progress.snapTo(Color(0f, 0f, 0f, 1f))
            return@LaunchedEffect
        }
        if (target == to && progress.value.alpha >= 1f) return@LaunchedEffect
        from = lerpListeningCardPalette(from, to, progress.value.alpha)
        to = target
        progress.snapTo(Color(0f, 0f, 0f, 0f))
        progress.animateTo(Color(0f, 0f, 0f, 1f), currentMotion.color())
    }
    return if (!shouldAnimate) target else lerpListeningCardPalette(from, to, progress.value.alpha)
}
