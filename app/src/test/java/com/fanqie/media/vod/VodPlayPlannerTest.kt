package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S-A3 supplement rules: availability gate + user-side measured media latency
 * ranking (priority dead since 2026-12-07), title matching, direct-media line
 * choice and episode-1 / remembered-episode selection. Pure JVM tests.
 */
class VodPlayPlannerTest {

    private fun summary(
        stableKey: String = "movie-key",
        mergeKey: String = "流浪地球:2019",
        title: String = "流浪地球",
        year: Int? = 2019,
        mediaType: MediaType = MediaType.MOVIE,
    ) = MediaSummary(
        stableKey = stableKey,
        mergeKey = mergeKey,
        title = title,
        year = year,
        mediaType = mediaType,
        cover = null,
        rating = null,
        region = null,
        remarks = null,
        sourceCount = 1,
        bestLine = null,
        genres = emptyList(),
    )

    private fun episode(index: Int, url: String = "https://cdn/x/$index.m3u8") = Episode(
        stableKey = "ep-$index",
        index = index,
        name = "第${index}集",
        playUrl = url,
        lineRef = LineRef("src", "线路1"),
    )

    private fun line(name: String = "线路1", vararg urls: String): Line = Line(
        sourceId = "src",
        lineName = name,
        episodes = urls.mapIndexed { index, url -> episode(index + 1, url) },
    )

    private fun page(summary: MediaSummary, lines: List<Line>): VodDetailPage = VodDetailPage(
        detail = MediaDetail(
            summary = summary,
            intro = null,
            actors = emptyList(),
            director = null,
            doubanId = null,
            metaSource = "maccms",
            lines = lines,
        ),
        lineMismatch = 0,
        skippedSegments = 0,
    )

    private fun candidate(
        id: String,
        health: Double = 0.7,
        healthMeasured: Boolean = true,
        priority: Int = 0,
        enabled: Boolean = true,
        open: Boolean = false,
        startsOk: Int = 0,
        mediaLatencyMs: Long = Long.MAX_VALUE,
    ) = PlaySourceCandidate(
        id = id,
        name = id,
        priority = priority,
        enabled = enabled,
        breakerOpen = open,
        healthScore = health,
        healthMeasured = healthMeasured,
        startsOk = startsOk,
        mediaLatencyMs = mediaLatencyMs,
    )

    @Test
    fun rankSourcesGatesThenSortsByUserSideMediaLatency() {
        val ranked = VodPlayPlanner.rankSources(
            listOf(
                candidate("slow", mediaLatencyMs = 500),
                candidate("disabled", enabled = false, mediaLatencyMs = 10),
                candidate("open", open = true, mediaLatencyMs = 20),
                candidate("below-gate", health = 0.2, mediaLatencyMs = 5),
                candidate("best", mediaLatencyMs = 100),
            ),
        )
        assertEquals(listOf("best", "slow"), ranked.map { it.id })
    }

    @Test
    fun rankSourcesIgnoresPriorityAndKeepsUnmeasuredSourcesLast() {
        val ranked = VodPlayPlanner.rankSources(
            listOf(
                candidate("high-priority-slow", priority = 100, mediaLatencyMs = 900),
                candidate("low-priority-fast", priority = 1, mediaLatencyMs = 100),
                candidate("unmeasured", priority = 200),
            ),
        )
        assertEquals(
            listOf("low-priority-fast", "high-priority-slow", "unmeasured"),
            ranked.map { it.id },
        )
    }

    @Test
    fun rankSourcesUsesStartsOkAsMediaLatencyTieBreaker() {
        val ranked = VodPlayPlanner.rankSources(
            listOf(
                candidate("fewer", startsOk = 2, mediaLatencyMs = 300),
                candidate("more", startsOk = 9, mediaLatencyMs = 300),
            ),
        )
        assertEquals("more", ranked.first().id)
    }

    @Test
    fun pickDetailPrefersTheExactStableKey() {
        val wanted = summary(stableKey = "wanted")
        val pages = listOf(
            page(summary(stableKey = "other", title = "流浪地球 2"), emptyList()),
            page(wanted, emptyList()),
        )
        assertEquals("wanted", VodPlayPlanner.pickDetail(pages, wanted)?.detail?.summary?.stableKey)
    }

    @Test
    fun pickDetailFallsBackToMergeKeyAndYear() {
        val wanted = summary(stableKey = "card-key", mergeKey = "流浪地球:2019", year = 2019)
        val pages = listOf(
            page(summary(stableKey = "remake", mergeKey = "流浪地球:2023", year = 2023), emptyList()),
            page(summary(stableKey = "source-key", mergeKey = "流浪地球:2019", year = 2019), emptyList()),
        )
        assertEquals("source-key", VodPlayPlanner.pickDetail(pages, wanted)?.detail?.summary?.stableKey)
    }

    @Test
    fun pickDetailMatchesPunctuationVariantTitles() {
        val wanted = summary(
            stableKey = "card",
            mergeKey = "苗寨秘事—1935:2026",
            title = "苗寨秘事—1935",
            year = 2026,
        )
        val source = summary(
            stableKey = "source",
            mergeKey = "苗寨秘事1935:2026",
            title = "苗寨秘事1935",
            year = 2026,
        )
        assertEquals(
            "source",
            VodPlayPlanner.pickDetail(listOf(page(source, emptyList())), wanted)?.detail?.summary?.stableKey,
        )
    }

    @Test
    fun pickDetailNeverPlaysAnUnrelatedTitle() {
        val wanted = summary(title = "流浪地球")
        val pages = listOf(page(summary(stableKey = "x", mergeKey = "别的:2020", title = "别的"), emptyList()))
        assertNull(VodPlayPlanner.pickDetail(pages, wanted))
    }

    @Test
    fun pickLinePrefersDirectMediaOverSharePages() {
        val share = line("分享页", "https://site/play/123.html")
        val direct = line("直链", "https://cdn/index.m3u8")
        assertEquals("直链", VodPlayPlanner.pickLine(listOf(share, direct))?.lineName)
    }

    @Test
    fun pickLineSkipsEmptyLines() {
        val empty = Line("src", "空线路", emptyList())
        val direct = line("直链", "https://cdn/a.mp4")
        assertEquals("直链", VodPlayPlanner.pickLine(listOf(empty, direct))?.lineName)
        assertNull(VodPlayPlanner.pickLine(listOf(empty)))
    }

    @Test
    fun movieAlwaysStartsAtTheFirstEpisode() {
        val episodes = listOf(episode(1), episode(2))
        assertEquals(1, VodPlayPlanner.pickEpisode(MediaType.MOVIE, episodes, rememberedIndex = 2)?.index)
    }

    @Test
    fun tvResumesTheRememberedEpisodeWhenItExists() {
        val episodes = listOf(episode(1), episode(2), episode(3))
        assertEquals(3, VodPlayPlanner.pickEpisode(MediaType.TV, episodes, rememberedIndex = 3)?.index)
    }

    @Test
    fun tvFallsBackToEpisodeOneWhenMemoryIsMissingOrStale() {
        val episodes = listOf(episode(1), episode(2))
        assertEquals(1, VodPlayPlanner.pickEpisode(MediaType.TV, episodes, rememberedIndex = null)?.index)
        assertEquals(1, VodPlayPlanner.pickEpisode(MediaType.TV, episodes, rememberedIndex = 99)?.index)
    }

    @Test
    fun searchKeywordKeepsPunctuationAndStripsOnlyTheTrailingYear() {
        val colonTitle = summary(
            mergeKey = "小屁孩日记圣诞节大暴走:2026",
            title = "小屁孩日记：圣诞节大暴走",
            year = 2026,
        )
        assertEquals("小屁孩日记：圣诞节大暴走", VodPlayPlanner.searchKeyword(colonTitle))

        val yearSuffix = summary(mergeKey = "流浪地球:2019", title = "流浪地球 2019")
        assertEquals("流浪地球", VodPlayPlanner.searchKeyword(yearSuffix))
    }

    @Test
    fun searchKeywordsFallsBackToTheNormalizedTitle() {
        val summary = summary(
            mergeKey = "小屁孩日记圣诞节大暴走:2026",
            title = "小屁孩日记：圣诞节大暴走",
            year = 2026,
        )
        assertEquals(
            listOf("小屁孩日记：圣诞节大暴走", "小屁孩日记圣诞节大暴走"),
            VodPlayPlanner.searchKeywords(summary),
        )
    }

    @Test
    fun directMediaDetectionCoversTheCommonExtensions() {
        assertTrue(VodPlayPlanner.isDirectMedia("https://cdn/a.m3u8?token=***"))
        assertTrue(VodPlayPlanner.isDirectMedia("https://cdn/a.mp4"))
        assertTrue(VodPlayPlanner.isDirectMedia("https://cdn/index.m3u8"))
        assertTrue(!VodPlayPlanner.isDirectMedia("https://site/play/123.html"))
    }
}
