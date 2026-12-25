package com.fanqie.media.manga

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 漫画源清单（`categories.manga`）解析与派发口解析。
 *
 * 这组测试钉的是「源从代码搬进数据」这件事本身：随包订阅必须能解出可用源、
 * 协议不认识必须整块闭暗（不能瞎解）、单条坏源不能拖死整批、
 * 下发体两种形状都吃且「零源」算失败。
 */
class MangaSubscriptionTest {

    private fun bundledManga(): MangaSubscription {
        val file = listOf(
            File("src/main/assets/subscription.json"),
            File("app/src/main/assets/subscription.json"),
        ).firstOrNull { it.isFile }
        assertNotNull("subscription.json 找不到", file)
        return MangaSubscription.parse(JSONObject(file!!.readText()))
    }

    @Test
    fun `出厂漫画订阅形态达标`() {
        val manga = bundledManga()
        assertTrue("至少要有一个内置漫画源", manga.sources.isNotEmpty())
        assertTrue("探产书名不能空（后台靠它判源变脸）", manga.titleProbes.isNotEmpty())
        val copy = manga.source("manga-copymanga")
        assertNotNull("拷贝漫画必须在清单里", copy)
        copy!!
        assertEquals(MangaSourceConfig.PROTOCOL_COPYMANGA, copy.protocol)
        // 镜像与请求头是实测值，缺一个都会被源判非法客户端或整章 404。
        assertTrue("镜像要 >=2", copy.mirrors.size >= 2)
        assertEquals("api.mangacopy.com", copy.mirrors.first())
        assertEquals("2026.08.21", copy.headers["Version"])
        assertEquals("https://2025copy.com", copy.headers["Origin"])
        assertEquals("1", copy.headers["platform"])
        assertEquals("1500", copy.imageResolution)
        assertTrue("限流间隔必须 >0（单源绝不并发）", copy.rateIntervalMs > 0)
        assertTrue("cache_hours 要在合理区间", manga.cacheHours in 1..168)
    }

    @Test
    fun `协议不认识就整块闭暗`() {
        val block = JSONObject("""{"protocol":"fanqie_manga_v99","sources":[{"id":"a","name":"n","protocol":"copymanga_v3","api_base":"https://x.com/api"}]}""")
        assertTrue("新协议宁可不解，也不能瞎解", MangaSubscription.parseBlock(block).sources.isEmpty())
    }

    @Test
    fun `单条坏源只丢那一条`() {
        val block = JSONObject(
            """
            {"protocol":"fanqie_manga_v1","sources":[
              {"id":"bad","name":"缺协议","api_base":"https://x.com/api"},
              {"id":"good","name":"好的","protocol":"copymanga_v3","api_base":"https://y.com/api"}
            ]}
            """.trimIndent(),
        )
        val parsed = MangaSubscription.parseBlock(block)
        assertEquals(1, parsed.sources.size)
        assertEquals("good", parsed.sources.first().id)
    }

    @Test
    fun `api_base 缺协议头直接判坏`() {
        val block = JSONObject(
            """{"protocol":"fanqie_manga_v1","sources":[
              {"id":"x","name":"n","protocol":"copymanga_v3","api_base":"x.com/api"}]}""",
        )
        assertTrue(MangaSubscription.parseBlock(block).sources.isEmpty())
    }

    @Test
    fun `mirrors 缺省用 api_base 的域名`() {
        val block = JSONObject(
            """{"protocol":"fanqie_manga_v1","sources":[
              {"id":"x","name":"n","protocol":"copymanga_v3","api_base":"https://api.example.com/api/v3"}]}""",
        )
        val config = MangaSubscription.parseBlock(block).sources.first()
        assertEquals(listOf("api.example.com"), config.mirrors)
        assertEquals("api.example.com", config.primaryHost)
    }

    @Test
    fun `登记表按协议装源，不认识的协议丢掉`() {
        val good = MangaSubscriptionTest::class.java.let { bundledManga().source("manga-copymanga") }!!
        val built = MangaSourceRegistry.from(listOf(good))
        assertEquals(1, built.size)
        assertEquals("manga-copymanga", built.first().id)

        val unknown = good.copy(protocol = "mihon_ext")
        assertTrue("没有解析器的协议不能装出源", MangaSourceRegistry.from(listOf(unknown)).isEmpty())
    }

    @Test
    fun `下发体两种形状都吃`() {
        val flat = JSONObject(
            """
            {"manga_version":"20261224","min_client_version":"0.5.0","sources":[
              {"id":"manga-copymanga","name":"拷贝漫画","protocol":"copymanga_v3",
               "api_base":"https://api.mangacopy.com/api/v3","mirrors":["api.mangacopy.com","mapi.copy20.com"],
               "headers":{"Version":"2026.08.21"},"rate_interval_ms":600}]}
            """.trimIndent(),
        )
        val fromFlat = MangaWireParser.parseNetwork(flat.toString()).getOrThrow()
        assertEquals("20261224", fromFlat.version)
        assertEquals(1, fromFlat.sources.size)

        val nested = JSONObject("""{"categories":{"manga":${flat.toString()}}}""")
        val fromNested = MangaWireParser.parseNetwork(nested.toString()).getOrThrow()
        assertEquals(1, fromNested.sources.size)
        assertEquals("manga-copymanga", fromNested.sources.first().id)
    }

    @Test
    fun `下发体零源算失败而不是清空源池`() {
        val empty = JSONObject("""{"manga_version":"1","sources":[]}""")
        val result = MangaWireParser.parseNetwork(empty.toString())
        assertFalse("一条都没解出来必须算失败（好让缓存/内置顶上）", result.isSuccess)
    }
}
