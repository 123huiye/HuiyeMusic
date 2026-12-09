package com.songguomusic.app.ui.motion

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.ExperimentalTransitionApi
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** One transition owns button dismissal, back preview, commit and cancellation. */
@OptIn(ExperimentalTransitionApi::class)
@Composable
internal fun <T> rememberQueueReturnTransition(
    targetState: T,
    backEnabled: Boolean,
    backTarget: T,
    onBackCommitted: () -> Unit,
    label: String,
    referenceCard: Boolean = false,
): Transition<T> {
    val state = remember { SeekableTransitionState(targetState) }
    val transition = rememberTransition(state, label)
    val motion = LocalSongMotion.current
    val latestTarget by rememberUpdatedState(targetState)
    val latestCommit by rememberUpdatedState(onBackCommitted)
    var seeking by remember { mutableStateOf(false) }
    var releasedGesture by remember { mutableStateOf(false) }
    val velocity = remember { GestureProgressVelocity() }

    LaunchedEffect(targetState, seeking, motion, referenceCard) {
        if (seeking) return@LaunchedEffect
        if (!motion.animationsEnabled) {
            state.snapTo(targetState)
            releasedGesture = false
        } else if (state.currentState == targetState && state.targetState != targetState) {
            // Cancellation retraces the same timeline. Changing target immediately would swap
            // AnimatedContent's layers and turn a cancelled back into another entrance.
            val fraction = Animatable(state.fraction)
            val previewTarget = state.targetState
            coroutineScope {
                val seek = launch {
                    snapshotFlow { fraction.value }.collect { state.seekTo(it.coerceIn(0f, 1f), previewTarget) }
                }
                fraction.animateTo(0f, if (referenceCard) motion.referenceSurface(true) else motion.settle(),
                    initialVelocity = velocity.velocity(android.os.SystemClock.uptimeMillis()))
                seek.cancelAndJoin()
            }
            state.snapTo(targetState)
            releasedGesture = false
        } else if (releasedGesture && state.targetState == targetState && state.currentState != targetState) {
            val fraction = Animatable(state.fraction)
            coroutineScope {
                val seek = launch {
                    snapshotFlow { fraction.value }.collect { state.seekTo(it.coerceIn(0f, 1f), targetState) }
                }
                fraction.animateTo(1f, if (referenceCard) motion.referenceSurface(false) else motion.settle(),
                    initialVelocity = velocity.velocity(android.os.SystemClock.uptimeMillis()))
                seek.cancelAndJoin()
            }
            state.snapTo(targetState)
            releasedGesture = false
        } else {
            state.animateTo(targetState, animationSpec = if (referenceCard)
                motion.referenceSurface(targetState != backTarget)
                else sourceSurfaceSpec(motion, targetState != backTarget, SourceSurfaceKind.QUEUE))
        }
    }

    PredictiveBackHandler(enabled = backEnabled) { events ->
        val source = latestTarget
        val destination = backTarget
        seeking = true
        releasedGesture = false
        velocity.reset(state.fraction, android.os.SystemClock.uptimeMillis())
        try {
            events.collect { event ->
                if (motion.animationsEnabled && latestTarget == source) {
                    val p = cardBackPreviewProgress(event.progress)
                    velocity.sample(p, android.os.SystemClock.uptimeMillis())
                    state.seekTo(p, destination)
                }
            }
            if (latestTarget == source) { releasedGesture = true; latestCommit() }
        } catch (_: CancellationException) {
            // No navigation or queue mutations on cancellation. The effect above rolls back.
        } finally {
            seeking = false
        }
    }
    return transition
}
