package com.fanqie.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class EpgProgramsTest {

    private fun utcMs(text: String): Long =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(text)!!.time

    @Test
    fun scheduleUrlDerivesFromIndexUrl() {
        assertEquals(
            "https://api.example.com/epg/cctv1.2026-12-23.json",
            EpgProgramUrls.urlFor(
                "https://api.example.com/epg/index.json",
                "cctv1",
                "2026-12-23",
            ),
        )
        // Query/fragment on the index URL must not leak into the sibling path.
        assertEquals(
            "http://host/epg/cctv1.2026-12-23.json",
            EpgProgramUrls.urlFor("http://host/epg/index.json?v=2#x", "cctv1", "2026-12-23"),
        )
        assertNull(EpgProgramUrls.urlFor(null, "cctv1", "2026-12-23"))
        assertNull(EpgProgramUrls.urlFor("http://host/epg/index.json", "bad/id", "2026-12-23"))
        assertNull(EpgProgramUrls.urlFor("http://host/epg/index.json", "cctv1", "2026/12/23"))
        assertNull(EpgProgramUrls.urlFor("index.json", "cctv1", "2026-12-23"))
    }

    @Test
    fun parserAppliesExplicitIsoOffsets() {
        val expected = utcMs("2026-12-22T17:10:35")
        assertEquals(
            expected,
            EpgProgramParser.parseTimeMs("2026-12-23T01:10:35+08:00", "Asia/Shanghai"),
        )
        assertEquals(
            expected,
            EpgProgramParser.parseTimeMs("2026-12-22T17:10:35Z", "Asia/Shanghai"),
        )
        // Naive timestamps are read in the index timezone (Asia/Shanghai = UTC+8).
        assertEquals(
            expected,
            EpgProgramParser.parseTimeMs("2026-12-23T01:10:35", "Asia/Shanghai"),
        )
        assertNull(EpgProgramParser.parseTimeMs("not-a-time", "Asia/Shanghai"))
        assertNull(EpgProgramParser.parseTimeMs("2026-13-01T00:00:00+08:00", "Asia/Shanghai"))
        assertNull(EpgProgramParser.parseTimeMs(null, "Asia/Shanghai"))
    }

    @Test
    fun parserDropsInvalidAndBlankEventsAndSortsByStart() {
        val json = """
            {
              "epg_channel_id": "cctv1",
              "name": "CCTV-1综合",
              "date": "2026-12-23",
              "events": [
                {"start":"2026-12-23T08:00:00+08:00","stop":"2026-12-23T09:00:00+08:00","title":"朝闻天下"},
                {"start":"2026-12-23T07:00:00+08:00","stop":"2026-12-23T08:00:00+08:00","title":"生活圈"},
                {"start":"2026-12-23T09:00:00+08:00","stop":"2026-12-23T10:00:00+08:00","title":"  "},
                {"start":"2026-12-23T10:00:00+08:00","stop":"2026-12-23T09:30:00+08:00","title":"倒挂"},
                {"start":"bad","stop":"2026-12-23T11:00:00+08:00","title":"坏时间"}
              ]
            }
        """.trimIndent()
        val schedule = EpgProgramParser.parse(json, "fallback", "2026-12-23")
        assertNotNull(schedule)
        assertEquals("cctv1", schedule!!.epgChannelId)
        assertEquals("CCTV-1综合", schedule.name)
        assertEquals(2, schedule.programs.size)
        assertEquals(listOf("生活圈", "朝闻天下"), schedule.programs.map { it.title })
        assertTrue(schedule.programs[1].startMs > schedule.programs[0].startMs)
        // Missing events array is structurally unusable and must not invent an empty schedule.
        assertNull(EpgProgramParser.parse("""{"name":"x"}"""))
    }

    @Test
    fun guideComputesNowNextProgressAndRange() {
        val a = EpgProgram(utcMs("2026-12-23T00:00:00"), utcMs("2026-12-23T01:00:00"), "A")
        val b = EpgProgram(utcMs("2026-12-23T02:00:00"), utcMs("2026-12-23T03:00:00"), "B")
        val programs = listOf(a, b)
        val now = utcMs("2026-12-23T00:30:00")
        assertEquals(a, EpgProgramGuide.current(programs, now))
        assertEquals(b, EpgProgramGuide.next(programs, now))
        assertEquals(0, EpgProgramGuide.focusIndex(programs, now))
        assertEquals(0.5f, EpgProgramGuide.progressOf(a, now)!!, 0.0001f)
        assertNull(EpgProgramGuide.progressOf(b, now))
        // Between programmes: no current, next resolves to B.
        val gapNow = utcMs("2026-12-23T01:30:00")
        assertNull(EpgProgramGuide.current(programs, gapNow))
        assertEquals(b, EpgProgramGuide.next(programs, gapNow))
        assertEquals(1, EpgProgramGuide.focusIndex(programs, gapNow))
        // After the schedule ends: no next, focus stays on last (past) row.
        val late = utcMs("2026-12-23T04:00:00")
        assertNull(EpgProgramGuide.next(programs, late))
        assertEquals(1, EpgProgramGuide.focusIndex(programs, late))
        // Timezone-aware display clocks (Asia/Shanghai = UTC+8).
        assertEquals("08:00-09:00", EpgProgramGuide.timeRange(a, "Asia/Shanghai"))
        val nowNext = EpgProgramGuide.nowNext(programs, now)
        assertEquals(a, nowNext.current)
        assertEquals(b, nowNext.next)
        assertFalse(nowNext.isEmpty)
    }

    @Test
    fun guideLabelsTodayTomorrowAndOtherDays() {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.parse("2026-12-23 12:00")!!.time
        assertEquals("2026-12-23", EpgProgramGuide.formatDate(now, "Asia/Shanghai"))
        val labels = EpgProgramGuide.dayTabLabels(
            listOf("2026-12-23", "2026-12-24", "2026-12-25"),
            "Asia/Shanghai",
            now,
        )
        assertEquals(listOf("2026-12-23" to "今天", "2026-12-24" to "明天", "2026-12-25" to "12-25"), labels)
        // Triples round-trip used between coordinator/catalog and the phone sheet.
        val a = EpgProgram(1L, 2L, "A")
        assertEquals(listOf(a), EpgProgramGuide.fromTriples(EpgProgramGuide.toTriples(listOf(a))))
    }

    @Test
    fun epgChannelMatcherMapsDisplayNamesAndAliasesToOneLiveChannel() {
        val index = EpgIndexParser.Index(
            generatedAt = "",
            timezone = "Asia/Shanghai",
            dates = listOf("2026-12-23"),
            declaredChannelCount = 3,
            channels = listOf(
                EpgIndexParser.Channel("cctv1", "CCTV-1综合", emptyList()),
                EpgIndexParser.Channel("hunan", "湖南卫视", emptyList()),
                EpgIndexParser.Channel("cctv5plus", "CCTV-5+体育赛事", emptyList()),
                EpgIndexParser.Channel("unknown", "某台", emptyList()),
            ),
        )
        val mapping = EpgChannelMatcher.channelToEpg(
            epgChannels = index.channels,
            channelIds = listOf("live_cctv1", "live_hunan", "live_5plus", "live_other"),
            channelNames = mapOf(
                "live_cctv1" to "CCTV-1 综合",
                "live_hunan" to "湖南卫视",
                "live_5plus" to "CCTV-5+",
                "live_other" to "其他频道",
            ),
        )
        assertEquals("cctv1", mapping["live_cctv1"])
        assertEquals("hunan", mapping["live_hunan"])
        assertEquals("cctv5plus", mapping["live_5plus"])
        assertNull(mapping["live_other"])
    }
}
