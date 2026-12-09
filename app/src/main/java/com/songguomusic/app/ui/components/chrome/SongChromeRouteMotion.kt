package com.songguomusic.app.ui.components.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Root dock presence, driven by its first detail page's real surface clock whenever available. */
@Stable
internal class SongChromeRouteMotion(
    private val scope: CoroutineScope,
    initialRoot: Boolean = true,
    motion: SongMotionScheme = SongMotionScheme(),
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private class Source(val owner: String, val token: Any, val progress: () -> Float) {
        var fallbackOnly = false
        fun read(): Float? = progress().takeIf { it.isFinite() }?.coerceIn(0f, 1f)
    }

    private class NativeMapping(val source: Source, val start: Float, val shown: Float,
        val end: Float, val target: Float) {
        fun value(): Float? = source.read()?.let { raw ->
            val phase = ((raw - start) / (end - start)).coerceIn(0f, 1f)
            (shown + (target - shown) * phase).coerceIn(0f, 1f)
        }
    }

    private var policy = motion
    private var boundaryOwner: String? = null
    private var targetRoot = initialRoot
    private var source: Source? = null
    private var native by mutableStateOf<NativeMapping?>(null)
    private val fallback = Animatable(if (initialRoot) 1f else 0f)
    private var held by mutableFloatStateOf(Float.NaN)
    private var heldVelocity = 0f
    private var settle: Job? = null
    private var endpoint: Job? = null
    private var fallbackRunning by mutableStateOf(false)
    private var generation = 0
    // Samples are ordinary fields: observing a real clock never invalidates its own drawing.
    private var sampledValue = if (initialRoot) 1f else 0f
    private var sampledVelocity = 0f
    private var sampleTime = 0L

    fun value(): Float {
        val shown = when {
            !policy.spatialMotionEnabled -> if (targetRoot) 1f else 0f
            native != null -> native?.value() ?: sampledValue
            held.isFinite() -> held
            else -> fallback.value
        }.coerceIn(0f, 1f)
        sample(shown)
        return shown
    }

    private fun sample(shown: Float) {
        val now = nowNanos()
        if (sampleTime != 0L && shown != sampledValue) {
            val seconds = (now - sampleTime) / 1_000_000_000f
            if (seconds > .001f) sampledVelocity = ((shown - sampledValue) / seconds).coerceIn(-8f, 8f)
        }
        if (shown != sampledValue || sampleTime == 0L) sampleTime = now
        sampledValue = shown
    }

    private fun velocity(): Float = when {
        !policy.spatialMotionEnabled -> 0f
        native != null -> if (nowNanos() - sampleTime <= 120_000_000L) sampledVelocity else 0f
        held.isFinite() -> heldVelocity
        else -> fallback.velocity
    }

    /** Root selects one boundary owner. Nested pushes do not change this owner or its clock. */
    fun updateTarget(boundaryOwner: String?, targetRoot: Boolean) {
        if (this.boundaryOwner == boundaryOwner && this.targetRoot == targetRoot) return
        val shown = value()
        val speed = velocity()
        this.boundaryOwner = boundaryOwner
        this.targetRoot = targetRoot
        if (source?.owner != boundaryOwner) source = null
        adopt(shown, speed)
    }

    /** A provider may bind before Root's SideEffect; hold until that target owns the same entry. */
    fun bindSource(owner: String, token: Any, progress: () -> Float) {
        if (source?.let { it.owner == owner && it.token === token && it.progress === progress } == true) return
        val shown = value()
        val speed = velocity()
        val previous = source
        source = Source(owner, token, progress).also {
            // A new lambda for the same native lifecycle does not create a new clock.
            it.fallbackOnly = previous?.let { old ->
                old.owner == owner && old.token === token && old.fallbackOnly
            } == true
        }
        if (owner == boundaryOwner) adopt(shown, speed)
        else hold(shown, speed)
    }

    fun unbindSource(owner: String, token: Any) {
        if (source?.let { it.owner == owner && it.token === token } != true) return
        val shown = value()
        val speed = velocity()
        source = null
        animateFallback(shown, speed)
    }

    private fun hold(shown: Float, speed: Float) {
        generation++
        settle?.cancel()
        settle = null
        endpoint?.cancel()
        endpoint = null
        fallbackRunning = false
        native = null
        held = shown
        heldVelocity = speed
    }

    private fun adopt(shown: Float, speed: Float) {
        val current = source?.takeIf { it.owner == boundaryOwner }
        val raw = current?.read()
        val end = if (targetRoot) 0f else 1f
        if (policy.spatialMotionEnabled && current != null && !fallbackRunning &&
            canonicalEndpoint(raw, shown, speed)) {
            useCanonical(current, shown)
            return
        }
        if (!targetRoot && current != null && raw != null && raw <= .0001f &&
            shown > .0001f && shown < .9999f && speed > .0001f) {
            // An interrupted return is still moving toward Root. A new entry's
            // zero-speed clock cannot inherit that derivative: keep one finite
            // autonomous owner for this lifecycle instead of cutting or mixing it.
            current.fallbackOnly = true
        }
        if (policy.spatialMotionEnabled && current != null && !current.fallbackOnly &&
            raw != null && abs(end - raw) > .0001f) {
            hold(shown, speed)
            native = NativeMapping(current, raw, shown, end, if (targetRoot) 1f else 0f)
            held = Float.NaN
        } else {
            animateFallback(shown, speed)
            if (policy.spatialMotionEnabled && current != null) awaitCanonical(current)
        }
    }

    private fun canonicalEndpoint(raw: Float?, shown: Float, speed: Float): Boolean =
        abs(speed) <= .0001f && ((raw == 0f && shown == 1f) || (raw == 1f && shown == 0f))

    private fun useCanonical(current: Source, shown: Float) {
        hold(shown, 0f)
        current.fallbackOnly = false
        native = NativeMapping(current, 0f, 1f, 1f, 0f)
        held = Float.NaN
        sampledVelocity = 0f
    }

    /** Observe just this source and finite settle; after convergence, future reversals read native. */
    private fun awaitCanonical(current: Source) {
        val token = generation
        endpoint = scope.launch {
            snapshotFlow {
                val shown = if (held.isFinite()) held else fallback.value.coerceIn(0f, 1f)
                val speed = if (held.isFinite()) heldVelocity else fallback.velocity
                !fallbackRunning && canonicalEndpoint(current.read(), shown, speed)
            }.first { it }
            if (generation == token && source === current && current.owner == boundaryOwner) {
                val shown = if (held.isFinite()) held else fallback.value.coerceIn(0f, 1f)
                useCanonical(current, shown)
            }
        }
    }

    /** No usable native remainder: settle once, preserving the current pose and sampled speed. */
    private fun animateFallback(shown: Float, speed: Float) {
        hold(shown, speed)
        val target = if (targetRoot) 1f else 0f
        if (!policy.spatialMotionEnabled || abs(shown - target) <= .0001f) {
            held = target
            heldVelocity = 0f
            return
        }
        val token = generation
        settle = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            fallback.snapTo(shown)
            if (generation != token) return@launch
            held = Float.NaN
            fallbackRunning = true
            try {
                fallback.animateTo(target, policy.referenceSurface(opening = targetRoot), initialVelocity = speed)
            } finally {
                if (generation == token) fallbackRunning = false
            }
        }
    }

    fun updateMotionPolicy(next: SongMotionScheme) {
        if (policy == next) return
        val shown = value()
        val speed = velocity()
        policy = next
        adopt(shown, speed)
    }

    fun cancel() {
        val shown = value()
        hold(shown, 0f)
        source = null
    }
}

@Composable
internal fun rememberSongChromeRouteMotion(initialRoot: Boolean = true): SongChromeRouteMotion {
    val scope = rememberCoroutineScope()
    val motion = LocalSongMotion.current
    val state = remember(scope) { SongChromeRouteMotion(scope, initialRoot, motion) }
    LaunchedEffect(state, motion) { state.updateMotionPolicy(motion) }
    DisposableEffect(state) { onDispose { state.cancel() } }
    return state
}
