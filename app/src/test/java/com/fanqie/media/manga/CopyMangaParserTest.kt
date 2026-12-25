package com.fanqie.media.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拷贝漫画解析单测。JSON 形状取自 2026-12-24 对 `api.mangacopy.com` 的实抓响应
 * （`/api/v3/comics`、`/comic/<pw>/group/default/chapters`、`/comic/<pw>/chapter/<uuid>`），
 * 不是照着文档编的。
 */
class CopyMangaParserTest {

    private val comicsJson = """
    {"code":200,"message":"请求成功","results":{"total":57063,"list":[
      {"name":"魔都精兵的奴隸","path_word":"modujingbingdenuli",
       "cover":"https://sg.mangafunb.fun/g/modujingbingdenuli/cover/1655270665.jpg.328x422.jpg",
       "author":[{"name":"タカヒロ"}],"brief":"魔都出现后，拥有特殊能力的女性成为公家人员。",
       "status":{"value":0,"display":"連載中"},"theme":[{"name":"熱血","path_word":"rexue"}],
       "datetime_updated":"2026-12-20 03:10:00","popular":1234567},
      {"name":"鬼滅之刃","path_word":"guimiezhiren","alias":"鬼灭之刃",
       "cover":null,"author":[],"brief":"","status":{"value":1,"display":"已完結"},
       "theme":[],"datetime_updated":"None","popular":0}
    ]}}
    """.trimIndent()

    private val chaptersJson = """
    {"code":200,"results":{"total":216,"list":[
      {"index":0,"uuid":"52615840-10a4-11e9-b68d-00163e0ca5bd","count":216,"ordered":10,
       "name":"第01话","comic_path_word":"modujingbingdenuli","datetime_created":"2019-01-05"},
      {"index":1,"uuid":"c2d8f146-17b6-11e9-bfa4-00163e0ca5bd","count":216,"ordered":20,
       "name":"第02话","comic_path_word":"modujingbingdenuli","datetime_created":"2019-01-12"}
    ]}}
    """.trimIndent()

    @Test
    fun `comic list parses title cover author status and skips blanks`() {
        val items = CopyMangaParser.parseComicList(comicsJson)
        assertEquals(2, items.size)
        val first = items[0]
        assertEquals("modujingbingdenuli", first.path)
        assertEquals("魔都精兵的奴隸", first.title)
        assertEquals("タカヒロ", first.author)
        assertEquals("連載中", first.status)
        assertEquals(listOf("熱血"), first.genres)
        assertEquals(1234567L, first.popular)
        // 缺封面 / 缺副信息的那本：cover 为 null、日期 "None" 归一成 null，UI 才不留空位。
        val second = items[1]
        assertNull(second.cover)
        assertNull(second.updatedAt)
        assertEquals("已完結", second.status)
    }

    @Test
    fun `chapter list keeps source order and builds chapter path`() {
        val json = org.json.JSONObject(chaptersJson).optJSONObject("results")
        val chapters = CopyMangaParser.parseChapterList(json?.optJSONArray("list"))
        assertEquals(2, chapters.size)
        assertEquals("第01话", chapters[0].title)
        assertEquals(
            "modujingbingdenuli/chapter/52615840-10a4-11e9-b68d-00163e0ca5bd",
            chapters[0].path,
        )
        assertEquals(
            "52615840-10a4-11e9-b68d-00163e0ca5bd",
            CopyMangaParser.uuidOf(chapters[0].path),
        )
        assertEquals(
            "modujingbingdenuli",
            CopyMangaParser.pathWordOf(chapters[0].path),
        )
    }

    @Test
    fun `pages are reordered by words when the source shuffles them`() {
        val chapter = org.json.JSONObject(
            """
            {"is_long":true,"count":3,"contents":[
              {"url":"https://sm.mangafunb.fun/m/x/05be9/p1.jpg.c1500x.jpg"},
              {"url":"https://sm.mangafunb.fun/m/x/05be9/p2.jpg.c1500x.jpg"},
              {"url":"https://sm.mangafunb.fun/m/x/05be9/p3.jpg.c1500x.jpg"}],
             "words":[30,10,20]}
            """.trimIndent(),
        )
        val pages = CopyMangaParser.parsePages(chapter, "1200")
        assertEquals(3, pages.size)
        // words 升序 = 真实阅读顺序：p2(10) → p3(20) → p1(30)
        assertTrue(pages[0].url.contains("p2"))
        assertTrue(pages[1].url.contains("p3"))
        assertTrue(pages[2].url.contains("p1"))
        // 分辨率按设置替换（c1500x → c1200x），其余 url 一字不动。
        assertTrue(pages.all { ".c1200x.jpg" in it.url })
        assertEquals(listOf(0, 1, 2), pages.map { it.index })
    }

    @Test
    fun `pages without words keep source order`() {
        val chapter = org.json.JSONObject(
            """
            {"contents":[{"url":"https://h/a.jpg.c1500x.jpg"},{"url":"https://h/b.jpg.c1500x.jpg"}]}
            """.trimIndent(),
        )
        val pages = CopyMangaParser.parsePages(chapter, "800")
        assertEquals(listOf("https://h/a.jpg.c800x.jpg", "https://h/b.jpg.c800x.jpg"), pages.map { it.url })
    }

    @Test
    fun `empty or missing contents yield no pages`() {
        assertTrue(CopyMangaParser.parsePages(org.json.JSONObject("{}"), "1200").isEmpty())
        assertTrue(CopyMangaParser.parseComicList("""{"code":210,"results":{"detail":"x"}}""").isEmpty())
        assertTrue(CopyMangaParser.parseComicList("""{}""").isEmpty())
    }

    @Test
    fun `rank and newest feeds unwrap the nested comic object`() {
        // 形状取自 2026-12-24 实抓 /api/v3/ranks 与 /api/v3/update/newest
        val ranks = """
        {"code":200,"results":{"list":[
          {"sort":1,"popular":19134283,"comic":{"name":"腦洞學生會","path_word":"naoodngxueshenghui",
           "author":[{"name":"むちまろ"}],"cover":"https://sn.mangafunb.fun/x.jpg.328x422.jpg"}}]}}
        """.trimIndent()
        val ranked = CopyMangaParser.parseWrappedList(ranks)
        assertEquals(1, ranked.size)
        assertEquals("腦洞學生會", ranked[0].title)
        assertEquals("むちまろ", ranked[0].author)
        assertEquals(19134283L, ranked[0].popular)

        val newest = """
        {"code":200,"results":{"list":[
          {"name":"機翻1.1話","datetime_created":"2026-12-24",
           "comic":{"name":"邊緣人們的魔王城開拓記","path_word":"bianyuanrenmend",
                    "datetime_updated":"2026-12-01"}}]}}
        """.trimIndent()
        val fresh = CopyMangaParser.parseWrappedList(newest)
        assertEquals(1, fresh.size)
        // 外层日期是「这一话的时间」，比 comic 里的旧值新，要用外层。
        assertEquals("2026-12-24", fresh[0].updatedAt)
        assertEquals("bianyuanrenmend", fresh[0].path)
    }

    @Test
    fun `resolution swap only touches the digits before x dot`() {
        assertEquals(
            "https://h/x/1.jpg.c800x.jpg",
            CopyMangaParser.applyResolution("https://h/x/1.jpg.c1500x.jpg", "800"),
        )
        // webp 同规则；数字只在 cNNNNx 处出现一次，不会被别处的数字误伤。
        assertEquals(
            "https://h/2024/1.webp.c1200x.webp",
            CopyMangaParser.applyResolution("https://h/2024/1.webp.c1500x.webp", "1200"),
        )
        assertFalse(CopyMangaParser.applyResolution("https://h/a.jpg", "800").isEmpty())
    }
}
