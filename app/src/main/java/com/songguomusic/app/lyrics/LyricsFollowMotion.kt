package com.songguomusic.app.lyrics

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DurationBasedAnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateTo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.songguomusic.app.ui.motion.SongMotionDurations
import com.songguomusic.app.ui.motion.SongMotionScheme
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val LYRICS_ANCHOR_FRACTION = .32f
private const val LAST_STAGGERED_ROW = 4
private const val CARRY_RELEASE_MS = 76L

/** LazyList reports row offsets relative to its leading padding. Use the actual viewport origin. */
internal fun lyricViewportAnchor(startOffset: Int, endOffset: Int): Int =
    startOffset + ((endOffset - startOffset) * LYRICS_ANCHOR_FRACTION).roundToInt()

/** The list and type geometry share a response. Color transitions use a shorter clock. */
internal fun lyricFollowSpec(motion: SongMotionScheme): DurationBasedAnimationSpec<Float> =
    motion.response(SongMotionDurations.PANEL_OPEN)

internal fun lyricFocusSpring(motion: SongMotionScheme): FiniteAnimationSpec<Float> =
    motion.spatialSpring(dampingRatio = .48f, stiffness = 580f, visibilityThreshold = .002f)

internal fun lyricPlaybackFollowSpec(motion: SongMotionScheme): FiniteAnimationSpec<Float> =
    motion.spatialSpring(dampingRatio = .80f, stiffness = 195f, visibilityThreshold = .55f)

internal fun lyricRowDelayMillis(relativeIndex: Int): Long =
    if (relativeIndex < 0) 0L else 32L + 40L * relativeIndex.coerceAtMost(LAST_STAGGERED_ROW)

internal fun staggerLyricFollow(previous: Int?, next: Int, distance: Float?, isPlaying: Boolean): Boolean =
    isPlaying && previous != null && next == previous + 1 && distance != null && distance > 1f

/** Retain the actual scroll positions a delayed row still has to pass through. */
internal class LyricScrollTrail(private val delayNanos: Long) {
    private data class Sample(val time: Long, val position: Float)

    private val samples = ArrayDeque<Sample>()

    fun record(time: Long, position: Float) {
        samples.addLast(Sample(time, position))
        while (samples.size > 2 && samples[1].time <= time - delayNanos) samples.removeFirst()
    }

    fun positionAt(time: Long): Float {
        var before = samples.firstOrNull() ?: return 0f
        for (after in samples) {
            if (after.time >= time) {
                val span = after.time - before.time
                if (span <= 0L) return before.position
                val progress = (time - before.time).toFloat() / span
                return before.position + (after.position - before.position) * progress
            }
            before = after
        }
        return before.position
    }
}

/** Animate only a bounded distance when the target has already been measured. */
internal fun lyricFollowDistance(itemOffset: Int?, anchorOffset: Int, viewportHeight: Int): Float? {
    if (itemOffset == null || viewportHeight <= 0) return null
    val distance = itemOffset.toLong() + anchorOffset
    return distance.toFloat().takeIf { abs(it) <= viewportHeight * .85f }
}

internal fun lyricLineAlpha(relativeIndex: Int): Float = when (relativeIndex) {
    0 -> 1f
    1 -> .68f
    -1 -> .60f
    2 -> .51f
    -2 -> .45f
    else -> .40f
}

private class LyricRowOffsets(val firstIndex: Int, val offsets: FloatArray) {
    fun offsetFor(index: Int): Float {
        if (index < firstIndex || offsets.isEmpty()) return 0f
        return offsets[(index - firstIndex).coerceAtMost(offsets.lastIndex)]
    }

    companion object {
        val None = LyricRowOffsets(0, FloatArray(0))
    }
}

/** The row layers read offsets without recomposing lyrics on every scroll frame. */
internal class LyricsFollowMotion {
    private var velocity = 0f
    private var lastTarget: Int? = null
    private var rowOffsets by mutableStateOf(LyricRowOffsets.None)

    fun rowOffsetPx(index: Int): Float = rowOffsets.offsetFor(index)

    fun reset() {
        lastTarget = null
        settle()
    }

    private fun settle() {
        velocity = 0f
        rowOffsets = LyricRowOffsets.None
    }

    suspend fun follow(
        state: LazyListState,
        index: Int,
        anchorOffset: Int,
        motion: SongMotionScheme,
        isPlaying: Boolean,
    ) {
        val info = state.layoutInfo
        val distance = lyricFollowDistance(info.visibleItemsInfo.firstOrNull { it.index == index }?.offset,
            anchorOffset, info.viewportSize.height)
        val stagger = staggerLyricFollow(lastTarget, index, distance, isPlaying) && motion.spatialMotionEnabled
        lastTarget = index
        if (!stagger) settle()
        if (!motion.spatialMotionEnabled) {
            state.scrollToItem(index, anchorOffset)
            return
        }
        if (distance == null) {
            // Rows just past the viewport can still slide in on a short return.
            // A large seek locates directly without sweeping through the document.
            if (info.visibleItemsInfo.none { it.index == index } &&
                info.visibleItemsInfo.any { abs(it.index - index) <= 2 }
            ) {
                state.animateScrollToItem(index, anchorOffset)
            } else {
                state.scrollToItem(index, anchorOffset)
            }
            return
        }

        val durationScale = motion.manualDurationScale
        fun delayNanos(millis: Long) = (millis * durationScale.toDouble() * 1_000_000.0).toLong()
        val finalDelay = delayNanos(lyricRowDelayMillis(LAST_STAGGERED_ROW))
        val trail = if (stagger) LyricScrollTrail(finalDelay) else null
        val inheritedOffsets = rowOffsets
        val firstRow = (index - 2).coerceAtLeast(0)
        val delays = LongArray(index + LAST_STAGGERED_ROW - firstRow + 1) { slot ->
            delayNanos(lyricRowDelayMillis(firstRow + slot - index))
        }
        val releaseNanos = delayNanos(CARRY_RELEASE_MS).coerceAtLeast(1L)
        var firstFrame: Long? = null
        var lastFrame = 0L
        var traveled = 0f
        var reachedEdge = false
        fun updateRowOffsets(frameNanos: Long) {
            if (trail == null) return
            val start = firstFrame ?: frameNanos.also { firstFrame = it }
            val carry = 1f - ((frameNanos - start).toFloat() / releaseNanos).coerceIn(0f, 1f)
            trail.record(frameNanos, traveled)
            rowOffsets = LyricRowOffsets(firstRow, FloatArray(delays.size) { slot ->
                val delayedPosition = trail.positionAt(frameNanos - delays[slot])
                traveled - delayedPosition + carry * inheritedOffsets.offsetFor(firstRow + slot)
            })
        }

        // Retarget from the list's measured position. An interrupted row also keeps its last
        // drawn offset until it blends into the next wave. A real drag releases both in onPreScroll.
        state.scroll {
            var previous = 0f
            AnimationState(initialValue = 0f, initialVelocity = velocity).animateTo(
                targetValue = distance,
                animationSpec = if (stagger) lyricPlaybackFollowSpec(motion) else lyricFollowSpec(motion),
            ) {
                val delta = value - previous
                val consumed = scrollBy(delta)
                previous = value
                if (abs(delta - consumed) > .5f) {
                    reachedEdge = true
                    cancelAnimation()
                } else {
                    this@LyricsFollowMotion.velocity = velocity.takeIf(Float::isFinite) ?: 0f
                    traveled += consumed
                    lastFrame = lastFrameTimeNanos
                    updateRowOffsets(lastFrame)
                }
            }
        }
        velocity = 0f
        if (trail != null && !reachedEdge) {
            // The base list can stop while the lower rows are still finishing their copies.
            val scrollFinishedAt = lastFrame
            while (lastFrame - scrollFinishedAt < finalDelay) {
                withFrameNanos { frame ->
                    lastFrame = frame
                    updateRowOffsets(frame)
                }
            }
        }
        settle()
    }
}
