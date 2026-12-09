package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One painted horizontal offset, shared by touch, interruption and release. */
internal class MiniPlayerSwipeMotion(
    private val scope: CoroutineScope,
    motion: SongMotionScheme,
) {
    private var policy = motion
    private val animated = Animatable(0f)
    private var direct by mutableFloatStateOf(Float.NaN)
    private var settling: Job? = null
    private var generation = 0
    private var pointerActive = false
    private var dragged = false

    val value: Float get() = if (direct.isNaN()) animated.value else direct

    /** Observe DOWN without consuming it; a tap still belongs to the existing control. */
    fun pointerDown() {
        val painted = value
        generation++
        settling?.cancel()
        settling = null
        direct = painted
        pointerActive = true
        dragged = false
    }

    fun beginDrag(): Float {
        if (!pointerActive) pointerDown()
        dragged = true
        return value
    }

    fun dragTo(position: Float) {
        if (position.isFinite()) direct = position
    }

    /** The painted content carries a committed swipe through release, even before playback responds. */
    fun finishDrag(fingerVelocity: Float, committedDirection: Int = 0, thresholdPx: Float = 0f) {
        dragged = true
        pointerActive = false
        val releaseVelocity = if (committedDirection == 0) fingerVelocity else
            (fingerVelocity * committedDirection).coerceAtLeast(thresholdPx * 6f) * committedDirection
        val velocity = reorderAnimationVelocity(releaseVelocity, policy.systemDurationScale, policy.spatialMotionEnabled)
        settle(velocity)
    }

    fun pointerUpOrCancel() {
        if (pointerActive && !dragged) settle(0f)
        pointerActive = false
        dragged = false
    }

    fun updateMotion(next: SongMotionScheme) {
        if (next == policy) return
        val wasSettling = settling?.isActive == true && direct.isNaN()
        val speed = if (wasSettling) animated.velocity else 0f
        policy = next
        if (wasSettling || (!pointerActive && !next.spatialMotionEnabled)) settle(speed)
    }

    fun cancel() {
        generation++
        settling?.cancel()
        settling = null
        pointerActive = false
        dragged = false
    }

    private fun settle(velocity: Float) {
        val painted = value
        val token = ++generation
        settling?.cancel()
        // Keep the displayed position while the previous Animatable mutator retires.
        direct = painted
        settling = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            animated.snapTo(painted)
            if (token != generation) return@launch
            direct = Float.NaN
            if (!policy.spatialMotionEnabled) animated.snapTo(0f)
            else animated.animateTo(0f, policy.spatialSpring(dampingRatio = .68f, stiffness = 390f,
                visibilityThreshold = 1f), initialVelocity = velocity)
        }
    }
}

/** An ordinary playback update can claim only the latest, still-fresh swipe. */
internal class MiniPlayerSwipeHandoff {
    private data class Request(val source: String, val direction: Int, val timeMillis: Long)

    private var request: Request? = null

    fun commit(source: String?, direction: Int, timeMillis: Long) {
        request = source?.let { Request(it, direction, timeMillis) }
    }

    fun arrival(previous: String?, current: String?, timeMillis: Long): Int {
        val pending = request ?: return 0
        if (timeMillis - pending.timeMillis !in 0L..1_100L || previous != pending.source) {
            request = null
            return 0
        }
        if (current == previous) return 0
        request = null
        return if (current != null) pending.direction else 0
    }
}
