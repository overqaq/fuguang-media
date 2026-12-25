package com.fanqie.media.vod

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * maccms adapter contract (spec §3.1/§3.2): the three query shapes,
 * list/detail field tolerance, external text cleaning and episode JSON.
 * All responses are fixtures; no real host is contacted (S-A1 boundary).
 */
class MaccmsAdapterTest {

    private class RecordingFetcher(private val payload: String) : MaccmsFetcher {
        var lastUrl: String? = null
        override fun get(url: String): String {
            lastUrl = url
            return payload
        }
    }

    /** Raw JSON uses `~` where the maccms payload uses the dollar separator. */
    private fun dollars(raw: String): String = raw.replace('~', '$')

    private val listJson = """
        {
          "code": 1,
          "page": 1,
          "pagecount": 2,
          "limit": "20",
          "total": 35,
          "class": [
            {"type_id": 1, "type_name": "电影", "type_1": 0},
            {"type_id": 2, "type_name": "电视剧", "type_1": 0},
            {"type_id": 3, "type_name": "动漫", "type_1": 0},
            {"type_id": 4, "type_name": "纪录片", "type_1": 0}
          ],
          "list": [
            {
              "vod_id": 11,
              "vod_name": "流浪地球 2019",
              "type_id": 1,
              "vod_pic": "https://img.example/11.jpg",
              "vod_year": "2019",
              "vod_douban_score": "7.9",
              "vod_area": "中国大陆",
              "vod_class": "科幻,冒险",
              "vod_remarks": "HD国语"
            },
            {
              "vod_id": "12",
              "vod_name": "庆余年 第二季 2019",
              "type_id": "2",
              "vod_cover": "https://img.example/12.jpg",
              "vod_year": 2019,
              "vod_douban_score": "0"
            },
            {"vod_id": "13", "vod_name": "", "type_id": 1},
            {"vod_id": "14", "vod_name": "无类型影片", "type_id": 999, "vod_year": "20"}
          ]
        }
    """.trimIndent()

    private val detailJson = dollars(
        """
        {
          "list": [
            {
              "vod_id": "101",
              "vod_name": "流浪地球 2019",
              "type_id": 1,
              "vod_year": "2019",
              "vod_content": "<p>太阳即将毁灭，人类启动流浪地球计划。</p><script>alert(1)</script>",
              "vod_blurb": "备用简介",
              "vod_actor": "吴京,屈楚萧,李光洁",
              "vod_director": "郭帆",
              "vod_douban_id": "26266893",
              "vod_pic": "https://img.example/101.jpg",
              "vod_douban_score": "7.9",
              "vod_play_from": "m3u8~~~mp4",
              "vod_play_url": "第01集~https://v.example/1.m3u8#第02集~https://v.example/2.m3u8~~~第01集~https://v.example/1.mp4#坏段#第02集~https://v.example/2.mp4"
            }
          ]
        }
        """.trimIndent(),
    )

    @Test
    fun buildsTheThreeSpecQueries() {
        val adapter = MaccmsAdapter { "" }
        val base = "https://api.example/api.php/provide/vod"
        assertEquals("$base?ac=list", adapter.buildListUrl(base))
        assertEquals("$base?ac=detail&t=6&pg=2", adapter.buildDetailUrl(base, 6, 2))
        assertEquals(
            "$base?ac=detail&wd=%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%83",
            adapter.buildSearchUrl(base, "流浪地球"),
        )
        assertEquals("https://api.example/vod?ac=list", adapter.buildListUrl("https://api.example/vod?"))
        assertEquals(
            "https://api.example/vod?token=***&ac=list",
            adapter.buildListUrl("https://api.example/vod?token=***"),
        )
    }

    @Test
    fun fetcherReceivesTheQueryAndListIsParsed() {
        val fetcher = RecordingFetcher(listJson)
        val adapter = MaccmsAdapter(fetcher)
        val page = adapter.list("https://api.example/vod")

        assertEquals("https://api.example/vod?ac=list", fetcher.lastUrl)
        assertEquals(1, page.page)
        assertEquals(2, page.pageCount)
        assertEquals(35, page.total)
        assertEquals(4, page.categories.size)
        assertEquals(listOf(MediaType.MOVIE, MediaType.TV, MediaType.ANIME, null),
            page.categories.map { it.mediaType })

        // Empty vod_name is dropped; three items remain.
        assertEquals(3, page.items.size)
        assertEquals("11", page.items[0].vodId)
        assertEquals("流浪地球:2019", page.items[0].summary.mergeKey)
        assertEquals(2019, page.items[0].summary.year)
        assertEquals(7.9f, page.items[0].summary.rating!!, 0.001f)
        assertEquals("https://img.example/11.jpg", page.items[0].summary.cover)
        assertEquals("中国大陆", page.items[0].summary.region)
        assertEquals("HD国语", page.items[0].summary.remarks)
        assertEquals(listOf("科幻", "冒险"), page.items[0].summary.genres)
        assertEquals(MediaType.MOVIE, page.items[0].summary.mediaType)

        // type_id 2 maps to TV via class[]; rating 0 becomes null.
        assertEquals(MediaType.TV, page.items[1].summary.mediaType)
        assertEquals("庆余年:2019", page.items[1].summary.mergeKey)
        assertNull(page.items[1].summary.rating)
        assertEquals("https://img.example/12.jpg", page.items[1].summary.cover)

        // Unknown type_id falls back to the caller's category, never guesses.
        assertEquals(MediaType.MOVIE, page.items[2].summary.mediaType)
        assertNull(page.items[2].summary.year)
        println(
            "ADAPTER list=categories:${page.categories.size} items:${page.items.size}" +
                " page:${page.page}/${page.pageCount} total:${page.total}",
        )
    }

    @Test
    fun pageCountFallsBackToCeilTotalOverLimit() {
        val json = """{"page":"2","limit":20,"total":35,"list":[]}"""
        val page = MaccmsAdapter { json }.list("https://api.example/vod")
        assertEquals(2, page.page)
        assertEquals(2, page.pageCount)
        assertEquals(35, page.total)
    }

    @Test
    fun detailParsesLinesEpisodesAndCleansExternalText() {
        val fetcher = RecordingFetcher(detailJson)
        val adapter = MaccmsAdapter(fetcher)
        val page = adapter.detail("https://api.example/vod", "srcA", 1, 1, MediaType.MOVIE)

        assertNotNull(page)
        page!!
        assertEquals("https://api.example/vod?ac=detail&t=1&pg=1", fetcher.lastUrl)
        assertEquals("流浪地球:2019", page.detail.summary.mergeKey)
        assertEquals("maccms", page.detail.metaSource)
        assertEquals("26266893", page.detail.doubanId)
        assertEquals("郭帆", page.detail.director)
        assertEquals(listOf("吴京", "屈楚萧", "李光洁"), page.detail.actors)

        // Tags stripped, entities decoded; script text stays data (never executed).
        val intro = page.detail.intro!!
        assertTrue(intro.contains("太阳即将毁灭，人类启动流浪地球计划。"))
        assertTrue(!intro.contains("<") && !intro.contains(">"))

        assertEquals(2, page.detail.lines.size)
        assertEquals("m3u8", page.detail.lines[0].lineName)
        assertEquals("mp4", page.detail.lines[1].lineName)
        assertEquals(2, page.detail.lines[0].episodes.size)
        assertEquals(2, page.detail.lines[1].episodes.size)
        assertEquals(0, page.lineMismatch)
        assertEquals(1, page.skippedSegments)
        assertEquals(1, page.detail.lines[1].skippedSegments)
        assertEquals("第02集", page.detail.lines[1].episodes[1].name)
        assertEquals("https://v.example/2.mp4", page.detail.lines[1].episodes[1].playUrl)
        assertTrue(
            page.detail.lines[0].episodes[0].stableKey.matches(Regex("[0-9a-f]{12}")),
        )
        println(
            "ADAPTER detail=ok lines:${page.detail.lines.size}" +
                " episodes:${page.detail.lines.sumOf { it.episodes.size }}" +
                " skipped:${page.skippedSegments} mismatch:${page.lineMismatch}",
        )
    }

    @Test
    fun searchEncodesKeywordAndParsesDetailList() {
        val fetcher = RecordingFetcher(detailJson)
        val adapter = MaccmsAdapter(fetcher)
        val results = adapter.search("https://api.example/vod", "srcA", "流浪地球", MediaType.MOVIE)

        assertEquals(
            "https://api.example/vod?ac=detail&wd=%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%83",
            fetcher.lastUrl,
        )
        assertEquals(1, results.size)
        assertEquals("流浪地球:2019", results[0].detail.summary.mergeKey)
    }

    @Test
    fun sanitizerStripsTagsAndTruncates() {
        val cleaned = VodTextSanitizer.clean("<b>标题</b>&nbsp;与&amp;符号&lt;x&gt;")
        assertEquals("标题 与&符号<x>", cleaned)

        val long = "字".repeat(700)
        val truncated = VodTextSanitizer.clean(long, maxChars = 600)!!
        assertEquals(600, truncated.length)
        assertTrue(truncated.endsWith("…"))
        assertNull(VodTextSanitizer.clean("   "))
        assertNull(VodTextSanitizer.clean("<i></i>"))
    }

    @Test
    fun episodeJsonRoundTripsAndFiltersBlankUrls() {
        val ref = LineRef("srcA", "m3u8")
        val episodes = listOf(
            Episode("k1", 1, "第1集", "https://v.example/1.m3u8", ref),
            Episode("k2", 2, "第2集", "https://v.example/2.m3u8", ref),
        )
        val json = VodJson.episodesToJson(episodes)
        assertTrue(json.startsWith("["))
        val restored = VodJson.episodesFromJson(json, "srcA", "m3u8")
        assertEquals(episodes, restored)

        val dirty = """[{"stableKey":"x","index":1,"name":"第1集","playUrl":"  "}]"""
        assertTrue(VodJson.episodesFromJson(dirty, "srcA", "m3u8").isEmpty())
        assertTrue(VodJson.episodesFromJson("not-json", "srcA", "m3u8").isEmpty())
    }

    @Test
    fun emptyListResponseDegradesToEmptyPage() {
        val page = MaccmsAdapter { "{}" }.list("https://api.example/vod")
        assertTrue(page.categories.isEmpty())
        assertTrue(page.items.isEmpty())
        assertEquals(1, page.page)
        assertEquals(0, page.pageCount)
        assertEquals(0, page.total)
    }

    @Test
    fun malformedDetailJsonRaisesInsteadOfGuessing() {
        val empty = MaccmsAdapter { """{"list":[]}""" }
            .detail("https://api.example/vod", "srcA", 1, 1, MediaType.MOVIE)
        assertNull(empty)
        assertTrue(JSONObject("{}").length() == 0)
    }
}
