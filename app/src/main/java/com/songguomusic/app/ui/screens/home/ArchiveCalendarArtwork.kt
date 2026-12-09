package com.songguomusic.app.ui.screens.home

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.ArtworkFallbackImage
import kotlin.math.roundToInt

internal data class ArchiveCalendarArtworkKey(
    val accountScopeKey: String,
    val trackKey: String,
    val coverUri: String?,
    val decode: Int,
)

internal fun calendarArtworkKey(reference: MusicArchiveTrackReference, decodeSide: Float) =
    ArchiveCalendarArtworkKey(reference.accountScopeKey, reference.trackKey, reference.metadata.coverUri,
        decodeSide.roundToInt().coerceAtLeast(1))

/** Calendar-only successful pixels survive changes between wall, flow and native page owners. */
@Stable
internal class ArchiveCalendarArtworkStore(private val maxReady: Int = 256) {
    private val painters = mutableStateMapOf<ArchiveCalendarArtworkKey, Painter>()
    private val failed = mutableStateMapOf<ArchiveCalendarArtworkKey, Boolean>()
    private val pins = mutableMapOf<ArchiveCalendarArtworkKey, Int>()
    private val recency = LinkedHashSet<ArchiveCalendarArtworkKey>()

    // A frame may read readiness without mutating access order or any snapshot state.
    fun ready(key: ArchiveCalendarArtworkKey): Painter? = painters[key]

    fun isSettled(key: ArchiveCalendarArtworkKey): Boolean = painters[key] != null || failed[key] == true

    fun retain(key: ArchiveCalendarArtworkKey, painter: Painter) {
        failed.remove(key)
        painters[key] = painter
        touch(key)
        trim()
    }

    fun settle(key: ArchiveCalendarArtworkKey) {
        if (painters[key] == null) {
            failed[key] = true
            touch(key)
            trim()
        }
    }

    fun pin(key: ArchiveCalendarArtworkKey) {
        pins[key] = (pins[key] ?: 0) + 1
        if (painters.containsKey(key) || failed[key] == true) touch(key)
    }

    fun release(key: ArchiveCalendarArtworkKey) {
        val remaining = (pins[key] ?: 0) - 1
        if (remaining > 0) pins[key] = remaining else pins.remove(key)
        trim()
    }

    private fun touch(key: ArchiveCalendarArtworkKey) {
        recency.remove(key)
        recency.add(key)
    }

    private fun trim() {
        val limit = maxReady.coerceAtLeast(0)
        if (painters.size + failed.size <= limit) return
        val iterator = recency.iterator()
        while (painters.size + failed.size > limit && iterator.hasNext()) {
            val key = iterator.next()
            if ((pins[key] ?: 0) > 0) continue
            iterator.remove()
            painters.remove(key)
            failed.remove(key)
        }
        // More live consumers than the budget may temporarily exceed it. A release retries
        // eviction; a visible image is never discarded to satisfy the idle-cache limit.
    }
}

internal val LocalArchiveCalendarArtwork = staticCompositionLocalOf<ArchiveCalendarArtworkStore?> { null }

@Composable
internal fun ArchiveCalendarArtwork(
    reference: MusicArchiveTrackReference,
    decodeSide: Float,
    modifier: Modifier,
    cornerRadius: Dp = 0.dp,
) {
    val store = LocalArchiveCalendarArtwork.current
    val key = remember(reference.accountScopeKey, reference.trackKey, reference.metadata.coverUri, decodeSide) {
        calendarArtworkKey(reference, decodeSide)
    }
    val uri = remember(reference.metadata.coverUri) { reference.metadata.coverUri?.let(Uri::parse) }
    DisposableEffect(store, key) {
        store?.pin(key)
        onDispose { store?.release(key) }
    }
    val painter = store?.ready(key)
    if (painter != null) {
        Box(modifier.clip(RoundedCornerShape(cornerRadius))) {
            ArtworkFallbackImage(reference.trackKey, Modifier.fillMaxSize())
            Image(painter = painter, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize())
        }
    } else {
        ArtworkImage(uri, modifier, cornerRadius = cornerRadius, fallbackSeed = reference.trackKey,
            onLoadSettled = store?.let { pool -> { pool.settle(key) } },
            onSuccessfulPainter = store?.let { pool -> { _: Uri, loaded: Painter -> pool.retain(key, loaded) } })
    }
}
