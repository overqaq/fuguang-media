package com.fanqie.media.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelNormalizeTest {
    @Test
    fun cctvVariantsShareOneGroup() {
        val a = ChannelNormalizer.normalize("CCTV1")
        val b = ChannelNormalizer.normalize("CCTV1高清")
        val c = ChannelNormalizer.normalize("CCTV-1")
        val d = ChannelNormalizer.normalize("CCTV-1 综合")
        assertEquals("cctv1", a)
        assertEquals(a, b)
        assertEquals(a, c)
        assertEquals(a, d)
        assertEquals("cctv5+", ChannelNormalizer.normalize("CCTV-5+ 体育赛事"))
        assertEquals("cctv4k", ChannelNormalizer.normalize("CCTV-4K (1080p)"))
    }

    @Test
    fun mergeFixtureMatchesXteIptvContract() {
        val variants = listOf("", "高清", "-HD", "频道")

        // 119 normalised groups. 96 groups carry 5 unique URLs and 23 carry 4,
        // which gives 96*5 + 23*4 = 572 unique (group,url) pairs.
        // 43 groups have 8 rows and 76 have 7: 43*8 + 76*7 = 876 input rows.
        val entries = mutableListOf<ChannelEntry>()
        for (index in 0 until 119) {
            val uniqueUrls = if (index < 96) 5 else 4
            val rows = if (index < 43) 8 else 7
            for (row in 0 until rows) {
                val slot = row % uniqueUrls
                val name = "CH${index + 1}${variants[row % variants.size]}"
                val url = "http://cdn$slot.example/ch${index + 1}/$slot.m3u8"
                entries += ChannelEntry(name, url)
            }
        }
        val stats = ChannelNormalizer.merge(entries)
        println(stats.line())
        assertEquals(876, stats.input)
        assertEquals(119, stats.groups)
        assertEquals(572, stats.dedup)
        assertEquals("merge input=876 groups=119 dedup=572", stats.line())
    }

    @Test
    fun traditionalChineseAndAliasesCollapse() {
        assertEquals(
            ChannelNormalizer.normalize("湖南卫视高清"),
            ChannelNormalizer.normalize("湖南衛視"),
        )
        assertEquals(
            ChannelNormalizer.normalize("北京卫视"),
            ChannelNormalizer.normalize("BRTV 北京卫视 (1080p)"),
        )
        assertEquals(
            ChannelNormalizer.normalize("黑龙江卫视"),
            ChannelNormalizer.normalize("黑龙卫视 (720p)"),
        )
    }
}
