package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec §3.1 dirty-data contract for vod_play_url:
 * `$$$` lines, `#` episodes, `name$url` segments, dirty segments counted,
 * unequal line counts aligned to the smaller side.
 */
class VodPlayUrlParseTest {

    @Test
    fun parseCasesMatchSpec() {
        // --- multi_line: two vod_play_from lines, each with its own episodes ---
        val multiLine = VodPlayUrlParser.parse(
            playFrom = "腾讯\$\$\$爱奇艺",
            playUrl = "第01集\$https://v.qq.example/1.m3u8#第02集\$https://v.qq.example/2.m3u8" +
                "\$\$\$" +
                "第01集\$https://iq.example/1.m3u8#第02集\$https://iq.example/2.m3u8" +
                "#第03集\$https://iq.example/3.m3u8",
            sourceId = "mock",
        ) { index -> "mock-ep-$index" }
        assertEquals(2, multiLine.lines.size)
        assertEquals("腾讯", multiLine.lines[0].lineName)
        assertEquals("爱奇艺", multiLine.lines[1].lineName)
        assertEquals(2, multiLine.lines[0].episodes.size)
        assertEquals(3, multiLine.lines[1].episodes.size)
        assertEquals(0, multiLine.lineMismatch)
        assertEquals(0, multiLine.lines.sumOf { it.skippedSegments })
        assertEquals(
            LineRef("mock", "爱奇艺"),
            multiLine.lines[1].episodes[2].lineRef,
        )
        println("PARSE_CASE multi_line=ok lines=2 episodes=2/3 mismatch=0 skipped=0")

        // --- multi_ep: one line, three episodes, 1-based indexes and stable keys ---
        val multiEp = VodPlayUrlParser.parse(
            playFrom = "m3u8",
            playUrl = "第1集\$https://v.example/e1.m3u8#第2集\$https://v.example/e2.m3u8" +
                "#第3集\$https://v.example/e3.m3u8",
            sourceId = "mock",
        ) { index -> "ep-$index" }
        assertEquals(1, multiEp.lines.size)
        assertEquals(3, multiEp.lines[0].episodes.size)
        assertEquals(listOf(1, 2, 3), multiEp.lines[0].episodes.map { it.index })
        assertEquals(listOf("ep-1", "ep-2", "ep-3"), multiEp.lines[0].episodes.map { it.stableKey })
        assertEquals("第3集", multiEp.lines[0].episodes[2].name)
        println("PARSE_CASE multi_ep=ok episodes=3 indexes=1,2,3")

        // --- no_dollar: a segment without `$` is skipped and counted ---
        val noDollar = VodPlayUrlParser.parse(
            playFrom = "m3u8",
            playUrl = "第01集\$https://v.example/1.m3u8#第02集#第03集\$https://v.example/3.m3u8",
            sourceId = "mock",
        )
        assertEquals(1, noDollar.lines.size)
        assertEquals(2, noDollar.lines[0].episodes.size)
        assertEquals(1, noDollar.lines[0].skippedSegments)
        assertEquals(listOf("第01集", "第03集"), noDollar.lines[0].episodes.map { it.name })
        assertEquals(listOf(1, 2), noDollar.lines[0].episodes.map { it.index })
        println(
            "PARSE_CASE no_dollar=ok skipped_segments=${noDollar.lines[0].skippedSegments}" +
                " episodes=${noDollar.lines[0].episodes.size}",
        )

        // --- line_mismatch: 2 play_from lines vs 3 play_url lines ---
        val mismatched = VodPlayUrlParser.parse(
            playFrom = "线路A\$\$\$线路B",
            playUrl = "第1集\$https://a.example/1#第2集\$https://a.example/2" +
                "\$\$\$" +
                "第1集\$https://b.example/1" +
                "\$\$\$" +
                "第1集\$https://c.example/1",
            sourceId = "mock",
        )
        assertEquals(2, mismatched.lines.size)
        assertEquals(1, mismatched.lineMismatch)
        assertEquals(listOf("线路A", "线路B"), mismatched.lines.map { it.lineName })
        assertEquals(2, mismatched.lines[0].episodes.size)
        assertEquals(1, mismatched.lines[1].episodes.size)
        println(
            "PARSE_CASE line_mismatch=ok mismatch=${mismatched.lineMismatch}" +
                " kept=${mismatched.lines.size} dropped=1",
        )

        println("PARSE_CASES multi_line=ok multi_ep=ok no_dollar=ok line_mismatch=ok")
    }

    @Test
    fun dirtySegmentsAreCountedPerLine() {
        val result = VodPlayUrlParser.parse(
            playFrom = "A\$\$\$B",
            playUrl = "1\$https://a.example/1#坏段#3\$https://a.example/3" +
                "\$\$\$" +
                "1\$#坏段2",
            sourceId = "mock",
        )
        assertEquals(2, result.lines.size)
        assertEquals(1, result.lines[0].skippedSegments)
        assertEquals(2, result.lines[1].skippedSegments)
        assertEquals(2, result.lines[0].episodes.size)
        assertEquals(0, result.lines[1].episodes.size)
    }

    @Test
    fun blankEpisodeNameFallsBackToIndex() {
        val result = VodPlayUrlParser.parse(
            playFrom = "A",
            playUrl = "\$https://a.example/1#\$https://a.example/2",
            sourceId = "mock",
        )
        assertEquals(listOf("第1集", "第2集"), result.lines[0].episodes.map { it.name })
    }

    @Test
    fun blankPlayFromSynthesizesLineNames() {
        val result = VodPlayUrlParser.parse(
            playFrom = null,
            playUrl = "第1集\$https://a.example/1\$\$\$第1集\$https://a.example/2",
            sourceId = "mock",
        )
        assertEquals(listOf("线路1", "线路2"), result.lines.map { it.lineName })
        assertEquals(0, result.lineMismatch)
    }

    @Test
    fun blankPlayUrlReturnsNoLines() {
        assertTrue(VodPlayUrlParser.parse("m3u8", "   ", "mock").lines.isEmpty())
        assertTrue(VodPlayUrlParser.parse("m3u8", null, "mock").lines.isEmpty())
    }

    @Test
    fun urlMayContainDollarAfterTheFirstSeparator() {
        val result = VodPlayUrlParser.parse("A", "1\$https://a.example/x\$y", "mock")
        assertEquals("https://a.example/x\$y", result.lines[0].episodes[0].playUrl)
    }
}
