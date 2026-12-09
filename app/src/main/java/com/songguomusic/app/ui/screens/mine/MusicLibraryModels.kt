package com.songguomusic.app.ui.screens.mine

import androidx.compose.runtime.Immutable
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.prefs.MineModule
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID

@Immutable
internal data class MusicAccountUiModel(
    val source: MusicSource,
    val loggedIn: Boolean,
    val nickname: String,
    val avatarUrl: String,
    val isVip: Boolean,
    val writeReady: Boolean,
    val playlistCount: Int,
    val loading: Boolean,
    val statusMessage: String,
)

internal sealed interface PlaylistDestination {
    data class Album(val album: com.songguomusic.app.data.model.CatalogAlbum) : PlaylistDestination
    data class Artist(val artist: com.songguomusic.app.data.model.CatalogArtist) : PlaylistDestination
    data object LocalLibrary : PlaylistDestination
    data class LocalPlaylist(val id: Long) : PlaylistDestination
    data class NeteasePlaylist(val id: Long) : PlaylistDestination
    data class Platform(val playlist: PlatformPlaylist) : PlaylistDestination
}

internal fun pluginLibraryItems(
    playlists: List<PlatformPlaylist>,
    category: LibraryCategory,
): List<UnifiedPlaylistUiModel> = playlists.map { playlist ->
    val collectionType = when (category) {
        LibraryCategory.ALBUMS -> "专辑"
        LibraryCategory.ARTISTS -> "歌手"
        else -> null
    }
    UnifiedPlaylistUiModel(
        stableKey = "PLUGIN:${playlist.id}",
        source = MusicSource.PLUGIN,
        name = playlist.name,
        songCount = playlist.trackCount,
        artworkUrl = playlist.artworkUrl,
        destination = PlaylistDestination.Platform(playlist),
        owned = playlist.owned,
        countsAsPlaylist = collectionType == null,
        descriptionOverride = when {
            collectionType != null -> buildList {
                add(collectionType)
                if (playlist.trackCount > 0) add("${playlist.trackCount} 首")
                if (playlist.creatorName.isNotBlank()) add(playlist.creatorName)
            }.joinToString(" · ")
            playlist.trackCount < 0 -> ""
            else -> null
        },
    )
}

@Immutable
internal data class UnifiedPlaylistUiModel(
    val stableKey: String,
    val source: MusicSource,
    val name: String,
    val songCount: Int,
    val artworkUrl: String = "",
    val detail: String = "",
    val destination: PlaylistDestination?,
    val localEntity: PlaylistEntity? = null,
    val countsAsPlaylist: Boolean = true,
    val owned: Boolean = true,
    val descriptionOverride: String? = null,
)

/** “全部”保持原有的新建本地歌单语义；明确选中平台时才写入对应云端。 */
internal fun playlistCreationTarget(selectedSource: MusicSource?): MusicSource =
    selectedSource ?: MusicSource.LOCAL

internal fun supportsPlaylistCreation(source: MusicSource): Boolean =
    source in setOf(MusicSource.LOCAL, MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.QQ)

/** Refresh the selected account, or every connected account while the combined tab is visible. */
internal fun accountPlaylistRefreshTargets(
    selectedSource: MusicSource?,
    availableSources: List<MusicSource>,
): List<MusicSource> {
    val connectedAccounts = availableSources.filter { source ->
        source in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI)
    }
    return selectedSource?.takeIf(connectedAccounts::contains)?.let(::listOf)
        ?: if (selectedSource == null) connectedAccounts else emptyList()
}

/**
 * 来源入口跟随登录态，而不是跟随当前是否已经有歌单。
 * 这样一个刚登录、云端目录为空的账号也能创建自己的第一张歌单。
 */
internal fun availablePlaylistSources(
    neteaseLoggedIn: Boolean,
    loggedPlatformSources: Set<MusicSource>,
): List<MusicSource> = listOf(
    MusicSource.NETEASE,
    MusicSource.KUGOU,
    MusicSource.QQ,
    MusicSource.QISHUI,
    MusicSource.LOCAL,
).filter { source ->
    when (source) {
        MusicSource.NETEASE -> neteaseLoggedIn
        MusicSource.LOCAL -> true
        else -> source in loggedPlatformSources
    }
}

/**
 * Preserve every provider's native order while avoiding a new sequence of large platform blocks.
 * Account-card reordering intentionally does not affect this content order.
 */
internal fun interleavePlaylistsBySource(items: List<UnifiedPlaylistUiModel>): List<UnifiedPlaylistUiModel> {
    val sourceOrder = listOf(
        MusicSource.NETEASE,
        MusicSource.KUGOU,
        MusicSource.QQ,
        MusicSource.LOCAL,
        MusicSource.QISHUI,
    )
    val groups = sourceOrder.associateWith { source ->
        items.asSequence()
            .filter { it.source == source }
            .distinctBy(UnifiedPlaylistUiModel::stableKey)
            .toList()
    }
    val maximum = groups.values.maxOfOrNull { it.size } ?: 0
    return buildList(items.size) {
        repeat(maximum) { index ->
            sourceOrder.forEach { source -> groups.getValue(source).getOrNull(index)?.let(::add) }
        }
    }
}

/**
 * Applies the user's persisted master order to the playlists that are currently available.
 *
 * Persisted keys that temporarily disappear (for example while an account is signed out or a
 * provider refresh fails) deliberately stay in the master order. New playlists are appended in
 * the provider baseline order until the next drag persists the reconciled order.
 */
internal fun applyPlaylistOrder(
    items: List<UnifiedPlaylistUiModel>,
    savedOrder: List<String>,
): List<UnifiedPlaylistUiModel> {
    val uniqueItems = items.distinctBy(UnifiedPlaylistUiModel::stableKey)
    val byKey = uniqueItems.associateBy(UnifiedPlaylistUiModel::stableKey)
    return mergePlaylistOrder(savedOrder, uniqueItems.map(UnifiedPlaylistUiModel::stableKey))
        .mapNotNull(byKey::get)
}

/** Keeps stale saved keys, removes malformed duplicates, and appends genuinely new keys. */
internal fun mergePlaylistOrder(
    savedOrder: List<String>,
    currentBaselineKeys: List<String>,
): List<String> = buildList {
    val seen = HashSet<String>()
    (savedOrder + currentBaselineKeys).forEach { rawKey ->
        if (rawKey.isNotBlank() && seen.add(rawKey)) add(rawKey)
    }
}

/**
 * Reorders only the currently visible projection and replaces those slots in the master order.
 * Hidden providers and temporarily unavailable playlists therefore keep their exact positions.
 */
internal fun reorderPlaylistProjection(
    savedOrder: List<String>,
    currentKeys: List<String>,
    visibleKeys: List<String>,
    fromIndex: Int,
    toIndex: Int,
): List<String> {
    val master = mergePlaylistOrder(savedOrder, currentKeys)
    val visible = visibleKeys.distinct().filter(master::contains)
    if (fromIndex !in visible.indices || toIndex !in visible.indices || fromIndex == toIndex) {
        return master
    }

    val reordered = visible.toMutableList().apply {
        add(toIndex, removeAt(fromIndex))
    }
    val visibleSet = visible.toHashSet()
    val replacements = reordered.iterator()
    return master.map { key ->
        if (key in visibleSet) replacements.next() else key
    }
}

internal fun buildMusicAccountModels(
    order: List<MineModule>,
    neteaseSession: NeteaseSession?,
    platformSessions: Map<MusicSource, PlatformSession?>,
    neteasePlaylistCount: Int,
    platformPlaylistCounts: Map<MusicSource, Int>,
    loadingSources: Set<MusicSource>,
): List<MusicAccountUiModel> = order.mapNotNull { module ->
    val source = module.accountSource() ?: return@mapNotNull null
    if (source == MusicSource.SPOTIFY) return@mapNotNull null
    if (source == MusicSource.NETEASE) {
        MusicAccountUiModel(
            source = source,
            loggedIn = neteaseSession != null,
            nickname = neteaseSession?.profile?.nickname.orEmpty(),
            avatarUrl = neteaseSession?.profile?.avatarUrl.orEmpty(),
            isVip = (neteaseSession?.profile?.vipType ?: 0) > 0,
            writeReady = neteaseSession != null,
            playlistCount = neteasePlaylistCount,
            loading = source in loadingSources,
            statusMessage = "登录后管理云端歌单",
        )
    } else {
        val session = platformSessions[source]
        MusicAccountUiModel(
            source = source,
            loggedIn = session?.loggedIn == true,
            nickname = session?.nickname.orEmpty(),
            avatarUrl = session?.avatarUrl.orEmpty(),
            isVip = session?.vipKnown == true && session.vipType > 0,
            writeReady = session?.writeReady == true,
            playlistCount = platformPlaylistCounts[source] ?: 0,
            loading = source in loadingSources,
            statusMessage = session?.message?.takeIf(String::isNotBlank)
                ?: "登录后同步账号音乐",
        )
    }
}

internal fun buildUnifiedPlaylistModels(
    localSongCount: Int,
    localPlaylists: List<PlaylistEntity>,
    localPlaylistSongCounts: Map<Long, Int>,
    favoriteCount: Int,
    neteaseSession: NeteaseSession?,
    neteasePlaylists: List<RemotePlaylist>,
    platformSessions: Map<MusicSource, PlatformSession?>,
    platformPlaylists: Map<MusicSource, List<PlatformPlaylist>>,
): List<UnifiedPlaylistUiModel> {
    val raw = buildList {
        add(
            UnifiedPlaylistUiModel(
                stableKey = "LOCAL:library",
                source = MusicSource.LOCAL,
                name = "本地音乐",
                songCount = localSongCount,
                detail = if (localSongCount > 0) "设备音乐" else "查看设备音乐",
                destination = PlaylistDestination.LocalLibrary,
                countsAsPlaylist = false,
            ),
        )
        add(
            UnifiedPlaylistUiModel(
                stableKey = "LOCAL:$FAVORITES_PLAYLIST_ID",
                source = MusicSource.LOCAL,
                name = "我喜欢的音乐",
                songCount = favoriteCount,
                destination = PlaylistDestination.LocalPlaylist(FAVORITES_PLAYLIST_ID),
            ),
        )
        localPlaylists.forEach { playlist ->
            add(
                UnifiedPlaylistUiModel(
                    stableKey = "LOCAL:${playlist.id}",
                    source = MusicSource.LOCAL,
                    name = playlist.name,
                    songCount = localPlaylistSongCounts[playlist.id] ?: 0,
                    destination = PlaylistDestination.LocalPlaylist(playlist.id),
                    localEntity = playlist,
                ),
            )
        }
        if (neteaseSession != null) {
            neteasePlaylists.forEach { playlist ->
                add(
                    UnifiedPlaylistUiModel(
                        stableKey = "NETEASE:${playlist.id}",
                        source = MusicSource.NETEASE,
                        name = playlist.name,
                        songCount = playlist.trackCount,
                        artworkUrl = playlist.coverUrl,
                        detail = if (playlist.owned) "我创建的" else "我收藏的",
                        owned = playlist.owned,
                        destination = PlaylistDestination.NeteasePlaylist(playlist.id),
                    ),
                )
            }
        }
        listOf(MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI).forEach { source ->
            if (platformSessions[source]?.loggedIn != true) return@forEach
            platformPlaylists[source].orEmpty().forEach { playlist ->
                add(
                    UnifiedPlaylistUiModel(
                        stableKey = "${source.name}:${playlist.id}",
                        source = source,
                        name = playlist.name,
                        songCount = playlist.trackCount,
                        artworkUrl = playlist.artworkUrl,
                        detail = when {
                            source == MusicSource.QISHUI -> ""
                            playlist.owned -> "我创建的"
                            playlist.creatorName.isNotBlank() -> "收藏自 ${playlist.creatorName}"
                            else -> "我收藏的"
                        },
                        destination = if (source == MusicSource.QQ || source == MusicSource.KUGOU) {
                            PlaylistDestination.Platform(playlist)
                        } else null,
                        owned = playlist.owned,
                    ),
                )
            }
        }
    }
    return interleavePlaylistsBySource(raw)
}

private fun MineModule.accountSource(): MusicSource? = when (this) {
    MineModule.NETEASE -> MusicSource.NETEASE
    MineModule.KUGOU -> MusicSource.KUGOU
    MineModule.QQ -> MusicSource.QQ
    MineModule.QISHUI -> MusicSource.QISHUI
    MineModule.SPOTIFY -> MusicSource.SPOTIFY
    MineModule.LOCAL -> null
}
