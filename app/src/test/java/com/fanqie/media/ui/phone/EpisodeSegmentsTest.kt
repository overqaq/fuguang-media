package com.fanqie.media.ui.phone

import com.fanqie.media.vod.Episode
import com.fanqie.media.vod.LineRef
import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeSegmentsTest {
    private fun episodes(count: Int): List<Episode> =
        (1..count).map {
            Episode(
                stableKey = "ep-$it",
                index = it,
                name = "第${it}集",
                playUrl = "https://example.com/$it.m3u8",
                lineRef = LineRef("src-1", "默认线路"),
            )
        }

    @Test
    fun shortSeriesUsesSingleSegment() {
        val segs = EpisodeSegments.build(episodes(24), reversed = false)
        assertEquals(1, segs.size)
        assertEquals("1-24", segs[0].label)
        assertEquals(24, segs[0].episodes.size)
    }

    @Test
    fun longSeriesSplitsIntoThirtyEpisodeChunksAscendingAndDescending() {
        val asc = EpisodeSegments.build(episodes(82), reversed = false)
        assertEquals(listOf("1-30", "31-60", "61-82"), asc.map { it.label })
        assertEquals(0, EpisodeSegments.segmentIndexFor(asc, 12))
        assertEquals(1, EpisodeSegments.segmentIndexFor(asc, 45))
        assertEquals(2, EpisodeSegments.segmentIndexFor(asc, 80))

        val desc = EpisodeSegments.build(episodes(82), reversed = true)
        assertEquals(listOf("82-53", "52-23", "22-1"), desc.map { it.label })
        assertEquals(0, EpisodeSegments.segmentIndexFor(desc, 80))
        assertEquals(1, EpisodeSegments.segmentIndexFor(desc, 45))
        assertEquals(2, EpisodeSegments.segmentIndexFor(desc, 12))
    }
}
