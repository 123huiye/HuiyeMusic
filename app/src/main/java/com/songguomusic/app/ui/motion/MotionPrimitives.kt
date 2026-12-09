package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import kotlinx.coroutines.delay

internal const val MiniPlayerFullFadeEnd = .18f
internal const val MiniPlayerImmersiveFadeEnd = .32f

/** Only a fully concealed Mini may stop its metadata; source hosts and live drags stay intact. */
internal fun shouldAnimateMiniPlayerMetadata(
    sourceIndependent: Boolean,
    hostVisible: Boolean,
    hasPresentSession: Boolean,
    fullProgress: Float,
    awaitingCover: Boolean,
    holdingMiniGesture: Boolean,
): Boolean = sourceIndependent || holdingMiniGesture ||
    (hostVisible && (!hasPresentSession || awaitingCover || fullProgress < MiniPlayerFullFadeEnd))

/** Publishes completed GPU recordings to draw consumers without observing their producer. */
internal class RecordedSceneFrames {
    var contentSignal by mutableLongStateOf(0L)
        private set
    private var recordSerial = 0L

    fun didRecord() {
        // The producer must never read snapshot state: it would subscribe to its own writes.
        recordSerial++
        contentSignal = recordSerial
    }
}

/** Normalized progress/second; ignore repeated timestamps and stale release samples. */
internal class GestureProgressVelocity {
    private var time = 0L
    private var value = 0f
    private var speed = 0f
    fun reset(value: Float, timeMillis: Long) {
        this.value = value; time = timeMillis; speed = 0f
    }
    fun sample(value: Float, timeMillis: Long) {
        val dt = timeMillis - time
        if (dt > 0) {
            val instantaneous = ((value - this.value) * 1000f / dt).coerceIn(-8f, 8f)
            speed = if (dt > 100) instantaneous else speed * .25f + instantaneous * .75f
            this.value = value; time = timeMillis
        }
    }
    fun velocity(timeMillis: Long): Float = if (timeMillis - time > 100) 0f else speed
}

private fun queueBarPhase(progress: Float, start: Float, end: Float): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val t = ((p - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun queueBarSurfaceAlpha(progress: Float): Float = queueBarPhase(progress, 0f, .20f)

internal fun queueBarAnimationTarget(requested: Boolean, miniVisible: Boolean, prepared: Boolean?): Boolean =
    requested && miniVisible && prepared != false

internal fun coexistingSurfaceMotionAnchor(
    anchor: SurfaceAnchor,
    destination: androidx.compose.ui.geometry.Rect,
    preserveCoexistingSource: Boolean,
): SurfaceAnchor =
    if (preserveCoexistingSource) anchor.copy(visual = null)
    else surfaceMotionAnchor(anchor, destination).copy(visual = null)

/** Fixed-height list rows use the same midpoint dead band as card groups, in O(1). */
internal fun lazyReorderTarget(current: Int, top: Float, rowHeight: Float, count: Int): Int {
    if (count <= 1 || rowHeight <= 0f) return 0
    val position = top / rowHeight
    return when {
        position >= current + 0.58f -> kotlin.math.floor(position + 0.42f).toInt()
        position <= current - 0.58f -> kotlin.math.ceil(position - 0.42f).toInt()
        else -> current
    }.coerceIn(0, count - 1)
}

/** Smooth, bounded edge velocity in px/s, independent of the display's frame rate. */
internal fun reorderEdgeVelocity(y: Float, top: Float, bottom: Float, zone: Float, maxSpeed: Float): Float {
    if (zone <= 0 || bottom <= top) return 0f
    val penetration = when {
        y < top + zone -> -((top + zone - y) / zone).coerceIn(0f, 1f)
        y > bottom - zone -> ((y - bottom + zone) / zone).coerceIn(0f, 1f)
        else -> 0f
    }
    return penetration * kotlin.math.abs(penetration) * maxSpeed
}

/** Read-only observations of existing published values; no actions or accessibility text. */
internal data class NowPlayingArtworkIdentity(
    val songKey: String?,
    val artworkUri: String?,
    val nowPlayingTint: Int?,
    val playerTint: Int?,
)

internal data class RenderedArtworkIdentity(
    val requestedUri: String?,
    val currentArtworkKey: String?,
    val currentArtworkUri: String?,
    val outgoingArtworkKey: String?,
    val progress: Float,
)

internal val NowPlayingArtworkIdentityKey =
    SemanticsPropertyKey<NowPlayingArtworkIdentity>("NowPlayingArtworkIdentity")
internal val RenderedArtworkIdentityKey =
    SemanticsPropertyKey<RenderedArtworkIdentity>("RenderedArtworkIdentity")

/** A visible empty loading gap earns one local fade; cached/refresh/paged content stays opaque. */
@Composable
internal fun Modifier.contentArrival(identity: Any?, hasContent: Boolean, loading: Boolean): Modifier {
    val motion = LocalSongMotion.current
    val opacity = remember(identity) { Animatable(1f) }
    LaunchedEffect(opacity, hasContent, loading, motion) {
        when {
            !motion.animationsEnabled -> opacity.snapTo(1f)
            hasContent -> if (opacity.value != 1f) opacity.animateTo(1f, motion.fade())
            else -> {
                opacity.snapTo(1f)
                if (loading) {
                    // Prime only an empty layer. Neither data, layout nor input waits for this timer.
                    delay(160)
                    opacity.snapTo(.45f)
                }
            }
        }
    }
    return graphicsLayer {
        alpha = if (hasContent && motion.animationsEnabled) opacity.value else 1f
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}
