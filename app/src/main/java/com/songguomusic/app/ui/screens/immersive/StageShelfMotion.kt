package com.songguomusic.app.ui.screens.immersive

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DurationBasedAnimationSpec
import androidx.compose.animation.core.animateTo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.songguomusic.app.ui.motion.SongMotionDurations
import com.songguomusic.app.ui.motion.SongMotionScheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Selection remains the nearest card; velocity changes only the journey to that card. */
internal fun stageShelfLanding(position: Float, count: Int): Float =
    clampShelfPosition(clampShelfPosition(position, count).roundToInt().toFloat(), count)

internal fun stageShelfSettleSpec(motion: SongMotionScheme): DurationBasedAnimationSpec<Float> =
    motion.response(SongMotionDurations.STANDARD)

/** A real card/second sample enters Compose's scaled animation clock exactly once. */
internal fun stageShelfAnimationVelocity(physicalVelocity: Float, motion: SongMotionScheme): Float =
    if (!physicalVelocity.isFinite() || !motion.spatialMotionEnabled) 0f
    else (physicalVelocity.coerceIn(-8f, 8f).toDouble() * motion.systemDurationScale)
        .coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()

/** Samples displayed, clamped card positions, never pointer travel beyond a catalog boundary. */
internal class StageShelfDragVelocity {
    private var time: Long? = null
    private var position = 0f
    private var velocity = 0f

    fun reset(position: Float, timeMillis: Long) {
        this.position = position
        time = timeMillis
        velocity = 0f
    }

    fun rebase(position: Float) {
        this.position = position
        velocity = 0f
    }

    fun sample(position: Float, timeMillis: Long) {
        val previousTime = time ?: return reset(position, timeMillis)
        val elapsed = timeMillis - previousTime
        if (!position.isFinite() || elapsed <= 0L) return
        velocity = if (elapsed > 100L || position == this.position) 0f
            else ((position - this.position) * (1000.0 / elapsed)).coerceIn(-8.0, 8.0).toFloat()
        this.position = position
        time = timeMillis
    }

    fun at(timeMillis: Long): Float =
        if (time?.let { timeMillis - it in 0L..100L } == true) velocity else 0f
}

/** One Compose owner for direct dragging and a finite release; GLES only presents the value. */
internal class StageShelfMotion {
    private var generation = 0L
    private var job: Job? = null
    private var velocity = 0f
    private var gestureOwned = false
    private var disposed = false
    private val dragVelocity = StageShelfDragVelocity()
    var target: Float? = null
        private set
    var isSettling by mutableStateOf(false)
        private set
    var isDragging by mutableStateOf(false)
        private set

    fun cancel() {
        generation++
        job?.cancel()
        job = null
        target = null
        velocity = 0f
        gestureOwned = false
        isDragging = false
        isSettling = false
    }

    /** DOWN keeps the displayed position and prevents an old response from following the finger. */
    fun grab(position: Float, timeMillis: Long): Long? {
        if (disposed) return null
        cancel()
        gestureOwned = true
        dragVelocity.reset(position, timeMillis)
        return generation
    }

    fun dragged(owner: Long, position: Float, timeMillis: Long) {
        if (!ownsGesture(owner)) return
        isDragging = true
        dragVelocity.sample(position, timeMillis)
    }

    fun ownsGesture(owner: Long): Boolean = !disposed && gestureOwned && owner == generation

    fun release(owner: Long, scope: CoroutineScope, position: Float, count: Int, motion: SongMotionScheme,
        upTimeMillis: Long?, onPosition: (Float) -> Unit) {
        if (!ownsGesture(owner)) return
        val physicalVelocity = if (isDragging && upTimeMillis != null) dragVelocity.at(upTimeMillis) else 0f
        settle(scope, position, stageShelfLanding(position, count), motion, physicalVelocity, onPosition)
    }

    /** A hidden/closed shelf reaches a stable selection without leaving a background clock. */
    fun finish(position: Float, count: Int, onPosition: (Float) -> Unit) {
        val endpoint = target?.let { clampShelfPosition(it, count) } ?: stageShelfLanding(position, count)
        cancel()
        if (!disposed) onPosition(endpoint)
    }

    fun dispose() {
        cancel()
        disposed = true
    }

    fun updateBounds(scope: CoroutineScope, position: Float, count: Int, motion: SongMotionScheme,
        onPosition: (Float) -> Unit) {
        if (disposed) return
        val current = clampShelfPosition(position, count)
        val landing = target
        if (current != position) {
            onPosition(current)
            dragVelocity.rebase(current)
        }
        if (landing != null) {
            // Keep a valid live target moving; a catalog update must not strand a half card.
            settle(scope, current, clampShelfPosition(landing, count), motion, onPosition = onPosition)
        }
    }

    fun settle(scope: CoroutineScope, position: Float, next: Float, motion: SongMotionScheme,
        releaseVelocity: Float? = null, onPosition: (Float) -> Unit) {
        if (disposed || !position.isFinite() || !next.isFinite()) return
        // Retargeting an existing AnimationState already has animation-time velocity.
        val initialVelocity = if (releaseVelocity != null) stageShelfAnimationVelocity(releaseVelocity, motion)
            else velocity.takeIf { it.isFinite() } ?: 0f
        cancel()
        if (!motion.spatialMotionEnabled || position == next) {
            onPosition(next)
            return
        }
        val owner = generation
        target = next
        velocity = initialVelocity
        isSettling = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                AnimationState(position, initialVelocity = initialVelocity).animateTo(next, stageShelfSettleSpec(motion)) {
                    if (generation == owner) {
                        this@StageShelfMotion.velocity = this.velocity
                        onPosition(value)
                    }
                }
            } finally {
                if (generation == owner) {
                    target = null
                    velocity = 0f
                    isSettling = false
                    job = null
                }
            }
        }
    }
}
