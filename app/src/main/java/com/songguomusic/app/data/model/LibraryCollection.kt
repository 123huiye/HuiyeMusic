package com.songguomusic.app.data.model

import kotlinx.serialization.Serializable

enum class LibraryCategory(val label: String) {
    RECENT("近期"), CREATED("我的"), COLLECTED("收藏"), ALBUMS("专辑"), ARTISTS("歌手"),
}

@Serializable
data class LibraryVisit(
    val key: String,
    val source: MusicSource,
    val accountId: String,
    val visitedAt: Long,
    val album: CatalogAlbum? = null,
    val artist: CatalogArtist? = null,
)

data class AccountCollectionPage(
    val albums: List<CatalogAlbum> = emptyList(),
    val artists: List<CatalogArtist> = emptyList(),
    val nextOffset: Int? = null,
)

/** Deduplicate by identity, not title; one record per account and entity. */
internal fun mergeLibraryVisit(previous: List<LibraryVisit>, visit: LibraryVisit): List<LibraryVisit> =
    (listOf(visit) + previous.filterNot {
        it.key == visit.key && it.source == visit.source && it.accountId == visit.accountId
    }).sortedByDescending { it.visitedAt }.take(300)
