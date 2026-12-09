package com.songguomusic.app.ui.screens.playlist

import android.content.Context
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import coil3.BitmapImage
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.util.ArtworkDisplaySourceUriKey
import com.songguomusic.app.util.ArtworkRequest
import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.artworkMemoryMatchIdentity
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// Align collage tiles with the song-row artwork sizing bucket (<=300px) so the background
// collage shares the exact same HTTP request, disk cache, and Coil memory bitmap as the song list.
private const val PLAYLIST_WALL_MAX_IMAGE_SIDE_PX = 300
internal const val PLAYLIST_WALL_MAX_UNIQUE_COVERS = 17
private const val WALL_COALESCE_BUDGET_MS = 160L
private const val WALL_EMPTY_SONGS_COALESCE_MS = 220L
private const val WALL_ENTRANCE_BASE_DURATION_MS = 430f

internal fun playlistWallImageSidePx(viewportWidth: Dp, density: Density): Int =
    with(density) { (viewportWidth * .68f).toPx().roundToInt().coerceIn(1, PLAYLIST_WALL_MAX_IMAGE_SIDE_PX) }

private data class MemoryWallCoverSeed(
    val covers: Map<String, PreparedPlaylistWallCover>,
    val fullResolutionIdentities: Set<String>,
)

/**
 * Synchronously reuse already-decoded Coil memory bitmaps (including 160px song-row thumbnails
 * and 150/300px card covers) by matching on size-bucket-insensitive artwork identity so cached
 * pages seed the full non-repeating collage on Frame 0 instead of suffering partial late swaps.
 */
private fun memoryCachedWallCovers(
    context: Context,
    identities: Set<String>,
    sizePx: Int,
    opacity: State<Float>,
): MemoryWallCoverSeed {
    val memory = context.imageLoader.memoryCache ?: return MemoryWallCoverSeed(emptyMap(), emptySet())
    if (identities.isEmpty() || memory.keys.isEmpty()) return MemoryWallCoverSeed(emptyMap(), emptySet())
    val matchToIdentities = HashMap<String, MutableList<String>>(identities.size * 2)
    for (identity in identities) {
        val matchKey = artworkMemoryMatchIdentity(identity)
        matchToIdentities.getOrPut(matchKey) { ArrayList(2) }.add(identity)
    }
    val byIdentity = HashMap<String, android.graphics.Bitmap>(identities.size * 2)
    for (cacheKey in memory.keys) {
        val matchKey = artworkMemoryMatchIdentity(cacheKey.key)
        val targets = matchToIdentities[matchKey] ?: continue
        val bitmap = (memory[cacheKey]?.image as? BitmapImage)?.bitmap ?: continue
        if (bitmap.isRecycled || minOf(bitmap.width, bitmap.height) < 96) continue
        val area = bitmap.width.toLong() * bitmap.height
        for (identity in targets) {
            val existing = byIdentity[identity]
            if (existing == null || area > existing.width.toLong() * existing.height) {
                byIdentity[identity] = bitmap
            }
        }
    }
    if (byIdentity.isEmpty()) return MemoryWallCoverSeed(emptyMap(), emptySet())
    // Reuse song-row 160px Coil memory bitmaps directly so re-entry paints Frame 0 cleanly without delayed swaps.
    val sufficientSide = minOf(sizePx, 150).coerceAtLeast(96)
    val fullRes = HashSet<String>(byIdentity.size)
    val covers = buildMap(byIdentity.size) {
        for ((identity, hit) in byIdentity) {
            put(identity, PreparedPlaylistWallCover(BitmapPainter(hit.asImageBitmap()), opacity, failed = false))
            if (minOf(hit.width, hit.height) >= sufficientSide) fullRes += identity
        }
    }
    return MemoryWallCoverSeed(covers, fullRes)
}

/** Match the Crop painter's effective request, including its inexact decode precision. */
internal fun playlistWallArtworkRequest(context: Context, uri: Uri, sizePx: Int): ImageRequest =
    ImageRequest.Builder(context).data(ArtworkRequest(uri))
        .apply { extras[ArtworkDisplaySourceUriKey] = uri.toString() }
        .size(sizePx.coerceAtLeast(1))
        .scale(Scale.FILL)
        .precision(Precision.INEXACT)
        .crossfade(false)
        .build()

internal class PreparedPlaylistWall(
    val covers: Map<String, PreparedPlaylistWallCover>,
    val opacity: State<Float>,
    val rearEntrance: State<Float> = opacity,
    val stableSlots: List<String>? = null,
    val suppressTileCrossfade: () -> Boolean = { false },
)

internal class PreparedPlaylistWallCover(
    val painter: Painter,
    val opacity: State<Float>,
    val failed: Boolean,
)

/**
 * Pure policy helper deciding whether enough distinct collage covers have decoded to start the
 * unified wave entrance together instead of seeding a single cover and flickering late tiles.
 */
internal fun isPlaylistWallCoalesceReady(
    artworkDataReady: Boolean,
    distinctCandidateCount: Int,
    readyDistinctCount: Int,
    hasRearCandidates: Boolean,
): Boolean {
    if (distinctCandidateCount <= 0 || readyDistinctCount <= 0) return false
    if (!artworkDataReady && !hasRearCandidates) return false
    val target = minOf(distinctCandidateCount, 9)
    return readyDistinctCount >= target
}

/**
 * Single unified, identity-keyed cover-collage preparation used identically across ALL song
 * collection pages (local/Netease/QQ/Kugou/plugin playlists, Daily Recommendation, Private Radar,
 * Artist, and Album).
 *
 * Key guarantees:
 * 1. Prepares up to 17 distinct canonical cover identities (9 upper + up to 8 lower tiles) so
 *    collections with enough tracks display non-repeating artwork across the entire viewport.
 * 2. Entrance animation state (`hasCompletedEntrance` / `hasCompletedRearEntrance`) is decoupled
 *    from cache hits via `rememberSaveable`: every fresh page entry plays the unified staggered
 *    collage reveal even when 100% memory-cached, while in-page refreshes and back-stack returns
 *    never replay or jump.
 * 3. Size-bucket-insensitive memory matching + short coalescing prevents 1-cover-replicated-17x
 *    placeholder walls and eliminates partial per-tile flicker after landing.
 */
@Composable
internal fun rememberPreparedPlaylistWall(
    uris: List<Uri>,
    sizePx: Int,
    foregroundUri: Uri? = null,
    sourcePreview: Painter? = null,
    artworkDataReady: Boolean = true,
    entranceDelayMs: Long = 0L,
): PreparedPlaylistWall {
    val context = LocalContext.current
    val motion = LocalSongMotion.current
    val currentMotion by rememberUpdatedState(motion)
    val opaque = remember { mutableFloatStateOf(1f) }

    val candidateIdentities = remember(uris) {
        uris.map { artworkDisplayIdentity(it.toString()) }
    }
    val foregroundIdentity = remember(foregroundUri) {
        foregroundUri?.let { artworkDisplayIdentity(it.toString()) }
    }
    val distinctEntries = remember(uris, candidateIdentities) {
        val seen = LinkedHashMap<String, Uri>(PLAYLIST_WALL_MAX_UNIQUE_COVERS)
        for (index in uris.indices) {
            val identity = candidateIdentities[index]
            if (identity !in seen) {
                seen[identity] = uris[index]
                if (seen.size >= PLAYLIST_WALL_MAX_UNIQUE_COVERS) break
            }
        }
        seen
    }

    // Retain already-resolved covers by identity across refreshes so unchanged covers never flash
    // or re-scan Coil's memory cache when the song list revalidates.
    val stickyCovers = remember(sizePx) { LinkedHashMap<String, PreparedPlaylistWallCover>(24) }
    val memoryFullRes = remember(sizePx) { LinkedHashSet<String>(24) }
    val missingForMemory = remember(distinctEntries.keys) {
        distinctEntries.keys.filterTo(LinkedHashSet()) { it !in stickyCovers }
    }
    val memorySeed = remember(context, missingForMemory, sizePx) {
        if (missingForMemory.isEmpty()) MemoryWallCoverSeed(emptyMap(), emptySet())
        else memoryCachedWallCovers(context, missingForMemory, sizePx, opaque)
    }
    if (memorySeed.covers.isNotEmpty()) {
        for ((identity, cover) in memorySeed.covers) {
            stickyCovers.putIfAbsent(identity, cover)
        }
        memoryFullRes += memorySeed.fullResolutionIdentities
    }
    if (foregroundIdentity != null && sourcePreview != null) {
        stickyCovers.putIfAbsent(foregroundIdentity, PreparedPlaylistWallCover(sourcePreview, opaque, failed = false))
    }

    // Skip creating redundant Coil painters for covers already satisfied at full collage resolution
    // from Coil's memory cache — avoids up to 17 mid-flight painter swaps and FBO invalidations.
    val painters = buildMap<String, AsyncImagePainter>(distinctEntries.size) {
        for ((identity, uri) in distinctEntries) {
            if (identity in memoryFullRes && identity in stickyCovers) continue
            put(identity, key(identity, sizePx) {
                var successfulUri by remember(context, identity, sizePx) { mutableStateOf<Uri?>(null) }
                val requestUri = successfulUri ?: uri
                val request = remember(context, identity, sizePx, requestUri) {
                    playlistWallArtworkRequest(context, requestUri, sizePx)
                }
                rememberAsyncImagePainter(
                    request,
                    contentScale = ContentScale.Crop,
                    onState = { state ->
                        if (state is AsyncImagePainter.State.Success) {
                            val completed = state.result.request.extras[ArtworkDisplaySourceUriKey]
                            if (completed != null && artworkDisplayIdentity(completed) == identity) {
                                successfulUri = Uri.parse(completed)
                            }
                        }
                    },
                )
            })
        }
    }
    val painterStates = painters.mapValues { (identity, painter) ->
        key(identity, sizePx) { painter.state.collectAsState().value }
    }

    // Decoupled per-entry entrance completion flags saved across back-stack navigation so:
    // - Fresh page entry ALWAYS plays the unified collage reveal (even with 100% cache hits).
    // - In-page refreshes and returning from child routes NEVER replay or jump.
    var hasCompletedEntrance by rememberSaveable { mutableStateOf(false) }
    var hasCompletedRearEntrance by rememberSaveable { mutableStateOf(false) }
    val entranceAnimatable = remember {
        Animatable(if (hasCompletedEntrance || !motion.animationsEnabled) 1f else 0f)
    }
    val rearEntranceAnimatable = remember {
        Animatable(if (hasCompletedRearEntrance || !motion.animationsEnabled) 1f else 0f)
    }

    // Build live identity -> cover map without ever downgrading a ready cover back to empty/alpha=0.
    val liveCovers = buildMap<String, PreparedPlaylistWallCover>(distinctEntries.size + 2) {
        for (identity in distinctEntries.keys) {
            val existing = stickyCovers[identity]
            val state = painterStates[identity]
            when {
                state is AsyncImagePainter.State.Success -> {
                    val cover = PreparedPlaylistWallCover(state.painter, opaque, failed = false)
                    stickyCovers[identity] = cover
                    put(identity, cover)
                }
                existing != null -> put(identity, existing)
            }
        }
        if (foregroundIdentity != null && foregroundIdentity !in this) {
            stickyCovers[foregroundIdentity]?.let { put(foregroundIdentity, it) }
        }
    }

    val hasAnyRealCover = liveCovers.isNotEmpty()
    val hasRearCandidates = candidateIdentities.size > 1
    val readyDistinctCount = remember(distinctEntries.keys, liveCovers.keys) {
        distinctEntries.keys.count { it in liveCovers }
    }
    val coalesceReady = isPlaylistWallCoalesceReady(
        artworkDataReady = artworkDataReady,
        distinctCandidateCount = distinctEntries.size,
        readyDistinctCount = readyDistinctCount,
        hasRearCandidates = hasRearCandidates,
    )

    // Brief coalescing window so fast disk-cache decodes (30-120ms) enter together in one unified
    // wave rather than replicating a single preview across all 17 slots and flickering later.
    var coalesceTimedOut by remember { mutableStateOf(hasCompletedEntrance) }
    LaunchedEffect(hasCompletedEntrance, hasRearCandidates, artworkDataReady) {
        if (hasCompletedEntrance || coalesceTimedOut) return@LaunchedEffect
        val waitMs = if (!artworkDataReady && !hasRearCandidates) {
            WALL_EMPTY_SONGS_COALESCE_MS
        } else {
            WALL_COALESCE_BUDGET_MS
        }
        delay(waitMs)
        coalesceTimedOut = true
    }

    val canRevealWall = hasCompletedEntrance || coalesceReady || (coalesceTimedOut && hasAnyRealCover)

    var displayedSlots by remember(sizePx) {
        mutableStateOf(
            if (canRevealWall && candidateIdentities.isNotEmpty() && hasAnyRealCover) {
                selectStablePlaylistWallSlots(candidateIdentities, liveCovers.keys, foregroundIdentity)
                    .takeIf { it.isNotEmpty() }
            } else null,
        )
    }

    // Reconcile slots strictly by canonical identity:
    // - Before and during the unified entrance, adopt newly decoded covers immediately so they
    //   ride the single wave without triggering separate partial tile crossfades.
    // - After entrance settles, only fill genuinely missing/changed slots without reshuffling.
    if (canRevealWall && candidateIdentities.isNotEmpty() && hasAnyRealCover) {
        val current = displayedSlots
        val next = if (current == null || current.isEmpty()) {
            selectStablePlaylistWallSlots(candidateIdentities, liveCovers.keys, foregroundIdentity)
        } else if (current.size == 1 && candidateIdentities.size > 1) {
            // Transitioning from hero-only fallback to the full multi-cover collage.
            selectStablePlaylistWallSlots(candidateIdentities, liveCovers.keys, foregroundIdentity)
        } else {
            val stitched = selectArtistWallSlots(candidateIdentities, liveCovers.keys, current)
            if (stitched == current) current else stitched
        }
        if (next.isNotEmpty() && next != current) {
            displayedSlots = next
        }
    }

    // Preserve covers referenced by currently displayed slots even during transient list refreshes.
    val resolvedCovers = if (displayedSlots.isNullOrEmpty()) {
        liveCovers
    } else {
        buildMap(liveCovers.size + displayedSlots!!.size) {
            putAll(liveCovers)
            for (identity in displayedSlots!!) {
                if (identity !in this) {
                    stickyCovers[identity]?.let { put(identity, it) }
                }
            }
        }
    }

    val wallHasVisibleContent = !displayedSlots.isNullOrEmpty() && resolvedCovers.isNotEmpty()
    val hasRearSlotsReady = (displayedSlots?.size ?: 0) > 1 && resolvedCovers.isNotEmpty()

    // Drive the unified entrance once per fresh page visit.
    LaunchedEffect(wallHasVisibleContent, hasCompletedEntrance, motion.animationsEnabled) {
        if (!wallHasVisibleContent) return@LaunchedEffect
        if (hasCompletedEntrance || !currentMotion.animationsEnabled) {
            if (entranceAnimatable.value < 1f) entranceAnimatable.snapTo(1f)
            hasCompletedEntrance = true
            return@LaunchedEffect
        }
        if (entranceDelayMs > 0L) delay(entranceDelayMs)
        val durationMs = (WALL_ENTRANCE_BASE_DURATION_MS * currentMotion.manualDurationScale)
            .roundToInt().coerceIn(180, 720)
        entranceAnimatable.animateTo(1f, tween(durationMillis = durationMs, easing = LinearEasing))
        hasCompletedEntrance = true
    }

    // Drive rear 16 tiles in sync with the main entrance when available, or as one unified wave
    // if songs arrived after a slow-network hero-only fallback.
    LaunchedEffect(hasRearSlotsReady, hasCompletedRearEntrance, motion.animationsEnabled) {
        if (!hasRearSlotsReady) return@LaunchedEffect
        if (hasCompletedRearEntrance || !currentMotion.animationsEnabled) {
            if (rearEntranceAnimatable.value < 1f) rearEntranceAnimatable.snapTo(1f)
            hasCompletedRearEntrance = true
            return@LaunchedEffect
        }
        // Only apply entry alignment delay on initial simultaneous start; late-arriving rear sets
        // start immediately once coalesced.
        if (!hasCompletedEntrance && entranceDelayMs > 0L) delay(entranceDelayMs)
        val durationMs = (WALL_ENTRANCE_BASE_DURATION_MS * currentMotion.manualDurationScale)
            .roundToInt().coerceIn(180, 720)
        rearEntranceAnimatable.animateTo(1f, tween(durationMillis = durationMs, easing = LinearEasing))
        hasCompletedRearEntrance = true
    }

    val suppressCrossfade = remember(entranceAnimatable, rearEntranceAnimatable) {
        { entranceAnimatable.value < .92f || rearEntranceAnimatable.value < .92f }
    }

    return PreparedPlaylistWall(
        covers = resolvedCovers,
        opacity = entranceAnimatable.asState(),
        rearEntrance = rearEntranceAnimatable.asState(),
        stableSlots = displayedSlots,
        suppressTileCrossfade = suppressCrossfade,
    )
}
