package com.songguomusic.app.ui.screens.library

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.PageGlassIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.model.Album
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.AddToPlaylistDialog
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.LocalLiquidGlassColor
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SongRow
import com.songguomusic.app.util.hasAudioPermission

@Composable
fun LibraryScreen(
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val artists by viewModel.artists.collectAsStateWithLifecycle()
    val favoriteIds by viewModel.favoriteIds.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()

    var addTarget by remember { mutableStateOf<Song?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        viewModel.onPermissionResult(result.values.any { it })
    }

    // 回到本页时若尚未加载且有权限，触发刷新
    LaunchedEffect(songs) {
        if (songs == null && hasAudioPermission(context)) {
            viewModel.refresh()
        }
    }

    if (songs == null && !hasAudioPermission(context)) {
        com.songguomusic.app.ui.components.TintedGlassContent {
        PermissionGate(
            onRequest = {
                val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                permissionLauncher.launch(permissions)
            },
        )
        }
        return
    }

    var drillAlbum by remember { mutableStateOf<Album?>(null) }
    var drillArtist by remember { mutableStateOf<String?>(null) }

    com.songguomusic.app.ui.components.TintedGlassContent {
    CompositionLocalProvider(LocalLiquidGlassColor provides playbackGlassColor) {
        when {
            drillAlbum != null -> {
                val album = requireNotNull(drillAlbum)
                val albumSongs = remember(songs, album.albumId) {
                    localAlbumSongs(songs.orEmpty(), album.albumId)
                }
                Column(Modifier.fillMaxSize()) {
                    DrillTopBar(title = album.name, subtitle = "${album.artist} · ${album.songCount} 首") {
                        drillAlbum = null
                    }
                    SongList(
                        songs = albumSongs,
                        favoriteIds = favoriteIds,
                        onPlay = { list, index ->
                            viewModel.play(list, index, album.name)
                            onOpenPlayer()
                        },
                        onToggleFavorite = viewModel::toggleFavorite,
                        onAddToPlaylist = { addTarget = it },
                    )
                }
            }

            drillArtist != null -> {
                val artist = requireNotNull(drillArtist)
                val artistSongs = remember(songs, artist) {
                    localArtistSongs(songs.orEmpty(), artist)
                }
                Column(Modifier.fillMaxSize()) {
                    DrillTopBar(title = artist, subtitle = "${artistSongs.size} 首") {
                        drillArtist = null
                    }
                    SongList(
                        songs = artistSongs,
                        favoriteIds = favoriteIds,
                        onPlay = { list, index ->
                            viewModel.play(list, index, artist)
                            onOpenPlayer()
                        },
                        onToggleFavorite = viewModel::toggleFavorite,
                        onAddToPlaylist = { addTarget = it },
                    )
                }
            }

            else -> MainLibrary(
                songs = songs.orEmpty(),
                loading = loading,
                albums = albums,
                artists = artists,
                favoriteIds = favoriteIds,
                onRefresh = viewModel::refresh,
                onOpenAlbum = { drillAlbum = it },
                onOpenArtist = { drillArtist = it },
                onPlay = { list, index ->
                    viewModel.play(list, index, "音乐库")
                    onOpenPlayer()
                },
                onToggleFavorite = viewModel::toggleFavorite,
                onAddToPlaylist = { addTarget = it },
            )
        }
    }

    }
    addTarget?.let { song ->
        AddToPlaylistDialog(
            playlists = playlists,
            onAddTo = { id ->
                viewModel.addToPlaylist(id, song.id)
                addTarget = null
            },
            onCreateAndAdd = { name ->
                viewModel.createAndAdd(name, song.id)
                addTarget = null
            },
            onDismiss = { addTarget = null },
            song = song,
            glassColor = playbackGlassColor,
        )
    }
}

@Composable
private fun PermissionGate(onRequest: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.LibraryMusic,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.permission_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.permission_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = onRequest) {
            Text(stringResource(R.string.permission_grant))
        }
    }
}

@Composable
private fun DrillTopBar(title: String, subtitle: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset,
                end = PageCardMetrics.HorizontalPadding,
                top = 4.dp,
                bottom = 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PageGlassIconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back),
                modifier = Modifier.size(PageHeaderMetrics.IconSize))
        }
        Column(Modifier.padding(start = 6.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = PageHeaderMetrics.CompactTitleSize,
                    lineHeight = PageHeaderMetrics.CompactTitleLineHeight,
                    fontWeight = PageHeaderMetrics.TitleWeight,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MainLibrary(
    songs: List<Song>,
    loading: Boolean,
    albums: List<Album>,
    artists: List<com.songguomusic.app.data.model.Artist>,
    favoriteIds: Set<Long>,
    onRefresh: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (String) -> Unit,
    onPlay: (List<Song>, Int) -> Unit,
    onToggleFavorite: (Long) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    start = PageCardMetrics.HorizontalPadding,
                    end = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset,
                    top = 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.tab_library),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = PageHeaderMetrics.PageTitleSize,
                    lineHeight = PageHeaderMetrics.PageTitleLineHeight,
                    fontWeight = PageHeaderMetrics.TitleWeight,
                ),
                modifier = Modifier.weight(1f),
            )
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
            }
            PageGlassIconButton(onClick = onRefresh) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = stringResource(R.string.refresh),
                    modifier = Modifier.size(PageHeaderMetrics.IconSize),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        TabRow(selectedTabIndex = selectedTab, containerColor = Color.Transparent) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text(stringResource(R.string.tab_songs)) },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text(stringResource(R.string.tab_albums)) },
            )
            Tab(
                selected = selectedTab == 2,
                onClick = { selectedTab = 2 },
                text = { Text(stringResource(R.string.tab_artists)) },
            )
        }

        when (selectedTab) {
            0 -> {
                if (songs.isEmpty() && !loading) {
                    EmptyHint(stringResource(R.string.no_music_found))
                } else {
                    Column {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${songs.size} 首",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            FilterChip(
                                selected = favoritesOnly,
                                onClick = { favoritesOnly = !favoritesOnly },
                                label = { Text(stringResource(R.string.favorites_only)) },
                                leadingIcon = {
                                    Icon(
                                        if (favoritesOnly) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }
                        val displayed = remember(songs, favoriteIds, favoritesOnly) {
                            localLibraryVisibleSongs(songs, favoriteIds, favoritesOnly)
                        }
                        if (displayed.isEmpty()) {
                            EmptyHint(stringResource(R.string.empty_favorites))
                        } else {
                            SongList(displayed, favoriteIds, onPlay, onToggleFavorite, onAddToPlaylist)
                        }
                    }
                }
            }

            1 -> AlbumsGrid(albums, onOpenAlbum)
            2 -> ArtistsList(artists, onOpenArtist)
        }
    }
}

@Composable
private fun SongList(
    songs: List<Song>,
    favoriteIds: Set<Long>,
    onPlay: (List<Song>, Int) -> Unit,
    onToggleFavorite: (Long) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize()) {
        items(songs.size, key = { songs[it].id }, contentType = { "library_song" }) { index ->
            val song = songs[index]
            SongRow(
                song = song,
                index = index + 1,
                isFavorite = song.id in favoriteIds,
                onPlay = { onPlay(songs, index) },
                onToggleFavorite = { onToggleFavorite(song.id) },
                onAddToPlaylist = { onAddToPlaylist(song) },
            )
        }
    }
}

@Composable
private fun AlbumsGrid(albums: List<Album>, onOpenAlbum: (Album) -> Unit) {
    if (albums.isEmpty()) {
        EmptyHint(stringResource(R.string.no_music_found))
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(albums, key = { it.albumId }, contentType = { "library_album" }) { album ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenAlbum(album) },
            ) {
                ArtworkImage(
                    uri = album.artworkUri,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                    cornerRadius = 16.dp,
                    fallbackSeed = album.albumId,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = album.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = album.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ArtistsList(
    artists: List<com.songguomusic.app.data.model.Artist>,
    onOpenArtist: (String) -> Unit,
) {
    if (artists.isEmpty()) {
        EmptyHint(stringResource(R.string.no_music_found))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(artists, key = { it.name }, contentType = { "library_artist" }) { artist ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenArtist(artist.name) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = artist.name.take(1),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = artist.name,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${artist.songCount} 首",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(32.dp),
        )
    }
}
