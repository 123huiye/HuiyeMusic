package com.songguomusic.app.ui.components

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.repository.CreateAndCollectOperation
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

internal fun canCreateCloudPlaylist(source: MusicSource) = source in setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.PLUGIN)
internal data class CreatedCollection(val id: String, val platform: PlatformPlaylist? = null)
internal data class PluginPlaylistAccess(val scope: String, val canCreate: Boolean)

@HiltViewModel
class CloudPlaylistCreationViewModel @Inject constructor(
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val plugins: MusicPluginRepository,
    private val pluginApp: PluginAppRepository,
) : ViewModel() {
    internal val pluginAccess = combine(plugins.store.plugins, plugins.accountChanges.onStart { emit("") }) { installed, _ ->
        installed.filter { it.enabled }.associate { plugin ->
            val capabilities = plugin.capabilities
            plugin.manifest.id to PluginPlaylistAccess(
                scope = plugins.accountScope(plugin.manifest.id),
                canCreate = "createPlaylist" in capabilities && "addToPlaylist" in capabilities &&
                    ("signIn" !in capabilities || plugins.isSignedIn(plugin.manifest.id)),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    // The dialog's saved operation id survives activity recreation; an in-flight cloud write
    // stays owned by this ViewModel instead of being re-posted when Compose mounts again.
    private val operations = mutableMapOf<String, CreateAndCollectOperation<CreatedCollection>>()
    internal fun operation(id: String, song: Song) = operations.getOrPut(id) {
        require(canCreateCloudPlaylist(song.source))
        var pluginOwner: String? = null
        var pluginScope: String? = null
        CreateAndCollectOperation(
            account = {
                if (song.source == MusicSource.PLUGIN) {
                    val source = pluginApp.source(checkNotNull(song.pluginId))
                    if (source.accountId.isNullOrBlank() && "signIn" in source.capabilities) null
                    else platforms.pluginSongAccountOwner(song)?.also { currentOwner ->
                        if (pluginOwner == null) {
                            pluginOwner = currentOwner
                            pluginScope = source.scope
                        }
                    }
                } else if (song.source == MusicSource.NETEASE) netease.session.first()?.profile?.userId?.toString()
                else platforms.session(song.source).first()?.takeIf { it.loggedIn }?.userId
            },
            create = { name, confirmed ->
                if (song.source == MusicSource.PLUGIN) {
                    check(platforms.pluginSongAccountOwner(song) == pluginOwner) { "音源账号已变化，请重新打开" }
                    val created = pluginApp.createPlaylist(checkNotNull(song.pluginId), name, expectedScope = checkNotNull(pluginScope))
                    confirmed(CreatedCollection(created.id, created))
                } else if (song.source == MusicSource.NETEASE) netease.createPlaylist(name) { confirmed(CreatedCollection(it.id.toString())) }
                else platforms.createPlaylist(song.source, name) { confirmed(CreatedCollection(it.id, it)) }
                Unit
            },
            add = { target ->
                if (song.source == MusicSource.NETEASE) {
                    netease.addSongToPlaylist(target.id.toLong(), song.remoteId?.toLongOrNull() ?: song.id, song)
                    // Populate the confirmed new playlist's artwork/count as well as its contents.
                    runCatching { netease.loadPlaylistSongs(target.id.toLong(), forceRefresh = true) }
                } else {
                    platforms.addToPlaylist(checkNotNull(target.platform), song, expectedOwner = pluginOwner)
                    runCatching { platforms.loadPlaylists(song.source, forceRefresh = true, pluginId = song.pluginId) }
                }
                Unit
            },
        )
    }
    internal fun submit(id: String, song: Song, name: String) { viewModelScope.launch { operation(id, song).submit(name) } }
    internal fun forget(id: String) { if (operations[id]?.state?.value?.busy != true) operations.remove(id) }
}
