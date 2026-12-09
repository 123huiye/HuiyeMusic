package com.songguomusic.app.ui.screens.home

import android.net.Uri
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.imageLoader
import coil3.request.SuccessResult
import com.songguomusic.app.data.remote.NeteaseRecommendationRefresh
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.screens.playlist.playlistWallArtworkRequest
import com.songguomusic.app.ui.screens.playlist.playlistWallCoverSlots
import com.songguomusic.app.ui.screens.playlist.playlistWallImageSidePx
import com.songguomusic.app.util.artworkDisplayIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

internal class HomeRadarArtworkPreparationState {
    var viewportSize by mutableStateOf(IntSize.Zero)
        private set
    var viewportBounds by mutableStateOf(Rect.Zero)
        private set
    var cardBounds by mutableStateOf(Rect.Zero)
        private set
    var cardLifted by mutableStateOf(false)
        private set

    fun placeViewport(coordinates: LayoutCoordinates) {
        viewportSize = coordinates.size
        viewportBounds = coordinates.boundsInWindow()
    }

    fun placeCard(coordinates: LayoutCoordinates) {
        cardBounds = coordinates.boundsInWindow()
    }

    fun updateCardLifted(lifted: Boolean) { cardLifted = lifted }

    val cardVisible: Boolean
        get() = cardBounds.width > 0f && cardBounds.height > 0f &&
            viewportBounds.overlaps(cardBounds)
}

private data class RadarArtworkCohort(
    val identity: RecommendationMosaicIdentity,
    val viewportSize: IntSize,
    val imageSidePx: Int,
    val uris: List<Uri>,
)

private data class RadarArtworkPlacement(
    val cohort: RadarArtworkCohort,
    val viewportBounds: Rect,
    val cardBounds: Rect,
)

/** Prepare only the visible account/window's wall requests in the existing Coil cache. */
@Composable
internal fun rememberHomeRadarArtworkPreparation(
    snapshot: RecommendationMosaicSnapshot?,
    accountSession: StateFlow<NeteaseSession?>,
    scrollState: ScrollState,
    enabled: Boolean,
): HomeRadarArtworkPreparationState {
    val context = LocalContext.current
    val density = LocalDensity.current
    val owner = LocalSurfaceOwner.current
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val currentSnapshot by rememberUpdatedState(snapshot)
    val currentEnabled by rememberUpdatedState(enabled)
    // Scrolling can restart a preparation, but it does not change this snapshot's cover order.
    val artworkUris by remember {
        derivedStateOf {
            currentSnapshot?.let { current ->
                playlistWallCoverSlots(current.songs).map { it.albumArtUri }
                    .distinct()
                    .distinctBy { artworkDisplayIdentity(it.toString()) }
                    .take(com.songguomusic.app.ui.screens.playlist.PLAYLIST_WALL_MAX_UNIQUE_COVERS)
            }.orEmpty()
        }
    }
    val placement = remember(owner) { HomeRadarArtworkPreparationState() }
    LaunchedEffect(context, owner, accountSession, density.density, placement, scrollState, lifecycle) {
        if (owner == null) return@LaunchedEffect
        accountSession.map { it?.profile?.userId?.takeIf { id -> id > 0 }?.toString() }
            .distinctUntilChanged().collectLatest { accountId ->
                var completedCohort: RadarArtworkCohort? = null
                snapshotFlow {
                    val current = currentSnapshot
                    val viewport = placement.viewportSize
                    if (!currentEnabled || !window.isWindowFocused ||
                        lifecycleState != Lifecycle.State.RESUMED || scrollState.isScrollInProgress ||
                        !placement.cardVisible || placement.cardLifted || viewport.width <= 0 || viewport.height <= 0 ||
                        current == null || current.identity.source != "NETEASE_RADAR" ||
                        current.identity.accountId != accountId ||
                        current.identity.windowDate != NeteaseRecommendationRefresh.dailyWindowDate()) {
                        null
                    } else {
                        val uris = artworkUris
                        if (uris.isEmpty()) null else RadarArtworkPlacement(
                            RadarArtworkCohort(current.identity, viewport,
                                playlistWallImageSidePx(with(density) { viewport.width.toDp() }, density), uris),
                            placement.viewportBounds, placement.cardBounds)
                    }
                }.collectLatest prepare@ { target ->
                    val cohort = target?.cohort ?: return@prepare
                    if (cohort == completedCohort) return@prepare
                    // Let the visible Home settle before beginning bounded image work.
                    withFrameNanos { }
                    withFrameNanos { }
                    delay(350L)
                    val now = Instant.now()
                    if (NeteaseRecommendationRefresh.dailyWindowDate(now) != cohort.identity.windowDate) return@prepare
                    val untilWindowEnd = NeteaseRecommendationRefresh.millisUntilNextDailyWindow(now)
                    try {
                        val completed = withTimeoutOrNull(minOf(4_000L, untilWindowEnd)) {
                            var allSucceeded = true
                            for (uri in cohort.uris) {
                                currentCoroutineContext().ensureActive()
                                if (NeteaseRecommendationRefresh.dailyWindowDate() != cohort.identity.windowDate) {
                                    return@withTimeoutOrNull false
                                }
                                val result = context.imageLoader.execute(
                                    playlistWallArtworkRequest(context, uri, cohort.imageSidePx))
                                allSucceeded = result is SuccessResult && allSucceeded
                            }
                            allSucceeded
                        }
                        if (completed == true) completedCohort = cohort
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Normal visible painters retain their existing error/retry ownership.
                    }
                }
            }
    }
    return placement
}
