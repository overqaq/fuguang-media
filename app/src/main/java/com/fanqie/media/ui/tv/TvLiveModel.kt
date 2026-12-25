package com.fanqie.media.ui.tv
import androidx.compose.runtime.*
import com.fanqie.media.iptv.*
import com.fanqie.media.vod.*
enum class TvLiveTab(val label: String) {
    Cctv("央视"),
    Satellite("卫视"),
    Local("地方"),
    Mine("我的"),
}
enum class TvLiveRailDestination(val label: String) {
    Live("直播"),
    Guide("节目单"),
    Home("首页"),
}
data class TvLiveCategory(val tab: TvLiveTab, val group: String? = null) {
    val label: String get() = group ?: tab.label
    val listKey: String get() = if (group == null) "tab:${tab.name}" else "group:${tab.name}:$group"
}
enum class TvLiveStatus(val label: String) {
    Alive("存活"),
    Slow("延时"),
    Frozen("冻结"),
    Unmeasured("待测"),
}
data class TvLiveChannel(
    val id: String, val name: String, val group: String, val logo: String?, val latencyMs: Long, val status: TvLiveStatus,
    val epgProgram: String? = null, val epgChannelId: String? = null, val number: Int = 0, val streams: List<StreamUrl> = emptyList(),
    val stream: StreamUrl? = null, val manualSourceUrl: String? = null) {
    val epgLine: String
        get() = epgProgram?.takeIf { it.isNotBlank() } ?: TvLiveCopy.NO_EPG
    val playUrl: String?
        get() = stream?.url?.takeIf { it.isNotBlank() }
    val canPlay: Boolean
        get() = playUrl != null
}
data class TvLiveCatalog(val channels: List<TvLiveChannel>, val favoriteIds: Set<String> = emptySet(), val rankingUpdatedAt: Long = 0L, val sourceLine: String = "")
sealed interface TvLiveLoadResult {
    data object Loading : TvLiveLoadResult
    data class Ready(val catalog: TvLiveCatalog) : TvLiveLoadResult
    data class Failed(val message: String) : TvLiveLoadResult
}
data class TvLiveEmpty(val title: String, val detail: String)
object TvLiveCopy {
    const val NO_EPG = "暂无节目单"
    const val TITLE = "直播"
    const val LOADING = "正在载入频道单"
    const val LOAD_FAILED = "频道单加载失败"
    const val RETRY = "重试"
    const val EMPTY_CATALOG_TITLE = "暂无频道"
    const val EMPTY_CATALOG_DETAIL = "频道单为空，重试一次"
    const val EMPTY_TAB_TITLE = "该分组暂无频道"
    const val EMPTY_TAB_DETAIL = "换一个分组，或重试频道单"
    const val EMPTY_MINE_TITLE = "还没有收藏频道"
    const val EMPTY_MINE_DETAIL = "收藏后会出现在「我的」"
    const val DETAIL_EPG_LABEL = "节目单"
    const val GUIDE_ENTRY = "节目单"
    const val PLAY = "播放"
    const val PLAY_HINT = "OK 播放 · BACK 返回"
    const val DETAIL_HINT = "OK 查看详情 · BACK 退出直播屏"
    const val LATENCY_PENDING = "待测"
    const val LATENCY_UNIT = " ms"
    const val NOW_PROGRAM_FALLBACK = "暂无节目单"
}
object TvLiveCatalogLogic {
    const val SLOW_LATENCY_MS = 150L
    fun tabOf(group: String): TvLiveTab = when {
        group.contains("央视") -> TvLiveTab.Cctv
        group.contains("卫视") -> TvLiveTab.Satellite
        else -> TvLiveTab.Local
    }
    private val leadingSymbols = Regex("^[^\\p{L}\\p{N}]+")
    private val groupSuffix = Regex("(频道|备用)+$")
    fun displayGroup(group: String): String {
        val cleaned = group.replace(leadingSymbols, "").trim()
        val simplified = cleaned.replace(groupSuffix, "").trim()
        return simplified.ifBlank { cleaned.ifBlank { group } }
    }
    fun build(
        channels: List<IptvChannel>, ranking: RankingSnapshot = RankingSnapshot(), favoriteIds: Set<String> = emptySet(), sourceLine: String = "",
        epgChannelIds: Map<String, String> = emptyMap(), manualSourceUrls: Map<String, String> = emptyMap()
    ): TvLiveCatalog {
        val mapped = channels.map { channel -> val sources = ranking.channels[channel.id]?.sources.orEmpty()
            val alive = sources.filter { it.ok }
            val measured = sources.filter { it.measuredAt > 0L || it.latencyMs > 0L }
            val aliveLatency = alive.mapNotNull { it.latencyMs.takeIf { ms -> ms > 0L } }.minOrNull()
            val channelLatency = channel.urls.asSequence().map { it.latencyMs }.filter { it > 0L }.minOrNull()
            val latency = aliveLatency ?: channelLatency ?: 0L
            val status = when {
                alive.isNotEmpty() ->
                    if (latency >= SLOW_LATENCY_MS) TvLiveStatus.Slow else TvLiveStatus.Alive
                measured.isNotEmpty() -> TvLiveStatus.Frozen
                else -> TvLiveStatus.Unmeasured
            }
            TvLiveChannel(
                id = channel.id,
                name = channel.name,
                group = displayGroup(channel.group),
                logo = channel.logo,
                latencyMs = latency,
                status = status,
                epgProgram = null,
                epgChannelId = epgChannelIds[channel.id],
                streams = channel.urls,
                stream = channel.firstUrl,
                manualSourceUrl = manualSourceUrls[channel.id]?.takeIf { url ->
                    channel.urls.any { it.url == url }
                },)
        }
        return TvLiveCatalog(channels = mapped, favoriteIds = favoriteIds, rankingUpdatedAt = ranking.updatedAt, sourceLine = sourceLine)
    }
    fun forTab(catalog: TvLiveCatalog, tab: TvLiveTab): List<TvLiveChannel> = when (tab) {
        TvLiveTab.Mine -> catalog.channels.filter { it.id in catalog.favoriteIds } else -> catalog.channels.filter { tabOf(it.group) == tab }
    }
    fun categories(catalog: TvLiveCatalog): List<TvLiveCategory> {
        val out = mutableListOf(TvLiveCategory(TvLiveTab.Cctv), TvLiveCategory(TvLiveTab.Satellite))
        if (catalog.channels.any { tabOf(it.group) == TvLiveTab.Local }) { out.add(TvLiveCategory(TvLiveTab.Local)) }
        out.add(TvLiveCategory(TvLiveTab.Mine))
        val seen = linkedSetOf<String>()
        catalog.channels.forEach { channel ->
            if (channel.group.isNotBlank() && tabOf(channel.group) == TvLiveTab.Local) { seen.add(channel.group) }
        }
        seen.forEach { group -> out.add(TvLiveCategory(TvLiveTab.Local, group))
        }
        return out
    }
    fun forCategory(catalog: TvLiveCatalog, category: TvLiveCategory): List<TvLiveChannel> {
        val base = forTab(catalog, category.tab)
        return category.group?.let { g -> base.filter { it.group == g } } ?: base
    }
    fun emptyForCategory(catalog: TvLiveCatalog, category: TvLiveCategory): TvLiveEmpty? {
        if (category.group != null) {
            return if (forCategory(catalog, category).isEmpty()) {
                TvLiveEmpty(TvLiveCopy.EMPTY_TAB_TITLE, TvLiveCopy.EMPTY_TAB_DETAIL)
            } else { null }
        }
        return emptyFor(catalog, category.tab)
    }
    fun withNumbers(channels: List<TvLiveChannel>): List<TvLiveChannel> = channels.mapIndexed { index, channel -> channel.copy(number = index + 1) }
    fun clockText(nowMs: Long): String = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).format(java.util.Date(nowMs))
    fun topProgramLine(channel: TvLiveChannel?): String = channel?.epgProgram?.takeIf { it.isNotBlank() } ?: TvLiveCopy.NOW_PROGRAM_FALLBACK
    fun counts(catalog: TvLiveCatalog): Map<TvLiveTab, Int> = TvLiveTab.entries.associateWith { forTab(catalog, it).size }
    fun emptyFor(catalog: TvLiveCatalog, tab: TvLiveTab): TvLiveEmpty? {
        if (catalog.channels.isEmpty()) { return TvLiveEmpty(TvLiveCopy.EMPTY_CATALOG_TITLE, TvLiveCopy.EMPTY_CATALOG_DETAIL) }
        if (tab == TvLiveTab.Mine && catalog.favoriteIds.isEmpty()) { return TvLiveEmpty(TvLiveCopy.EMPTY_MINE_TITLE, TvLiveCopy.EMPTY_MINE_DETAIL) }
        if (forTab(catalog, tab).isEmpty()) { return TvLiveEmpty(TvLiveCopy.EMPTY_TAB_TITLE, TvLiveCopy.EMPTY_TAB_DETAIL) }
        return null
    }
}
object TvLivePlayAdapter {
    const val LIVE_EPISODE_INDEX = 1
    fun episodeOf(channel: TvLiveChannel): Episode? {
        val url = channel.playUrl ?: return null
        return Episode(
            stableKey = "live:${channel.id}", index = LIVE_EPISODE_INDEX, name = channel.name, playUrl = url,
            lineRef = LineRef(sourceId = channel.id, lineName = channel.group))
    }
    fun requestOf(channel: TvLiveChannel): TvLivePlayRequest = TvLivePlayRequest(
        channelName = channel.name, channelId = channel.id, epgProgram = channel.epgProgram, qualityLabel = channel.status.label,
        latencyLabel = latencyLabelOf(channel), episode = episodeOf(channel), stream = channel.stream,
        streams = TvLiveFailoverLogic.playableStreams(channel.streams), manualSourceUrl = channel.manualSourceUrl)
    fun latencyLabelOf(channel: TvLiveChannel): String? {
        if (channel.latencyMs <= 0L) return null
        return "${channel.latencyMs}${TvLiveCopy.LATENCY_UNIT}"
    }
}
data class TvLivePlayRequest(
    val channelName: String, val channelId: String = "", val epgProgram: String?, val qualityLabel: String, val latencyLabel: String?,
    val episode: Episode?, val stream: StreamUrl? = null, val streams: List<StreamUrl> = emptyList(), val manualSourceUrl: String? = null
) { val canPlay: Boolean get() = episode != null }
object TvLiveFocusPath {
    const val TAB_ROW = 0
    const val RETRY_ROW = 1
    const val COL_RAIL = 0
    const val COL_CATEGORY = 1
    const val COL_CHANNELS = 2
    const val COLUMN_COUNT = 3
    fun gridRows(channelCount: Int, columns: Int): List<Int> {
        val cols = columns.coerceAtLeast(1)
        if (channelCount <= 0) return emptyList()
        return List((channelCount + cols - 1) / cols) { row -> val remaining = channelCount - row * cols
            minOf(cols, remaining)
        }
    }
    fun contentRows(load: TvLiveLoadResult, tab: TvLiveTab, columns: Int): List<Int> = when (load) {
        TvLiveLoadResult.Loading -> emptyList()
        is TvLiveLoadResult.Failed -> listOf(1)
        is TvLiveLoadResult.Ready -> {
            val visible = TvLiveCatalogLogic.forTab(load.catalog, tab)
            if (visible.isEmpty()) listOf(1) else gridRows(visible.size, columns)
        }
    }
    fun channelIndex(rowIndex: Int, columnIndex: Int, columns: Int): Int {
        if (rowIndex <= TvLiveFocusPath.TAB_ROW) return -1
        return (rowIndex - 1) * columns.coerceAtLeast(1) + columnIndex
    }
}
@Stable class TvLiveFocusState(tabCount: Int) {
    private val tabs: Int = tabCount.coerceAtLeast(1)
    private var rows: List<Int> = emptyList()
    var tabIndex by mutableStateOf(0)
        private set
    var rowIndex by mutableStateOf(0)
        private set
    var columnIndex by mutableStateOf(0)
        private set
    val contentRowCount: Int get() = rows.size
    val isOnTabs: Boolean get() = rowIndex == TvLiveFocusPath.TAB_ROW
    fun contentRowSize(rowOneBased: Int): Int = rows.getOrNull(rowOneBased - 1) ?: 0
    fun setContentRows(next: List<Int>) {
        if (next == rows) return
        rows = next
        rowIndex = rowIndex.coerceIn(0, rows.size)
        if (rowIndex == TvLiveFocusPath.TAB_ROW) {
            columnIndex = 0
        } else { columnIndex = columnIndex.coerceIn(0, (contentRowSize(rowIndex) - 1).coerceAtLeast(0)) }
    }
    fun moveHorizontal(delta: Int): Boolean {
        if (rowIndex == TvLiveFocusPath.TAB_ROW) {
            val next = (tabIndex + delta).coerceIn(0, tabs - 1)
            if (next == tabIndex) return false
            tabIndex = next
            return true
        }
        val size = contentRowSize(rowIndex)
        if (size <= 0) return false
        val next = (columnIndex + delta).coerceIn(0, size - 1)
        if (next == columnIndex) return false
        columnIndex = next
        return true
    }
    fun moveVertical(delta: Int): Boolean {
        val next = (rowIndex + delta).coerceIn(0, rows.size)
        if (next == rowIndex) return false
        rowIndex = next
        columnIndex = if (rowIndex == TvLiveFocusPath.TAB_ROW) {
            0
        } else { columnIndex.coerceIn(0, (contentRowSize(rowIndex) - 1).coerceAtLeast(0)) }
        return true
    }
    fun focusGrid(rowOneBased: Int, column: Int) {
        if (rows.isEmpty()) return
        rowIndex = rowOneBased.coerceIn(0, rows.size)
        columnIndex = if (rowIndex == TvLiveFocusPath.TAB_ROW) {
            0
        } else { column.coerceIn(0, (contentRowSize(rowIndex) - 1).coerceAtLeast(0)) }
    }
    fun selectTab(index: Int) {
        tabIndex = index.coerceIn(0, tabs - 1)
        rowIndex = TvLiveFocusPath.TAB_ROW
        columnIndex = 0
    }
}
@Stable class TvLiveColumnFocusState(val columnCount: Int = TvLiveFocusPath.COLUMN_COUNT) {
    var column by mutableStateOf(TvLiveFocusPath.COL_CHANNELS)
        private set
    private val rowCursors = MutableList(columnCount.coerceAtLeast(0)) { 0 }
    private val rowSizes = MutableList(columnCount.coerceAtLeast(0)) { 0 }
    fun setColumnSizes(index: Int, size: Int) {
        if (index !in rowSizes.indices) return
        rowSizes[index] = size.coerceAtLeast(0)
        rowCursors[index] = rowCursors[index].coerceIn(0, (size - 1).coerceAtLeast(0))
    }
    fun rowIndex(index: Int): Int = rowCursors.getOrNull(index) ?: 0
    fun setRowIndex(index: Int, row: Int) {
        if (index !in rowCursors.indices) return
        rowCursors[index] = row.coerceIn(0, (rowSizes[index] - 1).coerceAtLeast(0))
    }
    fun moveHorizontal(delta: Int): Boolean {
        val next = (column + delta).coerceIn(0, (columnCount - 1).coerceAtLeast(0))
        if (next == column) return false
        column = next
        return true
    }
    fun moveVertical(delta: Int): Boolean {
        val size = rowSizes.getOrElse(column) { 0 }
        if (size <= 0) return false
        val next = (rowIndex(column) + delta).coerceIn(0, size - 1)
        if (next == rowIndex(column)) return false
        setRowIndex(column, next)
        return true
    }
    fun focusCell(index: Int, row: Int) {
        if (index !in rowCursors.indices) return
        column = index
        setRowIndex(index, row)
    }
}
