package com.fanqie.media.vod

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S-A2: the shipped subscription must keep ≥5 search-capable maccms sources,
 * each with an explicit movie/tv/anime type_map, plus the three hit probes.
 */
class VodSubscriptionTest {

    private fun bundled(): VodSubscription {
        val candidates = listOf(
            File("src/main/assets/subscription.json"),
            File("app/src/main/assets/subscription.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("subscription.json not found from ${File(".").absolutePath}", file)
        return VodSubscription.parse(file!!.readText())
    }

    @Test
    fun bundledSubscriptionHasAtLeastFiveTypedSources() {
        val subscription = bundled()
        assertTrue("sources=${subscription.sources.size}", subscription.sources.size >= 5)

        val ids = subscription.sources.map { it.id }
        assertEquals("duplicate source ids: $ids", ids.size, ids.toSet().size)

        subscription.sources.forEach { source ->
            assertTrue("blank id", source.id.isNotBlank())
            assertTrue("${source.id} api_base", source.apiBase.startsWith("http"))
            assertNotNull("${source.id} movie type", source.typeId(MediaType.MOVIE))
            assertNotNull("${source.id} tv type", source.typeId(MediaType.TV))
            assertNotNull("${source.id} anime type", source.typeId(MediaType.ANIME))
        }
    }

    @Test
    fun bundledSubscriptionHasThreeHitProbes() {
        val subscription = bundled()
        assertEquals(3, subscription.hitProbes.size)
        assertTrue(subscription.hitProbes.none { it.isBlank() })
    }

    @Test
    fun bundledSubscriptionHasFourHomeRowsPerCategory() {
        val subscription = bundled()
        val sourceIds = subscription.sources.map { it.id }.toSet()
        assertTrue("home rows=${subscription.homeSections.size}", subscription.homeSections.size >= 8)

        val ids = subscription.homeSections.map { it.id }
        assertEquals("duplicate section ids: $ids", ids.size, ids.toSet().size)

        listOf(MediaType.MOVIE, MediaType.TV, MediaType.ANIME).forEach { category ->
            val rows = subscription.homeSections.filter { it.category == category }
            assertTrue("$category rows=${rows.size}", rows.size >= 4)
            rows.forEach { section ->
                assertTrue("${section.id} title", section.title.isNotBlank())
                assertTrue(
                    "${section.id} unknown source ${section.sourceId}",
                    section.sourceId in sourceIds,
                )
                assertTrue("${section.id} pg=${section.page}", section.page >= 1)
                assertTrue("${section.id} n=${section.limit}", section.limit in 1..60)
            }
        }
    }

    @Test
    fun bundledAnimeHomeRowsBindToAnimeSources() {
        val subscription = bundled()
        val rows = subscription.homeSections.filter { it.category == MediaType.ANIME }
        assertTrue("anime rows=${rows.size}, want >= 4", rows.size >= 4)
        assertEquals("anime row titles must be distinct", rows.size, rows.map { it.title }.distinct().size)
        val byId = subscription.sources.associateBy { it.id }
        rows.forEach { row ->
            val source = byId[row.sourceId]
            assertTrue("${row.id} bound to missing source ${row.sourceId}", source != null)
            assertNotNull("${row.id} source ${row.sourceId} has no anime type", source!!.typeId(MediaType.ANIME))
        }
        println("VOD_ANIME_HOME rows=${rows.size}")
    }

    @Test
    fun homeSectionParseRequiresCategoryAndCoercesBounds() {
        val subscription = VodSubscription.parse(
            """
            {
              "version": 1,
              "categories": {
                "vod": {
                  "sources": [
                    {
                      "id": "src-x",
                      "name": "X",
                      "api_base": "https://example.test/api.php/provide/vod/",
                      "type_map": { "movie": 7 }
                    }
                  ],
                  "home": {
                    "sections": [
                      { "id": "a", "title": "最新电影", "category": "movie", "source": "src-x", "pg": 0, "n": 999 },
                      { "id": "b", "title": "无类型", "source": "src-x" },
                      { "id": "c", "title": "剧集", "category": "tv", "source": "src-x", "sort": "hits" }
                    ]
                  }
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals(2, subscription.homeSections.size)
        val first = subscription.homeSections.first()
        assertEquals(1, first.page)
        assertEquals(60, first.limit)
        assertEquals("tv", subscription.homeSections[1].category.wire)
        assertEquals("hits", subscription.homeSections[1].sort)
    }

    @Test
    fun unknownTypesNeverGuessFromTheName() {
        val subscription = VodSubscription.parse(
            """
            {
              "version": 1,
              "categories": {
                "vod": {
                  "sources": [
                    {
                      "id": "src-x",
                      "name": "X",
                      "api_base": "https://example.test/api.php/provide/vod/",
                      "type_map": { "movie": 7 }
                    }
                  ],
                  "probe": { "hit_probes": ["a", "b", "c"] }
                }
              }
            }
            """.trimIndent(),
        )
        val source = subscription.sources.single()
        assertEquals(7, source.typeId(MediaType.MOVIE))
        assertNull(source.typeId(MediaType.TV))
        assertNull(source.typeId(MediaType.ANIME))
    }
}
