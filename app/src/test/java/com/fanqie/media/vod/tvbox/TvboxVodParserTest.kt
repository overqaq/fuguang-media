package com.fanqie.media.vod.tvbox

import com.fanqie.media.vod.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * D1 ① 两解析器边界样例 + ③ T1b 准入硬检查（含"篡改 1 字节必须被拒"）。
 * 纯 JVM 单测，不碰设备不碰 d8。
 */
class TvboxVodParserTest {

    // ---------- ① vod_play_url 三级切分（$$$ / # / $）边界 ----------

    @Test
    fun playUrlEmptyString() {
        val r = com.fanqie.media.vod.VodPlayUrlParser.parse("线A", "", "src")
        assertEquals(0, r.lines.size)
        val r2 = com.fanqie.media.vod.VodPlayUrlParser.parse(null, null, "src")
        assertEquals(0, r2.lines.size)
    }

    @Test
    fun playUrlSingleLine() {
        val r = com.fanqie.media.vod.VodPlayUrlParser.parse(
            playFrom = "ffm3u8",
            playUrl = "正片\$https://a.example/x.m3u8",
            sourceId = "src",
        )
        assertEquals(1, r.lines.size)
        assertEquals("ffm3u8", r.lines[0].lineName)
        assertEquals(1, r.lines[0].episodes.size)
        assertEquals("https://a.example/x.m3u8", r.lines[0].episodes[0].playUrl)
    }

    @Test
    fun playUrlDirtySegmentWithoutDollar() {
        // 脏段（无 $）跳过并计数；空地址段也计 skipped
        val r = com.fanqie.media.vod.VodPlayUrlParser.parse(
            playFrom = "l1",
            playUrl = "脏段没有分隔符#第1集\$https://a/1.m3u8#第2集\$",
            sourceId = "src",
        )
        assertEquals(1, r.lines.size)
        assertEquals(1, r.lines[0].episodes.size)
        assertEquals(2, r.lines[0].skippedSegments)
    }

    @Test
    fun playUrlMultiLine() {
        val r = com.fanqie.media.vod.VodPlayUrlParser.parse(
            playFrom = "l1\$\$\$l2\$\$\$l3",
            playUrl = "a\$https://a1#b\$https://a2\$\$\$c\$https://c1\$\$\$d\$https://d1",
            sourceId = "src",
        )
        assertEquals(3, r.lines.size)
        assertEquals(listOf("l1", "l2", "l3"), r.lines.map { it.lineName })
        assertEquals(2, r.lines[0].episodes.size)
        assertEquals(1, r.lines[1].episodes.size)
        assertEquals(0, r.lineMismatch)
    }

    @Test
    fun playUrlLineMismatch() {
        val r = com.fanqie.media.vod.VodPlayUrlParser.parse(
            playFrom = "l1\$\$\$l2\$\$\$l3",
            playUrl = "a\$https://a1\$\$\$b\$https://b1",
            sourceId = "src",
        )
        assertEquals(2, r.lines.size)
        assertEquals(1, r.lineMismatch)
    }

    // ---------- ① Vod JSON → 现有 VOD 模型 ----------

    private val detailJson =
        """
        {"list":[{
          "vod_id":"101","vod_name":"测试片 2024","vod_pic":"https://pic/a.jpg",
          "type_id":"1","vod_year":"2024","vod_area":"中国","vod_remarks":"HD",
          "vod_actor":"甲,乙","vod_director":"丙","vod_content":"简介文本",
          "vod_play_from":"ffm3u8""" + "$$$" + """qq",
          "vod_play_url":"第1集""" + "$" + """https://v/1.m3u8#第2集""" + "$" + """https://v/2.m3u8""" + "$$$" + """第1集""" + "$" + """https://q/1.m3u8"
        }]}
        """.trimIndent()

    @Test
    fun detailMapsToMediaDetail() {
        val page = TvboxVodParser.parseDetailPage(detailJson, "tvbox-src", MediaType.MOVIE)
        assertNotNull(page)
        page!!
        val d = page.detail
        // summary.title 保留原文（与 MaccmsAdapter.buildSummary 同口径）；stableKey 是规范标题哈希
        assertEquals("测试片 2024", d.summary.title)
        val expectedKey = com.fanqie.media.vod.TitleNormalizer.parse("测试片 2024", "2024", "movie").stableKey
        assertEquals(expectedKey, d.summary.stableKey)
        assertEquals(2024, d.summary.year)
        assertEquals("tvbox", d.metaSource)
        assertEquals(2, d.lines.size)
        assertEquals("ffm3u8", d.lines[0].lineName)
        assertEquals(2, d.lines[0].episodes.size)
        assertEquals(1, d.lines[1].episodes.size)
        assertEquals(0, page.lineMismatch)
        assertEquals(0, page.skippedSegments)
        assertEquals(listOf("甲", "乙"), d.actors)
    }

    @Test
    fun homeContentCategoriesAndList() {
        val json = """
        {"class":[
          {"type_id":"1","type_name":"电影"},
          {"type_id":"2","type_name":"电视剧"},
          {"type_name":"缺id脏条目"},
        ],
        "list":[{"vod_id":"9","vod_name":"首页片","type_id":"1"}]}
        """.trimIndent()
        val cats = TvboxVodParser.parseCategories(json)
        assertEquals(2, cats.size)
        assertEquals(MediaType.MOVIE, cats[0].mediaType)
        assertEquals(MediaType.TV, cats[1].mediaType)
        val items = TvboxVodParser.parseVideoList(json, "src")
        assertEquals(1, items.size)
        assertEquals("9", items[0].vodId)
    }

    @Test
    fun garbageJsonReturnsEmptyNotThrow() {
        assertTrue(TvboxVodParser.parseCategories("not json").isEmpty())
        assertTrue(TvboxVodParser.parseVideoList(null, "src").isEmpty())
        assertTrue(TvboxVodParser.parseDetailPages("{bad", "src").isEmpty())
    }

    @Test
    fun playerContentParse0And1() {
        val ok = TvboxVodParser.parsePlayerContent("""{"parse":0,"url":"https://v/x.m3u8","header":{"User-Agent":"tv"}}""")
        assertTrue(ok.supported)
        assertEquals("https://v/x.m3u8", ok.url)
        assertEquals("tv", ok.header["User-Agent"])
        val noParse = TvboxVodParser.parsePlayerContent("""{"parse":1,"url":"https://page"}""")
        assertFalse(noParse.supported)
        assertEquals(1, noParse.parse)
        val empty = TvboxVodParser.parsePlayerContent("")
        assertFalse(empty.supported)
        val noUrl = TvboxVodParser.parsePlayerContent("""{"parse":0,"url":""}""")
        assertFalse(noUrl.supported)
    }

    // ---------- ③ T1b 白名单准入 ----------

    /** 构造真实形态 dex 头：magic "dex\n" + ASCII 版本 "035" + NUL（同 d8 产物字节布局）。 */
    private fun fakeDex(version: Int): ByteArray {
        val b = ByteArray(112)
        "dex\n".toByteArray().copyInto(b, 0)
        version.toString().padStart(3, '0').toByteArray().copyInto(b, 4)
        b[7] = 0
        return b
    }

    private fun fakeJar(dexVersion: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("classes.dex"))
            z.write(fakeDex(dexVersion))
            z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun admissionAcceptsWhitelisted035() {
        val jar = fakeJar(35)
        val sha = SpiderJarAdmission.sha256Hex(jar)
        val v = SpiderJarAdmission.checkBytes(jar, setOf(sha))
        assertTrue("expect accept, got: ${v.reason}", v.accepted)
        assertEquals(35, v.dexVersion)
    }

    @Test
    fun admissionRejectsTamperedOneByte() {
        val jar = fakeJar(35)
        val sha = SpiderJarAdmission.sha256Hex(jar)
        val tampered = jar.copyOf().also { it[20] = (it[20].toInt() xor 0x01).toByte() }
        val v = SpiderJarAdmission.checkBytes(tampered, setOf(sha))
        assertFalse("篡改 1 字节必须被拒", v.accepted)
        assertTrue(v.reason.contains("白名单"))
    }

    @Test
    fun admissionAcceptsNon035DexVersionIsRecordedOnly() {
        // D2-R1：非 035（039）不得再被拒——版本只记录，实加载才是主判。
        val jar = fakeJar(39)
        val sha = SpiderJarAdmission.sha256Hex(jar)
        val v = SpiderJarAdmission.checkBytes(jar, setOf(sha))
        assertTrue("版本不得作为拒绝理由: ${v.reason}", v.accepted)
        assertEquals(39, v.dexVersion)
        assertEquals("039", v.dexVersionText)
    }

    @Test
    fun admissionRejectsJarWithoutClassesDex() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("other.txt"))
            z.write("hi".toByteArray())
            z.closeEntry()
        }
        val jar = out.toByteArray()
        val v = SpiderJarAdmission.checkBytes(jar, setOf(SpiderJarAdmission.sha256Hex(jar)))
        assertFalse(v.accepted)
        assertTrue(v.reason.contains("classes.dex"))
    }

    @Test
    fun dexVersionParsesHeaderBytes() {
        assertEquals(35, SpiderJarAdmission.dexVersionOf(fakeDex(35)))
        assertEquals(38, SpiderJarAdmission.dexVersionOf(fakeDex(38)))
        // 真实 d8 产物头样本（spider_r8_dex.jar 前 12 字节，037）
        val real = byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x37, 0x00, 0x2F, 0x1C, 0x8D.toByte(), 0x02)
        assertEquals(37, SpiderJarAdmission.dexVersionOf(real))
        assertNull(SpiderJarAdmission.dexVersionOf(ByteArray(4)))
        assertNull(SpiderJarAdmission.dexVersionOf(ByteArray(8))) // bad magic
    }
}
