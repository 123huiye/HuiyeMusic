package com.songguomusic.app.ui.screens.home

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.musicarchive.MusicArchiveTrack
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.theme.SongText as Text

/** Stable named page sections let the former navigation controls scroll within one route. */
internal class ArchivePageItems {
    class Section(val key: String, val content: @Composable () -> Unit)
    val entries = mutableListOf<Section>()
    fun item(key: String, content: @Composable () -> Unit) { entries += Section(key, content) }
    fun <T> items(
        values: List<T>,
        key: (T) -> String,
        @Suppress("UNUSED_PARAMETER") contentType: ((T) -> String)? = null,
        content: @Composable (T) -> Unit,
    ) {
        values.forEach { value -> item(key(value)) { content(value) } }
    }
}

@Composable
internal fun ArchiveFullTrackRow(
    track: MusicArchiveTrack,
    actions: MusicArchiveActions,
    palette: ListeningCardPalette,
    onBoundsChanged: (MusicArchiveTrack, Rect) -> Unit = { _, _ -> },
    daily: Boolean = false,
    enabled: Boolean = true,
    onOpenWithCover: ((MusicArchiveTrack, ArchiveDetailCoverCarry?) -> Unit)? = null,
) {
    val reference = track.reference()
    val coverUri = reference.metadata.coverUri?.let(Uri::parse)
    val retainedCover = if (onOpenWithCover != null) {
        remember(reference.eventId, reference.accountScopeKey, reference.trackKey, coverUri) {
            arrayOfNulls<Painter>(1)
        }
    } else null
    val title = track.entry.metadata.title.ifBlank { "未保存歌名" }
    val coverCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val summary = if (daily) "${track.eventCount} 次 · ${compactArchiveDuration(track.periodListenedMs)}"
        else "${track.recordDays} 天 · ${track.eventCount} 次 · ${compactArchiveDuration(track.periodListenedMs)}"
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Row(
            Modifier.fillMaxWidth().testTag("archive_full_track_${track.entry.eventId}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 82.dp)
                    .clickable(enabled = enabled, role = Role.Button) {
                        coverCoordinates[0]?.takeIf { it.isAttached }?.let { onBoundsChanged(track, it.boundsInRoot()) }
                        if (onOpenWithCover != null) {
                            val sourcePainter = retainedCover?.get(0)
                            onOpenWithCover(track, sourcePainter?.let { ArchiveDetailCoverCarry(reference, it) })
                        } else actions.track(track)
                    }
                    .testTag("archive_full_track_open_${track.entry.eventId}").padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArtworkImage(
                    coverUri,
                    Modifier.size(ArchiveSongRowCoverSize)
                        .onGloballyPositioned {
                            coverCoordinates[0] = it
                            onBoundsChanged(track, it.boundsInRoot())
                        }.archiveIdentity(reference),
                    cornerRadius = 12.dp,
                    fallbackSeed = track.entry.eventId,
                    onSuccessfulPainter = retainedCover?.let { cover ->
                        { loadedUri: Uri, painter: Painter ->
                            if (loadedUri == coverUri) cover[0] = painter
                        }
                    },
                )
                Column(Modifier.weight(1f).padding(start = ArchiveSongRowTextGap)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        track.entry.metadata.artist.ifBlank { "未保存歌手" },
                        Modifier.padding(top = 3.dp),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        summary,
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            GlassIconButton(
                onClick = { actions.play(track.reference()) },
                modifier = Modifier.size(48.dp).testTag("archive_full_track_play_${track.entry.eventId}"),
                enabled = enabled,
            ) {
                SoftLiquidIcon(SoftLiquidGlyph.PLAY, contentDescription = "回听$title", modifier = Modifier.size(22.dp), tint = palette.accent)
            }
        }
        HorizontalDivider(
            Modifier.padding(start = ArchiveSongRowCoverSize + ArchiveSongRowTextGap),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .07f),
        )
    }
}
