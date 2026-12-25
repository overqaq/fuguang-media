package com.fanqie.media.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerCinemaPrefsTest {

    @Test
    fun aspectModeCyclesAndParsesSafely() {
        assertEquals(VideoAspectMode.FILL, VideoAspectMode.FIT.next())
        assertEquals(VideoAspectMode.STRETCH, VideoAspectMode.FILL.next())
        assertEquals(VideoAspectMode.FIT, VideoAspectMode.STRETCH.next())
        assertEquals(VideoAspectMode.FIT, VideoAspectMode.fromKey(null))
        assertEquals(VideoAspectMode.FIT, VideoAspectMode.fromKey("unknown"))
        assertEquals(VideoAspectMode.FILL, VideoAspectMode.fromKey("fill"))
    }

    @Test
    fun skipIntroAndOutroRulesGuardShortClipsAndBoundaries() {
        assertTrue(SkipSegmentOptions.shouldAutoSkipIntro(introSeconds = 90, positionMs = 1_500L, durationMs = 2_400_000L))
        assertFalse(SkipSegmentOptions.shouldAutoSkipIntro(introSeconds = 0, positionMs = 1_500L, durationMs = 2_400_000L))
        assertFalse(SkipSegmentOptions.shouldAutoSkipIntro(introSeconds = 90, positionMs = 25_000L, durationMs = 2_400_000L))
        assertFalse(SkipSegmentOptions.shouldAutoSkipIntro(introSeconds = 90, positionMs = 1_000L, durationMs = 95_000L))

        assertTrue(SkipSegmentOptions.shouldTriggerOutroSkip(outroSeconds = 90, positionMs = 2_320_000L, durationMs = 2_400_000L))
        assertFalse(SkipSegmentOptions.shouldTriggerOutroSkip(outroSeconds = 90, positionMs = 2_000_000L, durationMs = 2_400_000L))
        assertFalse(SkipSegmentOptions.shouldTriggerOutroSkip(outroSeconds = 90, positionMs = 10_000L, durationMs = 80_000L))
        assertFalse(SkipSegmentOptions.shouldTriggerOutroSkip(outroSeconds = 0, positionMs = 2_390_000L, durationMs = 2_400_000L))
    }

    @Test
    fun skipSegmentLabelsFormatCleanly() {
        assertEquals("关", SkipSegmentOptions.format(0))
        assertEquals("30秒", SkipSegmentOptions.format(30))
        assertEquals("1分钟", SkipSegmentOptions.format(60))
        assertEquals("1分30秒", SkipSegmentOptions.format(90))
        assertEquals("2分钟", SkipSegmentOptions.format(120))
    }

    @Test
    fun streamStatsResolutionAndFpsBadges() {
        val uhd = PlayerStreamStats(width = 3840, height = 2160, fps = 60f, videoCodec = "H.265")
        assertEquals("4K", uhd.resolutionBadge)
        assertEquals("60fps", uhd.fpsBadge)
        assertEquals("4K · 60fps · H.265", uhd.compactSummary)

        val fhd = PlayerStreamStats(width = 1920, height = 1080, fps = 24f, videoCodec = "H.264")
        assertEquals("1080P", fhd.resolutionBadge)
        assertNull(fhd.fpsBadge)
        assertEquals("1080P · H.264", fhd.compactSummary)

        val empty = PlayerStreamStats()
        assertNull(empty.resolutionBadge)
        assertEquals("检测中", empty.resolutionText)
    }

    @Test
    fun durationAndTimerFormatting() {
        assertEquals("00:00", PlayerRuntimeInspector.formatDuration(0L))
        assertEquals("02:05", PlayerRuntimeInspector.formatDuration(125_000L))
        assertEquals("1:05:09", PlayerRuntimeInspector.formatDuration(3_909_000L))
        assertEquals("15:00", PlayerRuntimeInspector.formatRemainingTimer(15 * 60_000L))
    }
}
