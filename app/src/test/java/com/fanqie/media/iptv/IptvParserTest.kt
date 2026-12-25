package com.fanqie.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvParserTest {
    @Test
    fun parsesM3uWithHeadersAndMultipleUrls() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-name="CCTV1" group-title="央视",CCTV-1 综合
            #EXTVLCOPT:http-user-agent=FanqieUA
            #EXTVLCOPT:http-referrer=http://ref.example/
            http://a.example/1.m3u8
            http://b.example/2.m3u8
            #EXTINF:-1 tvg-name="CCTV2" group-title="央视",CCTV-2 财经
            http://c.example/3.m3u8|User-Agent@InlineUA&Referer@http://inline.example/
        """.trimIndent()
        val entries = IptvParser.parse(text, "test")
        assertEquals(3, entries.size)
        assertEquals("http://a.example/1.m3u8", entries[0].url)
        assertEquals("FanqieUA", entries[0].headers["User-Agent"])
        assertEquals("http://ref.example/", entries[0].headers["Referer"])
        assertEquals("http://b.example/2.m3u8", entries[1].url)
        assertEquals("InlineUA", entries[2].headers["User-Agent"])
        assertEquals("http://inline.example/", entries[2].headers["Referer"])
    }

    @Test
    fun parsesTvBoxTxt() {
        val text = """
            央视,#genre#
            CCTV1,http://a.example/1.m3u8#http://b.example/2.m3u8
            卫视,#genre#
            湖南卫视,http://c.example/3.m3u8
        """.trimIndent()
        val entries = IptvParser.parse(text, "test")
        assertEquals(3, entries.size)
        assertEquals("央视", entries[0].group)
        assertEquals(2, entries.count { it.name == "CCTV1" })
        assertEquals("卫视", entries[2].group)
    }

    @Test
    fun parsesTvBoxJson() {
        val text = """
            {"groups":[{"name":"央视","channel":[
              {"name":"CCTV1","urls":["http://a.example/1.m3u8","http://b.example/2.m3u8"]}
            ]}]}
        """.trimIndent()
        val entries = IptvParser.parse(text, "test")
        assertEquals(2, entries.size)
        assertEquals("CCTV1", entries[0].name)
        assertEquals("http://b.example/2.m3u8", entries[1].url)
        assertTrue(IptvParser.detect(text) == "json")
    }
}
