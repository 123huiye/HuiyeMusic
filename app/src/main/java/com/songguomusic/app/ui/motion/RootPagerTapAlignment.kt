package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.pager.PagerState
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Keep one owner for a deliberate page movement. A trailing native Default fling must not
 * replace it, while the next UserInput may still interrupt it normally.
 * A lost token never starts the supplied work. Cancellation propagates to the caller.
 */
internal suspend fun <T> withRootPagerUserScrollOwnership(
    state: ScrollableState,
    isCurrent: () -> Boolean = { true },
    block: suspend ScrollScope.() -> T,
): T? {
    if (!isCurrent()) return null
    var result: T? = null
    state.scroll(MutatePriority.UserInput) {
        if (isCurrent()) result = block()
    }
    return result
}

/**
 * Align only the page that was actually hit. Uses Pager's public logical page distance, including
 * page spacing, inside the existing ScrollScope; never nests animateScrollToPage or another scroll.
 * The caller opens its surface only after true and after its final owner/token check.
 */
@OptIn(ExperimentalFoundationApi::class)
internal suspend fun alignRootPagerForTap(
    pager: PagerState,
    targetPage: Int,
    durationMillis: Int,
    isCurrent: () -> Boolean,
): Boolean {
    if (!isCurrent() || targetPage !in 0 until pager.pageCount) return false
    return withRootPagerUserScrollOwnership(pager, isCurrent) {
        if (targetPage !in 0 until pager.pageCount) return@withRootPagerUserScrollOwnership false
        val initialDistance = rootPagerTapDistance(
            pager.getOffsetDistanceInPages(targetPage),
            pager.layoutInfo.pageSize,
            pager.layoutInfo.pageSpacing,
        ) ?: return@withRootPagerUserScrollOwnership false
        with(pager) { updateTargetPage(targetPage) }
        val duration = durationMillis.coerceIn(0, 90)
        var consumed = 0f
        if (duration > 0 && abs(initialDistance) > .5f) {
            animate(
                initialValue = 0f,
                targetValue = initialDistance,
                animationSpec = tween(durationMillis = duration, easing = LinearEasing),
            ) { value, _ ->
                if (!isCurrent()) throw CancellationException("Root pager tap was superseded")
                consumed += scrollBy(value - consumed)
            }
        }
        if (!isCurrent()) return@withRootPagerUserScrollOwnership false
        // Account for Pager's actual rounded consumption rather than assuming the animation's
        // requested endpoint was consumed. Re-read the public page metric after its remeasure.
        val remaining = rootPagerTapDistance(
            pager.getOffsetDistanceInPages(targetPage),
            pager.layoutInfo.pageSize,
            pager.layoutInfo.pageSpacing,
        ) ?: return@withRootPagerUserScrollOwnership false
        if (remaining != 0f) scrollBy(remaining)
        val finalDistance = rootPagerTapDistance(
            pager.getOffsetDistanceInPages(targetPage),
            pager.layoutInfo.pageSize,
            pager.layoutInfo.pageSpacing,
        ) ?: return@withRootPagerUserScrollOwnership false
        isCurrent() && pager.currentPage == targetPage && abs(finalDistance) <= .5f
    } ?: false
}

/** The same finite pixel metric used by the real Pager adapter. */
internal fun rootPagerTapDistance(
    offsetDistanceInPages: Float,
    pageSize: Int,
    pageSpacing: Int,
): Float? {
    val stride = pageSize.toLong() + pageSpacing.toLong()
    if (pageSize <= 0 || stride <= 0L || !offsetDistanceInPages.isFinite()) return null
    return (offsetDistanceInPages.toDouble() * stride.toDouble()).toFloat().takeIf { it.isFinite() }
}

/** A dock command keeps the actual viewport moving across the entire distance. */
@OptIn(ExperimentalFoundationApi::class)
internal suspend fun moveRootPagerToTab(
    pager: PagerState,
    targetPage: Int,
    motion: SongMotionScheme,
) {
    if (targetPage !in 0 until pager.pageCount) return
    if (!motion.spatialMotionEnabled) {
        pager.scrollToPage(targetPage)
        return
    }
    withRootPagerUserScrollOwnership(pager) {
        moveRootPagerWithinScroll(pager, targetPage, motion)
    }
}

/** Continue a movement using the Pager mutation already owned by the caller. */
@OptIn(ExperimentalFoundationApi::class)
internal suspend fun ScrollScope.moveRootPagerWithinScroll(
    pager: PagerState,
    targetPage: Int,
    motion: SongMotionScheme,
    releaseVelocityPxPerSecond: Float? = null,
) {
    if (targetPage !in 0 until pager.pageCount) return
    val pages = pager.getOffsetDistanceInPages(targetPage)
    val distance = rootPagerTapDistance(pages, pager.layoutInfo.pageSize, pager.layoutInfo.pageSpacing) ?: return
    with(pager) { updateTargetPage(targetPage) }
    if (motion.spatialMotionEnabled && abs(distance) > .5f) {
        val animation = if (abs(pages) > 1.01f) {
            tween<Float>(motion.durationMillis(rootTabLongTravelMillis(pages)), easing = FastOutSlowInEasing)
        } else motion.page<Float>()
        // Compose already scales the animation clock. Match the measured physical speed
        // in that clock, and let a snap back start toward its target without a forward kick.
        val initialVelocity = releaseVelocityPxPerSecond?.let {
            homeWallReleaseVelocity(distance, it, motion.systemDurationScale)
        } ?: 0f
        var consumed = 0f
        animate(0f, distance, initialVelocity = initialVelocity, animationSpec = animation) { value, _ ->
            val next = if (releaseVelocityPxPerSecond == null) value else homeWallReleasePosition(value, consumed, distance)
            consumed += scrollBy(next - consumed)
        }
    }
    val remaining = rootPagerTapDistance(
        pager.getOffsetDistanceInPages(targetPage), pager.layoutInfo.pageSize, pager.layoutInfo.pageSpacing,
    )
    if (remaining != null && remaining != 0f) scrollBy(remaining)
}

internal fun homeWallReleaseVelocity(distance: Float, physicalVelocity: Float, durationScale: Float): Float {
    val scaled = physicalVelocity * durationScale
    return if (scaled.isFinite() && scaled * distance > 0f) scaled else 0f
}

/** Inherited fling speed can carry the spring past its anchor; keep the page on this leg. */
internal fun homeWallReleasePosition(value: Float, consumed: Float, distance: Float): Float =
    if (distance >= 0f) value.coerceIn(consumed.coerceIn(0f, distance), distance)
    else value.coerceIn(distance, consumed.coerceIn(distance, 0f))

/** Extra page widths have time to move, without making a far tap feel like several separate hops. */
internal fun rootTabLongTravelMillis(pages: Float): Int =
    320 + ((abs(pages) - 1f).coerceIn(0f, 2f) * 55f).roundToInt()
