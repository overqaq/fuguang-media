package com.fanqie.media.vod

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 短剧板块守卫（2026-12-24 开工）。
 *
 * 钉住四件实测出来的事实（号段正本：`outputs/duanju_20261224/probe_duanju.txt`）：
 * 1. 短剧**不挂根分类**——金鹰 30 / 红牛 30 / 极速 38 的「短剧」根类型 `total=0`，
 *    每个源的 `type_map.shortdrama` 必须指到有货的叶子分类（雷 693 同源）。
 * 2. 短剧叶子分散在多个分类上，所以订阅体额外给 `shortdrama_types`（分类页 chips 用它）。
 * 3. **擦边的不要**（2026-12-24 拍板）：五个「擦边短剧」叶子一个都不许进列表。
 * 4. 无尽的 `ac=detail&wd=` 不按关键词过滤（三个探针都返回 total=128146 全量），
 *    必须用 `search: false` 标掉，否则搜索被它灌满。
 */
class ShortDramaSubscriptionTest {

    private fun bundled(): VodSubscription {
        val candidates = listOf(
            File("src/main/assets/subscription.json"),
            File("app/src/main/assets/subscription.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("subscription.json not found from ${File(".").absolutePath}", file)
        return VodSubscription.parse(file!!.readText())
    }

    /** 各源实测有货的短剧叶子（主叶子在首位），与 SubscriptionTypeMapTest 同源。 */
    private val shortDramaLeaves = mapOf(
        "src-modu" to setOf(38),
        "src-jinying" to setOf(41, 40, 43, 45, 46, 42, 44),
        "src-hongniu" to setOf(44, 43, 46, 48, 49, 45, 47),
        "src-wujin" to setOf(59, 54, 55, 58, 57, 56, 41),
        "src-baidu" to setOf(54),
        "src-jisu" to setOf(46, 45, 48, 50, 52, 47, 49),
        "src-xigua" to setOf(39, 43, 41, 44, 45, 42),
        "src-baofeng" to setOf(58, 61, 62, 66, 60, 65),
        "src-guangsu" to setOf(45, 44, 47, 49, 50, 46, 48),
        "src-360" to setOf(46, 28),
        "src-ffzy" to setOf(36),
        "src-liangzi" to setOf(46, 49, 52),
        "src-duboku" to setOf(6),
        "src-keke" to setOf(6),
        "src-nnyy" to setOf(6),
    )

    /** 实测出来的「擦边短剧」叶子，拍板不收。 */
    private val excludedEdgy = mapOf(
        "src-jinying" to 47,
        "src-hongniu" to 50,
        "src-jisu" to 53,
        "src-wujin" to 62,
        "src-guangsu" to 51,
    )

    @Test
    fun `每个源都指向有货的短剧叶子分类`() {
        val subscription = bundled()
        subscription.sources.forEach { source ->
            val typeId = source.typeId(MediaType.SHORT)
            assertTrue("${source.id} 缺 shortdrama 映射", typeId != null)
            val allowed = shortDramaLeaves[source.id]
            assertTrue("${source.id} 不在短剧守卫表里", allowed != null)
            assertTrue(
                "${source.id} shortdrama 指向 t=$typeId，不在实测有货列表 $allowed 里",
                typeId in allowed!!,
            )
        }
    }

    @Test
    fun `短剧首页行至少四条且都绑在有短剧叶子的源上`() {
        val subscription = bundled()
        val rows = subscription.homeSections.filter { it.category == MediaType.SHORT }
        assertTrue("短剧首页行=${rows.size}，要求 >= 4", rows.size >= 4)
        val byId = subscription.sources.associateBy { it.id }
        rows.forEach { row ->
            val source = byId[row.sourceId]
            assertTrue("${row.id} 绑了不存在的源 ${row.sourceId}", source != null)
            assertTrue(
                "${row.id} 绑的 ${row.sourceId} 没有短剧叶子，这一行会永远空",
                source!!.typeId(MediaType.SHORT) != null,
            )
            assertTrue("${row.id} 标题为空", row.title.isNotBlank())
        }
    }

    @Test
    fun `shortdrama_types 已解析且不含拍板不收的擦边分类`() {
        val subscription = bundled()
        val byId = subscription.sources.associateBy { it.id }
        shortDramaLeaves.forEach { (sourceId, leaves) ->
            val source = byId.getValue(sourceId)
            assertTrue("$sourceId 没解析出 shortdrama_types", source.shortDramaTypes.isNotEmpty())
            assertTrue(
                "$sourceId shortdrama_types=${source.shortDramaTypes} 出现未实测的号",
                source.shortDramaTypes.all { it in leaves },
            )
            assertTrue(
                "$sourceId 主叶子 ${source.typeId(MediaType.SHORT)} 必须在 shortDramaTypes 里",
                source.typeId(MediaType.SHORT) in source.shortDramaTypes,
            )
        }
        excludedEdgy.forEach { (sourceId, typeId) ->
            assertFalse(
                "$sourceId 的擦边叶子 t=$typeId 不该进 shortdrama_types（2026-12-24 拍板：擦边的不要）",
                typeId in byId.getValue(sourceId).shortDramaTypes,
            )
        }
    }

    @Test
    fun `搜索不可信的源被标掉`() {
        val byId = bundled().sources.associateBy { it.id }
        // 实测：三个探针片名都返回 total=128146，等于不按关键词过滤。
        assertFalse("无尽的 wd= 不过滤，必须标 search:false", byId.getValue("src-wujin").searchEnabled)
        listOf("src-modu", "src-jinying", "src-hongniu", "src-jisu", "src-xigua").forEach { id ->
            assertTrue("$id 搜索实测正常，不该被标掉", byId.getValue(id).searchEnabled)
        }
    }

    @Test
    fun `分类名推断认短剧但不把漫剧当短剧`() {
        listOf("短剧", "短剧大全", "现代都市", "古装仙侠", "女频恋爱", "反转爽剧", "都市脑洞", "擦边短剧")
            .forEach { name ->
                assertEquals("$name 应判成短剧", MediaType.SHORT, MediaType.fromTypeName(name))
            }
        // 「AI漫剧」是独立一格（魔都 42 / 红牛 51 / 极速 54 / 无尽 63），不能并进短剧。
        assertEquals(null, MediaType.fromTypeName("AI漫剧"))
        assertEquals(MediaType.TV, MediaType.fromTypeName("国产电视剧"))
        assertEquals(MediaType.ANIME, MediaType.fromTypeName("国产动漫"))
    }

    @Test
    fun `短剧的 wire 值与订阅体一致`() {
        assertEquals("shortdrama", MediaType.SHORT.wire)
        assertEquals(MediaType.SHORT, MediaType.fromWire("shortdrama"))
    }

    /**
     * 远程下发那份（`server/crowd_latency/app/vod_sources.json`）也得带短剧映射。
     *
     * 远程清单是**整份盖掉**内置订阅的（`VOD_APPLY tier=network`），内置加了短剧而远程
     * 没跟，老用户联网后短剧页直接空白（2026-12-24 实测：线上 vod_version=20270037 短剧行=0）。
     * 同步靠 `tools/sources/apply_shortdrama_to_vod_doc.py`，这条测试钉住结果。
     */
    @Test
    fun `远程下发清单也带短剧映射`() {
        val candidates = listOf(
            File("server/crowd_latency/app/vod_sources.json"),
            File("../server/crowd_latency/app/vod_sources.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("远程清单正本没找到", file)
        // 仓库里那份是**服务端正本**（`{"vod": ...}`），下发口会包成
        // `{"vod_version", "categories": {"vod": ...}}`（server/crowd_latency/app/vod_sources.py）。
        val stored = JSONObject(file!!.readText())
        val wire = JSONObject()
            .put("vod_version", stored.optInt("vod_version", 1))
            .put("categories", JSONObject().put("vod", stored.optJSONObject("vod")))
        val remote = VodSubscription.parseRemote(wire.toString())
        val rows = remote.homeSections.filter { it.category == MediaType.SHORT }
        assertTrue("远程清单短剧行=${rows.size}，要求 >= 4", rows.size >= 4)
        assertEquals("短剧行标题不能重名", rows.size, rows.map { it.title }.distinct().size)
        val remoteSourceIds = remote.sources.map { it.id }.toSet()
        rows.forEach { assertTrue("${it.id} 绑的 ${it.sourceId} 不在远程池里", it.sourceId in remoteSourceIds) }
        remote.sources.forEach { source ->
            assertTrue("远程 ${source.id} 没有短剧叶子", source.typeId(MediaType.SHORT) != null)
        }
        // 内置首页有行的品类，远程一个都不能丢（不然那个页对老用户直接空）。
        val builtinCategories = bundled().homeSections.map { it.category }.toSet()
        val remoteCategories = remote.homeSections.map { it.category }.toSet()
        assertTrue(
            "远程缺品类 ${builtinCategories - remoteCategories}",
            (builtinCategories - remoteCategories).isEmpty(),
        )
    }
}
