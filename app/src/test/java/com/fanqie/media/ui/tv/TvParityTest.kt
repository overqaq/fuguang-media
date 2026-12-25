package com.fanqie.media.ui.tv

import androidx.compose.ui.input.key.Key
import com.fanqie.media.vod.Episode
import com.fanqie.media.vod.LineRef
import com.fanqie.media.vod.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 三端功能同步新增逻辑的回归：直播搜索、收藏槽位、广告源排序、设置「更多设置」行。 */
class TvParityTest {

    private fun channel(
        id: String,
        name: String,
        group: String,
        number: Int = 0,
    ): TvLiveChannel = TvLiveChannel(
        id = id,
        name = name,
        group = group,
        logo = null,
        latencyMs = 100L,
        status = TvLiveStatus.Alive,
        number = number,
    )

    @Test
    fun liveSearchMatchesChannelNameAndGroupIgnoringCaseAndWhitespace() {
        val channels = listOf(
            channel("c1", "CCTV-1 综合", "央视", 1),
            channel("c2", "CCTV-2 财经", "央视", 2),
            channel("h1", "湖南卫视", "卫视", 3),
        )
        assertTrue(TvLiveSearchLogic.filter(channels, "   ").isEmpty())
        assertEquals(listOf("c1", "c2"), TvLiveSearchLogic.filter(channels, " cctv ").map { it.id })
        assertEquals(listOf("h1"), TvLiveSearchLogic.filter(channels, "卫视").map { it.id })
        assertEquals(listOf("c2"), TvLiveSearchLogic.filter(channels, "财经").map { it.id })
        assertTrue(TvLiveSearchLogic.filter(channels, "不存在的台").isEmpty())
    }

    @Test
    fun liveSearchCapsResultsAtLimit() {
        val channels = List(TvLiveSearchLogic.RESULT_LIMIT + 20) { index ->
            channel("ch-$index", "频道 $index", "测试", index + 1)
        }
        val results = TvLiveSearchLogic.filter(channels, "频道")
        assertEquals(TvLiveSearchLogic.RESULT_LIMIT, results.size)
        assertEquals("ch-0", results.first().id)
    }

    @Test
    fun searchKeyMapsToSearchActionAndHostWiresLiveSearch() {
        assertEquals(TvKeyAction.Search, tvKeyActionOf(Key(84)))
        val fullscreen = source("TvLiveFullscreenScreen.kt")
        assertTrue(fullscreen.contains("TvKeyAction.Search"))
        assertTrue(fullscreen.contains("onOpenSearch()"))
        val host = source("TvMainActivity.kt")
        assertTrue(host.contains("onOpenSearch = { activeScreen = TvStartScreen.LiveSearch }"))
        assertTrue(host.contains("TvLiveSearchScreen("))
        assertTrue(host.contains("TvStartScreen.LiveSearch"))
    }

    @Test
    fun favoriteActionIndexSitsAfterPlayIntroAndLine() {
        assertEquals(1, TvDetailFocusPath.favoriteActionIndex(introExpandable = false, multiLine = false))
        assertEquals(2, TvDetailFocusPath.favoriteActionIndex(introExpandable = true, multiLine = false))
        assertEquals(2, TvDetailFocusPath.favoriteActionIndex(introExpandable = false, multiLine = true))
        assertEquals(3, TvDetailFocusPath.favoriteActionIndex(introExpandable = true, multiLine = true))
    }

    @Test
    fun cleanSourcesSortBeforeAdSourcesAndSourceLineShowsAdSuffix() {
        val ep1 = Episode(
            stableKey = "ad-1",
            index = 1,
            name = "第 1 集",
            playUrl = "https://cdn.example.com/ad-1.m3u8",
            lineRef = LineRef(sourceId = "ad", lineName = "线路一"),
        )
        val ep2 = Episode(
            stableKey = "clean-1",
            index = 1,
            name = "第 1 集",
            playUrl = "https://cdn.example.com/clean-1.m3u8",
            lineRef = LineRef(sourceId = "clean", lineName = "线路一"),
        )
        val adLines = listOf(TvDetailLineRow("线路一", 1, null, null, episodes = listOf(ep1)))
        val cleanLines = listOf(TvDetailLineRow("线路一", 1, null, null, episodes = listOf(ep2)))
        val content = TvDetailContent(
            request = TvDetailRequest(stableKey = "demo", title = "示例剧集", mediaType = MediaType.TV),
            title = "示例剧集",
            mediaType = MediaType.TV,
            year = 2024,
            region = "中国大陆",
            genres = listOf("剧情"),
            intro = null,
            cover = null,
            sources = listOf(
                TvDetailSourceRow("ad", "源一", 1, null, sourceName = "源一", hasAd = true),
                TvDetailSourceRow("clean", "源二", 1, null, sourceName = "源二", hasAd = false),
            ),
            selectedSourceId = "ad",
            episodes = listOf(ep1),
            related = emptyList(),
            lines = adLines,
            sourceLines = mapOf("ad" to adLines, "clean" to cleanLines),
        )
        // 未标广告（或已标干净）的源优先，有广告源排后。
        val targets = TvDetailSwitchLogic.targets(content)
        assertTrue(targets.first() is TvDetailSwitchTarget.Source)
        assertEquals(
            listOf("clean", "ad"),
            targets.filterIsInstance<TvDetailSwitchTarget.Source>().map { it.sourceId },
        )
        // 当前选中源有广告 → 来源行带「有广告」标注。
        assertTrue(TvDetailLogic.sourceLine(content).contains("有广告"))
        val clean = content.copy(selectedSourceId = "clean", episodes = listOf(ep2), lines = cleanLines)
        assertFalse(TvDetailLogic.sourceLine(clean).contains("有广告"))
    }

    @Test
    fun settingsMoreRowOpensMoreScreenAndKeepsModuleMenus() {
        val machine = TvSettingsMachine(extraRows = 1)
        // 5 行 = 3 个模块行 + 更多设置 + 打开 App 先进。
        assertEquals(3, machine.contentRows(5))
        repeat(3) { machine.onKey(TvSettingKey.Down, 5) }
        assertEquals(3, machine.focus)
        assertTrue(machine.onActionRow(5))
        // 固定功能行不弹排序菜单，OK = 进「更多设置」。
        assertEquals(TvSettingEffect.None, machine.onKey(TvSettingKey.Menu, 5))
        assertFalse(machine.inMenu())
        assertEquals(TvSettingEffect.OpenMore, machine.onKey(TvSettingKey.Ok, 5))
        // 入口行 OK = 切换启动页，仍不吃菜单。
        machine.onKey(TvSettingKey.Down, 5)
        assertEquals(4, machine.focus)
        assertTrue(machine.onEntryRow(5))
        assertEquals(TvSettingEffect.None, machine.onKey(TvSettingKey.Menu, 5))
        assertEquals(TvSettingEffect.CycleEntry, machine.onKey(TvSettingKey.Ok, 5))

        // 模块行菜单语义保持：上移/下移后光标跟着条目走（菜单 0=上移，1=下移）。
        val modules = TvSettingsMachine(extraRows = 1)
        modules.onKey(TvSettingKey.Down, 5)
        assertEquals(1, modules.focus)
        modules.onKey(TvSettingKey.Menu, 5)
        assertTrue(modules.inMenu())
        assertEquals(TvSettingEffect.MoveUp, modules.onKey(TvSettingKey.Ok, 5))
        assertEquals(0, modules.focus)
        modules.onKey(TvSettingKey.Down, 5)
        assertEquals(1, modules.focus)
        modules.onKey(TvSettingKey.Menu, 5)
        modules.onKey(TvSettingKey.Right, 5)
        assertEquals(TvSettingEffect.MoveDown, modules.onKey(TvSettingKey.Ok, 5))
        assertEquals(2, modules.focus)
    }

    private fun source(rel: String): String = java.io.File(
        System.getProperty("user.dir"),
        "../app/src/main/java/com/fanqie/media/ui/tv/$rel",
    ).canonicalFile.readText()
}
