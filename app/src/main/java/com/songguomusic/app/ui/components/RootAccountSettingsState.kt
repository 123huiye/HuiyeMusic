package com.songguomusic.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import com.songguomusic.app.ui.motion.GestureProgressVelocity
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.referenceCardContentAlpha
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal enum class RootCardTarget { ACCOUNT, SETTINGS }

@Composable
internal fun rememberRootAccountSettingsState(): RootAccountSettingsState {
    val scope = rememberCoroutineScope()
    val motion = LocalSongMotion.current
    val density = LocalDensity.current.density
    val state = remember(scope) { RootAccountSettingsState(scope, motion, density) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(state, lifecycle) {
        // Preserve the former panel contract: accepted business work must not be
        // lost when pausing/rotation cancels the presentation's coroutine scope.
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) state.panel.finishPendingExit()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            state.panel.finishPendingExit()
        }
    }
    SideEffect { state.updatePolicy(motion, density) }
    return state
}

/** One attached carrier changes targets; business slots do not own its animation. */
internal class RootAccountSettingsState(
    private val scope: CoroutineScope,
    private var motion: SongMotionScheme,
    private var density: Float,
) {
    var present by mutableStateOf(false)
        private set
    var target by mutableStateOf<RootCardTarget?>(null)
        private set
    var closing by mutableStateOf(false)
        private set
    var previewing by mutableStateOf(false)
        private set
    var session by mutableLongStateOf(0L)
        private set
    var revision by mutableLongStateOf(0L)
        private set
    var sourceAnchor by mutableStateOf<SurfaceAnchor?>(null)
        private set
    var onSelection: () -> Unit = {}
    var onClosed: () -> Unit = {}

    // Existing content still uses LocalGlassPanelMotion for deferred business
    // actions. It is a completion/input facade, never a second surface clock.
    val panel = GlassPanelMotion()
    private val horizontalEdges = Animatable(Offset.Zero, Offset.VectorConverter)
    private val verticalEdges = Animatable(Offset.Zero, Offset.VectorConverter)
    private val corner = Animatable(0f)
    private val elevation = Animatable(0f)
    private val optical = Animatable(0f)
    private val accountMix = Animatable(1f)
    private var initialized = false
    private var pendingPose by mutableStateOf<ButtonGlassPose?>(null)
    private var pendingMix by mutableStateOf<Float?>(null)
    private var speed = CarrierSpeed()
    private var job: Job? = null
    private var operation = 0L
    private val targets = mutableStateMapOf<RootCardTarget, Rect>()
    private val anchors = mutableMapOf<RootCardTarget, SurfaceAnchor>()
    private var previewStart: ButtonGlassPose? = null
    private var previewStartMix = 1f
    private val previewSpeed = GestureProgressVelocity()

    init {
        panel.updateMotionPolicy(motion)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { panel.progress.snapTo(1f) }
    }

    private val rawPose: ButtonGlassPose?
        get() = pendingPose ?: if (!initialized) null else ButtonGlassPose(
            bounds = Rect(horizontalEdges.value.x, verticalEdges.value.x, horizontalEdges.value.y, verticalEdges.value.y),
            cornerRadiusPx = corner.value,
            elevationPx = elevation.value,
            opticalProgress = optical.value,
            opticalVelocity = speed.optical,
            contentAlpha = referenceCardContentAlpha(optical.value),
        )

    val pose: ButtonGlassPose? by derivedStateOf { rawPose }

    val motionActive: Boolean
        get() = present && (previewing || closing ||
            (pendingPose != null && target?.let(targets::containsKey) == true) ||
            horizontalEdges.isRunning || verticalEdges.isRunning || corner.isRunning || elevation.isRunning ||
            optical.isRunning || accountMix.isRunning)

    fun getTarget(kind: RootCardTarget): Rect? = targets[kind]

    fun weight(kind: RootCardTarget): Float {
        val account = (pendingMix ?: accountMix.value).coerceIn(0f, 1f)
        return if (kind == RootCardTarget.ACCOUNT) account else 1f - account
    }

    fun updateAnchor(kind: RootCardTarget, anchor: SurfaceAnchor?) {
        val valid = anchor?.takeIf { it.bounds.validCarrierBounds() && it.radius.isFinite() } ?: return
        val previous = anchors.put(kind, valid)
        if (target != kind) return
        sourceAnchor = valid
        if (present && closing && !previewing &&
            (previous?.bounds != valid.bounds || previous?.radius != valid.radius)) retargetCurrent()
    }

    fun select(kind: RootCardTarget, anchor: SurfaceAnchor?) {
        if (present && target == kind && !closing && !previewing && !panel.closing) {
            // Repeated taps do not restart the same spring or its content mix.
            onSelection()
            updateAnchor(kind, anchor)
            return
        }
        onSelection()
        val previousPose = rawPose
        anchor?.takeIf { it.bounds.validCarrierBounds() && it.radius.isFinite() }?.let { anchors[kind] = it }
        revision++
        previewing = false
        previewStart = null
        if (!present) {
            session++
            initialized = false
            speed = CarrierSpeed()
            val source = anchors[kind]
            val initialBounds = source?.bounds ?: targets[kind]
            if (kind == RootCardTarget.ACCOUNT && source != null) targets.remove(kind)
            pendingPose = initialBounds?.let {
                ButtonGlassPose(it, source?.radius ?: 30f * density, sourceElevation(kind), 0f, contentAlpha = 0f)
            }
            pendingMix = if (kind == RootCardTarget.ACCOUNT) 1f else 0f
        } else if (previousPose != null) {
            // Publish the captured presentation before cancelling its mutator.
            pendingPose = previousPose
            pendingMix = pendingMix ?: accountMix.value
        }
        present = true
        target = kind
        sourceAnchor = anchors[kind]
        closing = false
        panel.reopen()
        panel.sourceReturnHandoff.reclaim()
        retargetCurrent()
    }

    fun reportTarget(kind: RootCardTarget, destination: Rect) {
        if (!destination.validCarrierBounds()) return
        val old = targets.put(kind, destination)
        if (!present || target != kind || closing || previewing || old == destination) return
        if (rawPose == null) pendingPose = ButtonGlassPose(destination, 30f * density, 0f, 0f, contentAlpha = 0f)
        retargetCurrent()
    }

    fun close() {
        if (!present || closing) return
        revision++
        previewing = false
        previewStart = null
        closing = true
        if (!panel.closing) panel.dismiss {}
        retargetCurrent()
    }

    /**
     * The Root owner has accepted unrelated navigation/input. Retire this
     * session without executing an old card's deferred business selection.
     * Source cleanup still belongs to the attached host's exact consumer token.
     */
    fun finishImmediately() {
        if (!present) return
        revision++
        session++
        stopJob()
        previewing = false
        previewStart = null
        present = false
        target = null
        closing = false
        initialized = false
        pendingPose = null
        pendingMix = null
        speed = CarrierSpeed()
        sourceAnchor = null
        panel.parentBackGestureActive = false
        // Clear the Back lease only after preview has lost ownership, so its
        // cancellation cannot start a rebound on the retiring session.
        onSelection()
        panel.reopen() // Cancels completion; unlike finishPendingExit, runs no action.
        panel.sourceReturnHandoff.reclaim() // Invalidates any old draw-ack wait.
        onClosed()
    }

    fun beginPreview() {
        if (!present || closing || previewing) return
        val current = rawPose ?: return
        val mix = pendingMix ?: accountMix.value
        pendingPose = current
        pendingMix = mix
        stopJob()
        previewStart = current
        previewStartMix = mix
        previewSpeed.reset(0f, SystemClock.uptimeMillis())
        previewing = true
    }

    fun setPreview(fraction: Float) {
        if (!previewing || closing) return
        val start = previewStart ?: return
        val p = fraction.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        val source = closedPose(start).bounds
        previewSpeed.sample(p, SystemClock.uptimeMillis())
        val velocity = previewSpeed.velocity(SystemClock.uptimeMillis())
        val current = shallowCardBackPose(start, source, p)
        val previousFraction = (p - .001f).coerceAtLeast(0f)
        val previous = shallowCardBackPose(start, source, previousFraction)
        val rate = if (p > previousFraction) velocity / (p - previousFraction) else 0f
        pendingPose = current.copy(opticalVelocity = 0f)
        pendingMix = previewStartMix
        speed = CarrierSpeed(
            rect = difference(current.bounds, previous.bounds, rate, rate),
            corner = (current.cornerRadiusPx - previous.cornerRadiusPx) * rate,
        )
    }

    fun cancelPreview() {
        if (!previewing || closing) return
        previewing = false
        previewStart = null
        retargetCurrent()
    }

    fun commitPreview() {
        // A new selection cancels preview synchronously; an obsolete commit
        // cannot close that new selection even before the Back coroutine exits.
        if (!previewing || closing) return
        close()
    }

    internal fun updatePolicy(next: SongMotionScheme, nextDensity: Float) {
        if (motion == next && density == nextDensity) return
        motion = next
        density = nextDensity
        panel.updateMotionPolicy(next)
        if (present && !previewing) retargetCurrent()
    }

    private fun closedPose(current: ButtonGlassPose): ButtonGlassPose {
        val anchor = target?.let { anchors[it] }
        return ButtonGlassPose(anchor?.bounds ?: current.bounds, anchor?.radius ?: current.cornerRadiusPx,
            sourceElevation(target), 0f, contentAlpha = 0f)
    }

    private fun sourceElevation(kind: RootCardTarget?): Float =
        if (kind == RootCardTarget.ACCOUNT) 6f * density else 0f

    private fun accountTravel(current: ButtonGlassPose, closing: Boolean): AccountCardTravel? {
        if (target != RootCardTarget.ACCOUNT || !motion.spatialMotionEnabled ||
            (pendingMix ?: accountMix.value) < .999f) return null
        val source = anchors[RootCardTarget.ACCOUNT] ?: return null
        val destination = targets[RootCardTarget.ACCOUNT] ?: return null
        if (destination.width <= source.bounds.width || destination.height <= source.bounds.height) return null
        val button = closedPose(current)
        val card = ButtonGlassPose(destination, 30f * density, 12f * density, 1f)
        if (current == (if (closing) button else card)) return null
        return AccountCardTravel(button, card, current, closing)
    }

    private fun updateAccountPose(travel: AccountCardTravel, fraction: Float, velocity: Float) {
        val current = travel.sample(fraction)
        if (velocity != 0f && fraction > 0f && fraction < 1f) {
            val previousFraction = (fraction - .001f).coerceAtLeast(0f)
            val previous = travel.sample(previousFraction)
            val rate = velocity / (fraction - previousFraction)
            speed = CarrierSpeed(rect = difference(current.bounds, previous.bounds, rate, rate),
                corner = (current.cornerRadiusPx - previous.cornerRadiusPx) * rate,
                elevation = (current.elevationPx - previous.elevationPx) * rate,
                optical = (current.opticalProgress - previous.opticalProgress) * rate)
        } else {
            speed = CarrierSpeed()
        }
        pendingPose = current.copy(opticalVelocity = speed.optical)
    }

    private suspend fun syncCarrier(pose: ButtonGlassPose, mix: Float) {
        horizontalEdges.snapTo(Offset(pose.bounds.left, pose.bounds.right))
        verticalEdges.snapTo(Offset(pose.bounds.top, pose.bounds.bottom))
        corner.snapTo(pose.cornerRadiusPx)
        elevation.snapTo(pose.elevationPx)
        optical.snapTo(pose.opticalProgress)
        accountMix.snapTo(mix)
    }

    private fun retargetCurrent() {
        if (!present || previewing) return
        val current = rawPose ?: run {
            stopJob()
            if (closing) {
                val token = operation
                val selectedRevision = revision
                val selectedSession = session
                job = scope.launch { finishClosed(token, selectedRevision, selectedSession) }
            }
            return
        }
        val kind = target ?: return
        val destination = if (closing) closedPose(current) else {
            val targetBounds = targets[kind] ?: run { stopJob(); return }
            ButtonGlassPose(targetBounds, 30f * density, 12f * density, 1f)
        }
        val currentMix = pendingMix ?: accountMix.value
        val currentSpeed = speed
        pendingPose = current
        pendingMix = currentMix
        stopJob()
        val token = operation
        val selectedRevision = revision
        val closingNow = closing
        val selectedSession = session
        val policy = motion
        val stiffness = if (closingNow) 620f else 500f
        val contourSpring = if (kind == RootCardTarget.ACCOUNT) accountCardSpring(closingNow) else null
        val travel = accountTravel(current, closingNow)
        job = scope.launch {
            if (token != operation) return@launch
            if (travel != null) {
                val time = policy.durationMillis(travel.durationMillis)
                Animatable(0f).animateTo(1f, tween(time, easing = LinearEasing)) {
                    if (token == operation) updateAccountPose(travel, value, velocity)
                }
                syncCarrier(destination, currentMix)
                if (token != operation || selectedRevision != revision || selectedSession != session) return@launch
                initialized = true
                pendingPose = null
                pendingMix = null
                speed = CarrierSpeed()
                if (closingNow && closing) finishClosed(token, selectedRevision, selectedSession)
                return@launch
            }
            syncCarrier(current, currentMix)
            if (token != operation) return@launch
            initialized = true
            pendingPose = null
            pendingMix = null
            coroutineScope {
                launch {
                    horizontalEdges.animateTo(Offset(destination.bounds.left, destination.bounds.right),
                        policy.spatialSpring(dampingRatio = contourSpring?.damping ?: 1f,
                            stiffness = contourSpring?.widthStiffness ?: stiffness,
                            visibilityThreshold = Offset(.5f, .5f)),
                        initialVelocity = Offset(currentSpeed.rect.left, currentSpeed.rect.right)) {
                        if (token == operation) {
                            speed = speed.copy(rect = Rect(velocity.x, speed.rect.top, velocity.y, speed.rect.bottom))
                        }
                    }
                }
                launch {
                    verticalEdges.animateTo(Offset(destination.bounds.top, destination.bounds.bottom),
                        policy.spatialSpring(dampingRatio = contourSpring?.damping ?: 1f,
                            stiffness = contourSpring?.heightStiffness ?: stiffness,
                            visibilityThreshold = Offset(.5f, .5f)),
                        initialVelocity = Offset(currentSpeed.rect.top, currentSpeed.rect.bottom)) {
                        if (token == operation) {
                            speed = speed.copy(rect = Rect(speed.rect.left, velocity.x, speed.rect.right, velocity.y))
                        }
                    }
                }
                launch {
                    corner.animateTo(destination.cornerRadiusPx,
                        policy.spatialSpring(dampingRatio = 1f, stiffness = stiffness, visibilityThreshold = .1f),
                        initialVelocity = currentSpeed.corner) {
                        if (token == operation) speed = speed.copy(corner = velocity)
                    }
                }
                launch {
                    elevation.animateTo(destination.elevationPx,
                        policy.spatialSpring(dampingRatio = 1f, stiffness = stiffness, visibilityThreshold = .1f),
                        initialVelocity = currentSpeed.elevation) {
                        if (token == operation) speed = speed.copy(elevation = velocity)
                    }
                }
                launch {
                    optical.animateTo(destination.opticalProgress,
                        policy.spatialSpring(dampingRatio = 1f, stiffness = stiffness, visibilityThreshold = .0005f),
                        initialVelocity = currentSpeed.optical) {
                        if (token == operation) speed = speed.copy(optical = velocity)
                    }
                }
                launch {
                    val targetMix = if (kind == RootCardTarget.ACCOUNT) 1f else 0f
                    accountMix.animateTo(targetMix,
                        policy.spatialSpring(dampingRatio = 1f, stiffness = stiffness, visibilityThreshold = .0005f),
                        initialVelocity = currentSpeed.mix) {
                        if (token == operation) speed = speed.copy(mix = velocity)
                    }
                }
            }
            if (token != operation || selectedRevision != revision || selectedSession != session) return@launch
            speed = CarrierSpeed()
            if (!closingNow || !closing) return@launch
            finishClosed(token, selectedRevision, selectedSession)
        }
    }

    private suspend fun finishClosed(token: Long, selectedRevision: Long, selectedSession: Long) {
        if (token != operation || selectedRevision != revision || selectedSession != session || !closing) return
        panel.sourceReturnHandoff.handBack()
        if (token != operation || selectedRevision != revision || selectedSession != session || !closing) return
        present = false
        target = null
        closing = false
        panel.finishPendingExit()
        if (selectedRevision == revision && !present) onClosed()
    }

    private fun stopJob() {
        operation++
        job?.cancel()
        job = null
    }
}

private data class CarrierSpeed(
    val rect: Rect = Rect.Zero,
    val corner: Float = 0f,
    val elevation: Float = 0f,
    val optical: Float = 0f,
    val mix: Float = 0f,
)

private fun Rect.validCarrierBounds(): Boolean = left.isFinite() && top.isFinite() &&
    right.isFinite() && bottom.isFinite() && width > 0f && height > 0f

private fun difference(to: Rect, from: Rect, widthVelocity: Float, heightVelocity: Float): Rect = Rect(
    (to.left - from.left) * widthVelocity, (to.top - from.top) * heightVelocity,
    (to.right - from.right) * widthVelocity, (to.bottom - from.bottom) * heightVelocity,
)
