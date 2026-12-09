package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.components.GlassMaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.composed
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.glass.GlassRenderRole

internal val TintedGlassInk = Color(0xFF30312D)
internal val TintedGlassSecondaryInk = Color(0xFF42443F)

/** Joined library rows share a horizontal tint; only the group's outside rims catch light. */
internal enum class GlassCardSegment(val topRim: Boolean, val bottomRim: Boolean) {
    WHOLE(true, true), TOP(true, false), MIDDLE(false, false), BOTTOM(false, true),
}

internal fun glassCardSegment(index: Int, count: Int, lifted: Boolean = false): GlassCardSegment = when {
    lifted || count <= 1 -> GlassCardSegment.WHOLE
    index <= 0 -> GlassCardSegment.TOP
    index >= count - 1 -> GlassCardSegment.BOTTOM
    else -> GlassCardSegment.MIDDLE
}

internal fun tintedGlassSurfaceColors(colors: List<Color>): List<Color> {
    require(colors.size == 3)
    return colors.zip(listOf(0.88f, 0.82f, 0.86f)) { color, alpha -> color.copy(alpha = alpha) }
}

/**
 * Transparent legacy carrier with narrow palette-linked rims, cached by size.
 * The colours argument remains compatible, but no longer paints a body over the real page.
 */
internal fun Modifier.tintedGlassCard(
    colors: List<Color>,
    accent: Color,
    shape: Shape,
    segment: GlassCardSegment = GlassCardSegment.WHOLE,
    role: GlassRenderRole = GlassRenderRole.LEGACY,
): Modifier = composed {
    if (LocalLiquidGlassMaterialMode.current != null) Modifier.liquidGlassMaterial(shape, segment, role)
    else if (LocalCoverAmbient.current != null) Modifier.clearLiquidGlass(shape, segment, role) else Modifier
    .shadow(
        elevation = if (segment == GlassCardSegment.WHOLE) 3.dp else 0.dp,
        shape = shape,
        clip = false,
        ambientColor = accent.copy(alpha = 0.09f),
        spotColor = accent.copy(alpha = 0.13f),
    )
    .clip(shape)
    .drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val outerRim = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.76f), Color.White.copy(alpha = 0.23f),
                accent.copy(alpha = 0.20f), Color.White.copy(alpha = 0.50f),
            ),
            start = Offset.Zero,
            end = Offset(size.width, if (segment == GlassCardSegment.WHOLE) size.height else 0f),
        )
        val inset = 1.2.dp.toPx()
        val innerOutline = shape.createOutline(
            Size((size.width - inset * 2).coerceAtLeast(0f), (size.height - inset * 2).coerceAtLeast(0f)),
            layoutDirection,
            this,
        )
        val rimStroke = Stroke(1.dp.toPx())
        val innerStroke = Stroke(0.5.dp.toPx())
        val joinDepth = (inset * 2).coerceAtMost(size.height * 0.5f)
        val joinedEdgeBands = listOfNotNull(
            if (segment.topRim) null else (0f to joinDepth),
            if (segment.bottomRim) null else (size.height - joinDepth to size.height),
        )
        val outerSideXs = floatArrayOf(0f, size.width)
        val innerSideXs = floatArrayOf(inset, size.width - inset)
        onDrawWithContent {
            drawContent()
            // Avoid a repeated bevel at every joined row while keeping continuous side reflections.
            clipRect(
                top = if (segment.topRim) 0f else joinDepth,
                bottom = if (segment.bottomRim) size.height else size.height - joinDepth,
            ) {
                drawOutline(outline, brush = outerRim, style = rimStroke)
                translate(inset, inset) {
                    drawOutline(innerOutline, color = Color.White.copy(alpha = 0.20f), style = innerStroke)
                }
            }
            // Restore just the straight side rims across clipped joins, without horizontal seams.
            joinedEdgeBands.forEach { (startY, endY) ->
                outerSideXs.forEach { x ->
                    drawLine(outerRim, Offset(x, startY), Offset(x, endY), strokeWidth = rimStroke.width)
                }
                innerSideXs.forEach { x ->
                    drawLine(
                        Color.White.copy(alpha = 0.20f), Offset(x, startY), Offset(x, endY),
                        strokeWidth = innerStroke.width,
                    )
                }
            }
        }
    }

}

/** Dark neutral ink remains legible on translucent colored surfaces without recoloring the app. */
@Composable
internal fun TintedGlassContent(content: @Composable () -> Unit) {
    val playbackMaterial = if (LocalPlaybackGlassOptics.current) com.songguomusic.app.ui.glass.LocalGlassConfiguration.current
        ?.effective(com.songguomusic.app.ui.glass.GlassComponent.MINI_PLAYER) else null
    val darkInk = when (playbackMaterial?.appearance) {
        com.songguomusic.app.ui.glass.GlassAppearance.LIGHT -> true
        com.songguomusic.app.ui.glass.GlassAppearance.DARK -> false
        else -> LocalGlassDarkInk.current
    }
    val ambient = LocalCoverAmbient.current.takeUnless { darkInk }
        ?: if (playbackMaterial != null && !darkInk) coverAmbientHue(LocalLiquidGlassColor.current) else null
    val ink = if (ambient != null) ClearGlassInk else if (playbackMaterial != null) Color(0xFF16191C) else TintedGlassInk
    val secondaryInk = if (playbackMaterial != null && darkInk) ink.copy(alpha = .74f) else TintedGlassSecondaryInk
    val scheme = rememberTintedGlassScheme(ambient, playbackMaterial != null,
        ink, secondaryInk, MaterialTheme.colorScheme)
    GlassMaterialTheme(
        colorScheme = scheme,
    ) {
        CompositionLocalProvider(LocalContentColor provides ink, content = content)
    }
}

/** ColorScheme is a static local value; unchanged colours must keep its identity. */
@Composable
internal fun rememberTintedGlassScheme(
    ambient: Color?,
    playbackMaterial: Boolean,
    ink: Color,
    secondaryInk: Color,
    baseScheme: ColorScheme,
): ColorScheme = remember(ambient, playbackMaterial, ink, secondaryInk, baseScheme) {
    if (ambient != null) androidx.compose.material3.darkColorScheme(
        primary = androidx.compose.ui.graphics.lerp(ambient, Color.White, .68f),
        onPrimary = Color(0xFF13242B),
        background = coverAmbientBase(ambient),
        surface = coverAmbientBase(ambient),
        surfaceVariant = coverAmbientCenter(ambient),
        onSurface = ink,
        onBackground = ink,
        onSurfaceVariant = ClearGlassSecondaryInk,
    ) else if (playbackMaterial) androidx.compose.material3.lightColorScheme(
        primary = ink, onSurface = ink, onSurfaceVariant = secondaryInk, onBackground = ink,
    ) else baseScheme.copy(onSurface = ink, onSurfaceVariant = secondaryInk)
}
