package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 线路广告分组（2026-12-22 主人报的名单）：无广告 = 百度 / 极速 / 魔都 / 西瓜，
 * 有广告 = 金鹰 / 红牛，没点到的走默认（有广告）。长按标注必须能推翻内置名单。
 */
class VodSourceAdsTest {

    @Test
    fun cleanSourcesFromTheOwnerList() {
        listOf("百度云资源", "极速资源", "魔都资源", "西瓜资源").forEach {
            assertFalse("$it 应该算无广告", VodSourceAds.hasAd(it))
        }
    }

    @Test
    fun adSourcesFromTheOwnerList() {
        listOf("金鹰资源", "红牛资源").forEach {
            assertTrue("$it 应该算有广告", VodSourceAds.hasAd(it))
        }
    }

    @Test
    fun unlistedSourcesDefaultToHavingAds() {
        // 主人没点名的（无尽资源）宁可先归到有广告组，让主人长按挑出来。
        assertTrue(VodSourceAds.hasAd("无尽资源"))
        assertTrue(VodSourceAds.hasAd("天空资源"))
    }

    @Test
    fun keywordMatchingSurvivesRenamedSources() {
        assertFalse(VodSourceAds.hasAd("百度影音资源"))
        assertFalse(VodSourceAds.hasAd(" 魔都资源 "))
    }

    @Test
    fun manualMarkOverridesTheBuiltInList() {
        assertFalse(VodSourceAds.hasAd("金鹰资源", marked = false))
        assertTrue(VodSourceAds.hasAd("魔都资源", marked = true))
    }

    @Test
    fun serverDispatchedFlagOverridesTheBuiltInList() {
        // 服务器订阅里 `has_ad` 派下来的值走同一个 marked 口子（VodAdPrefs 按
        // 「手动标 > 服务器 > 内置名单」叠），所以新源不用升级 app 就能归类。
        assertFalse(VodSourceAds.hasAd("新来的资源", marked = false))
        assertTrue(VodSourceAds.hasAd("新来的资源", marked = true))
        // 没派发（null）才退回内置名单 / 默认未确认。
        assertTrue(VodSourceAds.hasAd("新来的资源", marked = null))
        assertFalse(VodSourceAds.hasAd("魔都资源", marked = null))
    }

    @Test
    fun untestedSourceIsMarkedUnconfirmedInsteadOfAdBearing() {
        // 无尽资源：主人还没测到它有片又能播的情况，不能直接说它「有广告」。
        assertFalse(VodSourceAds.known("无尽资源"))
        assertTrue(VodSourceAds.known("魔都资源"))
        assertTrue(VodSourceAds.known("无尽资源", marked = true))
        val unknown = DetailSourceFacts(
            "src-wujin", "无尽资源", healthScore = 0.9f, latencyMs = 900L,
            breakerOpen = false, hasAd = true, adKnown = false,
        )
        assertEquals("无尽资源 · 900ms（未确认）", VodDetailMerge.label("无尽资源", 900L) + VodDetailMerge.adSuffix(unknown))
        val known = unknown.copy(sourceName = "红牛资源", adKnown = true)
        assertEquals("红牛资源 · 900ms", VodDetailMerge.label("红牛资源", 900L) + VodDetailMerge.adSuffix(known))
    }

    @Test
    fun adFreeGroupIsListedBeforeTheAdGroup() {
        // 分组是最外层：无广告组整组在上，哪怕有广告的源更快。
        // 组内再按实测延迟升序。
        val facts = listOf(
            DetailSourceFacts("src-ad-90", "金鹰资源", healthScore = 0.9f, latencyMs = 90L, breakerOpen = false, hasAd = true),
            DetailSourceFacts("src-clean-900", "魔都资源", healthScore = 0.9f, latencyMs = 900L, breakerOpen = false, hasAd = false),
            DetailSourceFacts("src-ad-120", "红牛资源", healthScore = 0.9f, latencyMs = 120L, breakerOpen = false, hasAd = true),
            DetailSourceFacts("src-clean-1100", "西瓜资源", healthScore = 0.9f, latencyMs = 1_100L, breakerOpen = false, hasAd = false),
        )
        val pages = facts.associate { it.sourceId to page(it.sourceId) }
        val merged = VodDetailMerge.merge(facts, pages, stableKey = "group-test-" + System.nanoTime())
        assertEquals(
            listOf("src-clean-900", "src-clean-1100", "src-ad-90", "src-ad-120"),
            merged.sources.map { it.sourceId },
        )
        // 默认选中落在无广告组里最快的那条。
        assertEquals("src-clean-900", merged.selectedSourceId)
    }

    private fun page(title: String) = VodDetailPage(
        detail = MediaDetail(
            summary = MediaSummary(
                stableKey = "stable-$title",
                mergeKey = title,
                title = title,
                year = 2019,
                mediaType = MediaType.MOVIE,
                cover = null,
                rating = null,
                region = null,
                remarks = null,
                sourceCount = 1,
                bestLine = null,
                genres = emptyList(),
            ),
            intro = null,
            actors = emptyList(),
            director = null,
            doubanId = null,
            metaSource = "maccms",
            lines = listOf(
                Line(
                    "src",
                    "线路1",
                    (1..3).map {
                        Episode(
                            stableKey = "ep-$title-$it",
                            index = it,
                            name = "第${it}集",
                            playUrl = "https://cdn.example/$title/$it.m3u8",
                            lineRef = LineRef("src", "线路1"),
                        )
                    },
                ),
            ),
        ),
        lineMismatch = 0,
        skippedSegments = 0,
    )
}
