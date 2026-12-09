/* Smooth-union field adapted from Glass Island 1.4 FusionPlayground (Apache-2.0).
 * See this directory's retained LICENSE-APACHE-2.0.txt and NOTICE.txt. */
package com.songguomusic.app.ui.components.chrome

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal data class SongChromeControlFusionGeometry(
    val settingsCenterX: Float, val settingsCenterY: Float, val settingsRadius: Float,
    val accountCenterX: Float, val accountCenterY: Float, val accountRadius: Float,
    val smoothness: Float,
) {
    fun visible(settings: Boolean, account: Boolean) = copy(
        settingsRadius = if (settings) settingsRadius else 0f,
        accountRadius = if (account) accountRadius else 0f,
        smoothness = if (settings && account && settingsRadius > 0f) smoothness else 0f,
    )
}

/** Same polynomial smooth minimum as FusionPlayground; zero/hidden circles are absent. */
internal fun songChromeControlFusionDistance(g: SongChromeControlFusionGeometry, x: Float, y: Float): Float {
    fun circle(cx: Float, cy: Float, r: Float) = if (r > 0f) hypot(x - cx, y - cy) - r else 1e6f
    val a = circle(g.settingsCenterX, g.settingsCenterY, g.settingsRadius)
    val b = circle(g.accountCenterX, g.accountCenterY, g.accountRadius)
    if (g.settingsRadius <= 0f || g.accountRadius <= 0f || g.smoothness <= .001f) return min(a, b)
    val h = (.5f + .5f * (b - a) / g.smoothness).coerceIn(0f, 1f)
    return b + (a - b) * h - g.smoothness * h * (1f - h)
}

/** A value shape invalidates cached platform outlines when progress/visibility changes. */
internal data class SongChromeControlFusionShape(val geometry: SongChromeControlFusionGeometry) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val g = geometry
        fun oval(x: Float, y: Float, r: Float) = Path().apply {
            if (r > 0f) addOval(Rect(x - r, y - r, x + r, y + r))
        }
        if (g.settingsRadius <= 0f) return Outline.Generic(oval(g.accountCenterX, g.accountCenterY, g.accountRadius))
        if (g.accountRadius <= 0f) return Outline.Generic(oval(g.settingsCenterX, g.settingsCenterY, g.settingsRadius))
        val leftCircle = oval(g.settingsCenterX, g.settingsCenterY, g.settingsRadius)
        val rightCircle = oval(g.accountCenterX, g.accountCenterY, g.accountRadius)
        if (g.smoothness <= .001f) return Outline.Generic(Path.combine(PathOperation.Union, leftCircle, rightCircle))
        // Equal-height circles have one contiguous vertical cross-section per x.
        // Trace the exact shared SDF's zero contour, not two overlapping strokes.
        val minX = min(g.settingsCenterX - g.settingsRadius, g.accountCenterX - g.accountRadius) - g.smoothness / 4f
        val maxX = max(g.settingsCenterX + g.settingsRadius, g.accountCenterX + g.accountRadius) + g.smoothness / 4f
        val steps = ceil((maxX - minX) / max(.75f, density.density * .375f)).toInt().coerceAtLeast(2)
        val xs = FloatArray(steps + 3)
        val ys = FloatArray(steps + 3)
        val path = Path()
        var count = 0
        fun finish() {
            if (count == 0) return
            path.moveTo(xs[0], g.accountCenterY - ys[0])
            for (i in 1 until count) path.lineTo(xs[i], g.accountCenterY - ys[i])
            for (i in count - 1 downTo 0) path.lineTo(xs[i], g.accountCenterY + ys[i])
            path.close()
            count = 0
        }
        for (i in 0..steps) {
            val x = minX + (maxX - minX) * i / steps
            if (songChromeControlFusionDistance(g, x, g.accountCenterY) > 0f) { finish(); continue }
            var low = 0f
            var high = max(g.settingsRadius, g.accountRadius) + g.smoothness
            repeat(12) {
                val mid = (low + high) / 2f
                if (songChromeControlFusionDistance(g, x, g.accountCenterY + mid) <= 0f) low = mid else high = mid
            }
            xs[count] = x
            ys[count] = (low + high) / 2f
            count++
        }
        finish()
        return Outline.Generic(path)
    }
}

/** Replaces only this material instance's field; content texture still enters exactly once. */
internal const val ChromeControlFusionFieldShader = """
uniform float fieldFusionEnabled;
uniform float3 fusionCircleA;
uniform float3 fusionCircleB;
uniform float fusionSmoothness;

float4 chromeFusionField(float2 p, out float2 lensCenter) {
    float2 a = p - fusionCircleA.xy;
    float2 b = p - fusionCircleB.xy;
    float la = length(a);
    float lb = length(b);
    float da = fusionCircleA.z > 0. ? la - fusionCircleA.z : 1.e6;
    float db = fusionCircleB.z > 0. ? lb - fusionCircleB.z : 1.e6;
    float h = da < db ? 1. : 0.;
    float k = fusionSmoothness;
    if (k > .001 && fusionCircleA.z > 0. && fusionCircleB.z > 0.)
        h = clamp(.5 + .5 * (db - da) / k, 0., 1.);
    float distance = mix(db, da, h) - k * h * (1. - h);
    float2 gradient = mix(b / max(lb, .001), a / max(la, .001), h);
    float2 normal = gradient / max(length(gradient), .001);
    float depth = max(-distance, 0.);
    float edge = 1. - smoothstep(0., max(fieldBevel, .001), depth);
    lensCenter = mix(fusionCircleB.xy, fusionCircleA.xy, h);
    return float4(depth, normal, 1. - sqrt(max(1. - edge * edge, .0001)));
}
float2 chromeFusionRay(float2 point, float4 field, float2 center) {
    float magnification = fieldMagnification + .55 * fieldBulge;
    float2 transmitted = center + (point - center) / (1. + magnification);
    return transmitted - field.yz * fieldRefraction * field.w * (1. + .25 * fieldBulge);
}
"""
