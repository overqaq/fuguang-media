package com.fanqie.media.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** TV 点播与详情闪退修复的源级实物指针 + 详情动作行槽位逻辑。 */
class TvVodWiringTest {

    private fun source(rel: String): String = java.io.File(
        System.getProperty("user.dir"),
        "../app/src/main/java/com/fanqie/media/ui/tv/$rel",
    ).canonicalFile.readText()

    @Test
    fun hostWiresVodBrowseAndStopsPlaybackOnFullscreenExit() {
        val host = source("TvMainActivity.kt")
        assertTrue(host.contains("VodCatalogCoordinator(applicationContext, scope)"))
        assertTrue(host.contains("TvVodBrowseScreen("))
        assertTrue(host.contains("if (browsePage == TvRailDestination.Vod) {"))
        assertTrue(host.contains("vodCoordinator.openBrowse(MediaType.MOVIE)"))
        assertTrue(host.contains("onEnterItem = enterSummary"))
        val exitBlock = host.substringAfter("onExitFullscreen = {").substringBefore("onStateChange =")
        assertTrue("退出全屏必须停播并清空 session UI", exitBlock.contains("playerSession.closePlayback()"))
        // 全屏播放面仍由同一开关 gate，避免旧播放态盖住首页。
        assertTrue(host.contains("if (!fullscreenState.fullscreenOpen) {"))
    }

    @Test
    fun browseScreenKeepsSingleFocusRootAndFilterOverlay() {
        val browse = source("TvVodBrowseScreen.kt")
        assertTrue(browse.contains("focusRequester(rootRequester)"))
        assertTrue(browse.contains("BackHandler { handleBrowseBack() }"))
        assertTrue(browse.contains("TvVodFilterSheet("))
        assertTrue(browse.contains("TvVodBrowseLogic.shouldLoadMore("))
        assertTrue(browse.contains("distinctBy { it.stableKey }"))
        val search = source("TvVodSearchScreen.kt")
        assertTrue(search.contains("BasicTextField("))
        assertTrue(search.contains("BackHandler { handleBack() }"))
        assertTrue(search.contains("TvVodSearchStore(context)"))
        assertTrue(search.contains("distinctBy { it.stableKey }"))
    }

    @Test
    fun detailHasLoadingFocusFallbackAndBackFallback() {
        val detail = source("TvDetailScreen.kt")
        assertTrue(detail.contains("rootRequester"))
        assertTrue(detail.contains("BackHandler {"))
        assertTrue(detail.contains("TvDetailFocusPath.lineActionIndex("))
        val heroStart = detail.indexOf("private fun TvDetailHero(")
        assertTrue(heroStart >= 0)
        val heroEnd = detail.indexOf("\nprivate fun ", heroStart + 1)
        val heroBody = detail.substring(heroStart, if (heroEnd > 0) heroEnd else detail.length)
        assertFalse(
            "详情 hero 不得再把选线槽位硬编码回 ACTION_LINE_INDEX",
            heroBody.contains("ACTION_LINE_INDEX"),
        )
    }

    @Test
    fun multiLineActionSlotsMatchVisibleButtons() {
        // 短简介 + 多线路：播放(0) + 选线(1) + 收藏(2)，共 3 格。
        assertEquals(1, TvDetailFocusPath.lineActionIndex(introExpandable = false))
        assertEquals(
            3,
            TvDetailFocusPath.actionCount(introExpandable = false, multiLine = true),
        )
        // 长简介 + 多线路：播放(0) + 展开简介(1) + 选线(2) + 收藏(3)，共 4 格。
        assertEquals(2, TvDetailFocusPath.lineActionIndex(introExpandable = true))
        assertEquals(
            4,
            TvDetailFocusPath.actionCount(introExpandable = true, multiLine = true),
        )
        // 单线路：不渲染选线，播放 + 收藏（+ 可选展开简介）。
        assertEquals(2, TvDetailFocusPath.actionCount(introExpandable = false, multiLine = false))
        assertEquals(3, TvDetailFocusPath.actionCount(introExpandable = true, multiLine = false))
    }
}
