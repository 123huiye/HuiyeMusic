package com.songguomusic.app.ui.screens.catalog

import androidx.compose.runtime.saveable.listSaver
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.supportsArtistCatalog
import com.songguomusic.app.data.remote.catalog.isValidCatalogReference
import com.songguomusic.app.data.remote.catalog.knownCatalogReferences
import com.songguomusic.app.ui.screens.playlist.matchesPlaylistQuery
import java.net.URLEncoder
import java.text.Collator
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** User intent already applied to the saved grid, independent of composition lifetime. */
internal data class CatalogAlbumScrollResetState(
    val query: String,
    val sort: CatalogAlbumSort,
    val sortCompletionPending: Boolean = false,
) {
    companion object {
        val Saver = listSaver<CatalogAlbumScrollResetState, Any>(
            save = { listOf(it.query, it.sort.name, it.sortCompletionPending) },
            restore = {
                CatalogAlbumScrollResetState(
                    query = it[0] as String,
                    sort = CatalogAlbumSort.valueOf(it[1] as String),
                    sortCompletionPending = it[2] as Boolean,
                )
            },
        )
    }
}

internal data class CatalogAlbumScrollResetDecision(
    val state: CatalogAlbumScrollResetState,
    val scrollToStart: Boolean,
)

/** Returning to an unchanged index must not overwrite LazyGridState's restored position. */
internal fun catalogAlbumScrollReset(
    previous: CatalogAlbumScrollResetState,
    query: String,
    sort: CatalogAlbumSort,
    loading: Boolean,
    hasMore: Boolean,
): CatalogAlbumScrollResetDecision {
    val sortChanged = previous.sort != sort
    val intentChanged = previous.query != query || sortChanged
    val pending = if (sortChanged) sort != CatalogAlbumSort.DEFAULT else previous.sortCompletionPending
    // A requested full sort can insert earlier keys. Show its beginning once it finishes,
    // while retaining a user's subsequent scroll position on future navigation returns.
    val sortFinished = pending && !loading && !hasMore
    return CatalogAlbumScrollResetDecision(
        state = CatalogAlbumScrollResetState(query, sort, pending && !sortFinished),
        scrollToStart = intentChanged || sortFinished,
    )
}

enum class CatalogAlbumSort(val label: String) {
    DEFAULT("默认顺序"), NEWEST("最新发行"), OLDEST("最早发行"), NAME("专辑名称"),
}

private val catalogAlbumDatePattern = Regex("\\d{4}(?:-\\d{2}){0,2}")

internal fun sortedCatalogAlbums(items: List<CatalogAlbum>, sort: CatalogAlbumSort): List<CatalogAlbum> {
    if (sort == CatalogAlbumSort.DEFAULT) return items
    val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE)
    val byName = Comparator<CatalogAlbum> { left, right -> collator.compare(left.name, right.name) }
        .thenBy(CatalogAlbum::stableKey)
    if (sort == CatalogAlbumSort.NAME) return items.sortedWith(byName)
    val validDates = HashMap<String, Boolean>()
    fun date(album: CatalogAlbum): String? = album.releaseDate?.takeIf { value ->
        validDates.getOrPut(value) { value.matches(catalogAlbumDatePattern) && value.take(4) != "0000" }
    }
    return items.sortedWith(Comparator { left, right ->
        val a = date(left)
        val b = date(right)
        when {
            a == null && b == null -> byName.compare(left, right)
            a == null -> 1
            b == null -> -1
            a == b -> byName.compare(left, right)
            sort == CatalogAlbumSort.NEWEST -> b.compareTo(a)
            else -> a.compareTo(b)
        }
    })
}

internal fun shouldAutoLoadCatalogPage(
    lastVisibleIndex: Int, totalItems: Int, loading: Boolean, error: String?, hasMore: Boolean,
): Boolean = totalItems > 1 && lastVisibleIndex >= 0 && lastVisibleIndex >= totalItems - 5 &&
    !loading && error == null && hasMore

internal fun filterCatalogSongs(items: List<Song>, query: String): List<Song> =
    if (query.isBlank()) items else items.filter { it.matchesPlaylistQuery(query.trim()) }

internal fun filterCatalogAlbums(items: List<CatalogAlbum>, query: String): List<CatalogAlbum> {
    val term = query.trim()
    return if (term.isBlank()) items else items.filter { album ->
        listOf(album.name, album.artistName, album.releaseDate.orEmpty())
            .any { it.contains(term, ignoreCase = true) }
    }
}

internal fun shouldContinueCatalogSearch(query: String, loading: Boolean, error: String?, hasMore: Boolean): Boolean =
    query.isNotBlank() && !loading && error == null && hasMore

internal fun catalogSearchSummary(matches: Int, unit: String, incomplete: Boolean, error: String?): String =
    "找到 $matches $unit" + when {
        error != null -> " · 尚未检索完，请重试"
        incomplete -> " · 正在检索后续内容…"
        else -> ""
    }

/** The argument is a small, restorable identity, never an in-memory object or display-name lookup. */
object CatalogRoutes {
    const val SONG_PATTERN = "catalog_song?request={request}&x={x}&y={y}"
    const val ARTIST_PATTERN = "catalog_artist?ref={ref}"
    const val ALBUM_PATTERN = "catalog_album?ref={ref}"
    private val json = Json { ignoreUnknownKeys = true }
    fun song(song: Song, album: Boolean, x: Float = .5f, y: Float = 1f, selectedArtist: CatalogArtist? = null): String {
        require(selectedArtist == null || (!album && selectedArtist.source == song.source && selectedArtist.isValidCatalogReference()))
        // Only catalog identity/metadata belongs in a restorable route, never stream URLs or account data.
        val compact = song.copy(title = song.title.take(240), artist = song.artist.take(240), album = song.album.take(240),
            path = null, remoteStreamUrl = null, externalPlaybackUri = null,
            remoteArtworkUrl = song.remoteArtworkUrl?.take(2048),
            platformData = song.platformData.filterKeys { it in setOf("songmid", "songid", "album_mid", "album_id", "album_audio_id", "catalog_artists_complete") },
            catalogArtists = song.catalogArtists.take(12).map { it.compact() })
        return "catalog_song?request=${encode(json.encodeToString(CatalogSongRequest(compact, album, selectedArtist?.compact())))}&x=${x.coerceIn(0f, 1f)}&y=${y.coerceIn(0f, 1f)}"
    }
    fun decodeSong(request: String?): CatalogSongRequest? = request?.takeIf { it.length <= 40_000 }?.let {
        runCatching { json.decodeFromString<CatalogSongRequest>(it) }.getOrNull()?.takeIf { value ->
            value.song.source.supportsArtistCatalog && (value.selectedArtist == null ||
                (!value.album && value.selectedArtist.source == value.song.source && value.selectedArtist.isValidCatalogReference()))
        }
    }

    fun artist(artist: CatalogArtist): String = "catalog_artist?ref=${encode(json.encodeToString(artist.compact()))}"
    fun album(album: CatalogAlbum): String = "catalog_album?ref=${encode(json.encodeToString(album.copy(
        name = album.name.take(240), artistName = album.artistName.take(240),
        artworkUrl = album.artworkUrl?.take(2048), artists = album.artists.take(12).map { it.compact() },
    )))}"

    // Navigation already decoded the query argument. Decoding it twice corrupts names containing %.
    fun decodeArtist(ref: String?): CatalogArtist? = ref?.takeIf { it.length <= 40_000 }?.let {
        runCatching { json.decodeFromString<CatalogArtist>(it) }.getOrNull()?.takeIf { it.isValidCatalogReference() }
    }
    fun decodeAlbum(ref: String?): CatalogAlbum? = ref?.takeIf { it.length <= 40_000 }?.let {
        runCatching { json.decodeFromString<CatalogAlbum>(it) }.getOrNull()?.takeIf { it.isValidCatalogReference() }
    }

    internal fun destinationKey(pattern: String?, argument: String?): String? = when (pattern) {
        ARTIST_PATTERN -> decodeArtist(argument)?.stableKey
        ALBUM_PATTERN -> decodeAlbum(argument)?.stableKey
        SONG_PATTERN -> decodeSong(argument)?.let {
            songDestinationKey(it.song, it.album, it.selectedArtist)
        }
        else -> null
    }

    internal fun songDestinationKey(song: Song, album: Boolean, selectedArtist: CatalogArtist?): String? =
        if (album) song.knownCatalogReferences().album?.stableKey else selectedArtist?.stableKey

    /** Rebuild the matching argument values for a pop to one specific back-stack entry. */
    internal fun entryRoute(pattern: String?, argument: String?, x: Float = .5f, y: Float = 1f): String? {
        val encoded = encode(argument ?: return null)
        return when (pattern) {
            ARTIST_PATTERN -> "catalog_artist?ref=$encoded"
            ALBUM_PATTERN -> "catalog_album?ref=$encoded"
            SONG_PATTERN -> "catalog_song?request=$encoded&x=$x&y=$y"
            else -> null
        }
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    private fun CatalogArtist.compact() = copy(name = name.take(240), artworkUrl = artworkUrl?.take(2048), aliases = emptyList())
}

@Serializable
data class CatalogSongRequest(val song: Song, val album: Boolean, val selectedArtist: CatalogArtist? = null)
