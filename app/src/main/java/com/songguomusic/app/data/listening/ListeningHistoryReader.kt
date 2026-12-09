package com.songguomusic.app.data.listening

import com.songguomusic.app.player.listening.ListeningTime
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Read-only history queries. No credential, account mutation or playback resolver enters here. */
class ListeningHistoryReader internal constructor(private val source: ListeningHistorySource) {
    fun observeDaySummary(date: LocalDate): Flow<ListeningHistoryDaySummary> = source.observeDaySummary(date)
    fun observeChanges(): Flow<Long> = source.observeChanges()

    suspend fun page(
        query: ListeningHistoryQuery,
        limit: Int = 40,
        cursor: ListeningHistoryCursor? = null,
    ): ListeningHistoryPage = withContext(Dispatchers.IO) {
        require(limit in 1..200)
        val normalized = query.normalized()
        cursor?.let {
            require(it.query == normalized) { "分页位置不属于当前查找条件" }
            require(it.upperRecordedOrder >= 0 && it.beforeRecordedOrder > 0)
        }
        source.initialize()
        val upperOrder = cursor?.upperRecordedOrder ?: source.upperOrder()
        val beforeOrder = cursor?.beforeRecordedOrder ?: exclusiveUpperOrder(upperOrder)
        readPage(normalized, limit, upperOrder, beforeOrder)
    }

    suspend fun event(eventId: String, date: LocalDate? = null): ListeningHistoryEntry? = withContext(Dispatchers.IO) {
        require(eventId.isNotBlank())
        source.initialize()
        source.event(eventId)?.toHistoryEntry(ListeningHistoryQuery(from = date, to = date))
    }

    /** Locate without reading every newer page. The returned list starts at the requested event. */
    suspend fun pageFrom(eventId: String, date: LocalDate, limit: Int = 40): ListeningHistoryPage? = withContext(Dispatchers.IO) {
        require(limit in 1..200 && eventId.isNotBlank())
        source.initialize()
        val query = ListeningHistoryQuery(from = date, to = date)
        val target = source.event(eventId)?.toHistoryEntry(query) ?: return@withContext null
        readPage(query, limit, source.upperOrder(), exclusiveUpperOrder(target.recordedOrder)).takeIf {
            // Management may delete the event between the two read-only queries.
            it.entries.firstOrNull()?.eventId == eventId
        }
    }

    private suspend fun readPage(query: ListeningHistoryQuery, limit: Int, upperOrder: Long, initialBeforeOrder: Long): ListeningHistoryPage {
        if (upperOrder == 0L) return ListeningHistoryPage(emptyList(), null, 0, 0)
        val matches = ArrayList<ListeningHistoryEntry>(limit + 1)
        var beforeOrder = initialBeforeOrder
        var scanned = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            // Date/source predicates run in SQLite. Metadata is decoded a batch at a time so
            // Android releases without JSON1 still implement exact title/artist text matching.
            val rows = source.page(query, upperOrder, beforeOrder, BATCH_SIZE)
            if (rows.isEmpty()) break
            for (row in rows) {
                currentCoroutineContext().ensureActive()
                scanned = Math.incrementExact(scanned)
                val entry = row.toHistoryEntry(query)
                if (entry != null) matches += entry
                if (matches.size > limit) {
                    val entries = matches.take(limit)
                    return ListeningHistoryPage(entries, ListeningHistoryCursor(upperOrder, entries.last().recordedOrder, query), upperOrder, scanned)
                }
            }
            beforeOrder = rows.last().recordedOrder
            if (rows.size < BATCH_SIZE) break
        }
        return ListeningHistoryPage(matches, null, upperOrder, scanned)
    }

    private fun exclusiveUpperOrder(order: Long) = Math.incrementExact(order)

    private companion object { const val BATCH_SIZE = 200 }
}

internal interface ListeningHistorySource {
    suspend fun initialize()
    suspend fun upperOrder(): Long
    suspend fun event(eventId: String): ListeningStoredEvent?
    suspend fun page(query: ListeningHistoryQuery, upperOrder: Long, beforeOrder: Long, limit: Int): List<ListeningStoredEvent>
    fun observeDaySummary(date: LocalDate): Flow<ListeningHistoryDaySummary>
    fun observeChanges(): Flow<Long>
}

internal fun ListeningStoredEvent.toHistoryEntry(query: ListeningHistoryQuery): ListeningHistoryEntry? {
    if (query.keyword.isNotEmpty() && !metadata.title.contains(query.keyword, ignoreCase = true) &&
        !metadata.artist.contains(query.keyword, ignoreCase = true)) return null
    val snapshot = ListeningRecordCodec.decode(snapshotJson)
    val source = when (val identity = snapshot.context.trackIdentity) {
        is com.songguomusic.app.player.listening.TrackIdentity.Online -> identity.source
        is com.songguomusic.app.player.listening.TrackIdentity.Local -> "LOCAL"
    }
    if (query.source != null && source != query.source &&
        !(query.source == "PLUGIN" && source.startsWith("PLUGIN:"))) return null
    val matchingSegments = snapshot.segments.filter { segment ->
        val date = LocalDate.parse(segment.date)
        (query.from == null || !date.isBefore(query.from)) && (query.to == null || !date.isAfter(query.to))
    }
    val date = matchingSegments.maxOfOrNull { LocalDate.parse(it.date) } ?: return null
    val onDay = matchingSegments.filter { LocalDate.parse(it.date) == date }
    val first = onDay.first()
    val last = onDay.last()
    return ListeningHistoryEntry(eventId, recordedOrder, snapshot, metadata, date,
        onDay.fold(0L) { sum, segment -> Math.addExact(sum, segment.listenedMs) },
        ListeningTime(first.startedAtMonotonicMs, first.startedAtEpochMs, first.zoneId),
        ListeningTime(last.endedAtMonotonicMs, last.endedAtEpochMs, last.zoneId),
        snapshot.segments.map { it.date }.distinct().size > 1)
}
