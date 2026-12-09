package com.songguomusic.app.ui.screens.settings

import kotlin.math.abs
import kotlin.math.roundToInt

/** Hue is in degrees; saturation and value are in 0..1. All output colors are opaque. */
internal data class FontColorHsv(
    val hue: Float,
    val saturation: Float,
    val value: Float,
) {
    fun toArgb(): Long {
        val boundedHue = hue.bounded(360f)
        val sector = (if (boundedHue == 360f) 0f else boundedHue) / 60f
        val brightness = value.bounded(1f)
        val chroma = brightness * saturation.bounded(1f)
        val secondary = chroma * (1f - abs(sector % 2f - 1f))
        val offset = brightness - chroma
        val (red, green, blue) = when (sector.toInt()) {
            0 -> Triple(chroma, secondary, 0f)
            1 -> Triple(secondary, chroma, 0f)
            2 -> Triple(0f, chroma, secondary)
            3 -> Triple(0f, secondary, chroma)
            4 -> Triple(secondary, 0f, chroma)
            else -> Triple(chroma, 0f, secondary)
        }
        fun channel(component: Float): Long =
            ((component + offset) * 255f).roundToInt().coerceIn(0, 255).toLong()
        return 0xFF000000L or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }

    companion object {
        /** Achromatic colors keep the user's hue so changing S/V does not reset the hue slider. */
        fun fromArgb(argb: Long, fallbackHue: Float = 0f): FontColorHsv {
            val red = ((argb ushr 16) and 0xFF).toFloat() / 255f
            val green = ((argb ushr 8) and 0xFF).toFloat() / 255f
            val blue = (argb and 0xFF).toFloat() / 255f
            val maximum = maxOf(red, green, blue)
            val delta = maximum - minOf(red, green, blue)
            if (delta == 0f) return FontColorHsv(fallbackHue.bounded(360f), 0f, maximum)
            val sector = when (maximum) {
                red -> (green - blue) / delta
                green -> (blue - red) / delta + 2f
                else -> (red - green) / delta + 4f
            }
            val degrees = sector * 60f
            return FontColorHsv(
                hue = (if (degrees < 0f) degrees + 360f else degrees).bounded(360f),
                saturation = (delta / maximum).bounded(1f),
                value = maximum,
            )
        }
    }
}

/** Clamp endpoints and infinities; a missing numeric component behaves as its zero endpoint. */
private fun Float.bounded(maximum: Float): Float = if (isNaN()) 0f else coerceIn(0f, maximum)
