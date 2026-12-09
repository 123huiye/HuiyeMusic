package com.songguomusic.app.ui.screens.library

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.model.Album
import com.songguomusic.app.data.model.Artist
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.util.hasAudioPermission
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository,
    private val playerController: PlayerController,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    /** null = 尚未加载（等待权限） */
    private val _songs = MutableStateFlow<List<Song>?>(null)
    val songs: StateFlow<List<Song>?> = _songs

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    val albums: StateFlow<List<Album>> = _songs
        .projectLocalLibraryAlbums()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val artists: StateFlow<List<Artist>> = _songs
        .projectLocalLibraryArtists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val favoriteIds: StateFlow<Set<Long>> = playlistRepository.favoriteIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())

    val playlists: StateFlow<List<PlaylistEntity>> = playlistRepository.playlists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    init {
        if (hasAudioPermission(context)) loadInitial()
    }

    private fun loadInitial() {
        viewModelScope.launch {
            _loading.value = true
            _songs.value = musicRepository.loadSongs()
            _loading.value = false
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _loading.value = true
            _songs.value = musicRepository.loadSongs(forceRefresh = true)
            _loading.value = false
        }
    }

    fun onPermissionResult(granted: Boolean) {
        if (granted) refresh() else _songs.value = emptyList()
    }

    fun play(songs: List<Song>, startIndex: Int, source: String = "音乐库") {
        playerController.playQueue(songs, startIndex, source = source)
    }

    fun toggleFavorite(songId: Long) {
        viewModelScope.launch { playlistRepository.toggleFavorite(songId) }
    }

    fun addToPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch { playlistRepository.addSongToPlaylist(playlistId, songId) }
    }

    fun createAndAdd(name: String, songId: Long) {
        viewModelScope.launch {
            val id = playlistRepository.createPlaylist(name)
            playlistRepository.addSongToPlaylist(id, songId)
        }
    }
}
