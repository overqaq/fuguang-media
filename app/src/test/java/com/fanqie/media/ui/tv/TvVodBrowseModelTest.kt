package com.fanqie.media.ui.tv

import com.fanqie.media.vod.MediaType
import com.fanqie.media.vod.VodBrowseUi
import com.fanqie.media.vod.VodCatalogCoordinator
import com.fanqie.media.vod.VodTypeChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** TV 点播分类/筛选/搜索纯逻辑：遥控器路径与筛选映射的 JVM 回归。 */
class TvVodBrowseModelTest {

    @Test
    fun categoryTabsMapAllMediaTypesPlusSearch() {
        // 2026-12-24 短剧入列：顶部分类轨是 MediaType.entries + 搜索，现在四分类。
        assertEquals(4, TvVodBrowseLogic.SEARCH_INDEX)
        assertEquals(5, TvVodBrowseLogic.TOP_COUNT)
        assertEquals(MediaType.MOVIE, TvVodBrowseLogic.categoryAt(0))
        assertEquals(MediaType.TV, TvVodBrowseLogic.categoryAt(1))
        assertEquals(MediaType.ANIME, TvVodBrowseLogic.categoryAt(2))
        assertEquals(MediaType.SHORT, TvVodBrowseLogic.categoryAt(3))
        assertEquals(null, TvVodBrowseLogic.categoryAt(TvVodBrowseLogic.SEARCH_INDEX))
        assertEquals("电影", MediaType.MOVIE.vodLabel())
        assertEquals("剧集", MediaType.TV.vodLabel())
        assertEquals("动漫", MediaType.ANIME.vodLabel())
        assertEquals("短剧", MediaType.SHORT.vodLabel())
    }

    @Test
    fun barStartsWithTypeChipsThenFiveFilters() {
        val browse = VodBrowseUi(
            category = MediaType.TV,
            chips = listOf(VodTypeChip(null, "全部"), VodTypeChip(13, "国产剧")),
            selectedTypeId = 13,
            sort = VodCatalogCoordinator.SORT_HITS,
            year = 2024,
            area = "大陆",
            lang = "国语",
            mediaState = "正片",
        )
        val entries = TvVodBrowseLogic.barEntries(browse)
        assertEquals(2 + TvVodFilterKind.entries.size, entries.size)
        val chip = entries[1] as TvVodBarEntry.Chip
        assertEquals(13, chip.typeId)
        assertTrue(chip.selected)
        val sort = entries[2] as TvVodBarEntry.Filter
        assertEquals(TvVodFilterKind.SORT, sort.kind)
        assertTrue(sort.label.contains("最热"))
        assertTrue(sort.active)
        val year = entries[3] as TvVodBarEntry.Filter
        assertEquals("2024年", year.label)
        assertEquals(6, TvVodBrowseLogic.activeFilterCount(browse))
        assertTrue(TvVodBrowseLogic.hasActiveFilters(browse))
    }

    @Test
    fun filterSheetPreselectsCurrentValueAndMapsNullToAll() {
        val browse = VodBrowseUi(year = 2022, area = "日本", lang = null, mediaState = null)
        val sort = TvVodBrowseLogic.filterSpec(TvVodFilterKind.SORT, browse)
        assertEquals(0, sort.selectedIndex)
        assertEquals(VodCatalogCoordinator.SORT_TIME, sort.options[0].value)
        val year = TvVodBrowseLogic.filterSpec(TvVodFilterKind.YEAR, browse)
        assertEquals(2022, year.options[year.selectedIndex].value?.toInt())
        val area = TvVodBrowseLogic.filterSpec(TvVodFilterKind.AREA, browse)
        assertEquals("日本", area.options[area.selectedIndex].value)
        val lang = TvVodBrowseLogic.filterSpec(TvVodFilterKind.LANG, browse)
        assertEquals(0, lang.selectedIndex)
        assertEquals(null, lang.options[0].value)
        // 4 列网格：向下移动跨一行，选项不足一行时右侧钳制。
        val down = TvVodFilterSheetLogic.move(0, 0, TvKeyAction.DpadDown, year.options.size)
        assertEquals(1 to 0, down)
        val right = TvVodFilterSheetLogic.move(0, 3, TvKeyAction.DpadRight, 3)
        assertEquals(0 to 2, right)
    }

    @Test
    fun cursorWalksTopBarGridAndRailWithoutLosingPosition() {
        val start = TvVodCursor(zone = TvVodZone.TOP, topIndex = 0)
        fun move(c: TvVodCursor, action: TvKeyAction) = TvVodBrowseLogic.move(
            cursor = c,
            action = action,
            railCount = 4,
            topCount = TvVodBrowseLogic.TOP_COUNT,
            barCount = 7,
            itemCount = 13,
            columns = 5,
            selectedPageIndex = 1,
        )
        val leftToRail = move(start, TvKeyAction.DpadLeft)
        assertTrue(leftToRail.onRail)
        assertEquals(1, leftToRail.railIndex)
        val backToTop = move(leftToRail, TvKeyAction.DpadRight)
        assertFalse(backToTop.onRail)
        val downToBar = move(start, TvKeyAction.DpadDown)
        assertEquals(TvVodZone.CHIPS, downToBar.zone)
        val barToGrid = move(downToBar, TvKeyAction.DpadDown)
        assertEquals(TvVodZone.GRID, barToGrid.zone)
        val right = move(barToGrid.copy(gridRow = 2, gridCol = 4), TvKeyAction.DpadRight)
        // 末行只有 3 张卡（13 张、5 列），右移钳制在最后一列。
        assertEquals(2, right.gridRow)
        assertEquals(2, right.gridCol)
        val up = move(start.copy(zone = TvVodZone.GRID, gridRow = 0, gridCol = 2), TvKeyAction.DpadUp)
        assertEquals(TvVodZone.CHIPS, up.zone)
        val topSearch = move(start.copy(topIndex = 3), TvKeyAction.DpadRight)
        assertEquals(TvVodBrowseLogic.SEARCH_INDEX, topSearch.topIndex)
        // 空列表：网格光标钳回 (0,0)，不崩。
        val empty = TvVodBrowseLogic.clamp(
            cursor = start.copy(zone = TvVodZone.GRID, gridRow = 4, gridCol = 4),
            railCount = 4, topCount = 4, barCount = 7, itemCount = 0, columns = 5,
        )
        assertEquals(0, empty.gridRow)
        assertEquals(0, empty.gridCol)
    }

    @Test
    fun loadMoreTriggersNearLastTwoRowsOnlyWhenIdle() {
        val idle = VodBrowseUi(loading = false, loadingMore = false, end = false, page = 1)
        assertFalse(TvVodBrowseLogic.shouldLoadMore(idle, gridRow = 0, itemCount = 25, columns = 5))
        assertTrue(TvVodBrowseLogic.shouldLoadMore(idle, gridRow = 3, itemCount = 25, columns = 5))
        assertFalse(TvVodBrowseLogic.shouldLoadMore(idle.copy(loading = true), 4, 25, 5))
        assertFalse(TvVodBrowseLogic.shouldLoadMore(idle.copy(loadingMore = true), 4, 25, 5))
        assertFalse(TvVodBrowseLogic.shouldLoadMore(idle.copy(end = true), 4, 25, 5))
        assertFalse(TvVodBrowseLogic.shouldLoadMore(idle, 0, 0, 5))
    }

    @Test
    fun searchQueryNormalizationAndHistoryAreBoundedAndDeduped() {
        assertEquals("狂 飙", TvVodSearchLogic.normalizeQuery("  狂   飙  "))
        assertEquals(40, TvVodSearchLogic.normalizeQuery("a".repeat(80)).length)
        var history = emptyList<String>()
        for (i in 0 until 12) history = TvVodSearchLogic.remember(history, "词$i")
        assertEquals(TvVodSearchLogic.HISTORY_LIMIT, history.size)
        assertEquals("词11", history.first())
        history = TvVodSearchLogic.remember(history, "  词5 ")
        assertEquals("词5", history.first())
        assertEquals(history.size, history.distinct().size)
        val restored = TvVodSearchLogic.historyFromText(TvVodSearchLogic.historyToText(history))
        assertEquals(history, restored)
        assertEquals(emptyList<String>(), TvVodSearchLogic.historyFromText(null))
        assertEquals(emptyList<String>(), TvVodSearchLogic.historyFromText(" \n \n"))
    }

    @Test
    fun searchCursorHopsBoxSearchClearAndSuggestions() {
        val start = TvVodSearchCursor()
        fun move(c: TvVodSearchCursor, action: TvKeyAction, hasClear: Boolean = true) =
            TvVodSearchLogic.moveCursor(c, action, hasClear, recentCount = 3, hotCount = 2)
        val search = move(start, TvKeyAction.DpadRight)
        assertEquals(TvVodSearchZone.SEARCH, search.zone)
        val clear = move(search, TvKeyAction.DpadRight, hasClear = true)
        assertEquals(TvVodSearchZone.CLEAR, clear.zone)
        assertEquals(TvVodSearchZone.SEARCH, move(clear, TvKeyAction.DpadLeft).zone)
        assertEquals(TvVodSearchZone.SEARCH, move(search, TvKeyAction.DpadRight, hasClear = false).zone)
        val recent = move(start, TvKeyAction.DpadDown)
        assertEquals(TvVodSearchZone.RECENT, recent.zone)
        val hot = move(recent, TvKeyAction.DpadDown)
        assertEquals(TvVodSearchZone.HOT, hot.zone)
        assertEquals(TvVodSearchZone.RECENT, move(hot, TvKeyAction.DpadUp).zone)
        assertEquals(TvVodSearchZone.BOX, move(recent, TvKeyAction.DpadUp).zone)
        val noRecent = TvVodSearchLogic.moveCursor(start, TvKeyAction.DpadDown, true, 0, 2)
        assertEquals(TvVodSearchZone.HOT, noRecent.zone)
        val empty = TvVodSearchLogic.clampCursor(
            TvVodSearchCursor(zone = TvVodSearchZone.CLEAR),
            hasClear = false,
            recentCount = 0,
            hotCount = 0,
        )
        assertEquals(TvVodSearchZone.SEARCH, empty.zone)
    }

    @Test
    fun gridMoveClampsAcrossPartialLastRow() {
        // 10 项 / 5 列 = 2 行；从第 0 行第 4 列向下到末行只有 5 项仍在第 4 列。
        assertEquals(1 to 4, TvVodGridLogic.move(0, 4, TvKeyAction.DpadDown, 10, 5))
        assertEquals(1 to 3, TvVodGridLogic.move(1, 3, TvKeyAction.DpadRight, 9, 5))
        assertEquals(0 to 4, TvVodGridLogic.move(1, 4, TvKeyAction.DpadUp, 10, 5))
        assertEquals(0 to 0, TvVodGridLogic.move(2, 3, TvKeyAction.DpadUp, 0, 5))
    }
}
