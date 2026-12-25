package com.fanqie.media.ui.phone

import com.fanqie.media.ui.FollowEntry
import com.fanqie.media.vod.MediaSummary
import com.fanqie.media.vod.MediaType
import com.fanqie.media.vod.VodFavoriteUi
import com.fanqie.media.vod.VodHistoryUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 首页四块内容（2026-12-23 老板口径）的排序与选数纯逻辑单测。 */
class HomeContentTest {

    @Test fun searchOnlyOffersEnabledGroupsAndCombinesVideoTypes() {
        val tabs = listOf(FanqieTab.MUSIC, FanqieTab.MOVIE, FanqieTab.SERIES, FanqieTab.LIVE, FanqieTab.PROFILE)
        assertEquals(listOf(SearchGroup.Video, SearchGroup.Live, SearchGroup.Music), searchGroups(tabs))
        assertEquals("搜漫画", searchHint(listOf(FanqieTab.MANGA)))
        assertEquals(emptyList<SearchGroup>(), searchGroups(listOf(FanqieTab.PROFILE)))
    }

    private fun history(
        key: String,
        finished: Boolean = false,
        positionMs: Long = 12_000L,
    ) = VodHistoryUi(
        categoryId = "movie",
        stableKey = key,
        title = "片$key",
        cover = null,
        episode = 1,
        positionMs = positionMs,
        finished = finished,
        updatedAt = 0L,
    )

    private fun favorite(key: String) = VodFavoriteUi("movie", key, "藏$key", null, 0)

    private fun follow(key: String, ack: Int, latest: Int) = FollowEntry(
        item = MediaSummary(
            stableKey = key,
            mergeKey = key,
            title = "剧$key",
            year = 2026,
            mediaType = MediaType.TV,
            cover = null,
            rating = null,
            region = null,
            remarks = null,
            sourceCount = 1,
            bestLine = null,
            genres = emptyList(),
        ),
        acknowledged = ack,
        latest = latest,
        checked = 0L,
    )

    @Test
    fun `首页内容固定按四块顺序排列`() {
        assertEquals(
            listOf("继续播放", "追更 · 我的订阅", "最近观看", "我的收藏 · 追更提醒"),
            HomeContent.BLOCKS.map { it.title },
        )
    }

    @Test
    fun `继续播放取第一条未看完且有过进度的历史`() {
        val list = listOf(
            history("done", finished = true, positionMs = 99_000L),
            history("zero", finished = false, positionMs = 0L),
            history("watching", finished = false, positionMs = 8_000L),
            history("later", finished = false, positionMs = 5_000L),
        )
        assertEquals("watching", HomeContent.continuing(list)?.stableKey)
        assertNull(HomeContent.continuing(list.filter { it.finished || it.positionMs <= 0L }))
        assertNull(HomeContent.continuing(emptyList()))
    }

    @Test
    fun `最近观看与收藏首页只取前几条且保持原有顺序`() {
        val history = listOf(history("a"), history("b"), history("c"), history("d"))
        assertEquals(listOf("a", "b", "c"), HomeContent.recent(history).map { it.stableKey })
        val favorites = listOf(favorite("1"), favorite("2"), favorite("3"), favorite("4"))
        assertEquals(listOf("1", "2", "3"), HomeContent.favoritePreview(favorites).map { it.stableKey })
    }

    @Test
    fun `追更提醒只数有新集更新的订阅`() {
        val entries = listOf(
            follow("a", ack = 5, latest = 6),
            follow("b", ack = 8, latest = 8),
            follow("c", ack = 1, latest = 3),
        )
        assertEquals(2, HomeContent.reminderCount(entries))
        assertEquals(0, HomeContent.reminderCount(emptyList()))
    }
}
