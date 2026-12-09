package com.songguomusic.app.ui.screens.library

import com.songguomusic.app.data.model.Album
import com.songguomusic.app.data.model.Artist
import com.songguomusic.app.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Keep MediaStore aggregation off Main, without clearing the held display during refresh. */
internal fun Flow<List<Song>?>.projectLocalLibraryAlbums(): Flow<List<Album>> =
    map { localLibraryAlbums(it.orEmpty()) }.flowOn(Dispatchers.Default)

internal fun Flow<List<Song>?>.projectLocalLibraryArtists(): Flow<List<Artist>> =
    map { localLibraryArtists(it.orEmpty()) }.flowOn(Dispatchers.Default)

// These are the original library's grouping, first-row metadata and stable sorting rules.
internal fun localLibraryAlbums(songs: List<Song>): List<Album> =
    songs.groupBy { it.albumId }
        .map { (albumId, list) ->
            Album(
                albumId = albumId,
                name = list.first().album.ifBlank { Song.UNKNOWN_ALBUM },
                artist = list.first().displayArtist,
                songCount = list.size,
            )
        }
        .sortedWith(compareBy({ it.name.lowercase() }, { it.artist.lowercase() }))

internal fun localLibraryArtists(songs: List<Song>): List<Artist> =
    songs.groupBy { it.displayArtist }
        .map { (name, list) -> Artist(name = name, songCount = list.size) }
        .sortedBy { it.name.lowercase() }

internal fun localAlbumSongs(songs: List<Song>, albumId: Long): List<Song> =
    songs.filter { it.albumId == albumId }.sortedWith(compareBy({ it.track }, { it.title }))

internal fun localArtistSongs(songs: List<Song>, artist: String): List<Song> =
    songs.filter { it.displayArtist == artist }.sortedBy { it.title }

internal fun localLibraryVisibleSongs(
    songs: List<Song>, favoriteIds: Set<Long>, favoritesOnly: Boolean,
): List<Song> = if (favoritesOnly) songs.filter { it.id in favoriteIds } else songs
