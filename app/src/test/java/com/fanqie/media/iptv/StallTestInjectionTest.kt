package com.fanqie.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StallTestInjectionTest {
    @Test
    fun parsesCommaNewlineAndArrayFormsAndDropsInvalidUrls() {
        val parsed = StallTestInjection.parse(
            " http://127.0.0.1:18899/a.m3u8 ,\nhttp://127.0.0.1:18899/b.m3u8\n" +
                "ftp://invalid.example.com/c.m3u8,not-a-url," +
                "http://127.0.0.1:18899/a.m3u8 ",
        )
        assertEquals(
            listOf(
                "http://127.0.0.1:18899/a.m3u8",
                "http://127.0.0.1:18899/b.m3u8",
            ),
            parsed,
        )
        assertEquals(
            parsed,
            StallTestInjection.parse(
                arrayOf(
                    "http://127.0.0.1:18899/a.m3u8",
                    "http://127.0.0.1:18899/b.m3u8",
                ),
            ),
        )
    }

    @Test
    fun createsInMemoryHotChannelWithOrderedRanks() {
        val channel = StallTestInjection.createChannel(
            listOf(
                "http://127.0.0.1:18899/a.m3u8",
                "http://127.0.0.1:18899/b.m3u8",
                "http://127.0.0.1:18899/c.m3u8",
                "http://127.0.0.1:18899/d.m3u8",
            ),
        )
        assertNotNull(channel)
        requireNotNull(channel)
        assertEquals(StallTestInjection.CHANNEL_ID, channel.id)
        assertTrue(channel.hot == true)
        assertEquals((1..4).toList(), channel.urls.map { it.rank })
        assertEquals("stall-test", channel.urls.first().source)
        assertEquals(4, channel.urls.size)
    }

    @Test
    fun rejectsEmptyOrNonHttpLists() {
        assertNull(StallTestInjection.createChannel(emptyList()))
        assertNull(StallTestInjection.createChannel(listOf("not-a-url", "ftp://x/y")))
    }

    @Test
    fun capsTheInjectedList() {
        val urls = (0 until StallTestInjection.MAX_URLS + 5).map {
            "http://127.0.0.1:18899/$it.m3u8"
        }
        val channel = StallTestInjection.createChannel(urls)
        requireNotNull(channel)
        assertEquals(StallTestInjection.MAX_URLS, channel.urls.size)
    }
}
