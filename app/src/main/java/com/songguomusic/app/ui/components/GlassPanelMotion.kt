package com.songguomusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.runtime.*
import com.songguomusic.app.ui.motion.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Keep the window alive until its last exit frame. */
internal class GlassPanelMotion(private val entrySource: Offset? = null, private val returnTarget: (() -> Offset?)? = null,
    private val entryAnchor: SurfaceAnchor? = null, private val anchorTarget: (() -> SurfaceAnchor?)? = null,
    initialHandoff: SurfaceHandoff? = null,
    private val clockMillis: () -> Long = { android.os.SystemClock.uptimeMillis() },
    private val openingBounce: Boolean = false,
    private val openingSpec: ((SongMotionScheme) -> FiniteAnimationSpec<Float>)? = null) {
    var referenceCardMotion by mutableStateOf(false)
    var elasticButtonMotion = false
    val isReferenceMenuChild: Boolean = initialHandoff?.referenceChildCard == true
    val referenceChildKey: String? = initialHandoff?.referenceChildKey
    val referenceChildBackdrop: CoverBackdrop? = initialHandoff?.referenceChildBackdrop
    val referenceChildInput: GlassPanelInputHandoff? = if (isReferenceMenuChild) GlassPanelInputHandoff() else null
    // Placement remains attached to the first source even when return geometry targets More.
    val placementAnchor: SurfaceAnchor? get() = entryAnchor
    // Only a real retained source can carry a spring past its measured endpoints.
    internal val elasticReferenceChild: Boolean get() = isReferenceMenuChild && placementAnchor != null
    var referenceProgressReader: (() -> Float)? by mutableStateOf(null)
    val referenceVisualProgress: Float get() = referenceProgressReader?.invoke()
        ?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: visualProgress
    val sourceReturnHandoff = SourceReturnHandoff()
    private var returnPrepared by mutableStateOf(false)
    private var exitSource by mutableStateOf<Offset?>(null)
    private var exitAnchor by mutableStateOf<SurfaceAnchor?>(null)
    val anchor: SurfaceAnchor? get() = if (returnPrepared) exitAnchor else entryAnchor
    val source: Offset? get() = if (returnPrepared) exitSource else entrySource
    val exitToBottom: Boolean get() = returnPrepared && exitSource == null
    fun prepareReturn() {
        // Keep an interrupted entry on its current route until it reaches the open endpoint.
        if (returnPrepared || visualProgress != 1f) return
        val referenceReturn = entryHandoff?.takeIf { it.referenceChildCard }?.returnAnchor
        if (referenceReturn != null) {
            // Adopted entries can come from either More or the direct button. Only a
            // fully reopened card resolves that new endpoint; the current route stays put.
            exitAnchor = referenceReturn()
            exitSource = exitAnchor?.center
        } else {
            val target = returnTarget ?: return
            exitSource = target()
            exitAnchor = anchorTarget?.invoke()
        }
        returnPrepared = true
    }
    val progress = Animatable(0f)
    // Actual parent Back contact only; a cancelled preview's rebound remains interruptible.
    var parentBackGestureActive by mutableStateOf(false)
    // Animatable clears its velocity when an effect is cancelled. Preserve the actual last
    // sampled derivative independently so policy changes and rapid reversals remain continuous.
    private var progressVelocity = 0f
    private var motionPolicy by mutableStateOf<SongMotionScheme?>(null)
    fun updateMotionPolicy(motion: SongMotionScheme) { motionPolicy = motion }
    val drawStart = SurfaceDrawStart()
    private val gestureVelocity = GestureProgressVelocity()
    private var releaseVelocity: Float? = null
    private var previewGeneration = 0
    private var previewStart = 1f
    private var previewVelocity = 0f
    private var previewMoved = false
    private data class ProgressHandoff(val value: Float, val velocity: Float, val token: Int)
    private var pendingProgress by mutableStateOf<ProgressHandoff?>(null)
    private var entryHandoff: SurfaceHandoff? by mutableStateOf(initialHandoff)
    val parentHandoff: SurfaceHandoff? get() = entryHandoff
    private var retainedSourceParent by mutableStateOf<SurfaceHandoff?>(null)
    val retainedEntrySourceParent: SurfaceHandoff? get() = retainedSourceParent
    fun releaseParentHandoff(parent: SurfaceHandoff?, fromDispose: Boolean = false) {
        if (parent !== retainedSourceParent && parent?.completed == false &&
            (!parent.retainForReturn || fromDispose)) {
            if (parent.retainForReturn && parent.returningToParent) parent.finishReturn()
            else parent.complete()
        }
    }
    fun finishRetainedEntrySourceParent(expected: SurfaceHandoff? = retainedSourceParent) {
        if (expected == null || retainedSourceParent !== expected) return
        retainedSourceParent = null
        if (!expected.completed) {
            if (expected.retainForReturn && expected.returningToParent) expected.finishReturn()
            else expected.complete()
        }
    }
    fun bindEntryHandoff(handoff: SurfaceHandoff?) { entryHandoff = handoff }
    fun adoptReferenceChildHandoff(incoming: SurfaceHandoff): Boolean {
        if (!isReferenceMenuChild || !incoming.referenceChildCard || incoming.completed || previewing ||
            referenceChildKey == null || incoming.referenceChildKey != referenceChildKey ||
            referenceChildInput?.reopen() != true) return false
        return adoptRetainedHandoff(incoming)
    }
    /** The explicit host validates its identity and reopens its owned input before adoption. */
    fun adoptRetainedHandoff(incoming: SurfaceHandoff): Boolean {
        if (incoming.completed || closing || previewing) return false
        // Reopening keeps this panel's geometry and derivative. Only its new parent changes.
        val previous = entryHandoff
        val entryVisual = entryAnchor?.visual
        if (previous !== incoming && previous?.completed == false && previous.referenceChildCard &&
            !returnPrepared && visualProgress != 1f && entryVisual?.available == true &&
            previous.entryAnchor?.visual === entryVisual) {
            // A reversed entry can still reveal its original row later. Retain only
            // that source owner, with no modal input, until this route reaches full open.
            val older = retainedSourceParent
            retainedSourceParent = previous
            previous.referenceReturningToBrowse = true
            if (older !== previous && older?.completed == false) older.complete()
        }
        incoming.progress = referenceVisualProgress
        incoming.referenceReturningToBrowse = false
        entryHandoff = incoming
        if (previous !== incoming) releaseParentHandoff(previous)
        return true
    }
    val returnsToRetainedEntry: Boolean
        get() = !returnPrepared && entryHandoff?.completed == false &&
            entryHandoff?.entryAnchor?.continuousPanel == true
    var previewing by mutableStateOf(false)
        private set
    var previewExit by mutableFloatStateOf(0f)
        private set
    val visualProgress: Float get() = pendingProgress?.value ?: if (previewing) 1f - previewExit else progress.value
    val visualVelocity: Float get() = pendingProgress?.velocity ?: if (previewing) -previewSpeed() else progressVelocity
    fun beginPreview(paintedStart: Float = visualProgress) {
        if (closing) return
        // A new Back gesture starts at the painted position, including an interrupted cancellation.
        val current = paintedStart.coerceIn(0f, 1f)
        val currentVelocity = if (previewing) previewSpeed() else -progressVelocity
        prepareReturn()
        previewGeneration++
        previewStart = current
        previewExit = 1f - current
        gestureVelocity.reset(previewExit, clockMillis())
        previewVelocity = currentVelocity
        previewMoved = false
        previewing = true
        // The new preview owns the same painted value before an obsolete adoption is released.
        pendingProgress = null
    }
    fun preview(value: Float) { if (previewing && !closing) {
        // Platform progress is relative to this gesture, not the original fully-open endpoint.
        val next = 1f - previewStart * (1f - value.coerceIn(0f, 1f))
        if (next != previewExit) previewMoved = true
        previewExit = next
        gestureVelocity.sample(previewExit, clockMillis())
    } }
    private fun previewSpeed(): Float =
        if (previewMoved) gestureVelocity.velocity(clockMillis()) else previewVelocity
    suspend fun cancelPreview(motion: SongMotionScheme) {
        if (!previewing || closing) return
        val token = previewGeneration
        val rebound = Animatable(previewExit)
        var reboundVelocity = previewSpeed()
        // From here the rebound owns the derivative; a new Back can catch its real motion.
        previewVelocity = reboundVelocity
        previewMoved = false
        coroutineScope {
            val complete = CompletableDeferred<Unit>()
            val policy = launch {
                snapshotFlow { motionPolicy ?: motion }.collectLatest { currentMotion ->
                    rebound.animateTo(0f, currentMotion.referenceSurface(opening = true), initialVelocity = reboundVelocity) {
                        if (token == previewGeneration && !closing) {
                            previewExit = value.coerceIn(0f, 1f)
                            reboundVelocity = this.velocity
                            previewVelocity = this.velocity
                        }
                    }
                    complete.complete(Unit)
                }
            }
            try {
                complete.await()
            } finally {
                policy.cancel()
            }
        }
        if (token != previewGeneration) return
        progress.snapTo(1f)
        progressVelocity = 0f
        previewVelocity = 0f
        if (token != previewGeneration) return
        previewing = false
        returnPrepared = false
    }
    suspend fun commitPreview(action: () -> Unit) {
        if (closing) return
        val current = visualProgress
        // Invalidate the cancellation before snapTo can suspend on the progress mutator.
        val token = ++previewGeneration
        if (previewing) releaseVelocity = -previewSpeed()
        progress.snapTo(current)
        progressVelocity = 0f
        if (token != previewGeneration) return
        pendingProgress = null
        previewing = false
        action()
    }
    suspend fun commitDrag(visualProgress: Float, velocity: Float, action: () -> Unit) {
        if (closing) return
        val token = ++previewGeneration
        releaseVelocity = velocity.coerceIn(-8f, 8f)
        progress.snapTo(visualProgress.coerceIn(0f, 1f))
        progressVelocity = 0f
        if (token != previewGeneration) return
        pendingProgress = null
        previewing = false
        action()
    }
    suspend fun animateClosed(motion: SongMotionScheme, kind: SourceSurfaceKind) {
        if (!closing || exitHeldForTransfer) return
        if (!adoptPendingProgress() || !closing) return
        val speed = releaseVelocity
        releaseVelocity = null
        val spec = if (elasticButtonMotion || closingFromSpringBack) motion.capsuleSurface(false)
            else cardSurfaceSpec(motion, false, kind)
        progress.animateTo(0f, spec,
            initialVelocity = speed ?: progressVelocity) { progressVelocity = this.velocity }
        if (referenceCardMotion && closing) sourceReturnHandoff.handBack()
    }
    suspend fun animateOpened(motion: SongMotionScheme, kind: SourceSurfaceKind) {
        if (closing || previewing) return
        sourceReturnHandoff.reclaim()
        val token = previewGeneration
        if (!adoptPendingProgress() || token != previewGeneration || closing || previewing) return
        if (motion.animationsEnabled && progress.value == 0f) {
            drawStart.await()
            if (token != previewGeneration || closing || previewing) return
        }
        val spec = openingSpec?.invoke(motion) ?: if (elasticButtonMotion || openingBounce) motion.capsuleSurface(true)
            else cardSurfaceSpec(motion, true, kind)
        progress.animateTo(1f, spec,
            initialVelocity = progressVelocity) { progressVelocity = this.velocity }
        // Reverse along the prepared route until this owner reaches the open endpoint.
        if (token == previewGeneration && !closing && !previewing &&
            progress.value == 1f && visualProgress == 1f) returnPrepared = false
    }
    private suspend fun adoptPendingProgress(): Boolean {
        val handoff = pendingProgress ?: return true
        if (handoff.token != previewGeneration) return false
        // Keep painting the accepted value while snapTo waits for the progress mutator.
        progress.snapTo(handoff.value)
        if (pendingProgress !== handoff || handoff.token != previewGeneration) return false
        progressVelocity = handoff.velocity
        pendingProgress = null
        return true
    }
    var closing by mutableStateOf(false)
        private set
    var exitHeldForTransfer by mutableStateOf(false)
        private set
    var transferRevision by mutableIntStateOf(0)
        private set
    private val completion = GlassExitCompletion()
    var generation by mutableIntStateOf(0)
        private set
    private var reopenAllowed = true
    private var backCommit = false
    internal var closingFromSpringBack = false
        private set
    val canReopen: Boolean get() = !closing || reopenAllowed
    val usesSpringBack: Boolean get() = isReferenceMenuChild || placementAnchor != null

    /** Let the caller's existing dismissal own the release and the source handoff. */
    fun dismissFromCompletedBack(action: () -> Unit) {
        backCommit = true
        try { action() } finally { backCommit = false }
    }

    fun dismiss(allowReopen: Boolean = true, action: () -> Unit) {
        if (closing) return
        val current = visualProgress
        val velocity = if (previewing) -previewSpeed()
            else pendingProgress?.velocity ?: releaseVelocity ?: progressVelocity
        prepareReturn()
        val token = ++previewGeneration
        if (previewing) releaseVelocity = velocity
        if (previewing || pendingProgress != null) pendingProgress = ProgressHandoff(current, velocity, token)
        previewing = false
        reopenAllowed = allowReopen
        closingFromSpringBack = backCommit
        generation = completion.request(action)
        closing = true
        entryHandoff?.takeIf { it.referenceChildCard }?.referenceReturningToBrowse = true
        entryHandoff?.takeIf { it.referenceChildCard && allowReopen }?.beginReturn()
        referenceChildInput?.returnToBrowse(this)
    }
    /** Reserve the exact painted pose while another card prepares to take it over. */
    fun holdExitForTransfer(): Boolean {
        if (!closing || !canReopen || exitHeldForTransfer) return false
        val painted = visualProgress
        val speed = visualVelocity
        val token = ++previewGeneration
        pendingProgress = ProgressHandoff(painted, speed, token)
        exitHeldForTransfer = true
        return true
    }
    /** A cancelled incoming card gives the same pose and velocity back to this exit. */
    fun resumeExitAfterTransfer() {
        if (exitHeldForTransfer) {
            exitHeldForTransfer = false
            // A refused/reverse request can hold and release in the same event. The
            // boolean then coalesces; still restart so the held pose is adopted.
            transferRevision++
        }
    }
    fun reopen(): Boolean {
        if (!canReopen) return false
        entryHandoff?.takeIf { it.referenceChildCard }?.referenceReturningToBrowse = false
        entryHandoff?.cancelReturn()
        entryHandoff?.cancelReturnToSource()
        if (!closing) return true
        val token = ++previewGeneration
        // Opening can win before close consumes a preview/drag release. Adopt its
        // derivative now, and retire that one-shot release from future closes.
        progressVelocity = pendingProgress?.velocity ?: releaseVelocity ?: progressVelocity
        releaseVelocity = null
        // A pending snap still owns both the painted start and its derivative.
        pendingProgress = pendingProgress?.copy(token = token)
        completion.cancel()
        generation++
        exitHeldForTransfer = false
        closing = false
        closingFromSpringBack = false
        return true
    }
    /** The child has settled back onto our held pose; discard its obsolete departure speed. */
    fun reopenAfterTransferredReturn(): Boolean {
        if (!closing || !exitHeldForTransfer || !canReopen) return false
        progressVelocity = 0f
        releaseVelocity = null
        pendingProgress = pendingProgress?.copy(velocity = 0f)
        sourceReturnHandoff.reclaim()
        return reopen()
    }
    fun finishExit(token: Int) {
        completion.finish(token)
        if (closing && visualProgress <= 0f) finishRetainedEntrySourceParent()
    }
    fun finishPendingExit() {
        completion.finish(generation)
        if (closing) finishRetainedEntrySourceParent()
    }
}

/** Completion ownership is independent of animation jobs: policy changes may restart a job. */
internal class GlassExitCompletion {
    private var generation = 0
    private var action: (() -> Unit)? = null
    fun request(afterExit: () -> Unit): Int {
        if (action == null) {
            generation++
            action = afterExit
        }
        return generation
    }
    /** Non-navigating work starts at selection, while its owner still retires visually. */
    fun requestImmediate(onSelected: () -> Unit, afterExit: () -> Unit): Int {
        if (action != null) return generation
        val token = request(afterExit)
        onSelected()
        return token
    }
    fun cancel() { generation++; action = null }
    fun finishPending() { finish(generation) }
    fun finish(token: Int): Boolean {
        if (token != generation) return false
        val pending = action ?: return false
        action = null // Consume before invoking; callbacks may synchronously re-enter.
        pending()
        return true
    }
}

internal val LocalGlassPanelMotion = staticCompositionLocalOf<GlassPanelMotion?> { null }
/** A catalog resolver owns this menu handoff while waiting for identities, then supplies its picker. */
internal val LocalExternalGlassPanelHandoff = staticCompositionLocalOf<com.songguomusic.app.ui.motion.SurfaceHandoff?> { null }

/** Wrap actions that remove/switch the dialog; retry/loading actions remain in place. */
@Composable
internal fun glassDismissAction(action: () -> Unit): () -> Unit {
    val panel = LocalGlassPanelMotion.current
    val current by rememberUpdatedState(action)
    return remember(panel) { { val selectedAction = current
        if (panel == null) selectedAction() else panel.dismiss(action = selectedAction) } }
}

/** An accepted business action must not be cancelled by an unrelated new input. */
@Composable
internal fun glassCommittedAction(action: () -> Unit): () -> Unit {
    val panel = LocalGlassPanelMotion.current
    val current by rememberUpdatedState(action)
    return remember(panel) { { val selectedAction = current
        if (panel == null) selectedAction() else panel.dismiss(allowReopen = false, action = selectedAction) } }
}

@Composable
internal fun rememberGlassPanelMotion(
    returnKey: String? = null,
    kind: SourceSurfaceKind = SourceSurfaceKind.PAGE,
    sourceKey: String? = null,
    entryHandoff: SurfaceHandoff? = null,
    openingBounce: Boolean = false,
    openingSpec: ((SongMotionScheme) -> FiniteAnimationSpec<Float>)? = null,
): GlassPanelMotion {
    val source = LocalSurfaceSource.current
    val currentKey by rememberUpdatedState(returnKey)
    val externalHandoff = LocalExternalGlassPanelHandoff.current?.takeUnless { it.completed }
    // An explicit source owns both ends. A delayed press on a larger hit target must
    // neither replace its painted anchor nor make it claim another menu's handoff.
    val handoff = remember { entryHandoff ?: if (sourceKey == null) externalHandoff ?: source.claimHandoff() else null }
    val entryAnchor = handoff?.entryAnchor ?: source.recentAnchor()
    // A submenu row retires with its parent menu. Keep the parent's real, still-mounted
    // trigger for the return, rather than asking an absent row/key to supply a destination.
    val handoffReturn = handoff?.returnAnchor
    val state = remember {
        if (sourceKey != null) {
            val liveAnchor = { source.returnAnchor(sourceKey) }
            val keyedEntry = handoff?.entryAnchor ?: liveAnchor()
            GlassPanelMotion(keyedEntry?.center, { liveAnchor()?.center }, keyedEntry, liveAnchor,
                initialHandoff = handoff, openingBounce = openingBounce, openingSpec = openingSpec)
        } else GlassPanelMotion(entryAnchor?.center ?: source.recent(),
        handoffReturn?.let { { it()?.center } }
            ?: returnKey?.let { { source.returnTarget(currentKey.orEmpty()) } } ?: source.recentReturnTarget(),
        entryAnchor, handoffReturn
            ?: returnKey?.let { { source.returnAnchor(currentKey.orEmpty()) } } ?: source.recentAnchorReturnTarget(),
            initialHandoff = handoff, openingBounce = openingBounce, openingSpec = openingSpec)
    }
    val parentHandoff = state.parentHandoff
    DisposableEffect(source, state) {
        val key = state.referenceChildKey?.takeIf { state.isReferenceMenuChild }
        if (key != null) source.registerReferenceChildReopener(key, state, state::adoptReferenceChildHandoff)
        onDispose { source.unregisterReferenceChildReopener(state) }
    }
    LaunchedEffect(state, parentHandoff) {
        if (parentHandoff != null && !parentHandoff.completed) {
            if (parentHandoff.retainForReturn) {
                // Follow the real child in both directions; its menu stays alive behind it.
                snapshotFlow {
                    if (parentHandoff.completed) null else state.referenceVisualProgress
                }.takeWhile { it != null }.collect { progress ->
                    parentHandoff.progress = checkNotNull(progress)
                }
            } else {
                snapshotFlow {
                    val reference = state.isReferenceMenuChild || parentHandoff.referenceChildCard || state.referenceCardMotion
                    Triple(if (reference) state.referenceVisualProgress else state.progress.value, reference,
                        !state.closing && !state.previewing && state.visualProgress == 1f)
                }.first { (progress, reference, fullyOpen) ->
                    parentHandoff.progress = if (reference) progress else cardOutlineProgress(progress)
                    progress >= .995f && (!reference || fullyOpen)
                }
                withFrameNanos { }
                if (state.parentHandoff === parentHandoff) state.releaseParentHandoff(parentHandoff)
            }
        }
    }
    DisposableEffect(parentHandoff) { onDispose { state.releaseParentHandoff(parentHandoff, fromDispose = true) } }
    val retainedSourceParent = state.retainedEntrySourceParent
    LaunchedEffect(state, retainedSourceParent) {
        if (retainedSourceParent == null || retainedSourceParent.completed) return@LaunchedEffect
        snapshotFlow {
            state.referenceVisualProgress to (!state.closing && !state.previewing && state.visualProgress == 1f)
        }.collectLatest { (progress, fullyOpen) ->
            retainedSourceParent.progress = progress
            if (fullyOpen) {
                withFrameNanos { }
                if (!state.closing && !state.previewing && state.visualProgress == 1f)
                    state.finishRetainedEntrySourceParent(retainedSourceParent)
            }
        }
    }
    DisposableEffect(state) { onDispose { state.finishRetainedEntrySourceParent() } }
    val motion = LocalSongMotion.current
    SideEffect { state.updateMotionPolicy(motion) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(state, lifecycle) {
        // Deliver an accepted click before rotation tears down its owner. Animation cancellation
        // may shorten the exit, but must never silently discard the selected business callback.
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) state.finishPendingExit()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            state.finishPendingExit()
        }
    }
    LaunchedEffect(state.closing, state.generation, state.previewing, state.exitHeldForTransfer, state.transferRevision, motion, kind) {
        if (state.previewing || state.exitHeldForTransfer) return@LaunchedEffect
        if (state.closing) {
            val token = state.generation
            state.animateClosed(motion, kind)
            state.finishExit(token)
        } else state.animateOpened(motion, kind)
    }
    return state
}

@Composable
internal fun Modifier.glassPanelMotion(state: GlassPanelMotion): Modifier {
    return motionFrameRate { state.progress.isRunning || state.previewing || state.parentBackGestureActive }
        .sourceSurfaceMotion({ state.visualProgress }, source = state.source, exitToBottom = state.exitToBottom,
        anchor = state.anchor, cornerRadius = 30.dp, drawStart = state.drawStart,
        sourceRole = SurfaceSourceRole.REPLACE, cardMorph = true).trackSurfaceSource()
}
