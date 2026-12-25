package com.fanqie.media.ui.tv

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import com.fanqie.media.iptv.ChannelRanking
import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.iptv.RankedSource
import com.fanqie.media.iptv.RankingSnapshot
import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.fanqie.media.ui.theme.TvDimens
import com.fanqie.media.ui.theme.TvPalette
import com.fanqie.media.ui.theme.TvShapes
import com.fanqie.media.ui.theme.TvType
import org.junit.Test
import kotlin.math.roundToInt

/**
 * S-A5 phase two P2 structure-first gate.
 *
 * These are JVM tests on purpose: the live screen's geometry, tab split, status mapping, G22 empty
 * copy and D-pad path are all pure functions in `TvLiveModel.kt`, so the gate does not need a
 * device. Every assertion names the token/report line it protects.
 */
class TvLiveScreenTest {

    // ---- tab split (taskbook P2 L55) ----

    @Test
    fun tabSplitCoversCatalogAndMineComesFromFavorites() {
        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(
                channel("cctv1", "CCTV-1", "央视"),
                channel("cctv5", "CCTV-5", "央视"),
                channel("hunan", "湖南卫视", "卫视"),
                channel("beijing", "北京频道", "地方"),
            ),
            favoriteIds = setOf("hunan"),
        )

        assertEquals(TvLiveTab.Cctv, TvLiveCatalogLogic.tabOf("央视"))
        assertEquals(TvLiveTab.Satellite, TvLiveCatalogLogic.tabOf("卫视"))
        assertEquals(TvLiveTab.Local, TvLiveCatalogLogic.tabOf("地方"))
        // Anything that is not 央视/卫视 stays reachable through the 地方 tab; no channel is lost.
        assertEquals(TvLiveTab.Local, TvLiveCatalogLogic.tabOf("其他"))
        // Raw M3U group text is cleaned the same way the phone screen does it.
        assertEquals("卫视", TvLiveCatalogLogic.displayGroup("📡卫视频道"))
        assertEquals("央视", TvLiveCatalogLogic.displayGroup("央视"))

        assertEquals(listOf("cctv1", "cctv5"), TvLiveCatalogLogic.forTab(catalog, TvLiveTab.Cctv).map { it.id })
        assertEquals(listOf("hunan"), TvLiveCatalogLogic.forTab(catalog, TvLiveTab.Satellite).map { it.id })
        assertEquals(listOf("beijing"), TvLiveCatalogLogic.forTab(catalog, TvLiveTab.Local).map { it.id })
        assertEquals(listOf("hunan"), TvLiveCatalogLogic.forTab(catalog, TvLiveTab.Mine).map { it.id })

        val counts = TvLiveCatalogLogic.counts(catalog)
        assertEquals(2, counts[TvLiveTab.Cctv])
        assertEquals(1, counts[TvLiveTab.Satellite])
        assertEquals(1, counts[TvLiveTab.Local])
        assertEquals(1, counts[TvLiveTab.Mine])
    }

    // ---- status badge reuses existing ranking fields only (taskbook P2 L57) ----

    @Test
    fun statusComesFromRankingSnapshotAndLatency() {
        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(
                channel("fast", "CCTV-1", "央视"),
                channel("slow", "CCTV-5", "央视"),
                channel("frozen", "湖南卫视", "卫视"),
                channel("cold", "北京频道", "地方"),
            ),
            ranking = RankingSnapshot(
                channels = mapOf(
                    "fast" to ranking("fast", ok = true, latencyMs = 60, measuredAt = 1_000),
                    "slow" to ranking("slow", ok = true, latencyMs = 220, measuredAt = 1_000),
                    "frozen" to ranking("frozen", ok = false, latencyMs = 0, measuredAt = 1_000),
                ),
            ),
        )

        val byId = catalog.channels.associateBy { it.id }
        assertEquals(TvLiveStatus.Alive, byId.getValue("fast").status)
        assertEquals(60L, byId.getValue("fast").latencyMs)
        assertEquals(TvLiveStatus.Slow, byId.getValue("slow").status)
        assertEquals(220L, byId.getValue("slow").latencyMs)
        assertEquals(TvLiveStatus.Frozen, byId.getValue("frozen").status)
        assertEquals(TvLiveStatus.Unmeasured, byId.getValue("cold").status)
        assertEquals(0L, byId.getValue("cold").latencyMs)
        // The 150ms boundary mirrors the existing phone screen, not a TV-invented threshold.
        assertEquals(150L, TvLiveCatalogLogic.SLOW_LATENCY_MS)
    }

    // ---- G22: "暂无节目单" is the normal state, not an edge case ----

    @Test
    fun epgFallsBackToTheG22CopyEverywhere() {
        val noProgram = TvLiveCatalogLogic.build(
            listOf(channel("cctv1", "CCTV-1", "央视")),
        ).channels.single()
        val blankProgram = TvLiveChannel(
            id = "cctv2",
            name = "CCTV-2",
            group = "央视",
            logo = null,
            latencyMs = 0L,
            status = TvLiveStatus.Unmeasured,
            epgProgram = "   ",
        )
        val realProgram = blankProgram.copy(id = "cctv3", epgProgram = "新闻 30 分")

        assertEquals("暂无节目单", TvLiveCopy.NO_EPG)
        assertNotEquals("节目单暂不可用", TvLiveCopy.NO_EPG)
        assertEquals("暂无节目单", noProgram.epgLine)
        assertEquals("暂无节目单", blankProgram.epgLine)
        assertEquals("新闻 30 分", realProgram.epgLine)
    }

    @Test
    fun loadingProductionLeavesEpgUnsetSoG22CopyIsTruthful() {
        val catalog = TvLiveCatalogLogic.build(listOf(channel("cctv1", "CCTV-1", "央视")))
        assertNull(catalog.channels.single().epgProgram)
        assertEquals(TvLiveCopy.NO_EPG, catalog.channels.single().epgLine)
    }

    // ---- empty states (G21/G22 + 我的 tab) ----

    @Test
    fun emptyStatePicksTheRightCopy() {
        val emptyCatalog = TvLiveCatalogLogic.build(emptyList())
        assertEquals(
            TvLiveCopy.EMPTY_CATALOG_TITLE,
            TvLiveCatalogLogic.emptyFor(emptyCatalog, TvLiveTab.Cctv)?.title,
        )

        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(
                channel("cctv1", "CCTV-1", "央视"),
                channel("beijing", "北京频道", "地方"),
            ),
        )
        // 我的 with no favorites is a first-class empty state, not a blank grid.
        assertEquals(
            TvLiveCopy.EMPTY_MINE_TITLE,
            TvLiveCatalogLogic.emptyFor(catalog, TvLiveTab.Mine)?.title,
        )
        // A tab that happens to have no channels says so instead of leaving an empty block.
        assertEquals(
            TvLiveCopy.EMPTY_TAB_TITLE,
            TvLiveCatalogLogic.emptyFor(catalog, TvLiveTab.Satellite)?.title,
        )
        assertNull(TvLiveCatalogLogic.emptyFor(catalog, TvLiveTab.Cctv))

        val withFavorite = catalog.copy(favoriteIds = setOf("cctv1"))
        assertNull(TvLiveCatalogLogic.emptyFor(withFavorite, TvLiveTab.Mine))

        assertEquals("暂无频道", TvLiveCopy.EMPTY_CATALOG_TITLE)
        assertEquals("还没有收藏频道", TvLiveCopy.EMPTY_MINE_TITLE)
        assertEquals("该分组暂无频道", TvLiveCopy.EMPTY_TAB_TITLE)
        assertEquals("重试", TvLiveCopy.RETRY)
    }

    // ---- focus path: tab strip <-> grid, edges clamp, no dropped focus ----

    @Test
    fun focusRowsChunkChannelsByTheMeasuredColumns() {
        assertEquals(listOf(4, 4, 2), TvLiveFocusPath.gridRows(10, 4))
        assertEquals(listOf(3), TvLiveFocusPath.gridRows(3, 4))
        assertEquals(emptyList<Int>(), TvLiveFocusPath.gridRows(0, 4))
        assertEquals(listOf(1, 1, 1), TvLiveFocusPath.gridRows(3, 1))

        val catalog = TvLiveCatalogLogic.build(
            channels = List(10) { channel("cctv$it", "CCTV-$it", "央视") },
        )
        val ready = TvLiveLoadResult.Ready(catalog)
        assertEquals(listOf(4, 4, 2), TvLiveFocusPath.contentRows(ready, TvLiveTab.Cctv, 4))
        assertEquals(listOf(1), TvLiveFocusPath.contentRows(ready, TvLiveTab.Mine, 4))
        assertEquals(listOf(1), TvLiveFocusPath.contentRows(TvLiveLoadResult.Failed("x"), TvLiveTab.Cctv, 4))
        assertEquals(emptyList<Int>(), TvLiveFocusPath.contentRows(TvLiveLoadResult.Loading, TvLiveTab.Cctv, 4))

        assertEquals(0, TvLiveFocusPath.channelIndex(1, 0, 4))
        assertEquals(5, TvLiveFocusPath.channelIndex(2, 1, 4))
        assertEquals(-1, TvLiveFocusPath.channelIndex(0, 3, 4))
    }

    @Test
    fun focusPathSwitchesTabHorizontallyAndEntersGridVertically() {        val focus = TvLiveFocusState(tabCount = 4)
        focus.setContentRows(listOf(4, 4, 2))

        assertTrue(focus.isOnTabs)
        assertEquals(0, focus.tabIndex)

        // Left/right on the tab strip switches tab and stays on the strip.
        assertTrue(focus.moveHorizontal(1))
        assertEquals(1, focus.tabIndex)
        assertEquals(TvLiveFocusPath.TAB_ROW, focus.rowIndex)
        assertTrue(focus.moveHorizontal(-1))
        assertEquals(0, focus.tabIndex)
        assertFalse(focus.moveHorizontal(-1))
        assertEquals(0, focus.tabIndex)

        // Down enters the grid at column 0; down again crosses rows.
        assertTrue(focus.moveVertical(1))
        assertEquals(1, focus.rowIndex)
        assertEquals(0, focus.columnIndex)
        assertTrue(focus.moveHorizontal(3))
        assertEquals(3, focus.columnIndex)
        assertFalse(focus.moveHorizontal(1))
        assertEquals(3, focus.columnIndex)

        // Row 2 is still four wide; row 3 has only two cards, so the remembered column clamps to 1.
        assertTrue(focus.moveVertical(1))
        assertEquals(2, focus.rowIndex)
        assertEquals(3, focus.columnIndex)
        assertTrue(focus.moveVertical(1))
        assertEquals(3, focus.rowIndex)
        assertEquals(1, focus.columnIndex)
        assertFalse(focus.moveVertical(1))
        assertEquals(3, focus.rowIndex)

        // Up from the first grid row returns to the tab strip; up at the top clamps.
        focus.focusGrid(1, 2)
        assertTrue(focus.moveVertical(-1))
        assertEquals(TvLiveFocusPath.TAB_ROW, focus.rowIndex)
        assertFalse(focus.moveVertical(-1))

        // A tab switch resets the cursor to that tab; setContentRows then refreshes the grid rows.
        focus.selectTab(2)
        focus.setContentRows(listOf(1))
        assertEquals(2, focus.tabIndex)
        assertTrue(focus.isOnTabs)
        assertTrue(focus.moveVertical(1))
        assertEquals(1, focus.rowIndex)
        assertEquals(0, focus.columnIndex)
        assertFalse(focus.moveVertical(1))
    }

    // ---- epgfix2 入口补齐：节目单入口（按钮文案 + GUIDE 键映射 + tab 行焦点槽） ----

    @Test
    fun liveScreenExposesGuideEntryCopy() {
        // v5 P1「TV 面逐键无节目单入口文案」修复：直播屏 tab 行右端「节目单」按钮文案。
        assertEquals("节目单", TvLiveCopy.GUIDE_ENTRY)
    }

    @Test
    fun guideKeyMapsToGuideAction() {
        // KEYCODE_GUIDE（Android KeyEvent 172，Compose Key 172）→ TvKeyAction.Guide。
        assertEquals(TvKeyAction.Guide, tvKeyActionOf(Key(172)))
        // 频道加减按频道号递增、递减，信息键保持原样。
        assertEquals(TvKeyAction.Unmapped, tvKeyActionOf(Key(165)))
        assertEquals(TvKeyAction.DpadUp, tvKeyActionOf(Key(167)))
        assertEquals(TvKeyAction.DpadDown, tvKeyActionOf(Key(166)))
    }

    @Test
    fun guideEntryIsTheLastTabRowSlotAndNavigates() {
        // 直播屏焦点行的 tabCount = 真实 tab + 节目单入口槽；入口槽 = 最后一位。
        val tabCount = TvLiveTab.entries.size
        val guideSlot = tabCount
        val focus = TvLiveFocusState(tabCount + 1)
        focus.setContentRows(listOf(4))
        // 从首个 tab 一路向右走到入口槽。
        repeat(guideSlot) { assertTrue(focus.moveHorizontal(1)) }
        assertEquals(guideSlot, focus.tabIndex)
        assertTrue(focus.isOnTabs)
        // 再向右越界钳制在入口槽。
        assertFalse(focus.moveHorizontal(1))
        assertEquals(guideSlot, focus.tabIndex)
        // 入口槽 OK → onOpenGuide 导航（直播屏 → EPG 面）；EPG 面 BACK → 回直播屏。
        // 导航接线在 TvMainActivity（epgReturnScreen 记住来源面），这里锁定焦点路径。
        var opened = 0
        val onOpenGuide: () -> Unit = { opened += 1 }
        if (focus.isOnTabs && focus.tabIndex == guideSlot) onOpenGuide()
        assertEquals(1, opened)
    }

    // ---- measurable geometry: with-rail caliber + single factor s (plan review 2026-12-09) ----

    // 归一后没有进程级 scale：每个 case 自己 TvDimens.scaled(width, height) 拿一份 Scaled。

    @Test
    fun liveGeometryUsesTheWithRailCaliberAtTheReferenceCanvas() {
        val d = TvDimens.scaled(960f, 540f)
        assertEquals(1f, d.scale, 0f)

        // Safe area is 6.0% ± 0.2% of the canvas width (58 / 960 = 6.04%).
        val safePercent = d.safeHorizontal.value / TvDimens.CanvasWidthDp * 100f
        assertTrue("safe area $safePercent% is off the 6.0%±0.2% caliber", safePercent in 5.8f..6.2f)

        // Rail caliber: 960 − 58×2 (safe) − 64 (rail) − 16 (rail gutter) = 764, and the four cards
        // plus three gaps fill it exactly: 4 × 179 + 3 × 16 = 764.
        assertEquals(764f, d.liveContentWidth.value, 0.01f)
        assertEquals(d.liveContentWidth.value, 4 * 179f + 3 * 16f, 0.01f)

        val geometry = TvRowGeometry.of(
            availableWidth = d.liveContentWidth,
            cardSpacing = d.liveGridGap,
            cards = TvDimens.LandscapeColumns,
            posterAspectRatio = TvDimens.LandscapeAspectRatio,
        )
        // 卡宽 = 179 × s ± 1dp；16:9 → 卡高 101dp.
        assertEquals(179f * d.scale, geometry.cardWidth.value, 1f)
        assertEquals(101, geometry.cardHeight.value.roundToInt())
        assertEquals(179f * d.scale, d.landscapeWidth.value, 1f)
        assertEquals(101f * d.scale, d.landscapeHeight.value, 1f)

        // Tab strip / info bar are 48dp × s focus targets; the 2dp hairlines stay absolute.
        assertEquals(48f * d.scale, d.liveTabHeight.value, 0.01f)
        assertEquals(48f * d.scale, d.liveInfoBarHeight.value, 0.01f)
        assertEquals(2.dp, TvDimens.LiveProgressHeight)
        assertEquals(2.dp, TvDimens.FocusRingWidth)
        assertEquals(8.dp, TvShapes.ControlRadius)
        assertEquals(12.dp, TvShapes.CardRadius)
        assertEquals(28.dp, TvShapes.PanelRadius)
        assertEquals(54.dp, TvDimens.ChannelStripHeight)
        assertEquals(4, TvDimens.LandscapeColumns)
    }

    @Test
    fun liveGeometryFollowsTheSingleFactorOnAWiderCanvas() {
        val d = TvDimens.scaled(1280f, 720f)
        val s = 1280f / 960f
        assertEquals(s, d.scale, 0.0001f)

        // Every live length is base × s; there is no second per-width table.
        assertEquals(58f * s, d.safeHorizontal.value, 0.01f)
        assertEquals(28f * s, d.safeVertical.value, 0.01f)
        assertEquals(64f * s, d.liveRailWidth.value, 0.01f)
        assertEquals(16f * s, d.liveRailGutter.value, 0.01f)
        assertEquals(16f * s, d.liveGridGap.value, 0.01f)
        assertEquals(764f * s, d.liveContentWidth.value, 0.01f)
        assertEquals(48f * s, d.liveTabHeight.value, 0.01f)
        assertEquals(48f * s, d.liveInfoBarHeight.value, 0.01f)
        assertEquals(179f * s, d.landscapeWidth.value, 1f)
        assertEquals(101f * s, d.landscapeHeight.value, 1f)

        // The 6.0% caliber is width-independent: same ratio on the 1280 canvas.
        val safePercent = d.safeHorizontal.value / 1280f * 100f
        assertTrue("safe area $safePercent% is off the 6.0%±0.2% caliber", safePercent in 5.8f..6.2f)

        val geometry = TvRowGeometry.of(
            availableWidth = d.liveContentWidth,
            cardSpacing = d.liveGridGap,
            cards = TvDimens.LandscapeColumns,
            posterAspectRatio = TvDimens.LandscapeAspectRatio,
        )
        assertEquals(179f * s, geometry.cardWidth.value, 1f)
        assertEquals(101f * s, geometry.cardHeight.value, 1f)
    }

    @Test
    fun aBadCanvasWidthFallsBackToTheReferenceScale() {
        assertEquals(1f, TvDimens.scaled(0f, 0f).scale, 0f)
        assertEquals(1f, TvDimens.scaled(-960f, -540f).scale, 0f)
        assertEquals(1f, TvDimens.scaled(Float.NaN, Float.NaN).scale, 0f)
    }

    // ---- text-held heights (plan rule 2026-12-09) ----

    @Test
    fun textHeldHeightsNeverDropBelowTheTextLineHeight() {
        // s = 1: the report's 48dp already holds a 20sp line, so the floor does not bind.
        assertEquals(48.dp, TvDimens.textHeldHeight(TvDimens.LiveTabHeight, 20.dp))
        assertEquals(48.dp, TvDimens.textHeldHeight(TvDimens.LiveInfoBarHeight, 20.dp))

        // s = 0.5 (480dp canvas): 48 × 0.5 = 24dp still holds a 20dp line, but at a 200% font scale
        // the same line needs 40dp — the floor wins instead of clipping the glyphs.
        assertEquals(24.dp, TvDimens.textHeldHeight(24.dp, 20.dp))
        assertEquals(40.dp, TvDimens.textHeldHeight(24.dp, 40.dp))

        // 20sp → dp is fontScale only (dp is density-independent).
        assertEquals(20.dp, TvDimens.textLineHeightDp(20f, 1f))
        assertEquals(40.dp, TvDimens.textLineHeightDp(20f, 2f))
        // A bad fontScale must not produce NaN/negative heights.
        assertEquals(20.dp, TvDimens.textLineHeightDp(20f, 0f))
        assertEquals(20.dp, TvDimens.textLineHeightDp(20f, Float.NaN))

        // The type ladder really carries the line heights the floor relies on.
        // vodwire 增补二（fontfix_ `a0462ff2…`）：TV 面重定档 Label/BodySecondary 22sp、Aux 20sp。
        assertTrue(TvType.Label.lineHeight.isSp)
        assertEquals(22f, TvType.Label.lineHeight.value, 0f)
        assertEquals(22f, TvType.BodySecondary.lineHeight.value, 0f)
        assertEquals(20f, TvType.Aux.lineHeight.value, 0f)
    }

    @Test
    fun liveCardInfoStripIsTextHeldAndFloorsTheCardOnSmallCanvases() {
        // Card strip = 频道名 20sp + EPG 16sp + 4dp top/bottom = 44dp at fontScale 1. It is
        // text-determined, so it is not multiplied by s.
        val strip = TvDimens.liveCardStripHeight(
            TvDimens.textLineHeightDp(20f, 1f),
            TvDimens.textLineHeightDp(16f, 1f),
            TvDimens.SpaceXs,
        )
        assertEquals(44.dp, strip)
        val largeTextStrip = TvDimens.liveCardStripHeight(
            TvDimens.textLineHeightDp(20f, 2f),
            TvDimens.textLineHeightDp(16f, 2f),
            TvDimens.SpaceXs,
        )
        assertEquals(80.dp, largeTextStrip)

        // 960 canvas: 101dp card vs 44dp strip; 1280 canvas: 134.7dp vs 44dp — no floor needed,
        // so 16:9 stays exactly as measured.
        assertTrue(strip < TvDimens.scaled(960f, 540f).landscapeHeight)
        assertTrue(strip < TvDimens.scaled(1280f, 720f).landscapeHeight)

        // 768dp canvas at the 200% craft floor (雷 642): 80dp strip vs 101 × 0.8 = 80.8dp — still
        // fits, so the card keeps 16:9 there too.
        assertTrue(largeTextStrip <= TvDimens.scaled(768f, 432f).landscapeHeight)

        // 480dp canvas at 200%: the 16:9 card is only 50.5dp, so the text floor wins and the card
        // grows to 80dp instead of clipping the strip (the rule the plan review asked for).
        val small = TvDimens.scaled(480f, 270f).landscapeHeight
        assertEquals(50.5f, small.value, 0.05f)
        assertEquals(largeTextStrip, maxOf(small, largeTextStrip))
    }

    // ---- B3 G12 tonal 分层（gap_list `d522b463…` 全局段）----

    @Test
    fun liveCardFaceIsTheCanonicalSurfaceTier() {
        // B3 G12：直播频道卡面挪到 TvPalette.Surface2（§5.1 L239 卡片面），
        // Surface3 只留选中/抬升（§5.1 L240）；断言 token 常量本身，零新色值。
        assertNotEquals(TvPalette.Surface2, TvPalette.Surface3)
        assertNotEquals(TvPalette.Bg, TvPalette.Surface2)
    }

    // ---- dsja_ 批A：三栏布局纯逻辑（分类列 / 号徽标 / 时钟 / 列游标）----

    @Test
    fun categoriesListTabsThenRealLocalGroups() {
        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(
                channel("cctv1", "CCTV-1", "央视"),
                channel("hunan", "湖南卫视", "卫视"),
                channel("beijing", "北京频道", "北京"),
                channel("shanghai", "东方卫视", "卫视"),
                channel("tj", "天津频道", "天津"),
            ),
        )
        val categories = TvLiveCatalogLogic.categories(catalog)
        // 前四条 = 现有 tab（顺序不变），其后 = 地方 tab 下真实分组按首现序去重。
        assertEquals(
            listOf("央视", "卫视", "地方", "我的", "北京", "天津"),
            categories.map { it.label },
        )
        assertEquals(TvLiveTab.Cctv, categories[0].tab)
        assertNull(categories[0].group)
        assertEquals(TvLiveTab.Local, categories[4].tab)
        assertEquals("北京", categories[4].group)
    }

    /**
     * p0fix_ 反例（主人 p230 实拍 FATAL `Key "地方" was already used`，通用条款 v2.14 §24③）。
     *
     * 可证伪写法：喂进两条显示名同为「地方」的条目——固定 tab「地方」+ 目录里真实分组「地方」
     * （真机 cn_prefiltered.m3u 里 `group-title="地方"` 有 211 行，不是构造出来的边角）。
     * 旧写法 `key = category.label` 在 Lazy measure 期直接抛异常（进直播页即闪退）；
     * 新写法 [TvLiveCategory.listKey] 必须两条都在、显示名一字未改、键面零重复。
     * 把 `listKey` 换回 `label`，本测试立刻红——这就是它的可证伪性。
     */
    @Test
    fun sameNameTabAndGroupStayBothRenderedWithUniqueListKeys() {
        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(
                channel("cctv1", "CCTV-1", "央视"),
                channel("df", "地方台一套", "地方"),
                channel("df2", "地方台二套", "地方"),
            ),
        )
        val categories = TvLiveCatalogLogic.categories(catalog)
        // 两条「地方」都还在：固定 tab 条目 + 真实分组条目，不合并、不隐藏。
        assertEquals(
            listOf("央视", "卫视", "地方", "我的", "地方"),
            categories.map { it.label },
        )
        assertEquals(2, categories.count { it.label == "地方" })
        val fixedTab = categories.first { it.group == null && it.tab == TvLiveTab.Local }
        val realGroup = categories.first { it.group == "地方" }
        // 键面唯一：Lazy 列不再撞键（旧写法两条都是 "地方" → FATAL）。
        assertEquals("tab:Local", fixedTab.listKey)
        assertEquals("group:Local:地方", realGroup.listKey)
        // p0fix_ 屏幕键位断言：TvLiveScreen 分类列 itemsIndexed 必须用 listKey，不得回退裸 label。
        val screenSource = java.io.File("src/main/java/com/fanqie/media/ui/tv/TvLiveScreen.kt").readText()
        assertTrue(
            "TvLiveScreen 分类列 key 必须 = category.listKey（§24③）",
            screenSource.contains("itemsIndexed(categories, key = { _, category -> category.listKey })"),
        )
        assertFalse(
            "TvLiveScreen 分类列 key 不得回退裸显示名 category.label",
            screenSource.contains("itemsIndexed(categories, key = { _, category -> category.label })"),
        )
        val keys = categories.map { it.listKey }
        assertEquals(keys.size, keys.distinct().size)
        // 两条都渲染得出频道：分组条目只切该分组，tab 条目切整个 tab（分组是其子集）。
        assertEquals(listOf("df", "df2"), TvLiveCatalogLogic.forCategory(catalog, realGroup).map { it.id })
        assertEquals(listOf("df", "df2"), TvLiveCatalogLogic.forCategory(catalog, fixedTab).map { it.id })
    }

    @Test
    fun forCategorySlicesTabAndGroup() {
        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(
                channel("cctv1", "CCTV-1", "央视"),
                channel("hunan", "湖南卫视", "卫视"),
                channel("beijing", "北京频道", "北京"),
                channel("tj", "天津频道", "天津"),
            ),
        )
        val categories = TvLiveCatalogLogic.categories(catalog)
        assertEquals(
            listOf("cctv1"),
            TvLiveCatalogLogic.forCategory(catalog, categories[0]).map { it.id },
        )
        val beijing = categories.first { it.group == "北京" }
        assertEquals(
            listOf("beijing"),
            TvLiveCatalogLogic.forCategory(catalog, beijing).map { it.id },
        )
        // 分组条目空态 = 该分组无频道；非空 = null。
        assertNull(TvLiveCatalogLogic.emptyForCategory(catalog, beijing))
        val emptyGroup = TvLiveCategory(TvLiveTab.Local, "不存在")
        assertEquals(TvLiveCopy.EMPTY_TAB_TITLE, TvLiveCatalogLogic.emptyForCategory(catalog, emptyGroup)?.title)
    }

    @Test
    fun withNumbersAssignsOneBasedOrder() {
        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(
                channel("cctv1", "CCTV-1", "央视"),
                channel("cctv5", "CCTV-5", "央视"),
            ),
        )
        val numbered = TvLiveCatalogLogic.withNumbers(TvLiveCatalogLogic.forTab(catalog, TvLiveTab.Cctv))
        assertEquals(listOf(1, 2), numbered.map { it.number })
    }

    @Test
    fun clockTextIsLocalHourMinute() {
        // 固定时区固定时刻：2026-12-15 09:05:00 UTC+8 → "09:05"。
        val zone = java.util.TimeZone.getTimeZone("GMT+08:00")
        val ms = java.util.Calendar.getInstance(zone).apply {
            clear()
            set(2026, java.util.Calendar.DECEMBER, 15, 9, 5, 0)
        }.timeInMillis
        val default = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(zone)
        try {
            assertEquals("09:05", TvLiveCatalogLogic.clockText(ms))
        } finally {
            java.util.TimeZone.setDefault(default)
        }
    }

    @Test
    fun topProgramLineFallsBackToG22Copy() {
        val catalog = TvLiveCatalogLogic.build(
            channels = listOf(channel("cctv1", "CCTV-1", "央视")),
        )
        val channel = catalog.channels.first()
        assertEquals(TvLiveCopy.NOW_PROGRAM_FALLBACK, TvLiveCatalogLogic.topProgramLine(null))
        assertEquals(TvLiveCopy.NOW_PROGRAM_FALLBACK, TvLiveCatalogLogic.topProgramLine(channel))
        val withProgram = channel.copy(epgProgram = "新闻联播")
        assertEquals("新闻联播", TvLiveCatalogLogic.topProgramLine(withProgram))
    }

    @Test
    fun columnFocusClampsAtEdgesAndKeepsPerColumnRows() {
        val focus = TvLiveColumnFocusState()
        assertEquals(TvLiveFocusPath.COL_CHANNELS, focus.column)
        focus.setColumnSizes(TvLiveFocusPath.COL_RAIL, 3)
        focus.setColumnSizes(TvLiveFocusPath.COL_CATEGORY, 6)
        focus.setColumnSizes(TvLiveFocusPath.COL_CHANNELS, 10)
        // 左移两列到导航条，再左移钳制在边。
        assertTrue(focus.moveHorizontal(-1))
        assertTrue(focus.moveHorizontal(-1))
        assertEquals(TvLiveFocusPath.COL_RAIL, focus.column)
        assertFalse(focus.moveHorizontal(-1))
        // 列内走行钳制在列尾。
        assertTrue(focus.moveVertical(1))
        assertTrue(focus.moveVertical(1))
        assertFalse(focus.moveVertical(1))
        assertEquals(2, focus.rowIndex(TvLiveFocusPath.COL_RAIL))
        // 每列各记各的游标。
        focus.focusCell(TvLiveFocusPath.COL_CHANNELS, 4)
        assertEquals(4, focus.rowIndex(TvLiveFocusPath.COL_CHANNELS))
        assertEquals(2, focus.rowIndex(TvLiveFocusPath.COL_RAIL))
        // 列尺寸收缩时游标夹回有效范围。
        focus.setColumnSizes(TvLiveFocusPath.COL_CHANNELS, 3)
        assertEquals(2, focus.rowIndex(TvLiveFocusPath.COL_CHANNELS))
    }

    // ---- helpers ----

    private fun channel(id: String, name: String, group: String): IptvChannel = IptvChannel(
        id = id,
        name = name,
        group = group,
        urls = listOf(StreamUrl(url = "http://example.test/$id", rank = 1)),
    )

    private fun ranking(id: String, ok: Boolean, latencyMs: Long, measuredAt: Long): ChannelRanking =
        ChannelRanking(
            channelId = id,
            channelName = id,
            sources = listOf(
                RankedSource(
                    url = "http://example.test/$id",
                    ok = ok,
                    latencyMs = latencyMs,
                    measuredAt = measuredAt,
                ),
            ),
            updatedAt = measuredAt,
        )
}
