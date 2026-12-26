package com.fanqie.media.vod

import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分类映射守卫：`type_map` 必须指向**有货的叶子分类**，不能指父分类。
 *
 * maccms 的 `?ac=list&t=N` 只按 type_id 精确匹配，视频都挂在叶子分类上，
 * 指父分类（电影/电视剧/动漫）会返回 0 条——首页「更多剧集」那行永远红着就是这么来的。
 * 下面这份允许表是 2026-12-21 逐个源实测出来的（数量见
 * `outputs/evidence/typemap_20261221/REPORT.md`），改映射前先照那个口径重新测。
 */
class SubscriptionTypeMapTest {

    private fun bundled(): VodSubscription {
        val candidates = listOf(
            File("src/main/assets/subscription.json"),
            File("app/src/main/assets/subscription.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("subscription.json not found from ${File(".").absolutePath}", file)
        return VodSubscription.parse(file!!.readText())
    }

    /** 实测有货的叶子分类（源 → 分类 → 可用 type_id）。 */
    private val verifiedLeaves = mapOf(
        "src-modu" to mapOf(
            MediaType.MOVIE to setOf(10, 15),
            MediaType.TV to setOf(26),
            MediaType.ANIME to setOf(1, 2, 5),
            // 2026-12-24 短剧普查：魔都是唯一「短剧」根分类就有货的源（t=38 共 36357 条）。
            MediaType.SHORT to setOf(38),
        ),
        "src-jinying" to mapOf(
            MediaType.MOVIE to setOf(9, 14),
            MediaType.TV to setOf(3, 20),
            MediaType.ANIME to setOf(24, 25),
            // 金鹰的「短剧」根分类 t=30 是 0 条，货在 40~46 这些叶子上。
            MediaType.SHORT to setOf(41, 40, 43, 45, 46, 42, 44),
        ),
        "src-hongniu" to mapOf(
            MediaType.MOVIE to setOf(6, 10),
            MediaType.TV to setOf(12, 15),
            MediaType.ANIME to setOf(36, 37),
            MediaType.SHORT to setOf(44, 43, 46, 48, 49, 45, 47),
        ),
        "src-wujin" to mapOf(
            MediaType.MOVIE to setOf(7, 11),
            MediaType.TV to setOf(13, 16),
            MediaType.ANIME to setOf(29, 30),
            MediaType.SHORT to setOf(59, 54, 55, 58, 57, 56, 41),
        ),
        "src-baidu" to mapOf(
            MediaType.MOVIE to setOf(11, 6),
            MediaType.TV to setOf(13, 14),
            MediaType.ANIME to setOf(29, 30),
            // 百度只有 54「ai短剧」有货（449 条），64~69 六个短剧子分类全是 0。
            MediaType.SHORT to setOf(54),
        ),
        // 2026-12-21 电影猎手稳定线路入池（极速=jsm3u8、西瓜=xiguam3u8，
        // 分类号实测：极速 剧情片14/内地剧20/中国动漫24，西瓜 剧情片11/国产剧13/日韩动漫30）
        "src-jisu" to mapOf(
            MediaType.MOVIE to setOf(14, 9, 11),
            MediaType.TV to setOf(20),
            MediaType.ANIME to setOf(24, 25, 23),
            MediaType.SHORT to setOf(46, 45, 48, 50, 52, 47, 49),
        ),
        "src-xigua" to mapOf(
            MediaType.MOVIE to setOf(11, 6, 7),
            MediaType.TV to setOf(13),
            MediaType.ANIME to setOf(30, 29, 37),
            // 西瓜是现有唯一「整部都是真分集」的源（xiguam3u8 线，一部 13~146 集）。
            MediaType.SHORT to setOf(39, 43, 41, 44, 45, 42),
        ),
        // 2026-12-24 短剧普查入池（号段见 outputs/duanju_20261224/）：
        // 暴风是短剧货最多的源（短剧大全 t=58 共 12205 条，且分集/整剧两种形态都有）。
        "src-baofeng" to mapOf(
            MediaType.MOVIE to setOf(26, 22),
            MediaType.TV to setOf(31, 32),
            MediaType.ANIME to setOf(41, 40),
            MediaType.SHORT to setOf(58, 61, 62, 66, 60, 65),
        ),
        // 光速与金鹰/红牛/极速同源（短剧叶子条数一模一样），当互备用。
        "src-guangsu" to mapOf(
            MediaType.MOVIE to setOf(10, 7),
            MediaType.TV to setOf(13, 14),
            MediaType.ANIME to setOf(41, 42),
            MediaType.SHORT to setOf(45, 44, 47, 49, 50, 46, 48),
        ),
        // 2026-12-26 网站打包成源一期：360/非凡/量子 + 网站 API 化网关（独播库/可可影视/努努影院）
        "src-360" to mapOf(
            MediaType.MOVIE to setOf(6),
            MediaType.TV to setOf(13),
            MediaType.ANIME to setOf(29),
            MediaType.SHORT to setOf(46, 28),
        ),
        "src-ffzy" to mapOf(
            MediaType.MOVIE to setOf(6),
            MediaType.TV to setOf(13),
            MediaType.ANIME to setOf(25),
            MediaType.SHORT to setOf(36),
        ),
        "src-liangzi" to mapOf(
            MediaType.MOVIE to setOf(6),
            MediaType.TV to setOf(13),
            MediaType.ANIME to setOf(25),
            MediaType.SHORT to setOf(46, 49, 52),
        ),
        "src-duboku" to mapOf(
            MediaType.MOVIE to setOf(1),
            MediaType.TV to setOf(2),
            MediaType.ANIME to setOf(4),
            MediaType.SHORT to setOf(6),
        ),
        "src-keke" to mapOf(
            MediaType.MOVIE to setOf(1),
            MediaType.TV to setOf(2),
            MediaType.ANIME to setOf(4),
            MediaType.SHORT to setOf(6),
        ),
        "src-nnyy" to mapOf(
            MediaType.MOVIE to setOf(1),
            MediaType.TV to setOf(2),
            MediaType.ANIME to setOf(4),
            MediaType.SHORT to setOf(6),
        ),
    )

    /** 实测返回 0 条（或近乎 0）的父分类，指过去就是死映射。 */
    private val deadParents = mapOf(
        "src-modu" to setOf(7, 8),
        "src-jinying" to setOf(1, 2, 17),
        "src-hongniu" to setOf(1, 2, 4),
        "src-wujin" to setOf(1, 2, 4),
        "src-baidu" to setOf(1, 2, 4),
        "src-jisu" to setOf(1, 2, 17),
        "src-xigua" to setOf(1, 2, 4),
        // 暴风的「电影片 14 条 / 连续剧 7 条 / 动漫片 54 条」是空壳父分类；
        // 光速的电影 1 条 / 电视剧 0 条 / 动漫 0 条同理。
        "src-baofeng" to setOf(20, 30, 39),
        "src-guangsu" to setOf(1, 2, 4),
        "src-360" to setOf(1, 2, 4),
        "src-ffzy" to setOf(1, 2, 4),
        "src-liangzi" to setOf(1, 2, 4),
        "src-duboku" to emptySet(),
        "src-keke" to emptySet(),
        "src-nnyy" to emptySet(),
    )

    @Test
    fun `电影猎手稳定线路已入池`() {
        // 主人 2026-12-21 拍板：电影猎手那几条稳定线路优先加进来。
        // 实测对得上 from_code：极速=jsm3u8（vv.jisuzyv.com）、西瓜=xiguam3u8（svip.xgplay1x.com）。
        val ids = bundled().sources.map { it.id }
        assertTrue("极速资源未入池: $ids", "src-jisu" in ids)
        assertTrue("西瓜资源未入池: $ids", "src-xigua" in ids)
    }

    @Test
    fun `每个源的三个分类都指向实测有货的叶子分类`() {
        val subscription = bundled()
        subscription.sources.forEach { source ->
            val allow = verifiedLeaves[source.id]
            assertTrue("${source.id} 不在守卫表里，改映射要先实测", allow != null)
            MediaType.entries.forEach { media ->
                val typeId = source.typeId(media)
                assertTrue("${source.id} ${media.name} 缺映射", typeId != null)
                val allowed = allow!!.getValue(media)
                assertTrue(
                    "${source.id} ${media.name} 指向 t=$typeId，不在实测有货列表 $allowed 里",
                    typeId in allowed,
                )
            }
        }
    }

    @Test
    fun `没有任何分类指向实测为空的父分类`() {
        val subscription = bundled()
        subscription.sources.forEach { source ->
            val dead = deadParents.getValue(source.id)
            MediaType.entries.forEach { media ->
                val typeId = source.typeId(media)
                assertTrue(
                    "${source.id} ${media.name} 指向父分类 t=$typeId（实测 0 条，首页那行会永远转圈）",
                    typeId !in dead,
                )
            }
        }
    }
}
