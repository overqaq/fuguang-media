package com.fanqie.media.ui.phone

import com.fanqie.media.iptv.EpgProgram
import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class LiveEpgSheetTest {

    private fun shanghaiMs(text: String): Long =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.parse(text)!!.time

    private fun channel(id: String, name: String, vararg hosts: String): IptvChannel =
        IptvChannel(
            id = id,
            name = name,
            group = "央视",
            urls = hosts.mapIndexed { index, host ->
                StreamUrl(
                    url = "http://$host/live.m3u8",
                    source = "src$index",
                    rank = index + 1,
                    latencyMs = if (index == 0) 120L else 0L,
                )
            },
        )

    @Test
    fun programmeRowsMarkCurrentPastAndUpcomingWithProgress() {
        val now = shanghaiMs("2026-12-23 20:30")
        val programs = listOf(
            EpgProgram(shanghaiMs("2026-12-23 19:00"), shanghaiMs("2026-12-23 19:30"), "新闻联播"),
            EpgProgram(shanghaiMs("2026-12-23 20:00"), shanghaiMs("2026-12-23 21:00"), "焦点访谈"),
            EpgProgram(shanghaiMs("2026-12-23 21:00"), shanghaiMs("2026-12-23 22:00"), "电视剧"),
        )
        val rows = LiveEpgSheetLogic.programmeRows(programs, now, "Asia/Shanghai")
        assertEquals(3, rows.size)
        assertTrue(rows[0].isPast)
        assertFalse(rows[0].isNow)
        assertNull(rows[0].progress)
        assertEquals("19:00", rows[0].startLabel)
        assertEquals("19:30", rows[0].endLabel)

        assertTrue(rows[1].isNow)
        assertFalse(rows[1].isPast)
        assertEquals(0.5f, rows[1].progress!!, 0.0001f)
        assertEquals("20:00", rows[1].startLabel)
        assertEquals("21:00", rows[1].endLabel)

        assertFalse(rows[2].isNow)
        assertFalse(rows[2].isPast)
        assertNull(rows[2].progress)
    }

    @Test
    fun focusAndChannelSelectionFollowRealScheduleAndPlayingChannel() {
        val now = shanghaiMs("2026-12-23 20:30")
        val programs = listOf(
            EpgProgram(shanghaiMs("2026-12-23 19:00"), shanghaiMs("2026-12-23 19:30"), "A"),
            EpgProgram(shanghaiMs("2026-12-23 20:00"), shanghaiMs("2026-12-23 21:00"), "B"),
        )
        assertEquals(1, LiveEpgSheetLogic.focusIndex(programs, now))
        assertEquals("B", LiveEpgSheetLogic.channelNowLine(programs, now, "Asia/Shanghai"))

        val channels = listOf(channel("c1", "CCTV-1"), channel("c2", "CCTV-2"))
        // Explicit request wins, then the channel now playing, then the first channel.
        assertEquals("c2", LiveEpgSheetLogic.selectedChannelId(channels, "c1", "c2"))
        assertEquals("c1", LiveEpgSheetLogic.selectedChannelId(channels, "c1", null))
        assertEquals("c1", LiveEpgSheetLogic.selectedChannelId(channels, "c1", "gone"))
        assertEquals("c1", LiveEpgSheetLogic.selectedChannelId(channels, null, null))
        assertNull(LiveEpgSheetLogic.selectedChannelId(emptyList(), "c1", "c2"))
    }

    @Test
    fun dayTabsUseTodayTomorrowAndShortDateLabels() {
        val now = shanghaiMs("2026-12-23 12:00")
        val tabs = LiveEpgSheetLogic.dayTabs(
            dates = listOf("2026-12-23", "2026-12-24", "2026-12-25"),
            selectedDate = "2026-12-24",
            timezone = "Asia/Shanghai",
            nowMs = now,
        )
        assertEquals(listOf("今天", "明天", "12-25"), tabs.map { it.label })
        assertEquals(listOf(false, true, false), tabs.map { it.selected })
    }

    @Test
    fun sourceRowsStayStableAndDistinctAndFlagManualAndPlaying() {
        val ch = channel("c1", "CCTV-1", "a.example", "b.example", "a.example")
        val rows = LiveSourceSheetLogic.rows(ch, playingUrl = "http://b.example/live.m3u8", manualUrl = "http://a.example/live.m3u8")
        assertEquals(2, rows.size)
        assertEquals(listOf(1, 2), rows.map { it.index })
        assertEquals("http://a.example/live.m3u8", rows[0].url)
        assertTrue(rows[0].isManual)
        assertFalse(rows[0].isPlaying)
        assertEquals("b.example", rows[1].host)
        assertFalse(rows[1].isManual)
        assertTrue(rows[1].isPlaying)

        assertNull(LiveSourceSheetLogic.staleManualUrl(ch, "http://a.example/live.m3u8"))
        assertEquals(
            "http://gone",
            LiveSourceSheetLogic.staleManualUrl(ch, "http://gone"),
        )
        assertNull(LiveSourceSheetLogic.rows(null, null, null).firstOrNull())

        assertEquals("未测速", LiveSourceSheetLogic.latencyText(0L))
        assertEquals("120 ms", LiveSourceSheetLogic.latencyText(120L))
        assertEquals("1.5 s", LiveSourceSheetLogic.latencyText(1500L))
        assertTrue(LiveSourceSheetLogic.autoSubtitle(null).contains("最快"))
        assertTrue(LiveSourceSheetLogic.autoSubtitle("http://a").contains("取消"))
    }
}
