package com.songguomusic.app.data.musicarchive

import com.songguomusic.app.data.listening.ListeningHistoryEntry
import com.songguomusic.app.data.listening.ListeningTrackMetadata
import com.songguomusic.app.data.listening.accountKey
import com.songguomusic.app.data.listening.trackKey
import java.time.LocalDate
import kotlinx.serialization.Serializable

enum class MusicArchiveMood(val label: String) {
    CALM("平静"), JOY("开心"), NOSTALGIA("怀念"), SAD("难过"), ENERGY("充满力量"),
}

/** Only an original identity and display snapshot survive independently of listening activity. */
@Serializable
data class MusicArchiveTrackReference(
    val eventId: String,
    val trackKey: String,
    val accountScopeKey: String,
    val metadata: ListeningTrackMetadata,
    val activityDate: String,
)

@Serializable
data class MusicArchiveMemory(
    val id: String,
    val date: String,
    val story: String,
    val mood: String? = null,
    val pinned: Boolean = false,
    val track: MusicArchiveTrackReference? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class MusicArchiveBackup(val memories: List<MusicArchiveMemory> = emptyList())

data class MusicArchiveMemoryDraft(
    val id: String? = null,
    val date: LocalDate,
    val story: String,
    val mood: String? = null,
    val pinned: Boolean = false,
    val track: MusicArchiveTrackReference? = null,
)

/** Totals belong to every matching segment, rather than the representative entry's last day. */
data class MusicArchiveTrack(
    val entry: ListeningHistoryEntry,
    val periodListenedMs: Long,
    val eventCount: Int,
    val recordDays: Int,
    val firstDate: LocalDate,
    val lastDate: LocalDate,
) {
    fun reference() = MusicArchiveTrackReference(
        entry.eventId,
        trackKey(entry.snapshot.context.trackIdentity),
        accountKey(entry.snapshot.context.accountScope),
        entry.metadata,
        entry.date.toString(),
    )
}

/** Distinct scoped songs ranked by saved playback-event count, decoded one page at a time. */
data class MusicArchiveDay(
    val date: LocalDate,
    val recordedListenedMs: Long,
    val legacyListenedMs: Long,
    val totalTrackCount: Int,
    val eventCount: Int,
    val tracks: List<MusicArchiveTrack>,
    val nextOffset: Int?,
)

data class MusicArchiveCalendarCover(val date: LocalDate, val reference: MusicArchiveTrackReference)

/** Matching positive day segments, with scoped songs counted once per calendar date. */
data class MusicArchiveCalendarDay(val date: LocalDate, val listenedMs: Long, val songCount: Int)

data class MusicArchiveTrackDay(val date: LocalDate, val listenedMs: Long, val eventCount: Int)

data class MusicArchiveTrackHistory(
    val reference: MusicArchiveTrackReference,
    val track: MusicArchiveTrack?,
    val days: List<MusicArchiveTrackDay>,
    val nextBefore: LocalDate?,
)

fun MusicArchiveTrackReference.sameSong(other: MusicArchiveTrackReference): Boolean =
    trackKey == other.trackKey && accountScopeKey == other.accountScopeKey
