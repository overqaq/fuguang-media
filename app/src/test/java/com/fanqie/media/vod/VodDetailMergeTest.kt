package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P5 merge: source labels with the user-side measured latency, lowest-latency
 * default behind the availability gate (2026-12-07 ruling; priority is dead),
 * upstream episode count plus dirty-segment count (US-5), and the metadata
 * block rule that hides missing rating/director/actors entirely (US-8).
 */
class VodDetailMergeTest {

    private fun summary(title: String = "流浪地球", year: Int? = 2019) = MediaSummary(
        stableKey = "stable-$title",
        mergeKey = "$title:${year ?: ""}",
        title = title,
        year = year,
        mediaType = MediaType.MOVIE,
        cover = null,
        rating = null,
        region = null,
        remarks = null,
        sourceCount = 1,
        bestLine = null,
        genres = emptyList(),
    )

    private fun episodes(count: Int): List<Episode> = (1..count).map { index ->
        Episode(
            stableKey = "ep-$index",
            index = index,
            name = "第${index}集",
            playUrl = "https://cdn.example/$index.m3u8",
            lineRef = LineRef("src", "线路1"),
        )
    }

    private fun page(
        title: String = "流浪地球",
        lines: List<Line> = listOf(Line("src-a", "线路1", episodes(36), skippedSegments = 2)),
    ) = VodDetailPage(
        detail = MediaDetail(
            summary = summary(title),
            intro = null,
            actors = emptyList(),
            director = null,
            doubanId = null,
            metaSource = "maccms",
            lines = lines,
        ),
        lineMismatch = 0,
        skippedSegments = 2,
    )

    private fun facts(
        id: String,
        health: Float = 0.7f,
        latency: Long? = 46L,
        priority: Int = 0,
        startsOk: Int = 0,
        probed: Boolean = true,
        enabled: Boolean = true,
        breakerOpen: Boolean = false,
    ) =
        DetailSourceFacts(
            sourceId = id,
            sourceName = "源-$id",
            priority = priority,
            healthScore = health,
            probed = probed,
            enabled = enabled,
            startsOk = startsOk,
            latencyMs = latency,
            breakerOpen = breakerOpen,
        )

    @Test
    fun sourceLabelCarriesNameAndLatency() {
        assertEquals("魔都资源 · 46ms", VodDetailMerge.label("魔都资源", 46L))
        assertEquals("魔都资源 · 2s", VodDetailMerge.label("魔都资源", 2_400L))
        assertEquals("魔都资源", VodDetailMerge.label("魔都资源", null))
        assertEquals("魔都资源", VodDetailMerge.label("魔都资源", 0L))
    }

    @Test
    fun defaultSelectionIsTheLowestMeasuredMediaLatency() {
        // Health is only a gate now: the 0.9 health source is slower than the
        // 0.4 one, so the fast source must be selected.
        val merged = VodDetailMerge.merge(
            facts = listOf(
                facts("src-slow", 0.9f, latency = 7_133L),
                facts("src-fast", 0.4f, latency = 198L),
            ),
            pages = mapOf("src-slow" to page(), "src-fast" to page()),
        )
        assertEquals("src-fast", merged.selectedSourceId)
        assertEquals(listOf("src-fast", "src-slow"), merged.sources.map { it.sourceId })
    }

    @Test
    fun priorityNeverDecidesTheDefaultEvenWhenLatencyTies() {
        // Equal latency: startsOk then sourceId. Priority 100 loses to a 1.
        val merged = VodDetailMerge.merge(
            facts = listOf(
                facts("src-z", latency = 900L, priority = 100),
                facts("src-a", latency = 900L, priority = 1),
            ),
            pages = mapOf("src-z" to page(), "src-a" to page()),
        )
        assertEquals("src-a", merged.selectedSourceId)

        val byStarts = VodDetailMerge.merge(
            facts = listOf(
                facts("src-fewer", latency = 900L, startsOk = 3),
                facts("src-more", latency = 900L, startsOk = 10),
            ),
            pages = mapOf("src-fewer" to page(), "src-more" to page()),
        )
        assertEquals("src-more", byStarts.selectedSourceId)
    }

    @Test
    fun unavailableSourcesSinkToTheBottomButStayInTheList() {
        // bug1（2026-12-22）：探测失败/禁用/跳闸的线路不再被删，而是沉底；
        // 默认选中仍然是健在且最快的那一条。
        val merged = VodDetailMerge.merge(
            facts = listOf(
                // Lowest latency but no probe ever answered => health gate.
                facts("src-dead", health = 0.2f, latency = 50L),
                facts("src-disabled", enabled = false, latency = 100L),
                facts("src-tripped", breakerOpen = true, latency = 120L),
                facts("src-ok", health = 0.7f, latency = 900L),
            ),
            pages = mapOf(
                "src-dead" to page(),
                "src-disabled" to page(),
                "src-tripped" to page(),
                "src-ok" to page(),
            ),
        )
        assertEquals(
            listOf("src-ok", "src-dead", "src-disabled", "src-tripped"),
            merged.sources.map { it.sourceId },
        )
        assertEquals("src-ok", merged.selectedSourceId)
    }

    @Test
    fun anUnprobedSourceIsNotGatedOutBeforeT1Finishes() {
        val merged = VodDetailMerge.merge(
            facts = listOf(
                facts("src-unprobed", health = 0f, probed = false, latency = 400L),
                facts("src-measured", health = 0.7f, latency = 900L),
            ),
            pages = mapOf("src-unprobed" to page(), "src-measured" to page()),
        )
        assertEquals(listOf("src-unprobed", "src-measured"), merged.sources.map { it.sourceId })
    }

    @Test
    fun episodeCountAndSkippedSegmentsComeFromTheUpstreamLine() {
        val merged = VodDetailMerge.merge(
            facts = listOf(facts("src-a", 0.9f)),
            pages = mapOf("src-a" to page()),
        )
        assertEquals(36, merged.sources.first().episodeCount)
        assertEquals(2, merged.sources.first().skippedSegments)
        assertEquals(36, merged.episodes.size)
        assertTrue(merged.episodes.all { it.index in 1..36 })
    }

    @Test
    fun aSourceWithoutAPlayableLineIsHiddenWhenSomethingElsePlays() {
        // 2026-12-22 老板改口径：不可用的线路直接隐藏，不再沉底展示。
        val empty = page(lines = listOf(Line("src-b", "空线路", emptyList())))
        val merged = VodDetailMerge.merge(
            facts = listOf(facts("src-a", 0.5f), facts("src-b", 0.9f)),
            pages = mapOf("src-a" to page(), "src-b" to empty),
            stableKey = "hide-test-" + System.nanoTime(),
        )
        assertEquals(listOf("src-a"), merged.sources.map { it.sourceId })
        assertEquals("src-a", merged.selectedSourceId)
    }

    @Test
    fun allUnavailableSourcesAreStillShownSoThePageIsNeverEmpty() {
        // 全部线路都不可用时不能全隐藏，否则详情页空得什么都不剩。
        val emptyA = page("甲", lines = listOf(Line("src-a", "空", emptyList())))
        val emptyB = page("乙", lines = listOf(Line("src-b", "空", emptyList())))
        val merged = VodDetailMerge.merge(
            facts = listOf(facts("src-a", 0.9f, latency = 100L), facts("src-b", 0.9f, latency = 200L)),
            pages = mapOf("src-a" to emptyA, "src-b" to emptyB),
            stableKey = "alldead-test-" + System.nanoTime(),
        )
        assertEquals(listOf("src-a", "src-b"), merged.sources.map { it.sourceId })
    }

    @Test
    fun metadataBlockHidesWhenEverythingIsMissing() {
        assertFalse(VodDetailMerge.metadataVisible(null, null, emptyList()))
        assertFalse(VodDetailMerge.metadataVisible(0f, "  ", emptyList()))
        assertTrue(VodDetailMerge.metadataVisible(8.7f, null, emptyList()))
        assertTrue(VodDetailMerge.metadataVisible(null, "郭帆", emptyList()))
        assertTrue(VodDetailMerge.metadataVisible(null, null, listOf("吴京")))
        assertNull(VodDetailMerge.ratingLabel(0f))
        assertEquals("8.7", VodDetailMerge.ratingLabel(8.74f))
    }

    @Test
    fun onlyLongIntrosGetAnExpander() {
        assertFalse(VodDetailMerge.introExpandable("很短"))
        assertFalse(VodDetailMerge.introExpandable(null))
        assertTrue(VodDetailMerge.introExpandable("字".repeat(121)))
    }
}
