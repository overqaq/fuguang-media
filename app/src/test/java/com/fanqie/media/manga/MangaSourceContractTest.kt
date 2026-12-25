package com.fanqie.media.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 书源契约单测：换源/加源时这些不变量必须成立（和 `check_manga_sources.py` 同口径，
 * 一个跑在 JVM、一个跑在 CI 静态扫）。
 */
class MangaSourceContractTest {

    /** 一栏的「取数指纹」：同一套参数不该出现两栏（内容会长得一模一样）。 */
    private data class FeedShape(
        val kind: String,
        val ordering: String,
        val tag: String?,
        val audience: String,
    )

    @Test
    fun `registry ships at least one source with unique ids`() {
        val sources = MangaSourceRegistry.builtIn()
        assertTrue("至少要有一个内置书源", sources.isNotEmpty())
        assertEquals(sources.map { it.id }.distinct().size, sources.size)
        sources.forEach { assertTrue(it.name.isNotBlank()) }
    }

    @Test
    fun `feeds have unique ids and a source-side ordering`() {
        MangaSourceRegistry.builtIn().forEach { source ->
            val feeds = source.feeds()
            assertTrue("${source.id} 没有首页栏", feeds.isNotEmpty())
            assertEquals(feeds.map { it.id }.distinct().size, feeds.size)
            feeds.forEach {
                assertTrue("${it.id} 缺标题", it.title.isNotBlank())
                // 每一栏必须真能取到数：列表栏要有排序键或题材，榜单/最新话走别的端点。
                val hasKey = it.ordering.isNotBlank() || it.tag != null || it.kind != MangaFeed.KIND_COMICS
                assertTrue("${it.id} 既没排序键也没题材", hasKey)
                assertTrue("${it.id} 栏容量非法", it.limit in 1..60)
            }
            // 栏与栏不能是同一个取数方式（否则首页会长得一模一样，就是白屏的另一种形式）。
            val shapes = feeds.map { FeedShape(it.kind, it.ordering, it.tag, it.rankAudience) }.distinct()
            assertEquals("首页栏取数方式重复", feeds.size, shapes.size)
            assertTrue("首页至少要有一种非列表端点（榜单或最新话）", feeds.any { it.kind != MangaFeed.KIND_COMICS })
        }
    }

    @Test
    fun `copymanga mirrors are api hosts and de-duplicated`() {
        val mirrors = CopyMangaConfig.MIRRORS
        assertTrue("镜像太少，谈不上轮换", mirrors.size >= 3)
        assertEquals(mirrors.distinct().size, mirrors.size)
        mirrors.forEach {
            assertTrue("$it 不是 API 域名", it.startsWith("api.") || it.startsWith("mapi."))
            assertTrue("$it 不该带协议或路径", !it.contains('/'))
        }
        // 首选必须是本机实测 200 过的那条（2026-12-24）。
        assertEquals("api.mangacopy.com", mirrors.first())
        assertTrue(CopyMangaConfig.MIN_INTERVAL_MS >= 400L)
        assertEquals("/api/v3", CopyMangaConfig.API_PATH)
    }

    @Test
    fun `image request carries the page url`() {
        val source = MangaSourceRegistry.byId("manga-copymanga")
        assertNotNull(source)
        val request = requireNotNull(source).imageRequest("https://sm.mangafunb.fun/m/x/1.jpg.c1200x.jpg")
        assertEquals("https://sm.mangafunb.fun/m/x/1.jpg.c1200x.jpg", request.url.toString())
    }

    @Test
    fun `browse orderings are the source's own keys`() {
        val keys = MangaBrowseUi.ORDERINGS.map { it.first }
        assertTrue(keys.contains("-datetime_updated"))
        assertTrue(keys.contains("-popular"))
        assertEquals(keys.distinct().size, keys.size)
        assertEquals(MangaBrowseUi.DEFAULT_ORDERING, keys.first())
    }
}
