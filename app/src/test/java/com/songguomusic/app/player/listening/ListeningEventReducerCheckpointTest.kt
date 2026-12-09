package com.songguomusic.app.player.listening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ListeningEventReducerCheckpointTest {
    private val context = ListeningContext(
        trackIdentity = TrackIdentity.Online("netease", "1001"),
        accountScope = ListeningAccountScope.Online("netease", "1"),
        queueItemUid = "q-1",
        playbackGeneration = 1L,
    )

    private fun playingState(posMs: Long, durationMs: Long = 200_000L) = ListeningPlaybackState(
        context = context,
        isActuallyPlaying = true,
        positionMs = posMs,
        mediaDurationMs = durationMs,
        completeDurationMs = durationMs,
    )

    @Test fun checkpointsFireOnMilestonesAnd30sSteadyInterval() {
        var mono = 1_000L
        var epoch = Instant.parse("2026-12-08T02:00:00Z").toEpochMilli()
        val clock = ListeningClock { ListeningTime(mono, epoch, "Asia/Shanghai") }
        val reducer = ListeningEventReducer(
            processSessionId = "sess-1",
            clock = clock,
            idFactory = ListeningIdFactory { "evt-1" },
        )

        var seq = 1L
        val writeTimesMs = mutableListOf<Long>()
        val start = reducer.reduceForPersistence(ListeningInput("sess-1", seq++, playingState(0L)))
        assertNull(start.currentEvent)
        assertEquals("evt-1", reducer.currentEventId)
        assertTrue(start.writes.isEmpty())

        for (sec in 1..90) {
            mono += 1_000L
            epoch += 1_000L
            val out = reducer.reduceForPersistence(ListeningInput("sess-1", seq++, playingState(sec * 1_000L)))
            assertNull(out.currentEvent)
            if (out.writes.isNotEmpty()) {
                writeTimesMs += out.writes.single().snapshot.confirmedListenedMs
            }
        }

        // Expect checkpoints at 30s (effective milestone), 45s (short-listen threshold), and 75s (45s + 30s steady interval).
        assertEquals(listOf(30_000L, 45_000L, 75_000L), writeTimesMs)
        val snap = reducer.currentEvent
        assertNotNull(snap)
        assertEquals(90_000L, snap!!.confirmedListenedMs)
        assertTrue(snap.isEffective)
    }

    @Test fun dayBoundaryCacheSplitsAcrossMidnightAccurately() {
        var mono = 1_000L
        var epoch = Instant.parse("2026-12-08T15:59:58Z").toEpochMilli()
        val clock = ListeningClock { ListeningTime(mono, epoch, "Asia/Shanghai") }
        val reducer = ListeningEventReducer(
            processSessionId = "sess-2",
            clock = clock,
            idFactory = ListeningIdFactory { "evt-midnight" },
        )

        reducer.reduce(ListeningInput("sess-2", 1L, playingState(0L)))
        mono += 5_000L
        epoch += 5_000L
        val out = reducer.reduce(ListeningInput("sess-2", 2L, playingState(5_000L)))
        val segments = out.currentEvent!!.segments
        assertEquals(2, segments.size)
        assertEquals("2026-12-08", segments[0].date)
        assertEquals(2_000L, segments[0].listenedMs)
        assertEquals("2026-12-09", segments[1].date)
        assertEquals(3_000L, segments[1].listenedMs)
    }
}
