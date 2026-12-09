/*
 * Scoped use of SONG's Glass Island 1.4.0 reference-panel renderer, Apache-2.0.
 * Attribution is retained in the chrome NOTICE and Glass-Island asset license.
 */
package com.songguomusic.app.ui.screens.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.listening.ListeningHistoryEntry
import com.songguomusic.app.data.musicarchive.MusicArchiveTrack
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.motion.referencePanelMorphFrame
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import com.songguomusic.app.ui.components.ArtworkImage
import android.net.Uri

internal sealed interface ArchiveDetail {
    data class Day(val date: LocalDate) : ArchiveDetail
    data class Track(val reference: MusicArchiveTrackReference, val snapshot: MusicArchiveTrack? = null) : ArchiveDetail
    data class Record(val entry: ListeningHistoryEntry) : ArchiveDetail
}

internal class ArchiveDetailCoverCarry(
    private val reference: MusicArchiveTrackReference,
    val painter: Painter,
) {
    fun matches(target: MusicArchiveTrackReference): Boolean =
        target.eventId == reference.eventId && target.accountScopeKey == reference.accountScopeKey &&
            target.trackKey == reference.trackKey && target.metadata.coverUri == reference.metadata.coverUri
}

internal class ArchiveDetailSession(initialTarget: ArchiveDetail, val sourceKey: String, val source: Rect, radius: Float,
    val sourceTitle: Rect? = null, val sourceArtist: Rect? = null, initialCover: ArchiveDetailCoverCarry? = null,
) {
    var openingCover by mutableStateOf(initialCover)
        private set

    fun releaseOpeningCover(expected: ArchiveDetailCoverCarry) {
        if (openingCover === expected) openingCover = null
    }

    val sourceRadius = radius
    var target by mutableStateOf(initialTarget)
    var renderSnapshot: ArchiveDetailRenderSnapshot? = null
    val panel = GlassPanelMotion(entrySource = source.center, returnTarget = { source.center },
        entryAnchor = SurfaceAnchor(source, radius),
        anchorTarget = { SurfaceAnchor(source, radius) })
    val scroll = LazyListState()
    var contentCoordinates: LayoutCoordinates? = null
    val identityBounds = mutableStateMapOf<String, Rect>()
    private val identityCoordinates = mutableMapOf<String, LayoutCoordinates>()
    fun bindContent(coordinates: LayoutCoordinates) {
        contentCoordinates = coordinates
        identityCoordinates.toMap().forEach { (key, child) -> updateIdentityBounds(key, child) }
    }
    fun updateIdentityBounds(key: String, coordinates: LayoutCoordinates) {
        identityCoordinates[key] = coordinates
        val parent = contentCoordinates
        if (parent?.isAttached == true && coordinates.isAttached) {
            identityBounds[key] = parent.localBoundingBoxOf(coordinates, clipBounds = false)
        }
    }
}

internal class ArchiveDetailController {
    var sessions by mutableStateOf(emptyList<ArchiveDetailSession>())
        private set
    val owner: ArchiveDetailSession? get() = sessions.lastOrNull { !it.panel.closing }
    fun open(target: ArchiveDetail, sourceKey: String, bounds: Rect, radius: Float,
        sourceTitle: Rect? = null, sourceArtist: Rect? = null, openingCover: ArchiveDetailCoverCarry? = null,
    ) {
        if (bounds.width <= 0f || bounds.height <= 0f) return
        val returning = sessions.lastOrNull { it.sourceKey == sourceKey && it.panel.closing }
        if (returning != null && returning.panel.reopen()) {
            returning.target = target
            return
        }
        owner?.takeIf { it.sourceKey == sourceKey }?.let {
            it.target = target
            return
        }
        sessions = sessions + ArchiveDetailSession(target, sourceKey, bounds, radius, sourceTitle, sourceArtist, openingCover)
    }
    fun close(session: ArchiveDetailSession) {
        session.panel.dismiss { sessions = sessions.filterNot { it === session } }
    }
    fun closeAll() { sessions.forEach(::close) }
}

@Composable
internal fun ArchiveDetailHost(
    controller: ArchiveDetailController,
    readPageBounds: () -> Rect,
    bottomPadding: Dp,
    active: Boolean,
    ownsBack: Boolean,
    glassColor: Color,
    title: (ArchiveDetail) -> String,
    content: @Composable (ArchiveDetailSession) -> Unit,
) {
    val density = LocalDensity.current
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val owner = controller.owner
    BackHandler(enabled = active && ownsBack && owner != null) { owner?.let(controller::close) }
    LaunchedEffect(active) { if (!active) controller.closeAll() }
    if (controller.sessions.isEmpty()) return
    val pageBounds = readPageBounds()
    val inset = with(density) { 12.dp.toPx() }
    val bottom = with(density) { bottomPadding.toPx() }
    val destination = Rect(pageBounds.left + inset, pageBounds.top + inset,
        pageBounds.right - inset, (pageBounds.bottom - bottom).coerceAtLeast(pageBounds.top + inset + 1f))
    if (destination.width <= 0f || destination.height <= 0f) return
    val currentDestination by rememberUpdatedState(destination)
    val targetRadius = with(density) { 28.dp.toPx() }
    controller.sessions.forEach { session -> key(session) {
        val panel = session.panel
        val interactive = active && owner === session && !panel.closing
        var dragCoordinates by remember(session) { mutableStateOf<LayoutCoordinates?>(null) }
        SideEffect { panel.updateMotionPolicy(policy); panel.referenceCardMotion = true }
        val profile = ButtonGlassExpansionProfile.SETTINGS
        val poseProvider: () -> ButtonGlassPose? = remember(panel, targetRadius, density.density) {
            {
                panel.anchor?.let { source ->
                    val p = panel.visualProgress.coerceIn(0f, 1f)
                    val frame = referencePanelMorphFrame(source, currentDestination, p, targetRadius)
                    ButtonGlassPose(
                        bounds = frame.bounds,
                        cornerRadiusPx = (source.radius + (targetRadius - source.radius) * p)
                            .coerceIn(0f, frame.bounds.size.minDimension / 2f),
                        elevationPx = profile.shadowElevationDp(p, 18f) * density.density,
                        opticalProgress = p,
                        opticalVelocity = panel.visualVelocity,
                        shellAlpha = referenceCardSmoothPhase(p, 0f, .16f),
                        contentAlpha = profile.contentAlpha(p),
                    )
                }
            }
        }
        val detailHaptics by rememberUpdatedState(LocalHapticFeedback.current)
        val expansion = remember(panel, targetRadius, density.density, poseProvider) {
            ButtonGlassExpansion(panel, targetRadius, density.density,
                profile, poseProvider = poseProvider, sourceIdentityEnabled = false)
        }
        SideEffect { expansion.updateDestination(destination) }
        LaunchedEffect(panel.closing, panel.generation, policy) {
            if (panel.closing) {
                val token = panel.generation
                panel.animateClosed(policy, SourceSurfaceKind.PANEL)
                panel.finishExit(token)
            } else panel.animateOpened(policy, SourceSurfaceKind.PANEL)
        }
        Box(Modifier.fillMaxSize().paintOnlyRetiringScene { !active || controller.owner !== session || panel.closing }
            .testTag("archive_detail_layer")) {
            Box(Modifier.fillMaxSize().padding(bottom = bottomPadding)
                .graphicsLayer { alpha = panel.visualProgress * .12f }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                    enabled = interactive, onClick = { controller.close(session) }))
            Box(Modifier.offset { IntOffset((destination.left - pageBounds.left).roundToInt(),
                    (destination.top - pageBounds.top).roundToInt()) }
                .size(with(density) { destination.width.toDp() }, with(density) { destination.height.toDp() })
                .then(expansion.motionModifier(trackSource = false)).testTag("archive_detail_card")) {
                LiquidGlassOverlay(expansion.carrierShape(), Modifier.matchParentSize().then(expansion.carrierModifier()),
                    glassColor = glassColor, revealProgress = { panel.visualProgress }) { }
                Column(Modifier.fillMaxSize().then(expansion.contentModifier()).onGloballyPositioned {
                    session.bindContent(it)
                }) {
                    Row(Modifier.fillMaxWidth().onGloballyPositioned { dragCoordinates = it }.pointerInput(panel, interactive, policy) {
                        if (!interactive) return@pointerInput
                        var distance = 0f
                        var detentFired = false
                        val tracker = VelocityTracker()
                        val dismissThresholdPx = with(density) { com.songguomusic.app.ui.glass.UiLayerSpec.SheetDismissThresholdDp.toPx() }
                        detectVerticalDragGestures(onDragStart = { position ->
                            distance = 0f
                            detentFired = false
                            tracker.resetTracking()
                            tracker.addPosition(android.os.SystemClock.uptimeMillis(), dragCoordinates?.takeIf { it.isAttached }?.localToRoot(position) ?: position)
                            panel.beginPreview()
                        }, onVerticalDrag = { change, delta ->
                            change.consume()
                            distance = (distance + delta).coerceAtLeast(0f)
                            tracker.addPosition(change.uptimeMillis, dragCoordinates?.takeIf { it.isAttached }?.localToRoot(change.position) ?: change.position)
                            if (!detentFired && distance >= dismissThresholdPx) {
                                detentFired = true
                                detailHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } else if (detentFired && distance < dismissThresholdPx * 0.72f) {
                                detentFired = false
                            }
                            panel.preview(com.songguomusic.app.ui.motion.sheetPullPreviewProgress(distance, dismissThresholdPx))
                        }, onDragCancel = { detentFired = false; scope.launch { panel.cancelPreview(policy) } }, onDragEnd = {
                            val velocity = tracker.calculateVelocity().y
                            scope.launch {
                                if (distance >= dismissThresholdPx || velocity > 700f) {
                                    panel.commitPreview { controller.close(session) }
                                } else panel.cancelPreview(policy)
                            }
                        })
                    }.padding(start = 22.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(title(session.target), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        GlassIconButton(onClick = { controller.close(session) }, enabled = interactive,
                            modifier = Modifier.size(48.dp).testTag("archive_detail_close")) {
                            Icon(Icons.Rounded.Close, "关闭详情")
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) { content(session) }
                }
            }
            if (session.target is ArchiveDetail.Track) {
                ArchiveSharedSongIdentity(session, destination, pageBounds)
            }
        }
    } }
}

@Composable
private fun ArchiveSharedSongIdentity(session: ArchiveDetailSession, destination: Rect, page: Rect) {
    val target = session.target as? ArchiveDetail.Track ?: return
    val density = LocalDensity.current
    val progress = session.panel.visualProgress.coerceIn(0f, 1f)
    val contentTop = with(density) { 58.dp.toPx() }
    fun bounds(key: String, source: Rect): Rect {
        val end = session.identityBounds[key]?.translate(destination.topLeft) ?: source
        return androidx.compose.ui.geometry.lerp(source, end, progress).translate(-page.topLeft)
    }
    fun placed(rect: Rect) = Modifier.offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
        .size(with(density) { rect.width.coerceAtLeast(1f).toDp() }, with(density) { rect.height.coerceAtLeast(1f).toDp() })
    Box(Modifier.fillMaxSize().drawWithContent {
        val content = this
        if (progress >= .999f) clipRect(destination.left - page.left,
            destination.top - page.top + contentTop, destination.right - page.left, destination.bottom - page.top) { content.drawContent() }
        else drawContent()
    }) {
        val openingCover = session.openingCover?.takeIf { it.matches(target.reference) }
        ArtworkImage(target.reference.metadata.coverUri?.let(Uri::parse), placed(bounds("cover", session.source)),
            cornerRadius = with(density) { (session.sourceRadius + (18.dp.toPx() - session.sourceRadius) * progress).toDp() },
            fallbackSeed = target.reference.trackKey,
            openingArtworkPainter = openingCover?.painter,
            onLoadSuccess = openingCover?.let { cover -> { session.releaseOpeningCover(cover) } })
        session.sourceTitle?.let { source ->
            Text(target.reference.metadata.title.ifBlank { "未保存歌名" }, placed(bounds("title", source)),
                style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        session.sourceArtist?.let { source ->
            Text(target.reference.metadata.artist.ifBlank { "未保存歌手" }, placed(bounds("artist", source)),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}
