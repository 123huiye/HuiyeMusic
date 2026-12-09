package com.songguomusic.app.data.repository

import android.os.SystemClock
import com.songguomusic.app.data.local.MediaStoreDataSource
import com.songguomusic.app.data.model.Song
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 本地音乐仓库：同一进程内复用 MediaStore 扫描结果，避免相邻页面重复查询。 */
@Singleton
class MusicRepository @Inject constructor(
    private val mediaStoreDataSource: MediaStoreDataSource,
) {
    private data class Snapshot(val loadedAt: Long, val songs: List<Song>)

    private val loadLock = Mutex()
    @Volatile
    private var snapshot: Snapshot? = null

    suspend fun loadSongs(forceRefresh: Boolean = false, reportUnavailable: Boolean = false): List<Song> {
        val observedSnapshot = snapshot
        fun freshSnapshot(): List<Song>? = snapshot?.takeIf {
            !forceRefresh && SystemClock.elapsedRealtime() - it.loadedAt < CACHE_MAX_AGE_MS
        }?.songs

        freshSnapshot()?.let { return it }
        return loadLock.withLock {
            freshSnapshot()?.let { return@withLock it }
            if (forceRefresh) {
                snapshot?.takeIf { it !== observedSnapshot }?.songs?.let { return@withLock it }
            }
            val songs = mediaStoreDataSource.loadSongs()
            if (songs == null) {
                check(!reportUnavailable) { "暂时无法读取本地音乐" }
                return@withLock emptyList()
            }
            snapshot = Snapshot(SystemClock.elapsedRealtime(), songs)
            songs
        }
    }

    fun invalidate() {
        snapshot = null
    }

    private companion object {
        const val CACHE_MAX_AGE_MS = 60_000L
    }
}
