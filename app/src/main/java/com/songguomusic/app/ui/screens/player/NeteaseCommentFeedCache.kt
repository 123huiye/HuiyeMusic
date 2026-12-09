package com.songguomusic.app.ui.screens.player

import com.songguomusic.app.data.remote.NeteaseCommentSort

/**
 * In-memory cache for the three comment orders of the currently opened song.
 *
 * Loading/posting/reply-sheet state is deliberately transient. A cached feed only owns the stable
 * list and its pagination cursor, so switching tabs can restore immediately without sharing one
 * sort's loading job or expanded reply floor with another sort.
 */
internal class NeteaseCommentFeedCache {
    private var songKey: String? = null
    private val feeds = mutableMapOf<NeteaseCommentSort, NeteaseCommentsUiState>()

    /** Returns true when changing songs cleared the previous song's feeds. */
    fun prepareSong(targetSongKey: String): Boolean {
        if (songKey == targetSongKey) return false
        songKey = targetSongKey
        feeds.clear()
        return true
    }

    fun store(state: NeteaseCommentsUiState) {
        val stateSongKey = state.songKey ?: return
        if (state.pageNumber <= 0 || state.initialLoading) return
        prepareSong(stateSongKey)
        feeds[state.sort] = state.asStableCommentFeed()
    }

    fun restore(
        targetSongKey: String,
        sort: NeteaseCommentSort,
        transientSource: NeteaseCommentsUiState,
    ): NeteaseCommentsUiState? {
        if (songKey != targetSongKey) return null
        return feeds[sort]?.copy(
            initialLoading = false,
            loadingMore = false,
            posting = transientSource.posting,
            errorMessage = null,
            replyThreads = emptyMap(),
            postedRevision = transientSource.postedRevision,
        )
    }

    fun updateFeeds(
        targetSongKey: String,
        transform: (NeteaseCommentsUiState) -> NeteaseCommentsUiState,
    ) {
        if (songKey != targetSongKey) return
        feeds.keys.toList().forEach { sort ->
            feeds[sort] = transform(feeds.getValue(sort)).asStableCommentFeed()
        }
    }

    fun invalidate(targetSongKey: String, sort: NeteaseCommentSort) {
        if (songKey == targetSongKey) feeds.remove(sort)
    }

    internal fun hasFeed(targetSongKey: String, sort: NeteaseCommentSort): Boolean =
        songKey == targetSongKey && feeds.containsKey(sort)
}

internal fun NeteaseCommentsUiState.asStableCommentFeed(): NeteaseCommentsUiState = copy(
    initialLoading = false,
    loadingMore = false,
    posting = false,
    errorMessage = null,
    replyThreads = emptyMap(),
)
