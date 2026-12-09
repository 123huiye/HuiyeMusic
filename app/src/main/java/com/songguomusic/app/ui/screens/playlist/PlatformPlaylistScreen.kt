package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.ui.motion.contentArrival
import com.songguomusic.app.ui.motion.LocalSongPlayerOrigins

import androidx.compose.foundation.layout.only

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltViewModel
class PlatformPlaylistViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    savedStateHandle: SavedStateHandle,
    private val accountRepository: PlatformAccountRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {
    private val source = MusicSource.valueOf(checkNotNull(savedStateHandle["source"]))
    private val playlistId: String = checkNotNull(savedStateHandle["playlistId"])
    private var loadRequest = 0L
    val selectionKey: String = "${source.name}:$playlistId"

    private val initialCached = accountRepository.peekCachedPlaylistSongs(source, playlistId)
    val playlist = MutableStateFlow<PlatformPlaylist?>(initialCached?.first ?: accountRepository.cachedPlaylist(source, playlistId))
    val songs = MutableStateFlow<List<Song>>(initialCached?.second.orEmpty())
    val loading = MutableStateFlow(initialCached == null)
    val refreshing = MutableStateFlow(false)
    val resolvingIndex = MutableStateFlow<Int?>(null)
    val notice = MutableStateFlow<String?>(null)
    val loadError = MutableStateFlow<String?>(null)
    val likedKeys = accountRepository.likedKeys
    val writablePlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    val playlistsLoading = MutableStateFlow(false)
    val deletingPlaylist = MutableStateFlow(false)
    val batchBusy = MutableStateFlow(false)
    val accountOwner = MutableStateFlow<String?>(null)
    val accountAvatarUrl = accountRepository.playlistSession(source, playlistId)
        .map { it?.takeIf { account -> account.loggedIn }?.avatarUrl.orEmpty() }
        .distinctUntilChanged()

    init {
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordPlaylist(source, playlistId) }
        playlist.value = accountRepository.cachedPlaylist(source, playlistId)
        viewModelScope.launch {
            var previousAccount: String? = null
            var observedAccount = false
            accountRepository.observePlaylistSongs(source, playlistId).collectLatest { snapshot ->
                accountOwner.value = snapshot.accountId
                if (observedAccount && snapshot.accountId != previousAccount) {
                    ++loadRequest
                    loading.value = false
                    refreshing.value = false
                    songs.value = emptyList()
                    playlist.value = null
                    writablePlaylists.value = emptyList()
                    if (snapshot.accountId != null) load(forceRefresh = true, refreshMetadata = true)
                }
                previousAccount = snapshot.accountId
                observedAccount = true
                snapshot.value?.let { cached ->
                    playlist.value = cached.first
                    songs.value = cached.second
                }
            }
        }
        load()
        viewModelScope.launch {
            accountRepository.playlistMutations.collectLatest { mutation ->
                if (mutation.source == source && mutation.playlistId == playlistId && !batchBusy.value) load()
            }
        }
    }

    internal fun refresh() {
        if (loading.value || batchBusy.value || deletingPlaylist.value || resolvingIndex.value != null) return
        load(forceRefresh = true, refreshMetadata = true, userRefresh = true)
    }

    fun load(forceRefresh: Boolean = false, refreshMetadata: Boolean = false, userRefresh: Boolean = false) {
        val request = ++loadRequest
        if (songs.value.isEmpty() || forceRefresh) loading.value = true
        refreshing.value = userRefresh
        loadError.value = null
        viewModelScope.launch {
            val requestedAccount = accountScopeFor()
            try {
                val resolvedMeta = accountRepository.playlistMetadata(source, playlistId, refreshMetadata)
                accountRepository.loadPlaylistSongs(resolvedMeta, forceRefresh)
                // observePlaylistSongs owns presentation, including a newer background result.
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == loadRequest && accountScopeFor() == requestedAccount) {
                    val message = playlistLoadErrorMessage(error, source.displayName)
                    loadError.value = message
                    notice.value = message
                    if (userRefresh) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (request == loadRequest) {
                    loading.value = false
                    refreshing.value = false
                }
            }
        }
    }

    private suspend fun accountScopeFor(target: PlatformPlaylist? = null): String? =
        accountRepository.playlistAccountOwner(target?.source ?: source, target?.id ?: playlistId).first()

    fun playAll(shuffle: Boolean? = null, onStarted: () -> Unit) {
        val index = collectionPlaybackStartIndex(songs.value.size, playerController.playMode.value, shuffle) ?: return
        play(index, shuffle, onStarted)
    }

    fun play(index: Int, shuffle: Boolean? = null, onStarted: () -> Unit) {
        if (resolvingIndex.value != null || batchBusy.value) return
        val song = songs.value.getOrNull(index) ?: return
        song.platformData["unplayable_reason"]?.let {
            notice.value = it
            return
        }
        val owner = accountOwner.value
        val snapshot = songs.value
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        viewModelScope.launch {
            resolvingIndex.value = index
            try {
                if (accountScopeFor() != owner) return@launch
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                val playable = resolution.song
                if (accountScopeFor() != owner || songs.value.getOrNull(index)?.stableKey != song.stableKey ||
                    !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                if (playable == null) {
                    notice.value = resolution.message ?: "当前账号暂不支持播放这首歌"
                    return@launch
                }
                val sourceLabel = playlist.value?.name ?: source.displayName
                playerController.playOnlineQueue(
                    songs = snapshot,
                    startIndex = index,
                    playableCurrent = playable,
                    source = sourceLabel,
                    playlistKey = "${source.name}:$playlistId",
                    playlistArtworkUrl = playlist.value?.artworkUrl,
                    shuffle = shuffle,
                )
                resolution.message?.let { notice.value = it }
                onStarted()
            } finally {
                resolvingIndex.value = null
            }
        }
    }

    fun playNext(song: Song) {
        if (batchBusy.value) return
        val index = songs.value.indexOf(song).takeIf { it >= 0 }
        val owner = accountOwner.value
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        viewModelScope.launch {
            resolvingIndex.value = index
            try {
                if (accountScopeFor() != owner || songs.value.none { it.stableKey == song.stableKey }) return@launch
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                if (accountScopeFor() != owner || songs.value.none { it.stableKey == song.stableKey } ||
                    !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                resolution.song?.let {
                    playerController.playNext(it)
                    notice.value = "《${song.title}》已设为下一首"
                } ?: run { notice.value = resolution.message ?: "当前歌曲暂时无法播放" }
            } finally {
                resolvingIndex.value = null
            }
        }
    }

    fun remove(selected: Song, owner: String?) {
        if (owner != accountOwner.value || batchBusy.value ||
            resolvingIndex.value != null || deletingPlaylist.value) return
        val target = playlist.value?.takeIf { it.canBatchRemoveSongs() && !it.favorite } ?: return
        val previousSongs = songs.value
        // The row menu commits after its exit animation, by which time the list may have refreshed.
        val index = previousSongs.indexOfFirst { it.stableKey == selected.stableKey }
        val song = previousSongs.getOrNull(index) ?: return
        val remaining = previousSongs.filterIndexed { row, _ -> row != index }
        val optimisticPlaylist = target.copy(trackCount = remaining.size)
        resolvingIndex.value = index
        songs.value = remaining
        playlist.value = optimisticPlaylist
        viewModelScope.launch {
            try {
                check(accountScopeFor(target) == owner) { "音乐账号已切换，请重试" }
                accountRepository.removeFromPlaylist(target, song, owner)
                if (accountScopeFor(target) == owner) {
                    notice.value = if (source == MusicSource.PLUGIN) "已从《${target.name}》移除，歌单已刷新"
                        else "已从${source.displayName}云端移除，歌单已自动刷新"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (accountScopeFor(target) == owner) {
                    if (songs.value == remaining && playlist.value == optimisticPlaylist) {
                        songs.value = previousSongs
                        playlist.value = target
                    }
                    notice.value = error.message ?: "移除歌曲失败"
                }
            } finally {
                resolvingIndex.value = null
            }
        }
    }

    fun toggleFavorite(song: Song) {
        if (batchBusy.value) return
        val key = song.stableKey
        val currentlyLiked = playlist.value?.favorite == true || key in likedKeys.value
        val previousSongs = songs.value
        val previousPlaylist = playlist.value
        val owner = accountOwner.value
        val sourceName = song.platformData["pluginName"] ?: song.source.displayName
        val favoriteName = if (song.source == MusicSource.PLUGIN) "${sourceName}喜欢的音乐" else "${sourceName}我喜欢"
        val confirmation = if (song.source == MusicSource.PLUGIN) "" else "，云端已确认"
        if (currentlyLiked && previousPlaylist?.favorite == true) {
            songs.value = previousSongs.filterNot { it.stableKey == song.stableKey }
            playlist.value = previousPlaylist.copy(trackCount = songs.value.size)
        }
        viewModelScope.launch {
            resolvingIndex.value = songs.value.indexOf(song).takeIf { it >= 0 }
            val expectedOwner = owner.takeIf { source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.PLUGIN) }
            runCatching {
                check(accountScopeFor() == owner) { "音乐账号已切换，请重试" }
                accountRepository.toggleLiked(song, currentlyLiked, expectedOwner)
            }
                .onSuccess { liked ->
                    notice.value = if (liked) {
                        "已添加到$favoriteName$confirmation"
                    } else {
                        "已从${favoriteName}移除$confirmation"
                    }
                    AppNoticeCenter.post(if (liked) "已添加到$favoriteName" else "已从${favoriteName}移除")
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    if (accountScopeFor() != owner) return@onFailure
                    songs.value = previousSongs
                    playlist.value = previousPlaylist
                    notice.value = it.message ?: "${sourceName}红心操作失败"
                    AppNoticeCenter.post("${sourceName}红心操作未完成", failure = true)
                }
            resolvingIndex.value = null
        }
    }

    fun loadWritablePlaylists() {
        viewModelScope.launch {
            val requestedAccount = accountScopeFor()
            playlistsLoading.value = true
            try {
                val pluginId = playlist.value?.platformData?.get("pluginId")
                val targets = accountRepository.loadPlaylists(source, pluginId = pluginId).filter { target ->
                    target.writable && (source != MusicSource.PLUGIN || target.platformData["pluginId"] == pluginId)
                }
                if (accountScopeFor() == requestedAccount) {
                    writablePlaylists.value = targets
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (accountScopeFor() == requestedAccount) {
                    notice.value = error.message ?: "${source.displayName}歌单加载失败"
                }
            } finally {
                playlistsLoading.value = false
            }
        }
    }

    fun addToPlaylist(target: PlatformPlaylist, song: Song) {
        if (batchBusy.value) return
        if (!target.matchesSource(song)) {
            notice.value = "歌曲来源与目标歌单不一致"
            return
        }
        val owner = accountOwner.value
        viewModelScope.launch {
            val index = songs.value.indexOf(song).takeIf { it >= 0 }
            resolvingIndex.value = index
            val expectedOwner = owner.takeIf { target.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.PLUGIN) }
            runCatching {
                check(accountScopeFor(target) == owner) { "音乐账号已切换，请重试" }
                accountRepository.addToPlaylist(target, song, expectedOwner)
            }
                .onSuccess {
                    notice.value = "已收藏到《${target.name}》"
                    AppNoticeCenter.post("已加入《${target.name}》")
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    notice.value = it.message ?: "收藏到歌单失败"
                    AppNoticeCenter.post("未能加入《${target.name}》", failure = true)
                }
            resolvingIndex.value = null
        }
    }

    fun playNextBatch(selected: List<Song>, onCompleted: () -> Unit) {
        if (batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        val tracks = selected.toList().distinctBy(Song::stableKey)
        if (tracks.isEmpty()) return
        val owner = accountOwner.value
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        batchBusy.value = true
        viewModelScope.launch {
            val readySongs = mutableListOf<Song>()
            var accountChanged = false
            try {
                // Resolve in playlist order and commit only after the whole preparation remains valid.
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    if (accountScopeFor() != owner) {
                        accountChanged = true
                        break
                    }
                    try {
                        val playable = remoteMusicRepository.resolvePlayback(song).song ?: continue
                        if (accountScopeFor() != owner) {
                            accountChanged = true
                            break
                        }
                        readySongs += playable
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Other selected songs can still be resolved legitimately.
                    }
                }
                currentCoroutineContext().ensureActive()
                if (accountChanged || accountScopeFor() != owner || !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) {
                    notice.value = "播放状态或账号已变化，未修改播放队列"
                    return@launch
                }
                if (readySongs.isEmpty()) {
                    notice.value = "所选歌曲暂时无法播放，未修改播放队列"
                    return@launch
                }
                playerController.playNextBatch(readySongs.toList())
                notice.value = if (readySongs.size == tracks.size) {
                    "已将 ${readySongs.size} 首歌曲按原顺序设为下一首"
                } else {
                    "已加入下一首 ${readySongs.size}/${tracks.size} 首，其余歌曲暂时无法播放"
                }
                if (readySongs.size == tracks.size) onCompleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice.value = "加入下一首未完成，请查看播放队列"
            } finally {
                batchBusy.value = false
            }
        }
    }

    fun addBatchToPlaylist(target: PlatformPlaylist, selected: List<Song>, onCompleted: () -> Unit) {
        mutateBatch(target, selected, removing = false, onCompleted = onCompleted)
    }

    fun removeBatch(target: PlatformPlaylist, selected: List<Song>, onCompleted: () -> Unit) {
        mutateBatch(target, selected, removing = true, onCompleted = onCompleted)
    }

    private fun mutateBatch(
        target: PlatformPlaylist,
        selected: List<Song>,
        removing: Boolean,
        onCompleted: () -> Unit,
    ) {
        if (batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        val tracks = selected.toList().distinctBy(Song::stableKey)
        if (tracks.isEmpty()) return
        if ((!removing && !target.writable) || target.source != source || tracks.any { !target.matchesSource(it) } ||
            (removing && (!target.canBatchRemoveSongs() || target.id != playlistId))) {
            notice.value = "当前歌单不支持这项批量操作"
            return
        }
        val owner = accountOwner.value
        batchBusy.value = true
        viewModelScope.launch {
            var completed = 0
            var accountChanged = false
            try {
                if (owner.isNullOrBlank()) {
                    notice.value = "请先登录${target.source.displayName}账号"
                    return@launch
                }
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    if (accountScopeFor(target) != owner) {
                        accountChanged = true
                        break
                    }
                    try {
                        // Captured songs retain stable identity even as cache updates remove rows.
                        if (removing) accountRepository.removeFromPlaylist(target, song, expectedOwner = owner)
                        else accountRepository.addToPlaylist(target, song, expectedOwner = owner)
                        currentCoroutineContext().ensureActive()
                        if (accountScopeFor(target) != owner) {
                            accountChanged = true
                            break
                        }
                        completed++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Count only acknowledged operations; do not turn partial success into success.
                    }
                }
                currentCoroutineContext().ensureActive()
                accountChanged = accountChanged || accountScopeFor(target) != owner
                val action = if (removing && target.favorite) "取消收藏" else if (removing) "移除" else "收藏"
                val confirmation = if (target.source == MusicSource.PLUGIN) "" else "，云端已确认"
                notice.value = if (completed == tracks.size && !accountChanged) {
                    if (removing && target.favorite) "已取消收藏 $completed 首歌曲$confirmation"
                    else if (removing) "已从《${target.name}》移除 $completed 首歌曲$confirmation"
                    else "已收藏 $completed 首歌曲到《${target.name}》$confirmation"
                } else {
                    "已$action $completed/${tracks.size} 首，其余 ${tracks.size - completed} 首未完成" +
                        if (accountChanged) "，账号已切换，已停止操作" else "，请确认账号与歌单权限"
                }
                if (completed == tracks.size && !accountChanged) onCompleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice.value = "批量操作未完成，已确认 $completed/${tracks.size} 首"
            } finally {
                batchBusy.value = false
                if (completed > 0 && !accountChanged) load(forceRefresh = true)
            }
        }
    }

    fun clearNotice() { notice.value = null }

    fun deletePlaylist(onDeleted: () -> Unit) {
        if (deletingPlaylist.value || batchBusy.value) return
        val target = playlist.value ?: run {
            notice.value = "该平台歌单不可删除"
            return
        }
        if (!canDeletePlatformPlaylist(
                source = target.source,
                playlistId = target.id,
                platformData = target.platformData,
                owned = target.owned,
                writable = target.writable,
                favorite = target.favorite,
            )
        ) {
            notice.value = "该平台歌单不可删除"
            return
        }
        deletingPlaylist.value = true
        val owner = accountOwner.value
        viewModelScope.launch {
            val result = runCatching {
                check(accountScopeFor(target) == owner) { "音乐账号已切换，请重试" }
                accountRepository.deletePlaylist(target.source, target.id, expectedOwner = owner)
            }
            deletingPlaylist.value = false
            result
                .onSuccess { onDeleted() }
                .onFailure { error -> notice.value = error.message ?: "删除${target.source.displayName}歌单失败" }
        }
    }
}

@Composable
fun PlatformPlaylistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: PlatformPlaylistViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val backdropOwner by viewModel.accountOwner.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val songArrival = Modifier.contentArrival(viewModel, hasContent = songs.isNotEmpty(), loading = loading && !refreshing)
    val loadError by viewModel.loadError.collectAsStateWithLifecycle()
    val resolvingIndexState = viewModel.resolvingIndex.collectAsStateWithLifecycle()
    val likedKeysState = viewModel.likedKeys.collectAsStateWithLifecycle()
    val anyResolving by remember(resolvingIndexState) { derivedStateOf { resolvingIndexState.value != null } }
    val writablePlaylists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val deletingPlaylist by viewModel.deletingPlaylist.collectAsStateWithLifecycle()
    val batchBusyState = viewModel.batchBusy.collectAsStateWithLifecycle()
    val batchBusy by batchBusyState
    val accountOwner by viewModel.accountOwner.collectAsStateWithLifecycle()
    val accountAvatarUrl by viewModel.accountAvatarUrl.collectAsStateWithLifecycle(initialValue = "")
    val accountAvatarUri = remember(accountAvatarUrl) {
        accountAvatarUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val selection = rememberPlaylistBatchSelection(songs, resetKey = "${viewModel.selectionKey}:$accountOwner")
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember { mutableStateOf<Song?>(null) }
    var batchAddTarget by remember(accountOwner) { mutableStateOf<List<Song>?>(null) }
    var batchUnfavoriteTarget by remember(accountOwner) { mutableStateOf<Pair<PlatformPlaylist, List<Song>>?>(null) }
    var showDeletePlaylistConfirm by rememberSaveable { mutableStateOf(false) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleSongs = remember(songs, searchQuery) { playlistVisibleSongs(songs, searchQuery) }
    val rowKeys = remember(songs) { songCollectionRowKeys(songs) }
    val canDeletePlaylist = playlist?.let { current ->
        canDeletePlatformPlaylist(
            source = current.source,
            playlistId = current.id,
            platformData = current.platformData,
            owned = current.owned,
            writable = current.writable,
            favorite = current.favorite,
        )
    } == true
    val operationBusy = batchBusy || anyResolving || deletingPlaylist
    val refreshEnabled = refreshing || (!loading && !selection.active && !operationBusy)
    val playAll = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        viewModel.playAll(onStarted = onOpenCollectionPlayer)
    }
    val shuffle = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        viewModel.playAll(shuffle = true, onStarted = onOpenCollectionPlayer)
    }
    val playerOrigins = LocalSongPlayerOrigins.current
    val hero = playlist?.let { current ->
        val countLabel = if ((current.platformData["unavailable_track_count"]?.toIntOrNull() ?: 0) > 0)
            "${songs.size} / ${current.trackCount} 首可用"
        else "${current.trackCount.takeIf { it > 0 } ?: songs.size} 首"
        RemotePlaylistHeroSpec(
            artworkUri = current.artworkUrl.takeIf(String::isNotBlank)?.let(Uri::parse),
            fallbackSeed = "${current.source.name}:${current.id}",
            title = current.name,
            source = current.source,
            accountAvatarUri = accountAvatarUri,
            creatorLabel = current.creatorName,
            sourceSelection = musicSourceMarkSelection(current.source, current.platformData["pluginId"]),
            sourceLabel = current.platformData["pluginName"]?.takeIf(String::isNotBlank) ?: current.source.displayName,
            countLabel = countLabel,
            favorite = current.favorite,
            canBatchRemove = current.canBatchRemoveSongs(),
            canRemoveFromCurrent = current.canBatchRemoveSongs() && !current.favorite,
        )
    }

    RemotePlaylistDetailScaffold(
        hero = hero,
        songs = songs,
        visibleSongs = visibleSongs,
        rowKeys = rowKeys,
        palette = palette,
        selection = selection,
        loading = loading,
        refreshing = refreshing,
        refreshEnabled = refreshEnabled,
        onRefresh = viewModel::refresh,
        backdropOwner = backdropOwner,
        songArrival = songArrival,
        searchActive = searchActive,
        searchQuery = searchQuery,
        onSearchActiveChange = { searchActive = it },
        onSearchQueryChange = { searchQuery = it },
        onBack = onBack,
        overflowActions = buildList {
            add(
                PlaylistOverflowAction(
                    label = "随机播放",
                    enabled = songs.isNotEmpty() && !operationBusy,
                    playback = PlaylistOverflowPlayback(
                        start = { onStarted ->
                            playerOrigins?.cancelPending()
                            viewModel.playAll(shuffle = true, onStarted = onStarted)
                        },
                        openPlayer = onOpenCollectionPlayer,
                    ),
                ),
            )
            add(
                PlaylistOverflowAction(
                    label = "刷新歌单",
                    enabled = !loading && !operationBusy,
                    onClick = { viewModel.load(forceRefresh = true, refreshMetadata = true) },
                ),
            )
            if (canDeletePlaylist) {
                add(
                    PlaylistOverflowAction(
                        label = "删除歌单",
                        enabled = !loading && !operationBusy,
                        destructive = true,
                        onClick = { showDeletePlaylistConfirm = true },
                    ),
                )
            }
        },
        unavailableMessage = "歌单不可用，请确认账号登录状态",
        canPlay = songs.isNotEmpty() && !operationBusy,
        batchBarBusy = operationBusy,
        rowSelectionEnabled = !operationBusy,
        onPlayAll = playAll,
        onShuffle = shuffle,
        onBatchPlayNext = { viewModel.playNextBatch(selection.selectedSongs(songs), selection::finish) },
        onBatchCollect = {
            batchAddTarget = selection.selectedSongs(songs).toList().takeIf { it.isNotEmpty() }
            if (batchAddTarget != null) viewModel.loadWritablePlaylists()
        },
        onBatchRemove = {
            val currentPlaylist = playlist ?: return@RemotePlaylistDetailScaffold
            selection.selectedSongs(songs).toList().takeIf { it.isNotEmpty() }?.let {
                if (currentPlaylist.favorite) batchUnfavoriteTarget = currentPlaylist to it
                else viewModel.removeBatch(currentPlaylist, it, selection::finish)
            }
        },
        loadError = loadError,
        onRetryLoad = { viewModel.load(forceRefresh = true) },
        isSongFavorite = remember(playlist?.favorite, likedKeysState) {
            val favoritePlaylist = playlist?.favorite == true
            { song: Song -> favoritePlaylist || song.stableKey in likedKeysState.value }
        },
        isSongBusy = remember(resolvingIndexState, batchBusyState) {
            { originalIndex: Int, _: Song -> batchBusyState.value || resolvingIndexState.value == originalIndex }
        },
        canStartPlayback = { !selection.active && !viewModel.batchBusy.value && viewModel.resolvingIndex.value == null },
        onPlaySong = { originalIndex, _ -> viewModel.play(originalIndex, onStarted = onOpenPlayer) },
        onPlayNextSong = viewModel::playNext,
        onToggleFavoriteSong = viewModel::toggleFavorite,
        onAddSongToPlaylist = { song ->
            addTarget = song
            viewModel.loadWritablePlaylists()
        },
        onRemoveSongFromCurrent = { song -> viewModel.remove(song, accountOwner) },
    )

    addTarget?.let { target ->
        PlatformAddToPlaylistDialog(
            source = target.source,
            playlists = writablePlaylists.filter { it.id != playlist?.id && it.matchesSource(target) },
            loading = playlistsLoading,
            onAddTo = { selected ->
                viewModel.addToPlaylist(selected, target)
                addTarget = null
            },
            onRefresh = viewModel::loadWritablePlaylists,
            onDismiss = { addTarget = null },
            song = target,
            glassColor = playbackGlassColor,
        )
    }

    batchAddTarget?.let { selectedSongs ->
        PlatformAddToPlaylistDialog(
            source = selectedSongs.first().source,
            playlists = writablePlaylists.filter { it.writable && it.matchesSource(selectedSongs.first()) && it.id != playlist?.id },
            loading = playlistsLoading,
            onAddTo = { target ->
                batchAddTarget = null
                viewModel.addBatchToPlaylist(target, selectedSongs, selection::finish)
            },
            onRefresh = viewModel::loadWritablePlaylists,
            onDismiss = { batchAddTarget = null },
            song = null,
            glassColor = playbackGlassColor,
        )
    }

    batchUnfavoriteTarget?.let { (target, selectedSongs) ->
        LiquidGlassConfirmDialog(
            title = "取消收藏所选歌曲",
            message = "确定取消收藏“${target.name}”中的所选 ${selectedSongs.distinctBy(Song::stableKey).size} 首歌曲吗？",
            confirmLabel = "取消收藏",
            confirmEnabled = !operationBusy,
            destructive = true,
            glassColor = palette.accent,
            onConfirm = {
                batchUnfavoriteTarget = null
                viewModel.removeBatch(target, selectedSongs, selection::finish)
            },
            onDismiss = { batchUnfavoriteTarget = null },
        )
    }

    if (showDeletePlaylistConfirm && canDeletePlaylist) {
        playlist?.let { target ->
            LiquidGlassConfirmDialog(
                title = "删除歌单",
                message = "确定删除${target.source.displayName}歌单“${target.name}”吗？",
                confirmLabel = "删除",
                confirmEnabled = !deletingPlaylist,
                destructive = true,
                glassColor = palette.accent,
                onConfirm = {
                    showDeletePlaylistConfirm = false
                    viewModel.deletePlaylist(onBack)
                },
                onDismiss = { showDeletePlaylistConfirm = false },
            )
        }
    }
}

private fun PlatformPlaylist.canBatchRemoveSongs(): Boolean =
    if (source == MusicSource.PLUGIN) platformData["pluginCanRemove"] == "true"
    else writable && (!favorite || (owned && source in setOf(MusicSource.QQ, MusicSource.KUGOU)))

private fun PlatformPlaylist.matchesSource(song: Song): Boolean = source == song.source &&
    (source != MusicSource.PLUGIN || platformData["pluginId"] == song.pluginId)
