package com.songguomusic.app.ui.motion

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.drawWithContent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private class ImmersiveReturnAnchor {
    var resolved = false
    var footprint: SurfaceAnchor? = null
    var previewed = false
}

/** One opaque scene, including its controls, expands from the opener. Native back seeks
 * this same surface; only after the reduced preview does it travel back to the live opener. */
@Composable
internal fun AnimatedVisibilityScope.immersivePageMotion(
    origin: Offset?,
    entryAnchor: SurfaceAnchor? = null,
    returning: Boolean = true,
    nativeReturnIdentity: Boolean = false,
    nativeEntryIdentity: Boolean = false,
    preserveEntryPoseOnReturn: Boolean = false,
    onPresenceChanged: (Float) -> Unit = {},
    onProgressProviderChanged: ((() -> Float)?) -> Unit = {},
    artworkEntry: AlbumCoverEntry? = null,
    liquidCardGeometry: Boolean = false,
    interpolateDisplayCorners: Boolean = false,
    entryReady: Boolean = true,
    returnSourceDrawn: (() -> Boolean)? = null,
    backPreviewAllowed: Boolean = true,
    returnTarget: () -> SurfaceAnchor?,
): Modifier {
    val motion = LocalSongMotion.current
    val screenCorners = rememberSystemScreenCorners()
    val currentTarget by rememberUpdatedState(returnTarget)
    val currentReturning by rememberUpdatedState(returning)
    // Navigation disposes a covered destination's composition, then recreates it as PreEnter
    // on pop. Its saved entry has already arrived: it is an underlay, not a fresh source launch.
    var hasBeenPresented by rememberSaveable { mutableStateOf(false) }
    val restoringPresentedPage = remember { hasBeenPresented }
    val drawStart = remember { SurfaceDrawStart() }
    val playlistEntry = artworkEntry?.takeUnless { it.waitForTarget }
    val entering = !restoringPresentedPage && motion.animationsEnabled &&
        transition.targetState == EnterExitState.Visible
    val preparing = entering && (!drawStart.hasDrawn || !entryReady || artworkEntry?.let {
        if (it.waitForTarget) !it.targetReady && !it.preparationExpired
        else it.targetBounds == null && !it.playlistBackdropReady
    } == true)
    // The real cover can start as soon as its geometry is measured. Retain Navigation's
    // source owner separately until the wall can also carry the completed cover.
    val holdSource = preparing || (entering && playlistEntry?.playlistBackdropReady == false)
    transition.animateFloat(transitionSpec = {
        if (holdSource) snap(delayMillis = Int.MAX_VALUE) else snap()
    }, label = "immersivePreparation") {
        if (it == EnterExitState.Visible && holdSource) 1f else 0f
    }
    SideEffect {
        if (transition.currentState == EnterExitState.Visible) hasBeenPresented = true
    }
    var windowOrigin by remember { mutableStateOf(Offset.Zero) }
    val opening by transition.animateFloat(
        // A constant opening value must not stretch Navigation's predictive-return clock.
        transitionSpec = {
            if (!restoringPresentedPage && (initialState == EnterExitState.PreEnter || targetState == EnterExitState.PreEnter))
                sourceSurfaceSpec(motion, true) else snap()
        }, label = "immersiveEntry",
    ) { if (it == EnterExitState.PreEnter || (it == EnterExitState.Visible && preparing)) 0f else 1f }
    val gesture = LocalPageBackGesture.current
    val previewAllowed by rememberUpdatedState(backPreviewAllowed)
    fun previewDragging(): Boolean = previewAllowed && gesture.dragging
    val liveSourceDrawn by rememberUpdatedState(returnSourceDrawn)
    var previewedReturn by remember(transition) { mutableStateOf(false) }
    if (returnSourceDrawn != null) {
        SideEffect {
            if (previewDragging()) previewedReturn = true
            else if (backPreviewAllowed && transition.currentState == EnterExitState.Visible &&
                transition.targetState == EnterExitState.Visible) previewedReturn = false
        }
    }
    val committedReturn = returnSourceDrawn != null && motion.spatialMotionEnabled && returning &&
        transition.targetState == EnterExitState.PostExit && !previewDragging() && !previewedReturn
    var returnSourceReady by remember { mutableStateOf(false) }
    val holdReturn = committedReturn && !returnSourceReady
    if (returnSourceDrawn != null) {
        LaunchedEffect(committedReturn) {
            if (!committedReturn) {
                returnSourceReady = false
                return@LaunchedEffect
            }
            // A covered playlist remounts on Back. Its wall and foreground
            // must be ready before the moving detail reveals their pixels.
            withTimeoutOrNull(260) {
                snapshotFlow { liveSourceDrawn?.invoke() == true }.first { it }
            }
            returnSourceReady = true
        }
        transition.animateFloat(transitionSpec = {
            // A native Back can seek this Navigation transition. Keep its maximum
            // duration finite even if it samples the preparation state at commit.
            if (holdReturn) snap(delayMillis = 260) else snap()
        }, label = "immersiveReturnSource") {
            if (it == EnterExitState.PostExit && holdReturn) 1f else 0f
        }
    }
    val closing by transition.animateFloat(
        transitionSpec = {
            if (motion.animationsEnabled && (initialState == EnterExitState.PostExit || targetState == EnterExitState.PostExit))
                tween(motion.durationMillis(SongMotionDurations.SURFACE_CLOSE), easing = LinearEasing) else snap()
        },
        label = "immersiveReturn",
    ) { if (it == EnterExitState.PostExit && !holdReturn) 1f else 0f }
    val anchor = remember { ImmersiveReturnAnchor() }
    val currentSpatialMotion by rememberUpdatedState(motion.spatialMotionEnabled)
    var enteredWithoutMotion by remember(transition) { mutableStateOf(false) }
    var exitedWithoutMotion by remember(transition) { mutableStateOf(false) }
    SideEffect {
        if (!currentSpatialMotion && transition.targetState == EnterExitState.Visible) {
            enteredWithoutMotion = true
            hasBeenPresented = true
        }
        if (!currentSpatialMotion && transition.targetState == EnterExitState.PostExit && !previewDragging())
            exitedWithoutMotion = true
        if (transition.targetState != EnterExitState.PostExit) exitedWithoutMotion = false
    }
    fun entryProgress(): Float = when {
        restoringPresentedPage -> 1f
        enteredWithoutMotion || !currentSpatialMotion ->
            if (transition.targetState == EnterExitState.PreEnter) 0f else 1f
        else -> opening.coerceIn(0f, 1f)
    }
    val flight = remember(transition, playlistEntry) { PlaylistOpeningFlight() }
    val playlistFrame by remember(transition, playlistEntry) { derivedStateOf {
        flight.frame(entryProgress(), closing,
            currentReturning && transition.targetState == EnterExitState.PostExit)
    } }
    SideEffect {
        artworkEntry?.progress = if (playlistEntry != null) ({ playlistFrame.progress }) else ::entryProgress
        playlistEntry?.suppressPlaylistWall = { playlistFrame.reversing }
        playlistEntry?.onPlaylistWallDrawn = { flight.wallWasDrawn = true }
    }
    val returnMotion = remember { PageReturnMotion() }
    val returnFrame by remember(transition, gesture) { derivedStateOf {
        if (!currentSpatialMotion || exitedWithoutMotion) {
            // A same-target Transition keeps its old spec. Render/notify the logical endpoint now
            // and latch it, so re-enabling motion cannot reveal that unfinished clock again.
            PageReturnFrame(if (transition.targetState == EnterExitState.PostExit && !previewDragging()) 1f else 0f, 1f)
        } else returnMotion.frame(closing, previewDragging(), transition.targetState == EnterExitState.PostExit, currentReturning)
    } }
    val surfaceProgressState = remember { PageSurfaceProgress() }
    val currentMotion by rememberUpdatedState(motion)
    val surfaceProgress by remember(transition, gesture) { derivedStateOf {
        if (preserveEntryPoseOnReturn) surfaceProgressState.frame(entryProgress(), closing,
            currentReturning && transition.targetState == EnterExitState.PostExit && !previewDragging(),
            currentMotion)
        else if (returnFrame.departure > 0f) 1f - returnFrame.departure else entryProgress()
    } }
    val currentPresenceCallback by rememberUpdatedState(onPresenceChanged)
    val currentProgressProviderCallback by rememberUpdatedState(onProgressProviderChanged)
    val livePresence = rememberUpdatedState<(()->Float)> {
        if (preserveEntryPoseOnReturn) surfaceProgress else entryProgress() * (1f - returnFrame.departure)
    }
    DisposableEffect(transition) {
        currentProgressProviderCallback { livePresence.value() }
        onDispose { currentProgressProviderCallback(null) }
    }
    LaunchedEffect(transition) {
        var bouncedEmbeddedVisual: SurfaceVisual? = null
        snapshotFlow {
            if (preserveEntryPoseOnReturn) surfaceProgress else entryProgress() * (1f - returnFrame.departure)
        }.collect { presence ->
            currentPresenceCallback(presence)
            if (returnFrame.departure > 0f && presence <= .12f) {
                val visual = anchor.footprint?.takeIf { it.embeddedIcon }?.visual
                if (visual != null && visual !== bouncedEmbeddedVisual) {
                    bouncedEmbeddedVisual = visual
                    visual.embeddedReturnBounceVersion++
                }
            } else if (returnFrame.departure == 0f) {
                bouncedEmbeddedVisual = null
            }
        }
    }
    DisposableEffect(Unit) { onDispose { currentPresenceCallback(0f) } }
    return Modifier.motionFrameRate {
        currentSpatialMotion && !preparing && (transition.isRunning ||
            transition.currentState != transition.targetState || previewDragging())
    }.onGloballyPositioned { windowOrigin = it.localToScreen(Offset.Zero) }
        .drawWithContent { drawContent(); drawStart.markDrawn() }.graphicsLayer {
        val enter = entryProgress()
        val coherentProgress = surfaceProgress
        val departure = returnFrame.departure
        if (playlistEntry != null && playlistFrame.reversing) {
            // Before the wallpaper has shown, only the cover owns destination pixels.
            // Reverse it in screen coordinates instead of scaling the whole page too.
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            alpha = 1f
            shape = screenCorners
            clip = true
            anchor.resolved = false
            anchor.previewed = false
            return@graphicsLayer
        }
        val preview = returnFrame.previewScale
        val previewing = preview < 1f
        if (departure == 0f && !previewing) {
            anchor.resolved = false
            anchor.previewed = false
        } else if (!anchor.resolved) {
            // A partially opened page still belongs to its entry footprint. Switching it to a
            // newly measured return target mid-flight would also change the pose on this frame.
            anchor.footprint = if (preserveEntryPoseOnReturn &&
                (surfaceProgressState.returningFromPartialEntry || (previewing && enter < .9999f))) entryAnchor
            else currentTarget() ?: entryAnchor.takeIf { previewing }
            anchor.resolved = true
            anchor.previewed = previewing
        }
        val center = Offset(size.width / 2f, size.height / 2f)
        val start = origin?.minus(windowOrigin) ?: center
        val target = if (anchor.resolved) anchor.footprint?.center?.minus(windowOrigin) else null
        val previewOffset = sourceBackPreviewOffset(center, target, preview)
        val centeredReturn = target == null && anchor.previewed
        val exitScale = when {
            target != null -> preview + (.05f - preview) * departure
            centeredReturn -> preview + (CenteredBackEndScale - preview) * departure
            else -> preview
        }
        scaleX = sourceSurfaceScale(enter) * exitScale
        scaleY = scaleX
        translationX = (start.x - center.x) * (1f - enter) + ((target?.x ?: center.x) - center.x) * departure + previewOffset.x
        val exitY = target?.let { it.y - center.y } ?: if (centeredReturn) 0f else size.height
        translationY = (start.y - center.y) * (1f - enter) + exitY * departure + previewOffset.y
        alpha = sourceSurfaceAlpha(enter) * when {
            centeredReturn -> 1f - departure
            target != null -> ((1f - departure) / .12f).coerceIn(0f, 1f)
            else -> 1f
        }
        // The full screen already has these physical corners. Preserve the same outline
        // as it leaves the display edge, instead of growing from almost-square corners.
        shape = screenCorners
        clip = true
        if (artworkEntry != null && departure == 0f) {
            // This route's cover travels in its own background layer. Destination glyphs and
            // controls stay at their native size; the existing seekable Back path below remains.
            scaleX = preview
            scaleY = preview
            translationX = previewOffset.x
            translationY = previewOffset.y
            alpha = 1f
            return@graphicsLayer
        }
        val footprint = if (departure > 0f) anchor.footprint else entryAnchor
        if (footprint != null && (coherentProgress < .9999f || departure > 0f)) {
            val p = coherentProgress
            val full = Rect(windowOrigin, size)
            val targetRadius = screenCorners.topStart.toPx(size, this)
            val frame = if (liquidCardGeometry) liquidCardPageFrame(footprint, full, p, targetRadius)
                else surfaceFrame(footprint, full, p, targetRadius)
            val previewFactor = if (departure > 0f) preview else 1f
            scaleX = frame.scale * previewFactor
            scaleY = scaleX
            translationX = frame.bounds.center.x - full.center.x + previewOffset.x
            translationY = frame.bounds.center.y - full.center.y + previewOffset.y
            shape = if (liquidCardGeometry && interpolateDisplayCorners)
                ListeningCardPageShape(frame.localClip, footprint.radius, screenCorners, p)
            else SurfaceFrameShape(frame)
            if (footprint.visual?.available == true && !footprint.embeddedIcon) alpha = 1f
            else if (footprint.embeddedIcon && departure > 0f) {
                val t = ((1f - departure - .025f) / .16f).coerceIn(0f, 1f)
                alpha = t * t * (3f - 2f * t)
            }
        }
        // A completed Off return must also remove its retained source pixels while Navigation
        // finishes bookkeeping for a previously running clock.
        if ((!currentSpatialMotion || exitedWithoutMotion) &&
            transition.targetState == EnterExitState.PostExit && !previewDragging()) alpha = 0f
    }.surfaceIdentity(progress = { surfaceProgress },
        anchor = {
            if (playlistEntry != null && playlistFrame.reversing) null
            else if (returnFrame.departure > 0f) anchor.footprint?.takeUnless { it.embeddedIcon }
            else entryAnchor?.takeUnless { it.embeddedIcon }?.takeIf { artworkEntry == null }
        }, drawStart = drawStart,
        frameAt = { footprint, destination, p ->
            if (liquidCardGeometry) liquidCardPageFrame(footprint, destination, p, 0f)
            else surfaceFrame(footprint, destination, p, 0f)
        },
        sourceScreenScale = if (nativeReturnIdentity || nativeEntryIdentity) { frameScale ->
            // This is the same uniform scale used by the page's graphicsLayer above. Keep the
            // native opener during departure; entry still expands its original identity.
            if (returnFrame.departure > 0f && nativeReturnIdentity) frameScale * returnFrame.previewScale
            else if (returnFrame.departure == 0f && nativeEntryIdentity) frameScale else null
        } else null)
}
