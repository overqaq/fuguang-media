package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * §7.4 evidence lines and the US-3 record decoupling. Every expected string is
 * copied from the spec so a format drift fails the build, not the manual run.
 */
class VodProgressTest {

    @Test
    fun writebackRunsEveryFiveSeconds() {
        assertTrue(VodProgress.due(lastWriteAt = 0L, now = 1_000L))
        assertFalse(VodProgress.due(lastWriteAt = 10_000L, now = 12_000L))
        assertTrue(VodProgress.due(lastWriteAt = 10_000L, now = 15_000L))
    }

    @Test
    fun theAnchorNeverContainsASourceId() {
        val first = VodProgress.anchor("movie", "abc123")
        val second = VodProgress.anchor("movie", "abc123")
        assertTrue(VodProgress.sameAnchor(first, second))
        assertFalse(first.contains("src-a"))
        assertEquals("tv|abc123", VodProgress.anchor("tv", "abc123"))
    }

    @Test
    fun resumePositionKeepsTheMillisecondUnlessFinished() {
        assertEquals(1_200_000L, VodProgress.resumePosition(false, 1_200_000L, 2_400_000L))
        assertEquals(0L, VodProgress.resumePosition(true, 1_200_000L, 2_400_000L))
        assertEquals(0L, VodProgress.resumePosition(false, 0L, 0L))
        assertEquals(0L, VodProgress.resumePosition(false, 2_400_000L, 2_400_000L))
    }

    @Test
    fun historyWriteLineMatchesTheSpec() {
        assertEquals(
            "HISTORY_WRITE category=movie stable=abc123 ep=3 position_ms=1200000 source=src-a",
            VodProgress.historyLine(
                category = "movie",
                stableKey = "abc123",
                episode = 3,
                positionMs = 1_200_000L,
                sourceId = "src-a",
            ),
        )
    }

    @Test
    fun resumeLineKeepsEpisodeAndPositionButChangesSource() {
        assertEquals(
            "RESUME stable=abc123 ep=3 position_ms=1200000 source=src-b",
            VodProgress.resumeLine(
                stableKey = "abc123",
                episode = 3,
                positionMs = 1_200_000L,
                sourceId = "src-b",
            ),
        )
    }

    @Test
    fun episodesLineMatchesTheSpec() {
        assertEquals(
            "EPISODES stable=abc123 line=线路1 count=36 skipped=0",
            VodProgress.episodesLine("abc123", "线路1", 36, 0),
        )
        assertEquals(
            "EPISODES stable=abc123 line=线路1 count=35 skipped=2",
            VodProgress.episodesLine("abc123", "线路1", 35, 2),
        )
    }

    @Test
    fun firstFrameLineUsesTheSpecCategoryVocabulary() {
        assertEquals(
            "FIRST_FRAME category=movie elapsed_ms=4120 source=src-a line=线路1",
            VodProgress.firstFrameLine("movie", 4_120L, "src-a", "线路1"),
        )
    }
}
