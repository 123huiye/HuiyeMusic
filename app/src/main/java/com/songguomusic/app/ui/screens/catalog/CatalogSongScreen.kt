package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.ui.theme.SongText as Text

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.hilt.navigation.compose.hiltViewModel
import com.songguomusic.app.ui.components.PageGlassIconButton
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.coverAmbientBackground
import androidx.compose.ui.graphics.Color
import android.net.Uri

/** Resolving identity and displaying the catalog share one destination and one entrance. */
@Composable
internal fun CatalogSongScreen(
    state: CatalogEntryState,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color,
    viewModel: CatalogEntryViewModel,
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
) {
    when (val target = state.destination) {
        is CatalogEntryDestination.Artist -> {
            val detail: CatalogArtistViewModel = hiltViewModel(key = target.value.stableKey)
            LaunchedEffect(detail, target.value) { detail.bind(target.value) }
            CatalogArtistScreen(onBack, onOpenPlayer, playbackGlassColor, detail,
                onOpenCollectionPlayer = onOpenCollectionPlayer, initialArtist = target.value)
        }
        is CatalogEntryDestination.Album -> {
            val detail: CatalogAlbumViewModel = hiltViewModel(key = target.value.stableKey)
            LaunchedEffect(detail, target.value) { detail.bind(target.value) }
            CatalogAlbumScreen(onBack, onOpenPlayer, playbackGlassColor, detail,
                onOpenCollectionPlayer = onOpenCollectionPlayer, initialAlbum = target.value)
        }
        null -> if (state.artists.size > 1) {
            // Compatibility for a restored older song route without a chosen artist.
            Box(Modifier.fillMaxSize().coverAmbientBackground())
            CatalogArtistPickerDialog(CatalogArtistPickerState(state.song, state.artists), playbackGlassColor,
                onArtist = viewModel::selectArtist, onRetry = viewModel::retry, onDismiss = onBack)
        } else CatalogResolvingPage(state, onBack, viewModel::retry)
    }
}

@Composable
internal fun CatalogResolvingPage(
    state: CatalogEntryState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(Modifier.fillMaxSize().coverAmbientBackground().statusBarsPadding().testTag("catalog_resolving_page")) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(
            start = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset,
            end = PageCardMetrics.HorizontalPadding,
        ),
            verticalAlignment = Alignment.CenterVertically) {
            PageGlassIconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", Modifier.size(PageHeaderMetrics.IconSize))
            }
            Text(if (state.albumRequest) "专辑" else "歌手", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleMedium.copy(
                fontSize = PageHeaderMetrics.CompactTitleSize, lineHeight = PageHeaderMetrics.CompactTitleLineHeight,
                fontWeight = PageHeaderMetrics.TitleWeight,
            ))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (state.albumRequest) ArtworkImage(state.song?.remoteArtworkUrl?.let(Uri::parse), Modifier.size(104.dp), cornerRadius = 20.dp)
            Column(Modifier.weight(1f)) {
                Text(if (state.albumRequest) state.song?.album.orEmpty() else state.song?.artist.orEmpty(), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(12.dp))
                Text(state.song?.source?.displayName.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            }
        }
        when {
            state.error != null -> Column(Modifier.padding(horizontal = PageCardMetrics.HorizontalPadding, vertical = 20.dp)) {
                Text(state.error)
                TextButton(onClick = onRetry) { Text("重试") }
            }
            else -> Box(Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding, vertical = 24.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}
