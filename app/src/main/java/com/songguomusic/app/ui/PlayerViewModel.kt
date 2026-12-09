package com.songguomusic.app.ui

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.AccountWriteTarget
import com.songguomusic.app.data.model.accountWriteTarget
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.util.loadArtworkStageTint
import com.songguomusic.app.util.LastArtworkTint
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.flow.onEach
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** AppRoot 层使用的播放状态载体（MiniPlayer 等） */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val controller: PlayerController,
    private val playlistRepository: PlaylistRepository,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val musicPlugins: MusicPluginRepository,
    private val lyricsRepository: LyricsRepository,
    settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val song = controller.currentSong
    val sessionMetadataReady = controller.sessionMetadataReady
    val isPlaying = controller.isPlaying
    internal val miniPlayPauseShowsPause = controller.miniPlayPauseShowsPause
    val positionMs = controller.positionMs
    val durationMs = controller.durationMs
    val queue = controller.queue
    internal val playbackPrefetchNeighbors = controller.playbackPrefetchNeighbors
    internal val neighborPrefetchCount = settingsRepository.neighborPrefetchCount
    internal suspend fun prefetchNeighborAudio(song: Song): Boolean = controller.prefetchNeighborAudio(song)
    internal suspend fun prefetchNeighborLyrics(song: Song) {
        try {
            lyricsRepository.loadLyrics(
                song,
                includeWordTimings = true,
                preferNativeWordLines = true,
                recordReadFailure = false,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Best-effort warming must leave the current song and the other lanes alone.
        }
    }
    val playbackQualityPreferences = controller.playbackQualityPreferences
    val qualitySwitching = controller.qualitySwitching

    // The ordinary player and its queue use one local-favorites observer; online sources keep
    // their separate account-owned identities. This does not change the immersive ViewModel.
    private val localFavoriteIds = playlistRepository.favoriteIdsForUi
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)

    val isFavorite: StateFlow<Boolean> =
        combine(controller.currentSong, localFavoriteIds, neteaseAccountRepository.likedSongIds, platformAccountRepository.likedKeys) { song, local, remote, platform ->
            song != null && when (song.source) {
                MusicSource.LOCAL -> song.id in local
                MusicSource.NETEASE -> song.id in remote
                else -> song.stableKey in platform
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val favoriteKeys: StateFlow<Set<String>> = combine(localFavoriteIds, neteaseAccountRepository.likedSongIds, platformAccountRepository.likedKeys, controller.queue) { local, remote, platform, queue ->
        queue.asSequence()
            .filter { song ->
                when (song.source) {
                    MusicSource.LOCAL -> song.id in local
                    MusicSource.NETEASE -> song.id in remote
                    else -> song.stableKey in platform
                }
            }
            .map { it.stableKey }
            .toSet()
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())

    init {
        viewModelScope.launch {
            neteaseAccountRepository.session.map { it?.profile?.userId }.distinctUntilChanged().collectLatest { account ->
                neteaseAccountRepository.restoreLikedSongs()
                if (account != null) runCatching { neteaseAccountRepository.refreshLikedSongs() }
            }
        }
        listOf(MusicSource.QQ, MusicSource.KUGOU).forEach { source ->
            viewModelScope.launch {
                platformAccountRepository.session(source).map { it?.takeIf { it.loggedIn }?.userId }
                    .distinctUntilChanged().collectLatest { platformAccountRepository.restoreLiked(source) }
            }
        }
        viewModelScope.launch {
            controller.currentSong.distinctUntilChanged { previous, next -> previous?.stableKey == next?.stableKey }
                .flatMapLatest { current ->
                    if (current?.source == MusicSource.PLUGIN) musicPlugins.accountChanges
                        .filter { it == current.pluginId }.map { current }.onStart { emit(current) }
                    else flowOf(current)
                }
                .collectLatest { current ->
                if (current != null && current.source.accountWriteTarget == AccountWriteTarget.SOURCE_ACCOUNT) {
                    platformAccountRepository.restoreLiked(current.source)
                    // Fast skipping should not launch a cloud-favourite lookup for every transient
                    // queue item. Cached hearts are already visible while verification waits.
                    delay(700)
                    runCatching { platformAccountRepository.refreshLiked(current) }
                }
            }
        }
    }

    /** 当前歌曲封面主色系（播放条取色用） */
    private val lastArtworkTint = LastArtworkTint(context)
    val paletteColors: StateFlow<List<Color>> = controller.currentSong
        .map { it?.albumArtUri }
        .distinctUntilChanged()
        .mapLatest { artwork -> if (artwork == null) emptyList() else loadPalette(artwork) }
        // Missing metadata / a failed request must not flash the fallback hue between tracks.
        .filter { it.isNotEmpty() }
        .onEach { colors -> withContext(Dispatchers.IO) { lastArtworkTint.save(colors.first().toArgb()) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly,
            lastArtworkTint.read()?.let { listOf(Color(it)) } ?: emptyList())

    fun togglePlay() = controller.togglePlay()
    internal fun toggleMiniPlayback() = controller.toggleMiniPlayback()
    fun next() = controller.next()
    fun previous() = controller.previous()
    fun playAt(index: Int) = controller.playAt(index)
    fun removeAt(index: Int) = controller.removeAt(index)
    fun moveAt(fromIndex: Int, toIndex: Int) = controller.moveItem(fromIndex, toIndex)

    fun changePlaybackQuality(source: MusicSource, quality: PlaybackQuality) {
        viewModelScope.launch {
            controller.changePlaybackQuality(source, quality)
        }
    }

    /** 队列行上的播放/暂停：当前曲且在播 → 暂停；否则跳到该曲播放 */
    fun togglePlayAt(index: Int) {
        val songAt = controller.queue.value.getOrNull(index) ?: return
        val isCurrent = controller.currentSong.value?.stableKey == songAt.stableKey
        if (isCurrent && controller.isPlaying.value) {
            controller.togglePlay()
        } else {
            controller.playAt(index)
        }
    }

    fun toggleFavorite() {
        val current = controller.currentSong.value ?: return
        toggleFavorite(current)
    }

    fun toggleFavorite(songId: Long) {
        val song = controller.queue.value.firstOrNull { it.id == songId } ?: return
        toggleFavorite(song)
    }

    fun toggleFavorite(song: Song) {
        toggleFavorite(song, platformAccountRepository.pluginSongAccountOwner(song))
    }

    private fun toggleFavorite(song: Song, pluginOwner: String?) {
        if (song.source == MusicSource.PLUGIN && pluginOwner == null) {
            AppNoticeCenter.post("请先启用这首歌曲对应的音源", failure = true)
            return
        }
        val songId = song.id
        val sourceName = song.favoriteSourceName()
        viewModelScope.launch {
            if (!controller.sessionMetadataReady.value) controller.sessionMetadataReady.first { it }
            runCatching {
                when (song.source.accountWriteTarget) {
                    AccountWriteTarget.LOCAL_DATABASE -> {
                        playlistRepository.toggleFavorite(songId)
                        "本地红心已更新"
                    }
                    AccountWriteTarget.NETEASE_ACCOUNT -> {
                        val liked = songId in neteaseAccountRepository.likedSongIds.value
                        check(neteaseAccountRepository.setSongLikedConfirmed(songId, !liked, song))
                        favoriteResult(sourceName, !liked)
                    }
                    AccountWriteTarget.SOURCE_ACCOUNT -> {
                        val liked = song.stableKey in platformAccountRepository.likedKeys.value
                        val updated = platformAccountRepository.toggleLiked(song, liked, expectedOwner = pluginOwner)
                        favoriteResult(sourceName, updated)
                    }
                }
            }.onSuccess { AppNoticeCenter.post(it) }
                .onFailure { AppNoticeCenter.postFailure("${sourceName}收藏操作未完成", it) }
        }
    }

    private suspend fun loadPalette(artwork: android.net.Uri): List<Color> = withContext(Dispatchers.IO) {
        try {
            val tint = loadArtworkStageTint(context, artwork) ?: return@withContext emptyList()
            listOf(Color(tint))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

}

internal fun Song.favoriteSourceName(): String =
    if (source == MusicSource.PLUGIN) platformData["pluginName"] ?: pluginId ?: source.displayName
    else source.displayName

internal fun favoriteResult(sourceName: String, liked: Boolean): String =
    if (liked) "已添加到${sourceName}红心" else "已从${sourceName}红心移除"
