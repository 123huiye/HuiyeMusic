package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.musicarchive.*
import com.songguomusic.app.ui.theme.SongText as Text

internal val LocalArchiveHiddenSources = compositionLocalOf { emptyMap<Pair<String, String>, Set<Rect>>() }

/** The source and moving identity never paint the same cover or text twice. */
@Composable
internal fun Modifier.archiveIdentity(reference: MusicArchiveTrackReference? = null, onBounds: (Rect) -> Unit = {}): Modifier {
    val sources = LocalArchiveHiddenSources.current
    val hidden = reference?.let { sources[it.accountScopeKey to it.trackKey] }.orEmpty()
    var bounds by remember { mutableStateOf(Rect.Zero) }
    return onGloballyPositioned {
        bounds = it.boundsInWindow()
        onBounds(bounds)
    }.drawWithContent {
        // Follow placement changes only while a detail layer can hide this source.
        if (hidden.isEmpty() || bounds !in hidden) drawContent()
    }
}

internal fun archiveReferenceKey(reference: MusicArchiveTrackReference, context: String) =
    "$context:track:${reference.accountScopeKey}:${reference.trackKey}"

internal fun ArchivePageItems.trackHistorySections(
    session: ArchiveDetailSession,
    target: ArchiveDetail.Track,
    state: MusicArchiveState,
    actions: MusicArchiveActions,
) {
    val reference = target.reference
    val history = state.trackHistory?.takeIf { it.reference.sameSong(reference) }
    val track = history?.track
    val index = state.collection.indexOfFirst { it.sameSong(reference) }
    item("track-identity") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).testTag("archive_track_detail")) {
            Box(Modifier.fillMaxWidth(.64f).aspectRatio(1f).align(Alignment.CenterHorizontally)
                .onGloballyPositioned { coordinates -> session.updateIdentityBounds("cover", coordinates) })
            Spacer(Modifier.height(20.dp))
            Text(reference.metadata.title.ifBlank { "未保存歌名" }, Modifier.onGloballyPositioned {
                session.updateIdentityBounds("title", it)
            }.graphicsLayer { alpha = if (session.sourceTitle != null) 0f else 1f },
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
            Text(reference.metadata.artist.ifBlank { "未保存歌手" }, Modifier.padding(top = 6.dp).onGloballyPositioned {
                session.updateIdentityBounds("artist", it)
            }.graphicsLayer { alpha = if (session.sourceArtist != null) 0f else 1f },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            (track?.entry?.source ?: target.snapshot?.entry?.source)?.let { source ->
                Text(com.songguomusic.app.data.model.MusicSource.entries.firstOrNull { it.name == source }?.displayName
                    ?: source, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ actions.play(reference) }, enabled = state.operation == null,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("archive_track_replay")) { Text("回听") }
                TextButton({ actions.collectTrack(reference) }, enabled = !state.collectionSaving,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("archive_track_collect")) {
                    Text(if (index >= 0) "移出珍藏" else "加入珍藏")
                }
            }
            if (index >= 0) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("第 ${index + 1} 位", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton({ actions.moveCollectedTrack(reference, -1) }, enabled = index > 0 && !state.collectionSaving,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("archive_collection_move_previous")) { Text("向前") }
                TextButton({ actions.moveCollectedTrack(reference, 1) }, enabled = index < state.collection.lastIndex && !state.collectionSaving,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("archive_collection_move_next")) { Text("向后") }
            }
            track?.let {
                Text("本机首次记录 ${it.firstDate}", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("最近聆听 ${it.lastDate}", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${it.recordDays} 天 · ${it.eventCount} 次 · ${compactArchiveDuration(it.periodListenedMs)}",
                    Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium)
            }
            state.collectionError?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall) }
        }
    }
    items(history?.days.orEmpty(), key = { "track-day:${it.date}" }, contentType = { "archive_track_day" }) { day ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp).heightIn(min = 64.dp)
            .clickable { actions.day(day.date) }.testTag("archive_track_day_${day.date}"),
            verticalAlignment = Alignment.CenterVertically) {
            Text("${day.date.year}.${day.date.monthValue}.${day.date.dayOfMonth}", Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge)
            Text("${day.eventCount} 次 · ${compactArchiveDuration(day.listenedMs)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (state.trackHistoryLoading) item("track-loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp)) }
    if (state.trackHistoryError != null) item("track-error") {
        ArchiveInlineError(state.trackHistoryError) { actions.loadTrack(reference) }
    }
    if (history?.nextBefore != null) item("track-more") {
        TextButton({ actions.moreTrackDays(reference) }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = !state.trackHistoryLoading) { Text("更多日期") }
    }
    if (history != null && track == null) item("track-no-history") {
        Text("暂无符合当前设置的聆听记录", Modifier.padding(24.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
