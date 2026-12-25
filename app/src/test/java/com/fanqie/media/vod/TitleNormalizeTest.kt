package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec §5 merge contract: mergeKey = normalised title:year,
 * stableKey = sha1(category|title|year) first 12 hex chars.
 */
class TitleNormalizeTest {

    @Test
    fun mergeFixtureMatchesSpecContract() {
        val variants = listOf("", "高清", "-HD", "频道")

        // Same shape as the delivered XTE-IPTV fixture, re-used as the VOD merge fixture:
        // 119 normalised groups; 96 groups carry 5 unique markers, 23 carry 4
        // (96*5 + 23*4 = 572 distinct (mergeKey, marker) pairs);
        // 43 groups have 8 rows and 76 have 7 (43*8 + 76*7 = 876 input rows).
        val entries = mutableListOf<TitleEntry>()
        for (index in 0 until 119) {
            val uniqueMarkers = if (index < 96) 5 else 4
            val rows = if (index < 43) 8 else 7
            for (row in 0 until rows) {
                val slot = row % uniqueMarkers
                val name = "电影${index + 1}${variants[row % variants.size]}"
                val marker = "http://cdn$slot.example/vod${index + 1}/$slot.m3u8"
                entries += TitleEntry(name, marker)
            }
        }

        val stats = TitleNormalizer.merge(entries)
        println(stats.line())
        assertEquals(876, stats.input)
        assertEquals(119, stats.groups)
        assertEquals(572, stats.dedup)
        assertEquals("MERGE input=876 groups=119 dedup=572", stats.line())
    }

    @Test
    fun sameFilmFromDifferentSourcesMergesToOne() {
        // Same film, three collection-site naming habits:
        // space-year / colon-year / attached year with quality suffix.
        val inputs = listOf("流浪地球 2019", "流浪地球:2019", "流浪地球2019 高清")
        val infos = inputs.map { TitleNormalizer.parse(it, yearHint = null, category = "movie") }
        infos.forEach { info ->
            println(
                "MERGE_KEY title=${info.title} year=${info.year}" +
                    " merge_key=${info.mergeKey} stable_key=${info.stableKey}",
            )
        }

        val mergeKeys = infos.map { it.mergeKey }.distinct()
        val stableKeys = infos.map { it.stableKey }.distinct()
        assertEquals(1, mergeKeys.size)
        assertEquals(1, stableKeys.size)
        assertEquals("流浪地球:2019", mergeKeys.single())
        assertEquals(TitleNormalizer.stableKey("movie", "流浪地球", 2019), stableKeys.single())
        println(
            "MERGE_KEY inputs=${inputs.size} groups=${mergeKeys.size}" +
                " merge_key=${mergeKeys.single()} stable_key=${stableKeys.single()}",
        )
    }

    @Test
    fun seasonAndYearSuffixesAreStrippedForKeys() {
        val info = TitleNormalizer.parse("庆余年 第二季 2019", category = "tv")
        assertEquals("庆余年", info.title)
        assertEquals(2019, info.year)
        assertEquals("庆余年:2019", info.mergeKey)
    }

    @Test
    fun yearHintWinsWhenSuffixIsMissing() {
        val info = TitleNormalizer.parse("流浪地球", yearHint = "2019", category = "movie")
        assertEquals(2019, info.year)
        assertEquals("流浪地球:2019", info.mergeKey)
    }

    @Test
    fun nonFourDigitYearIsNotGuessed() {
        val info = TitleNormalizer.parse("无年份影片", yearHint = "20", category = "movie")
        assertNull(info.year)
        assertEquals("无年份影片:", info.mergeKey)
    }

    @Test
    fun stableKeyIsShortHexAndCategoryScoped() {
        val movie = TitleNormalizer.parse("流浪地球", yearHint = "2019", category = "movie")
        val tv = TitleNormalizer.parse("流浪地球", yearHint = "2019", category = "tv")
        assertTrue(movie.stableKey.matches(Regex("[0-9a-f]{12}")))
        assertNotEquals(movie.stableKey, tv.stableKey)
        assertEquals(movie.stableKey, TitleNormalizer.stableKey("movie", "流浪地球", 2019))
        assertTrue(TitleNormalizer.episodeKey("movie", "流浪地球", 2019, 1).matches(Regex("[0-9a-f]{12}")))
    }

    @Test
    fun qualitySuffixDoesNotChangeTheKey() {
        assertEquals(
            TitleNormalizer.parse("流浪地球 2019", category = "movie").mergeKey,
            TitleNormalizer.parse("流浪地球 2019 超清", category = "movie").mergeKey,
        )
    }
}
