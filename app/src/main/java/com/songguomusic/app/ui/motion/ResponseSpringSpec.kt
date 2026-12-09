package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.DurationBasedAnimationSpec
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FloatAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedDurationBasedAnimationSpec
import androidx.compose.animation.core.VectorizedFloatAnimationSpec
import kotlin.math.PI
import kotlin.math.exp

/** A predictable perceptual clock with critically damped, velocity-preserving motion.
 *
 * The physical response is x = target + (a + b*t)*exp(-omega*t). Its tiny residual is removed
 * with a Hermite correction over the final quarter: position and velocity stay continuous,
 * and every property arrives together, independently of distance or visibility threshold.
 */
internal class ResponseSpringSpec<T>(
    durationMillis: Int,
    responseSeconds: Float = responsePeriodSeconds(durationMillis),
    delayMillis: Int = 0,
) : DurationBasedAnimationSpec<T> {
    private val duration = durationMillis.coerceAtLeast(0)
    private val delay = delayMillis.coerceAtLeast(0)
    private val scalar = FloatResponseSpringSpec(duration, responseSeconds, delay)

    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<T, V>): VectorizedDurationBasedAnimationSpec<V> {
        val delegate = VectorizedFloatAnimationSpec<V>(scalar)
        return object : VectorizedDurationBasedAnimationSpec<V> {
            override val durationMillis = duration
            override val delayMillis = delay
            override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
                delegate.getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
            override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V): V =
                delegate.getVelocityFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
            override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
                (duration.toLong() + delay) * 1_000_000L
        }
    }
}

/** Eight natural radians put most travel early, without spending extra frames on an invisible tail. */
internal fun responsePeriodSeconds(durationMillis: Int): Float =
    (durationMillis.coerceAtLeast(1) / 1000f) * (2.0 * PI / 8.0).toFloat()

internal class FloatResponseSpringSpec(durationMillis: Int, responseSeconds: Float, delayMillis: Int = 0) : FloatAnimationSpec {
    private val durationNanos = durationMillis.coerceAtLeast(0).toLong() * 1_000_000L
    private val delayNanos = delayMillis.coerceAtLeast(0).toLong() * 1_000_000L
    private val seconds = durationNanos / 1_000_000_000.0
    private val response = (responseSeconds.takeIf { it.isFinite() && it > 0f }?.toDouble()
        ?: responsePeriodSeconds(durationMillis).toDouble())
        .coerceIn(seconds.coerceAtLeast(.001) * .25, seconds.coerceAtLeast(.001))
    private val curve = CriticalResponseCurve(if (seconds > 0.0) 2.0 * PI * seconds / response else 8.0)

    override fun getDurationNanos(initialValue: Float, targetValue: Float, initialVelocity: Float): Long = durationNanos + delayNanos

    override fun getValueFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        if (playTimeNanos < delayNanos) return initialValue
        val elapsed = playTimeNanos - delayNanos
        if (durationNanos == 0L || elapsed >= durationNanos) return targetValue
        val velocity = initialVelocity.takeIf { it.isFinite() } ?: 0f
        return (targetValue + curve.value(elapsed.toDouble() / durationNanos,
            initialValue.toDouble() - targetValue, velocity * seconds))
            .coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
    }

    override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: Float, targetValue: Float, initialVelocity: Float): Float {
        if (playTimeNanos < delayNanos || durationNanos == 0L) return 0f
        val elapsed = playTimeNanos - delayNanos
        if (elapsed >= durationNanos) return 0f
        val velocity = initialVelocity.takeIf { it.isFinite() } ?: 0f
        return (curve.derivative(elapsed.toDouble() / durationNanos,
            initialValue.toDouble() - targetValue, velocity * seconds) / seconds)
            .coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
    }

    override fun getEndVelocity(initialValue: Float, targetValue: Float, initialVelocity: Float): Float = 0f
}

private class CriticalResponseCurve(private val omega: Double) {
    private val endDecay = exp(-omega)
    private val tail = .25
    fun value(t: Double, a: Double, velocity: Double): Double {
        val b = velocity + omega * a
        val base = (a + b * t) * exp(-omega * t)
        if (t <= 1.0 - tail) return base
        val u = (t - (1.0 - tail)) / tail
        val endValue = (a + b) * endDecay
        val endVelocity = (b - omega * (a + b)) * endDecay
        return base - endValue * u * u * (3.0 - 2.0 * u) - endVelocity * tail * u * u * (u - 1.0)
    }
    fun derivative(t: Double, a: Double, velocity: Double): Double {
        val b = velocity + omega * a
        val base = (b - omega * (a + b * t)) * exp(-omega * t)
        if (t <= 1.0 - tail) return base
        val u = (t - (1.0 - tail)) / tail
        val endValue = (a + b) * endDecay
        val endVelocity = (b - omega * (a + b)) * endDecay
        return base - endValue * 6.0 * u * (1.0 - u) / tail - endVelocity * u * (3.0 * u - 2.0)
    }
}

/** PageReturn's linear clock and duration specs share exactly the same spatial phase. */
internal val ResponseSpringEasing: Easing = object : Easing {
    private val curve = CriticalResponseCurve(8.0)
    override fun transform(fraction: Float): Float = when {
        !fraction.isFinite() || fraction <= 0f -> 0f
        fraction >= 1f -> 1f
        else -> (1.0 + curve.value(fraction.toDouble(), -1.0, 0.0)).toFloat()
    }
}
