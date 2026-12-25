package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S-A3 §5 merge rules: the same title/year from several sources becomes one
 * card whose sourceCount is the number of sources that returned it.
 */
class VodCatalogMergeTest {

    private fun item(
        stableKey: String = "movie:1",
        mergeKey: String = "movie:1",
        title: String = "流浪地球",
        year: Int? = 2019,
        cover: String? = null,
        rating: Float? = null,
        region: String? = null,
        remarks: String? = null,
        bestLine: String? = null,
        genres: List<String> = emptyList(),
        sourceCount: Int = 1,
    ) = MediaSummary(
        stableKey = stableKey,
        mergeKey = mergeKey,
        title = title,
        year = year,
        mediaType = MediaType.MOVIE,
        cover = cover,
        rating = rating,
        region = region,
        remarks = remarks,
        sourceCount = sourceCount,
        bestLine = bestLine,
        genres = genres,
    )

    @Test
    fun sameStableKeyMergesAndSumsSourceCount() {
        val merged = VodCatalogMerge.merge(
            listOf(
                item(stableKey = "movie:1", cover = null, rating = 7.9f, region = null, sourceCount = 1),
                item(stableKey = "movie:1", cover = "https://img/1.jpg", rating = 8.6f, region = "大陆", sourceCount = 2),
            ),
        )
        assertEquals(1, merged.size)
        val card = merged.single()
        assertEquals(3, card.sourceCount)
        assertEquals("https://img/1.jpg", card.cover)
        assertEquals(8.6f, card.rating!!, 0.001f)
        assertEquals("大陆", card.region)
    }

    @Test
    fun blankStableKeyFallsBackToMergeKey() {
        val merged = VodCatalogMerge.merge(
            listOf(
                item(stableKey = "", mergeKey = "movie:42", title = "A"),
                item(stableKey = "movie:42", mergeKey = "movie:42", title = "A"),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals(2, merged.single().sourceCount)
    }

    @Test
    fun genresUnionIsStableAndCapped() {
        val merged = VodCatalogMerge.merge(
            listOf(
                item(genres = listOf("科幻", "冒险", "灾难")),
                item(genres = listOf("冒险", "剧情", "家庭", "动作", "悬疑", "喜剧", "动画", "战争", "历史")),
            ),
        )
        val genres = merged.single().genres
        assertEquals("科幻", genres.first())
        assertEquals(8, genres.size)
        assertEquals(genres.distinct().size, genres.size)
    }

    @Test
    fun missingFieldsAreFilledNotOverwritten() {
        val merged = VodCatalogMerge.merge(
            listOf(
                item(year = 2019, remarks = "HD", bestLine = "modu线路", sourceCount = 1),
                item(year = 2020, remarks = null, bestLine = null, sourceCount = 1),
            ),
        )
        val card = merged.single()
        assertEquals(2019, card.year)
        assertEquals("HD", card.remarks)
        assertEquals("modu线路", card.bestLine)
    }

    @Test
    fun zeroSourceCountNeverLeaksBelowOne() {
        val merged = VodCatalogMerge.merge(listOf(item(sourceCount = 0)))
        assertEquals(1, merged.single().sourceCount)
    }

    @Test
    fun emptyInputStaysEmpty() {
        assertTrue(VodCatalogMerge.merge(emptyList()).isEmpty())
        assertNull(VodCatalogMerge.merge(emptyList()).firstOrNull())
    }

    @Test
    fun searchLineMatchesAcceptanceFormat() {
        val line = VodCatalogMerge.searchLine(
            query = "狂飙",
            fanout = 5,
            returned = 37,
            partial = true,
            errors = 1,
            tookMs = 1234,
        )
        assertEquals(
            "SEARCH q=狂飙 fanout=5 returned=37 partial=true errors=1 took_ms=1234",
            line,
        )
    }
}
