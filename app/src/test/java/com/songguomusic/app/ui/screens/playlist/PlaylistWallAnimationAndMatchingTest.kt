package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.artworkMemoryMatchIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistWallAnimationAndMatchingTest {
    @Test fun memoryMatchIdentityAlignsSizeBucketsAcrossPublicCdns() {
        val neteaseOriginal = "https://p2.music.126.net/abcDEF123==/10995116999.jpg"
        val neteaseThumb = "https://p4.music.126.net/abcDEF123==/10995116999.jpg?param=160y160"
        val neteaseWall = "https://p1.music.126.net/abcDEF123==/10995116999.jpg?param=300y300"
        assertEquals(artworkMemoryMatchIdentity(neteaseOriginal), artworkMemoryMatchIdentity(neteaseThumb))
        assertEquals(artworkMemoryMatchIdentity(neteaseOriginal), artworkMemoryMatchIdentity(neteaseWall))
        // Display identity retains explicit query parameters while normalizing shards.
        assertNotEquals(artworkDisplayIdentity(neteaseOriginal), artworkDisplayIdentity(neteaseThumb))

        val signed = "https://p1.music.126.net/abc.jpg?param=160y160&token=secret"
        assertEquals(signed, artworkMemoryMatchIdentity(signed))

        val qqSmall = "https://y.gtimg.cn/music/photo_new/T002R150x150M000001abc.jpg"
        val qqMedium = "https://y.gtimg.cn/music/photo_new/T002R300x300M000001abc.jpg"
        val qqLarge = "https://y.gtimg.cn/music/photo_new/T002R500x500M000001abc.jpg"
        assertEquals(artworkMemoryMatchIdentity(qqSmall), artworkMemoryMatchIdentity(qqMedium))
        assertEquals(artworkMemoryMatchIdentity(qqMedium), artworkMemoryMatchIdentity(qqLarge))

        val kugou240 = "https://imge.kugou.com/stdmusic/240/20250101/cover.jpg"
        val kugou480 = "https://imge.kugou.com/stdmusic/480/20250101/cover.jpg"
        assertEquals(artworkMemoryMatchIdentity(kugou240), artworkMemoryMatchIdentity(kugou480))
    }

    @Test fun coalesceGateWaitsForBatchWhenMultipleCoversPending() {
        assertFalse(isPlaylistWallCoalesceReady(artworkDataReady = false, distinctCandidateCount = 1, readyDistinctCount = 1, hasRearCandidates = false))
        assertFalse(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 17, readyDistinctCount = 1, hasRearCandidates = true))
        assertTrue(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 17, readyDistinctCount = 9, hasRearCandidates = true))
        assertTrue(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 4, readyDistinctCount = 4, hasRearCandidates = true))
        assertTrue(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 1, readyDistinctCount = 1, hasRearCandidates = false))
    }

    @Test fun singleHeroCandidateDoesNotReplicateAcross17SlotsBeforeSongsArrive() {
        val heroOnly = selectStablePlaylistWallSlots(listOf("hero"), setOf("hero"), "hero")
        assertEquals(listOf("hero"), heroOnly)

        val candidates = (0 until 17).map { "c$it" }
        val fullReady = selectStablePlaylistWallSlots(candidates, candidates.toSet(), "c0")
        assertEquals(candidates, fullReady)
    }

    @Test fun staggeredTileEntrancePhaseIsMonotonicAndOrdered() {
        assertEquals(0f, playlistWallTileEntrancePhase(0f, 0f), 1e-4f)
        assertEquals(1f, playlistWallTileEntrancePhase(1f, 0.28f), 1e-4f)
        assertEquals(0f, playlistWallTileEntrancePhase(0.10f, 0.16f), 1e-4f)
        val centerAtMid = playlistWallTileEntrancePhase(0.45f, 0f)
        val rearAtMid = playlistWallTileEntrancePhase(0.45f, rearTileEntranceDelay(3))
        val lowerAtMid = playlistWallTileEntrancePhase(0.45f, lowerTileEntranceDelay(1, 1))
        assertTrue(centerAtMid > rearAtMid)
        assertTrue(rearAtMid > lowerAtMid)
        assertTrue(lowerAtMid > 0f)
        // Upper-bottom and lower-top tile delays must overlap seamlessly with no seam pause.
        assertTrue(lowerTileEntranceDelay(0, 0) <= rearTileEntranceDelay(7))
    }

    @Test fun dailyCdRendererWhitelistAcceptsAllNativeCoverFormats() {
        val jsFile = java.io.File("src/main/assets/daily_cd/renderer.js")
            .takeIf { it.isFile }
            ?: java.io.File("app/src/main/assets/daily_cd/renderer.js")
        assertTrue("daily_cd/renderer.js should exist", jsFile.isFile)
        val source = jsFile.readText()
        val match = Regex("""/\^\\/daily_cd\\/cover\\/[^;]+/""").find(source)
        assertTrue("cover path regex should be present in renderer.js", match != null)
        val pattern = match!!.value.removePrefix("/").removeSuffix("/").replace("\\/", "/")
        val regex = Regex(pattern)
        assertTrue(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.webp"))
        assertTrue(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.jpg"))
        assertTrue(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.png"))
        assertFalse(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.svg"))
        assertFalse(regex.matches("/daily_cd/cover/1-2/../secret.webp"))
    }
}
