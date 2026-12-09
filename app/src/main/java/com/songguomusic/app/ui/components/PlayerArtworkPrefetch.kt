package com.songguomusic.app.ui.components

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Scale
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.MAX_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.player.PlaybackPrefetchNeighbors
import com.songguomusic.app.util.ArtworkRequest
import com.songguomusic.app.util.artworkRequestPlan
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal const val PLAYER_ARTWORK_PREVIEW_SIDE_PX = 300

internal fun playerArtworkPreviewRequest(context: Context, uri: Uri, cacheOnly: Boolean): ImageRequest =
    ImageRequest.Builder(context)
        .data(ArtworkRequest(uri))
        .size(PLAYER_ARTWORK_PREVIEW_SIDE_PX)
        .scale(Scale.FIT)
        .allowHardware(false)
        .crossfade(false)
        .apply { if (cacheOnly) networkCachePolicy(CachePolicy.DISABLED) }
        .build()

/** Select queue slots before deduplicating so a repeated song cannot enlarge the configured window. */
internal fun orderedNeighborPrefetchTracks(neighbors: PlaybackPrefetchNeighbors, count: Int): List<Song> {
    val current = neighbors.current ?: return emptyList()
    val targets = buildList {
        for (distance in 0 until count.coerceIn(0, MAX_NEIGHBOR_PREFETCH_COUNT)) {
            neighbors.next.getOrNull(distance)?.let(::add)
            neighbors.previous.getOrNull(distance)?.let(::add)
        }
    }
    return targets.filterNot { it.stableKey == current.stableKey }.distinctBy(Song::stableKey)
}

@Composable
internal fun PrefetchPlaybackNeighbors(
    neighborsFlow: StateFlow<PlaybackPrefetchNeighbors>,
    countFlow: Flow<Int>,
    qualitySwitchingFlow: StateFlow<Boolean>,
    sessionMetadataReady: Boolean,
    prefetchAudio: suspend (Song) -> Boolean,
    prefetchLyrics: suspend (Song) -> Unit,
) {
    val neighbors by neighborsFlow.collectAsStateWithLifecycle()
    val count by countFlow.collectAsStateWithLifecycle(initialValue = 0)
    val qualitySwitching by qualitySwitchingFlow.collectAsStateWithLifecycle()
    val enabled = sessionMetadataReady && !qualitySwitching
    val context = LocalContext.current.applicationContext
    val decodeSidePx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.toPx().roundToInt().coerceIn(300, 1440)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tracks = remember(neighbors, count) { orderedNeighborPrefetchTracks(neighbors, count) }
    val latestTracks by rememberUpdatedState(tracks)
    val latestCurrent by rememberUpdatedState(neighbors.current)
    val warmAudio by rememberUpdatedState(prefetchAudio)
    val warmLyrics by rememberUpdatedState(prefetchLyrics)
    LaunchedEffect(context, lifecycle, enabled, neighbors.ready, neighbors.current?.stableKey, neighbors.audioScope, count, decodeSidePx) {
        if (!enabled || !neighbors.ready || count <= 0) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Let foreground resume frames settle at display refresh rate before running neighbor
            // full-res artwork decode, audio, and lyrics preloads.
            kotlinx.coroutines.delay(420L)
            prefetchNeighborWindows(snapshotFlow { latestTracks }, warmArtwork = { window ->
                val warmedUrls = mutableSetOf<String>()
                latestCurrent?.albumArtUri?.toString()?.let { warmedUrls += previewDownloadKey(it) }
                val immediateTargets = mutableListOf<Uri>()
                val previewTargets = mutableListOf<Uri>()
                for ((index, track) in window.withIndex()) {
                    if (!track.isLocal && track.remoteArtworkUrl.isNullOrBlank()) continue
                    val uri = track.albumArtUri
                    if (warmedUrls.add(previewDownloadKey(uri.toString()))) {
                        if (index < 2) immediateTargets += uri else previewTargets += uri
                    }
                }
                // Warm full player cover + extended reflection + Home diffusion + tint for immediate next/prev in parallel.
                coroutineScope {
                    immediateTargets.forEach { uri ->
                        launch { warmPlayerAndSharedArtwork(context, uri, decodeSidePx) }
                    }
                    previewTargets.forEach { uri ->
                        launch { context.imageLoader.execute(playerArtworkPreviewRequest(context, uri, cacheOnly = false)) }
                    }
                }
            }, warmAudio = { warmAudio(it) }, warmLyrics = { warmLyrics(it) })
        }
    }
}

private data class NeighborAudioTransfer(val track: Song, val result: Deferred<Boolean>)

internal suspend fun prefetchNeighborWindows(
    windows: Flow<List<Song>>,
    warmArtwork: suspend (List<Song>) -> Unit,
    warmAudio: suspend (Song) -> Boolean,
    warmLyrics: (suspend (Song) -> Unit)? = null,
) = coroutineScope {
    val playbackScope = this
    var transfer: NeighborAudioTransfer? = null
    windows.collectLatest { tracks ->
        transfer?.let { previous ->
            if (previous.result.isCancelled || previous.track !in tracks) {
                previous.result.cancelAndJoin()
                transfer = null
            }
        }
        if (tracks.isEmpty()) return@collectLatest

        // Only new work waits briefly for the queue to settle. A still-relevant transfer keeps its socket.
        delay(200)
        coroutineScope {
            // A slow image must never delay the next audio request.
            launch(start = CoroutineStart.UNDISPATCHED) { warmArtwork(tracks) }
            if (warmLyrics != null) launch {
                coroutineScope {
                    tracks.take(3).forEach { track -> launch { warmLyrics(track) } }
                }
            }
            val alreadyWarmed = transfer?.let { previous ->
                val cached = previous.result.await()
                transfer = null
                previous.track.takeIf { cached }
            }
            for (track in tracks) {
                if (track == alreadyWarmed) continue
                // A queue-window update may replace this collector. The enclosing playback
                // and lifecycle scope retains the one transfer while its actual track is in range.
                val result = playbackScope.async { warmAudio(track) }
                transfer = NeighborAudioTransfer(track, result)
                result.await()
                transfer = null
            }
        }
    }
}

private fun previewDownloadKey(url: String): String =
    artworkRequestPlan(url, PLAYER_ARTWORK_PREVIEW_SIDE_PX).download
