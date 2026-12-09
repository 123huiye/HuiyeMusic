package com.songguomusic.app.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.songguomusic.app.ui.motion.AccountCardClosingDamping
import com.songguomusic.app.ui.motion.AccountCardOpeningDamping
import com.songguomusic.app.ui.motion.AccountCardOpeningStiffness
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal data class AccountCardSpring(val damping: Float, val widthStiffness: Float, val heightStiffness: Float)

internal fun accountCardSpring(closing: Boolean): AccountCardSpring =
    if (closing) AccountCardSpring(1f, 435f, 295f) else AccountCardSpring(.84f, 510f, 390f)

private val accountGlyphReturn = CubicBezierEasing(.25f, .10f, .25f, 1f)
internal const val ButtonCardOpenMillis = 450
internal const val ButtonCardCloseMillis = 500

internal fun accountCardReturnTravel(timeSeconds: Float): Float =
    mix(response(timeSeconds, 165f, AccountCardClosingDamping), 1f,
        referenceCardSmoothPhase(timeSeconds, .39f, .50f))

/**
 * Reproduces the two visible actions of the recorded FlClash proxy overflow.
 * The two parts are sampled together. Their smooth union supplies a single glass boundary.
 */
internal class AccountCardTravel(
    private val button: ButtonGlassPose,
    private val card: ButtonGlassPose,
    private val start: ButtonGlassPose,
    private val closing: Boolean,
) {
    val durationMillis = if (closing) ButtonCardCloseMillis else ButtonCardOpenMillis
    private val diameter = button.bounds.size.minDimension
    private val discRadius = diameter / 2f
    private val origin = button.bounds.center
    private val landing = card.bounds.center
    private val openDistance = abs(landing.y - origin.y)
    private val openingFromButton = start.bounds == button.bounds && start.opticalProgress <= 0f
    private val resumeTime = if (closing || openingFromButton) 0f else {
        val targetWidth = card.bounds.width
        val seedWidth = diameter * .41f
        val shapeProgress = ((start.bounds.width - seedWidth) / (targetWidth - seedWidth))
            .coerceIn(0f, .95f)
        var lo = 0f
        var hi = .22f
        repeat(10) {
            val at = (lo + hi) / 2f
            if (response(at, AccountCardOpeningStiffness, AccountCardOpeningDamping) < shapeProgress) lo = at else hi = at
        }
        (lo + hi) / 2f
    }

    fun sample(fraction: Float): ButtonGlassPose {
        if (fraction <= 0f) return start
        if (fraction >= 1f) return if (closing) button else card
        val seconds = fraction * durationMillis / 1000f
        return if (closing) returnFrame(seconds) else openFrame(seconds)
    }

    private fun openFrame(seconds: Float): ButtonGlassPose {
        val end = durationMillis / 1000f
        val time = mix(resumeTime, end, seconds / end)
        val settle = referenceCardSmoothPhase(time, .33f, end)
        val travel = mix(response(time, AccountCardOpeningStiffness, AccountCardOpeningDamping), 1f, settle)
        val ink = travel.coerceIn(0f, 1f)
        val fromSize = card.bounds.size
        val width = mix(diameter * .41f, fromSize.width, travel)
        val scale = width / fromSize.width
        val unscaledHeight = mix(fromSize.width, fromSize.height, travel)
        val away = (landing.y - origin.y).compareTo(0f).toFloat()
        val stretch = minOf(1f, openDistance / diameter) * .48f * diameter + .124f * openDistance
        val center = mix(origin, landing, travel) + Offset(0f, away * stretch * pulse(time, .098f, 3.3f) * (1f - settle))
        val aperture = centered(center, width, unscaledHeight * scale)
        val round = (1f - response((time - .070f).coerceAtLeast(0f), 324f, .75f)) * (1f - settle)
        val radius = minOf(unscaledHeight / 2f, card.cornerRadiusPx + fromSize.width * .48f * round) * scale
        val inner = card.bounds.deflate(discRadius * .25f + diameter * .58f)
        val sunk = mix(origin, landing, .25f)
        val absorbAt = if (inner.isEmpty) landing else Offset(
            sunk.x.coerceIn(inner.left, inner.right), sunk.y.coerceIn(inner.top, inner.bottom),
        )
        val disc = mix(origin, absorbAt, travel)
        val lobe = mix(discRadius, discRadius * .25f, ink)
        val blur = sqrt((.50f * (1f - ink)).pow(2) + (.24f * pulse(time, .069f, 2.1f)).pow(2))
        val glyph = (1f - ink / .25f).coerceAtLeast(0f)
        val blend = diameter * .58f * referenceCardSmoothPhase(time, 0f, .030f) * (1f - settle)
        val shape = frame(aperture, radius, disc, lobe, blend,
            ink, ink, blur, scale, glyph, mix(button.elevationPx, card.elevationPx, ink))
        if (openingFromButton) return shape
        return joinOpening(shape, referenceCardSmoothPhase(seconds, 0f, .17f))
    }

    private fun returnFrame(time: Float): ButtonGlassPose {
        val body = start.bounds
        val from = start.accountFusion
        val settle = referenceCardSmoothPhase(time, .39f, .50f)
        val travel = accountCardReturnTravel(time)
        val amount = travel.coerceIn(0f, 1f)
        val distance = abs(body.center.y - origin.y)
        val away = (body.center.y - origin.y).compareTo(0f).toFloat()
        val returnDip = minOf(.21f * distance, .46f * diameter) * pulse(time, .072f, 2.4f) * (1f - settle)
        val buttonLift = minOf(.25f * distance, .40f * diameter) * pulse(time, .176f, 4.9f) * (1f - settle)
        val scale = mix(1f, diameter * .41f / maxOf(body.width, body.height), travel)
        val size = centered(mix(body.center, origin, travel) + Offset(0f, away * returnDip),
            body.width * scale, mix(body.height, body.width, travel) * scale)
        val radius = mix(start.cornerRadiusPx, body.width / 2f, travel) * scale
        val disc = mix(from?.sourceCenter ?: mix(origin, body.center, .25f), origin, travel) -
            Offset(0f, away * buttonLift)
        val lobe = mix(from?.sourceRadius ?: discRadius * .25f, discRadius, amount)
        val absorption = referenceCardSmoothPhase(time, .30f, .45f)
        val blend = mix(from?.smoothness ?: 0f, diameter * .58f, (time / .05f).coerceAtMost(1f)) * (1f - absorption)
        val visible = (1f - (time / .10f).coerceAtMost(1f)).pow(2)
        val ink = start.contentAlpha * visible
        val blur = mix(start.accountContentBlur ?: 0f, 1f, 1f - visible)
        val glyphIn = (.2f + .8f * accountGlyphReturn.transform((time / .235f).coerceAtMost(1f))) *
            referenceCardSmoothPhase(time, 0f, .024f)
        val glyph = mix(start.accountGlyphAlpha ?: 0f, 1f, glyphIn)
        return frame(size, radius, disc, lobe, blend, start.opticalProgress * (1f - amount),
            ink, blur, minOf(size.width / card.bounds.width, size.height / card.bounds.height), glyph,
            mix(start.elevationPx, button.elevationPx, amount))
    }

    private fun joinOpening(finish: ButtonGlassPose, weight: Float): ButtonGlassPose {
        val bounds = Rect(mix(start.bounds.topLeft, finish.bounds.topLeft, weight),
            mix(start.bounds.bottomRight, finish.bounds.bottomRight, weight))
        val first = start.accountFusion
        val next = checkNotNull(finish.accountFusion)
        return frame(bounds, mix(start.cornerRadiusPx, finish.cornerRadiusPx, weight),
            mix(first?.sourceCenter ?: start.bounds.center, next.sourceCenter, weight),
            mix(first?.sourceRadius ?: 0f, next.sourceRadius, weight),
            mix(first?.smoothness ?: 0f, next.smoothness, weight),
            mix(start.opticalProgress, finish.opticalProgress, weight),
            mix(start.contentAlpha, finish.contentAlpha, weight),
            mix(start.accountContentBlur ?: 0f, finish.accountContentBlur ?: 0f, weight),
            mix(start.accountContentScale ?: 1f, finish.accountContentScale ?: 1f, weight),
            mix(start.accountGlyphAlpha ?: 0f, finish.accountGlyphAlpha ?: 0f, weight),
            mix(start.elevationPx, finish.elevationPx, weight))
    }

    private fun frame(
        bounds: Rect, corner: Float, disc: Offset, radius: Float, smoothness: Float,
        material: Float, ink: Float, blur: Float, scale: Float, glyph: Float, elevation: Float,
    ): ButtonGlassPose {
        val rounding = corner.coerceIn(0f, bounds.size.minDimension / 2f)
        val joined = connectedDisc(bounds, rounding, disc, radius)
        return ButtonGlassPose(bounds, rounding, elevation, material, contentAlpha = ink,
            accountFusion = AccountCardFusion(bounds, rounding, joined, radius, smoothness),
            accountGlyphAlpha = glyph, accountContentBlur = blur, accountContentScale = scale)
    }
}

private fun centered(center: Offset, width: Float, height: Float): Rect {
    val half = Offset(width.coerceAtLeast(.01f) / 2f, height.coerceAtLeast(.01f) / 2f)
    return Rect(center - half, center + half)
}

internal fun connectedDisc(
    body: Rect,
    corner: Float,
    desired: Offset,
    radius: Float,
    outsideFraction: Float = .86f,
): Offset {
    val reach = radius * outsideFraction
    if (accountCardBodyDistance(body, corner, desired) <= reach) return desired
    var outside = 0f
    var inside = 1f
    repeat(11) {
        val middle = (inside + outside) / 2f
        if (accountCardBodyDistance(body, corner, mix(desired, body.center, middle)) > reach) {
            outside = middle
        } else {
            inside = middle
        }
    }
    return mix(desired, body.center, inside)
}

private fun mix(from: Float, to: Float, p: Float) = from + (to - from) * p
private fun mix(from: Offset, to: Offset, p: Float) = from + (to - from) * p

/** Underdamped unit step, used for the body response and the late corner release. */
private fun response(t: Float, stiffness: Float, damping: Float): Float {
    val natural = sqrt(stiffness)
    val decay = damping * natural
    val ring = natural * sqrt(1f - damping * damping)
    return 1f - exp(-decay * t) * (cos(ring * t) + decay / ring * sin(ring * t))
}

private fun pulse(t: Float, peak: Float, shape: Float): Float {
    val x = t / peak
    return x.pow(shape) * exp(shape * (1f - x))
}

internal fun rootCardContains(pose: ButtonGlassPose, point: Offset): Boolean {
    pose.accountFusion?.let { return it.distance(point) <= 0f }
    val bounds = pose.bounds
    if (!bounds.contains(point)) return false
    val radius = pose.cornerRadiusPx.coerceIn(0f, bounds.size.minDimension / 2f)
    val x = (abs(point.x - bounds.center.x) - (bounds.width / 2f - radius)).coerceAtLeast(0f)
    val y = (abs(point.y - bounds.center.y) - (bounds.height / 2f - radius)).coerceAtLeast(0f)
    return x * x + y * y <= radius * radius
}

/** Only the recorded content softens. The glass carrier has its own live optics. */
internal fun accountCardContentBlur(progress: Float): Float =
    1f - referenceCardSmoothPhase(progress, .51f, .99f)

/** Ease away the sharp rim during the morph, leaving the two resting poses intact. */
internal fun accountCardRimSoftening(progress: Float): Float =
    referenceCardSmoothPhase(progress, 0f, .06f) *
        (1f - referenceCardSmoothPhase(progress, .84f, 1f))

/** The moving account glass keeps the dock hidden until the source handoff releases its lease. */
internal fun rootCardSourceConsumerProgress(
    kind: RootCardTarget?,
    live: ButtonGlassPose?,
    source: Rect?,
    present: Boolean,
): Float {
    if (!present || live?.valid() != true || source == null) return Float.NaN
    return if (kind == RootCardTarget.ACCOUNT || live.bounds.overlaps(source))
        live.opticalProgress else Float.NaN
}

internal data class AccountCardInk(val header: Float, val rows: Float)

/** Each content group can be read as soon as the rounded aperture has room for it. */
internal fun accountCardInk(
    aperture: Size,
    native: Size,
    header: Size,
    firstRowHeight: Float,
    density: Float,
    progress: Float,
): AccountCardInk {
    if (progress <= 0f || header.height <= 0f) return AccountCardInk(0f, 0f)
    if (progress >= 1f) return AccountCardInk(1f, 1f)
    fun fit(need: Float, available: Float, final: Float, approach: Float): Float {
        val end = (need + approach * density).coerceAtMost(final)
        val start = need.coerceAtMost(end - 2f * density)
        return referenceCardSmoothPhase((available - start) / (end - start))
    }
    val height = fit(header.height, aperture.height, native.height, 18f)
    val title = fit(header.width, aperture.width, native.width, 26f)
    val rowsWidth = fit(native.width - 8f * density, aperture.width, native.width, 9f)
    val firstRow = fit(header.height + firstRowHeight, aperture.height, native.height, 20f)
    val reveal = referenceCardSmoothPhase(progress, .45f, .84f)
    return AccountCardInk(minOf(title, height) * reveal, minOf(rowsWidth, firstRow) * reveal)
}
