package com.fanqie.media.iptv

import com.fanqie.media.ui.tv.TvLiveCatalogLogic
import com.fanqie.media.ui.tv.TvLiveTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveScopeTest {
    private fun channel(id: String, group: String = "地方") = IptvChannel(
        id = id,
        name = id,
        group = group,
        urls = listOf(StreamUrl(url = "http://example/$id.m3u8", source = "t", rank = 1)),
    )

    @Test
    fun allowedScopeIsExactly18CctvMainPlus9HotSatellites() {
        assertEquals(18, LiveScope.CCTV_MAIN_IDS.size)
        assertEquals(9, LiveScope.HOT_SATELLITE_IDS.size)
        assertEquals(27, LiveScope.ALLOWED_IDS.size)
        assertTrue("cctv16" in LiveScope.CCTV_MAIN_IDS)
        assertTrue("cctv5+" in LiveScope.CCTV_MAIN_IDS)
        listOf("湖南卫视", "浙江卫视", "江苏卫视", "东方卫视", "北京卫视",
            "广东卫视", "深圳卫视", "安徽卫视", "山东卫视")
            .forEach { assertTrue(it in LiveScope.HOT_SATELLITE_IDS) }
    }

    @Test
    fun filterDropsSmallLocalAndVariantChannels() {
        val kept = listOf("cctv1", "cctv16", "cctv17", "cctv5+", "湖南卫视", "山东卫视")
        val dropped = listOf("cctv164k", "cctv4k", "cctv4欧洲", "靖江新闻综合", "CCTV第一剧场", "凤凰卫视")
        val all = (kept + dropped).map { channel(it) }
        val out = LiveScope.filter(all)
        assertEquals(kept, out.map { it.id })
        dropped.forEach { assertFalse(it, LiveScope.isAllowed(channel(it))) }
        assertEquals(27, HotChannels.BUILTIN_IDS.size)
        assertTrue(HotChannels.isHot(channel("cctv16")))
    }

    @Test
    fun tvCategoriesHideLocalTabWhenCatalogHasNoLocalChannel() {
        val catalog = TvLiveCatalogLogic.build(
            listOf(
                channel("cctv1", "央视"),
                channel("湖南卫视", "卫视"),
            ),
        )
        val categories = TvLiveCatalogLogic.categories(catalog)
        assertEquals(listOf("央视", "卫视", "我的"), categories.map { it.label })
        assertTrue(categories.none { it.tab == TvLiveTab.Local })
    }
}
