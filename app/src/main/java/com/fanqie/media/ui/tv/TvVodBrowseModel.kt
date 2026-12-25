package com.fanqie.media.ui.tv
import com.fanqie.media.vod.*
object TvVodCopy {
    const val TITLE = "影视点播"
    const val SEARCH = "搜索"
    const val SEARCH_PILL = "搜索片名 / 演员"
    const val SEARCH_PLACEHOLDER = "搜索片名、演员或关键词"
    const val SEARCH_TITLE = "搜索影视"
    const val SEARCH_HINT_INPUT = "OK 开始输入 · 方向键选搜索/热词 · 返回退出"
    const val SEARCH_HINT_TYPING = "输入后按搜索 · 返回收起键盘"
    const val SEARCH_HINT_RESULTS = "方向键选片 · OK 进入详情 · 返回重新输入"
    const val RECENT_TITLE = "最近搜索"
    const val HOT_TITLE = "热门搜索"
    const val CLEAR = "清空"
    const val RETRY = "重试"
    const val CLEAR_FILTERS = "清除筛选"
    const val REFRESH = "刷新"
    const val LOADING = "正在加载片单…"
    const val LOADING_MORE = "正在加载更多…"
    const val END = "已经到底了"
    const val SEARCHING = "正在全源搜索…"
    const val LOAD_FAILED = "片单没加载出来"
    const val LOAD_FAILED_HINT = "片源超时或暂时连不上"
    const val EMPTY = "没有找到符合条件的内容"
    const val EMPTY_HINT = "换个分类、年份或地区试试"
    const val EMPTY_CLEAR_HINT = "当前筛选太窄，清除筛选看看"
    const val SEARCH_EMPTY = "没有找到相关影片"
    const val SEARCH_EMPTY_HINT = "换个关键词，或返回重新输入"
    const val SEARCH_PARTIAL_PREFIX = "还有 "
    const val SEARCH_PARTIAL_SUFFIX = " 个源未响应 · 菜单键重试"
    const val MENU_RETRY_HINT = "菜单键重试"
    const val COUNT_SUFFIX = " 部"
    const val UNKNOWN_TITLE = "未命名影片"
    const val FILTER_TITLE_PREFIX = "筛选 · "
    const val FILTER_HINT = "方向键选择 · OK 确认 · 返回关闭"
    const val SEARCH_EMPTY_ACTION = "返回重新输入"
    const val SEARCH_RETRY_ACTION = "重新搜索"
    val DEFAULT_HOT: List<String> = listOf("狂飙", "繁花", "庆余年", "唐朝诡事录", "三体", "流浪地球", "斗罗大陆", "甄嬛传")
}
fun MediaType.vodLabel(): String = when (this) {
    MediaType.MOVIE -> "电影"
    MediaType.TV -> "剧集"
    MediaType.ANIME -> "动漫"
    MediaType.SHORT -> "短剧"
}
enum class TvVodZone { TOP, CHIPS, GRID }
data class TvVodCursor(
    val onRail: Boolean = false, val railIndex: Int = 0, val topIndex: Int = 0, val barIndex: Int = 0, val gridRow: Int = 0, val gridCol: Int = 0,
    val zone: TvVodZone = TvVodZone.TOP)
enum class TvVodFilterKind(val title: String) {
    SORT("排序"),
    YEAR("年份"),
    AREA("地区"),
    LANG("语言"),
    STATE("状态"),
}
data class TvVodFilterOption(val label: String, val value: String?)
data class TvVodFilterSpec(val kind: TvVodFilterKind, val title: String, val options: List<TvVodFilterOption>, val selectedIndex: Int)
sealed interface TvVodBarEntry {
    data class Chip(val typeId: Int?, val label: String, val selected: Boolean) : TvVodBarEntry
    data class Filter(val kind: TvVodFilterKind, val label: String, val active: Boolean) : TvVodBarEntry
}
object TvVodBrowseLogic {
    val SEARCH_INDEX: Int = MediaType.entries.size
    val TOP_COUNT: Int = MediaType.entries.size + 1
    val SORT_OPTIONS: List<Pair<String, String>> = listOf(
        "最新" to VodCatalogCoordinator.SORT_TIME, "最热" to VodCatalogCoordinator.SORT_HITS, "最高分" to VodCatalogCoordinator.SORT_SCORE,
        "顶" to VodCatalogCoordinator.SORT_UPS)
    val YEARS: List<Int> = listOf(2026, 2025, 2024, 2023, 2022, 2021, 2020, 2019, 2018, 2017, 2016, 2015)
    val AREAS: List<String> = listOf("大陆", "香港", "台湾", "美国", "韩国", "日本", "泰国", "印度", "英国", "法国", "其他")
    val LANGS: List<String> = listOf("国语", "粤语", "英语", "日语", "韩语", "其他")
    val STATES: List<String> = listOf("正片", "预告", "HD")
    fun categoryIndex(type: MediaType): Int = MediaType.entries.indexOf(type).coerceAtLeast(0)
    fun categoryAt(index: Int): MediaType? = MediaType.entries.getOrNull(index)
    fun railIndexFor(destinations: List<TvRailDestination>, selectedPage: TvRailDestination): Int = destinations.indexOf(selectedPage).coerceAtLeast(0)
    fun gridRowCount(itemCount: Int, columns: Int): Int { val cols = columns.coerceAtLeast(1); return if (itemCount <= 0) 0 else (itemCount + cols - 1) / cols }
    fun sortLabel(sort: String): String = SORT_OPTIONS.firstOrNull { it.second == sort }?.first ?: "最新"
    fun filterLabel(kind: TvVodFilterKind, browse: VodBrowseUi): String = when (kind) {
        TvVodFilterKind.SORT -> "排序 · ${sortLabel(browse.sort)}"
        TvVodFilterKind.YEAR -> browse.year?.let { "${it}年" } ?: "年份"
        TvVodFilterKind.AREA -> browse.area?.takeIf { it.isNotBlank() } ?: "地区"
        TvVodFilterKind.LANG -> browse.lang?.takeIf { it.isNotBlank() } ?: "语言"
        TvVodFilterKind.STATE -> browse.mediaState?.takeIf { it.isNotBlank() } ?: "状态"
    }
    fun filterActive(kind: TvVodFilterKind, browse: VodBrowseUi): Boolean = when (kind) {
        TvVodFilterKind.SORT -> browse.sort != VodCatalogCoordinator.SORT_TIME
        TvVodFilterKind.YEAR -> browse.year != null
        TvVodFilterKind.AREA -> !browse.area.isNullOrBlank()
        TvVodFilterKind.LANG -> !browse.lang.isNullOrBlank()
        TvVodFilterKind.STATE -> !browse.mediaState.isNullOrBlank()
    }
    fun activeFilterCount(browse: VodBrowseUi): Int = TvVodFilterKind.entries.count { filterActive(it, browse) } + if (browse.selectedTypeId != null) 1 else 0
    fun hasActiveFilters(browse: VodBrowseUi): Boolean = activeFilterCount(browse) > 0
    fun barEntries(browse: VodBrowseUi): List<TvVodBarEntry> {
        val chips = browse.chips.ifEmpty { listOf(VodTypeChip(null, "全部")) }
        return chips.map { chip -> TvVodBarEntry.Chip(typeId = chip.typeId, label = chip.name, selected = chip.typeId == browse.selectedTypeId)
        } + TvVodFilterKind.entries.map { kind -> TvVodBarEntry.Filter(kind = kind, label = filterLabel(kind, browse), active = filterActive(kind, browse))
        }
    }
    fun filterSpec(kind: TvVodFilterKind, browse: VodBrowseUi): TvVodFilterSpec {
        val options: List<TvVodFilterOption> = when (kind) {
            TvVodFilterKind.SORT -> SORT_OPTIONS.map { TvVodFilterOption(it.first, it.second) }
            TvVodFilterKind.YEAR -> listOf(TvVodFilterOption("全部", null)) + YEARS.map { TvVodFilterOption(it.toString(), it.toString()) }
            TvVodFilterKind.AREA -> listOf(TvVodFilterOption("全部", null)) + AREAS.map { TvVodFilterOption(it, it) }
            TvVodFilterKind.LANG -> listOf(TvVodFilterOption("全部", null)) + LANGS.map { TvVodFilterOption(it, it) }
            TvVodFilterKind.STATE -> listOf(TvVodFilterOption("全部", null)) + STATES.map { TvVodFilterOption(it, it) }
        }
        val selectedValue: String? = when (kind) {
            TvVodFilterKind.SORT -> browse.sort
            TvVodFilterKind.YEAR -> browse.year?.toString()
            TvVodFilterKind.AREA -> browse.area
            TvVodFilterKind.LANG -> browse.lang
            TvVodFilterKind.STATE -> browse.mediaState
        }
        val selected = options.indexOfFirst { it.value == selectedValue }
        return TvVodFilterSpec(kind = kind, title = kind.title, options = options, selectedIndex = selected.coerceAtLeast(0))
    }
    fun clamp(cursor: TvVodCursor, railCount: Int, topCount: Int, barCount: Int, itemCount: Int, columns: Int): TvVodCursor {
        val cols = columns.coerceAtLeast(1)
        val rows = gridRowCount(itemCount, cols)
        val row = if (rows <= 0) 0 else cursor.gridRow.coerceIn(0, rows - 1)
        val rowLen = if (rows <= 0) 1 else minOf(cols, itemCount - row * cols).coerceAtLeast(1)
        val col = cursor.gridCol.coerceIn(0, rowLen - 1)
        val zone = when { cursor.zone == TvVodZone.CHIPS && barCount <= 0 -> TvVodZone.TOP; else -> cursor.zone }
        return cursor.copy(
            onRail = cursor.onRail && railCount > 0, railIndex = if (railCount <= 0) 0 else cursor.railIndex.coerceIn(0, railCount - 1),
            topIndex = cursor.topIndex.coerceIn(0, (topCount - 1).coerceAtLeast(0)),
            barIndex = cursor.barIndex.coerceIn(0, (barCount - 1).coerceAtLeast(0)), gridRow = row, gridCol = col, zone = zone)
    }
    fun move(cursor: TvVodCursor, action: TvKeyAction, railCount: Int, topCount: Int, barCount: Int, itemCount: Int, columns: Int, selectedPageIndex: Int): TvVodCursor {
        val cols = columns.coerceAtLeast(1)
        val c = clamp(cursor, railCount, topCount, barCount, itemCount, cols)
        val railEdge = selectedPageIndex.coerceIn(0, (railCount - 1).coerceAtLeast(0))
        fun inRail(): TvVodCursor = if (railCount <= 0) c else c.copy(onRail = true, railIndex = railEdge)
        if (c.onRail) {
            return when (action) {
                TvKeyAction.DpadUp -> c.copy(railIndex = (c.railIndex - 1).coerceAtLeast(0))
                TvKeyAction.DpadDown -> c.copy(railIndex = (c.railIndex + 1).coerceAtMost((railCount - 1).coerceAtLeast(0)))
                TvKeyAction.DpadRight -> c.copy(onRail = false)
                TvKeyAction.DpadLeft -> c
                else -> c
            }
        }
        return when (c.zone) {
            TvVodZone.TOP -> when (action) {
                TvKeyAction.DpadLeft ->
                    if (c.topIndex == 0) inRail() else c.copy(topIndex = c.topIndex - 1)
                TvKeyAction.DpadRight -> c.copy(topIndex = (c.topIndex + 1).coerceAtMost((topCount - 1).coerceAtLeast(0)))
                TvKeyAction.DpadDown -> when { barCount > 0 -> c.copy(zone = TvVodZone.CHIPS); else -> c.copy(zone = TvVodZone.GRID) } else -> c
            }
            TvVodZone.CHIPS -> when (action) {
                TvKeyAction.DpadLeft ->
                    if (c.barIndex == 0) inRail() else c.copy(barIndex = c.barIndex - 1)
                TvKeyAction.DpadRight -> c.copy(barIndex = (c.barIndex + 1).coerceAtMost((barCount - 1).coerceAtLeast(0)))
                TvKeyAction.DpadUp -> c.copy(zone = TvVodZone.TOP)
                TvKeyAction.DpadDown -> c.copy(zone = TvVodZone.GRID)
                else -> c
            }
            TvVodZone.GRID -> {
                val rows = gridRowCount(itemCount, cols)
                when (action) {
                    TvKeyAction.DpadLeft -> { if (c.gridCol == 0) inRail() else c.copy(gridCol = c.gridCol - 1) }
                    TvKeyAction.DpadRight -> {
                        if (rows <= 0) c else {
                            val rowLen = minOf(cols, itemCount - c.gridRow * cols)
                            if (c.gridCol < rowLen - 1) c.copy(gridCol = c.gridCol + 1) else c
                        }
                    }
                    TvKeyAction.DpadUp -> when {
                        c.gridRow == 0 -> c.copy(zone = if (barCount > 0) TvVodZone.CHIPS else TvVodZone.TOP)
                        else -> {
                            val row = c.gridRow - 1
                            val rowLen = minOf(cols, itemCount - row * cols)
                            c.copy(gridRow = row, gridCol = c.gridCol.coerceAtMost(rowLen - 1))
                        }
                    }
                    TvKeyAction.DpadDown -> {
                        if (rows <= 0 || c.gridRow >= rows - 1) c else {
                            val row = c.gridRow + 1
                            val rowLen = minOf(cols, itemCount - row * cols)
                            c.copy(gridRow = row, gridCol = c.gridCol.coerceAtMost(rowLen - 1))
                        }
                    }
                    else -> c
                }
            }
        }
    }
    fun itemIndex(cursor: TvVodCursor, columns: Int): Int = cursor.gridRow * columns.coerceAtLeast(1) + cursor.gridCol
    fun shouldLoadMore(browse: VodBrowseUi, gridRow: Int, itemCount: Int, columns: Int): Boolean {
        if (browse.loading || browse.loadingMore || browse.end || itemCount <= 0) return false
        val rows = gridRowCount(itemCount, columns)
        return gridRow >= (rows - 2).coerceAtLeast(0)
    }
}
object TvVodFilterSheetLogic {
    const val COLUMNS: Int = 4
    fun selectedPosition(spec: TvVodFilterSpec): Pair<Int, Int> = TvVodGridLogic.position(spec.selectedIndex, COLUMNS)
    fun move(row: Int, col: Int, action: TvKeyAction, optionCount: Int, columns: Int = COLUMNS): Pair<Int, Int> = TvVodGridLogic.move(row, col, action, optionCount, columns)
    fun optionIndex(row: Int, col: Int, columns: Int = COLUMNS): Int = TvVodGridLogic.index(row, col, columns)
}
object TvVodGridLogic {
    fun rowCount(count: Int, columns: Int): Int { val cols = columns.coerceAtLeast(1); return if (count <= 0) 0 else (count + cols - 1) / cols }
    fun index(row: Int, col: Int, columns: Int): Int = row * columns.coerceAtLeast(1) + col
    fun position(index: Int, columns: Int): Pair<Int, Int> {
        val cols = columns.coerceAtLeast(1)
        val safe = index.coerceAtLeast(0)
        return safe / cols to safe % cols
    }
    fun move(row: Int, col: Int, action: TvKeyAction, count: Int, columns: Int): Pair<Int, Int> {
        val cols = columns.coerceAtLeast(1)
        if (count <= 0) return 0 to 0
        val rows = rowCount(count, cols)
        val r = row.coerceIn(0, rows - 1)
        val rowLen = minOf(cols, count - r * cols)
        val c = col.coerceIn(0, rowLen - 1)
        return when (action) {
            TvKeyAction.DpadLeft -> r to (c - 1).coerceAtLeast(0)
            TvKeyAction.DpadRight -> r to (c + 1).coerceAtMost(rowLen - 1)
            TvKeyAction.DpadUp -> if (r == 0) r to c else {
                val nr = r - 1
                val nlen = minOf(cols, count - nr * cols)
                nr to c.coerceAtMost(nlen - 1)
            }
            TvKeyAction.DpadDown -> if (r >= rows - 1) r to c else {
                val nr = r + 1
                val nlen = minOf(cols, count - nr * cols)
                nr to c.coerceAtMost(nlen - 1)
            }
            else -> r to c
        }
    }
}
enum class TvVodSearchZone { BOX, SEARCH, CLEAR, RECENT, HOT }
data class TvVodSearchCursor(val zone: TvVodSearchZone = TvVodSearchZone.BOX, val recentIndex: Int = 0, val hotIndex: Int = 0)
object TvVodSearchLogic {
    const val HISTORY_LIMIT: Int = 8
    const val QUERY_MAX_CHARS: Int = 40
    val DEFAULT_HOT: List<String> = TvVodCopy.DEFAULT_HOT
    fun normalizeQuery(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(QUERY_MAX_CHARS)
    fun remember(history: List<String>, raw: String, limit: Int = HISTORY_LIMIT): List<String> {
        val trimmed = normalizeQuery(raw)
        if (trimmed.isEmpty()) return history.map(::normalizeQuery).filter { it.isNotEmpty() }.distinct().take(limit)
        val next = listOf(trimmed) + history.map(::normalizeQuery).filter { it.isNotEmpty() && it != trimmed }
        return next.distinct().take(limit.coerceAtLeast(0))
    }
    fun historyFromText(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return text.lineSequence().map(::normalizeQuery).filter { it.isNotEmpty() }.distinct().take(HISTORY_LIMIT).toList()
    }
    fun historyToText(history: List<String>): String = history.map(::normalizeQuery).filter { it.isNotEmpty() }.distinct().take(HISTORY_LIMIT).joinToString("\n")
    fun clampCursor(cursor: TvVodSearchCursor, hasClear: Boolean, recentCount: Int, hotCount: Int): TvVodSearchCursor {
        val zone = when {
            cursor.zone == TvVodSearchZone.CLEAR && !hasClear -> TvVodSearchZone.SEARCH
            cursor.zone == TvVodSearchZone.RECENT && recentCount <= 0 -> TvVodSearchZone.BOX
            cursor.zone == TvVodSearchZone.HOT && hotCount <= 0 -> TvVodSearchZone.BOX
            else -> cursor.zone
        }
        return cursor.copy(
            zone = zone, recentIndex = if (recentCount <= 0) 0 else cursor.recentIndex.coerceIn(0, recentCount - 1),
            hotIndex = if (hotCount <= 0) 0 else cursor.hotIndex.coerceIn(0, hotCount - 1))
    }
    fun moveCursor(cursor: TvVodSearchCursor, action: TvKeyAction, hasClear: Boolean, recentCount: Int, hotCount: Int): TvVodSearchCursor {
        val c = clampCursor(cursor, hasClear, recentCount, hotCount)
        fun toSuggestions(fallback: TvVodSearchZone): TvVodSearchCursor = when {
            recentCount > 0 -> c.copy(zone = TvVodSearchZone.RECENT)
            hotCount > 0 -> c.copy(zone = TvVodSearchZone.HOT)
            else -> c.copy(zone = fallback)
        }
        return when (c.zone) {
            TvVodSearchZone.BOX -> when (action) {
                TvKeyAction.DpadRight -> c.copy(zone = TvVodSearchZone.SEARCH)
                TvKeyAction.DpadDown -> toSuggestions(TvVodSearchZone.BOX)
                else -> c
            }
            TvVodSearchZone.SEARCH -> when (action) {
                TvKeyAction.DpadLeft -> c.copy(zone = TvVodSearchZone.BOX)
                TvKeyAction.DpadRight ->
                    if (hasClear) c.copy(zone = TvVodSearchZone.CLEAR) else c
                TvKeyAction.DpadDown -> toSuggestions(TvVodSearchZone.SEARCH)
                else -> c
            }
            TvVodSearchZone.CLEAR -> when (action) {
                TvKeyAction.DpadLeft -> c.copy(zone = TvVodSearchZone.SEARCH)
                TvKeyAction.DpadDown -> toSuggestions(TvVodSearchZone.CLEAR)
                else -> c
            }
            TvVodSearchZone.RECENT -> when (action) {
                TvKeyAction.DpadLeft -> c.copy(recentIndex = (c.recentIndex - 1).coerceAtLeast(0))
                TvKeyAction.DpadRight -> c.copy(recentIndex = (c.recentIndex + 1).coerceAtMost((recentCount - 1).coerceAtLeast(0)))
                TvKeyAction.DpadUp -> c.copy(zone = TvVodSearchZone.BOX)
                TvKeyAction.DpadDown -> if (hotCount > 0) c.copy(zone = TvVodSearchZone.HOT, hotIndex = 0) else c
                else -> c
            }
            TvVodSearchZone.HOT -> when (action) {
                TvKeyAction.DpadLeft -> c.copy(hotIndex = (c.hotIndex - 1).coerceAtLeast(0))
                TvKeyAction.DpadRight -> c.copy(hotIndex = (c.hotIndex + 1).coerceAtMost((hotCount - 1).coerceAtLeast(0)))
                TvKeyAction.DpadUp -> c.copy(zone = if (recentCount > 0) TvVodSearchZone.RECENT else TvVodSearchZone.BOX)
                else -> c
            }
        }
    }
}
