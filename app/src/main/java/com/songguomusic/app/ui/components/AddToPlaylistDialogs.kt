package com.songguomusic.app.ui.components

import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID

/** Local playlist writes remain in the caller; shares the cloud picker and creation material. */
@Composable
fun AddToPlaylistDialog(
    playlists: List<PlaylistEntity>,
    onAddTo: (Long) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onDismiss: () -> Unit,
    song: Song? = null,
    glassColor: Color = LocalLiquidGlassColor.current,
) {
    var showCreate by rememberSaveable(song?.stableKey) { mutableStateOf(false) }
    var newName by rememberSaveable(song?.stableKey) { mutableStateOf("") }
        val items = buildList {
            add(PlaylistPickerItem("local:favorites", stringResource(R.string.my_favorites), "固定歌单",
                leadingKind = PlaylistPickerLeadingKind.FAVORITE))
            playlists.filter { it.id != FAVORITES_PLAYLIST_ID }.forEach {
                add(PlaylistPickerItem("local:${it.id}", it.name, "本地歌单", fallbackSeed = it.id))
            }
        }
        LiquidGlassPlaylistPickerDialog(
            title = stringResource(R.string.add_to_playlist), song = song, glassColor = glassColor, items = items,
            onCreate = { showCreate = true },
            editorTitle = "新建本地歌单", onEditorBack = { showCreate = false },
            editor = if (showCreate) ({
                PlaylistCreationForm(newName, { newName = it }, { showCreate = false },
                    onSubmit = glassCommittedAction {
                        if (newName.isNotBlank()) { onCreateAndAdd(newName.trim()); newName = "" }
                    }, backDismisses = false)
            }) else null,
            onItemClick = { item ->
                if (item.key == "local:favorites") onAddTo(FAVORITES_PLAYLIST_ID)
                else item.key.substringAfter("local:").toLongOrNull()?.let(onAddTo)
            },
            onDismiss = onDismiss,
        )
}

/** Kept for existing callers and stable local artwork fallbacks. */
fun playlistGradient(seed: Long): androidx.compose.ui.graphics.Brush {
    val h = ((seed * 31) and 0x7FFFFFFF) % 360
    val c1 = Color.hsv(h.toFloat(), 0.55f, 0.55f)
    val c2 = Color.hsv(((h + 50) % 360).toFloat(), 0.6f, 0.30f)
    return androidx.compose.ui.graphics.Brush.linearGradient(listOf(c1, c2))
}

@Composable
fun NeteaseAddToPlaylistDialog(
    playlists: List<RemotePlaylist>,
    loading: Boolean = false,
    onAddTo: (Long) -> Unit,
    onDismiss: () -> Unit,
    song: Song? = null,
    glassColor: Color = LocalLiquidGlassColor.current,
    onRefresh: (() -> Unit)? = null,
) {
    var creating by rememberSaveable(song?.stableKey) { mutableStateOf(false) }
    var draftName by rememberSaveable(song?.stableKey) { mutableStateOf("") }
    var editorBusy by rememberSaveable { mutableStateOf(false) }
    val items = playlists.map { playlist ->
        PlaylistPickerItem(
            key = "netease:${playlist.id}",
            title = playlist.name,
            subtitle = "${playlist.trackCount} 首",
            artworkUri = playlist.coverUrl.takeIf(String::isNotBlank)?.let(Uri::parse),
            fallbackSeed = "netease:${playlist.id}",
        )
    }

    LiquidGlassPlaylistPickerDialog(
        title = "收藏到歌单",
        sourceMark = { CatalogCollectionSourceMark(MusicSource.NETEASE, Modifier.testTag("collect_playlist_source_mark")) },
        song = song,
        glassColor = glassColor,
        items = items,
        loading = loading,
        emptyMessage = "没有可编辑的云端歌单",
        onItemClick = { item -> item.key.substringAfter("netease:").toLongOrNull()?.let(onAddTo) },
        onDismiss = onDismiss,
        editorTitle = "新建歌单", editorBusy = editorBusy,
        onEditorBack = { if (!editorBusy) { creating = false; onRefresh?.invoke() } },
        editor = if (creating && song != null) ({
            CloudPlaylistCreationEditor(song, draftName, { draftName = it }, onBack = { creating = false; onRefresh?.invoke() },
                onComplete = { onRefresh?.invoke(); onDismiss() }, onBusyChange = { editorBusy = it })
        }) else null,
        onCreate = if (song != null && song.source == MusicSource.NETEASE) ({ creating = true }) else null,
        onRefresh = onRefresh,
    )
}

@Composable
fun PlatformAddToPlaylistDialog(
    source: MusicSource,
    playlists: List<PlatformPlaylist>,
    loading: Boolean,
    onAddTo: (PlatformPlaylist) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    song: Song? = null,
    glassColor: Color = LocalLiquidGlassColor.current,
    creationViewModel: CloudPlaylistCreationViewModel = hiltViewModel(),
) {
    val pluginAccess by creationViewModel.pluginAccess.collectAsStateWithLifecycle()
    var creating by rememberSaveable(song?.stableKey) { mutableStateOf(false) }
    var draftName by rememberSaveable(song?.stableKey) { mutableStateOf("") }
    var editorBusy by rememberSaveable { mutableStateOf(false) }
    val candidates = playlists.filter { playlist ->
        playlist.writable && playlist.source == source && (source != MusicSource.PLUGIN ||
            playlist.platformData["pluginId"]?.let { pluginId ->
                pluginAccess[pluginId]?.scope == playlist.platformData["pluginScope"] &&
                    (song == null || song.pluginId == pluginId)
            } == true)
    }
    val items = candidates.map { playlist ->
        val artworkUri = playlist.artworkUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
        PlaylistPickerItem(
            key = "${playlist.source.name}:${playlist.id}",
            title = playlist.name,
            subtitle = if (playlist.trackCount >= 0) "${playlist.trackCount} 首" else "",
            artworkUri = artworkUri,
            fallbackSeed = "${playlist.source.name}:${playlist.id}",
            source = playlist.source,
            leadingKind = if (artworkUri == null) {
                PlaylistPickerLeadingKind.PLATFORM
            } else {
                PlaylistPickerLeadingKind.ARTWORK
            },
        )
    }

    val pluginId = song?.pluginId ?: candidates.firstOrNull()?.platformData?.get("pluginId")
    val pluginLabel = song?.platformData?.get("pluginName")
        ?: candidates.firstOrNull()?.platformData?.get("pluginName")
    val sourceSelection = musicSourceMarkSelection(source, pluginId)
    val sourceLabel = pluginLabel?.takeIf { source == MusicSource.PLUGIN && it.isNotBlank() } ?: source.displayName
    LiquidGlassPlaylistPickerDialog(
        title = "收藏到歌单",
        sourceMark = {
            CatalogCollectionSourceMark(source, Modifier.testTag("collect_playlist_source_mark"), sourceSelection, sourceLabel)
        },
        song = song,
        glassColor = glassColor,
        items = items,
        loading = loading,
        emptyMessage = "没有可写入的歌单，请确认账号已登录并刷新",
        onRefresh = onRefresh,
        onItemClick = { selected ->
            candidates.firstOrNull { "${it.source.name}:${it.id}" == selected.key }?.let(onAddTo)
        },
        onDismiss = onDismiss,
        editorTitle = "新建歌单", editorBusy = editorBusy,
        onEditorBack = { if (!editorBusy) { creating = false; onRefresh() } },
        editor = if (creating && song != null) ({
            CloudPlaylistCreationEditor(song, draftName, { draftName = it }, onBack = { creating = false; onRefresh() },
                onComplete = { onRefresh(); onDismiss() }, onBusyChange = { editorBusy = it })
        }) else null,
        onCreate = if (song != null && song.source == source && canCreateCloudPlaylist(source) &&
            (source != MusicSource.PLUGIN || song.pluginId?.let { pluginAccess[it]?.canCreate } == true)) ({ creating = true }) else null,
    )
}
