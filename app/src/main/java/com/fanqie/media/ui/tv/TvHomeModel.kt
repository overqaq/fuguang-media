package com.fanqie.media.ui.tv
import androidx.compose.runtime.*
import com.fanqie.media.vod.*
data class TvHomeRow(val id: String, val title: String, val items: List<TvHomeItem>)
data class TvHomeItem(
    val stableKey: String, val title: String, val cover: String?, val mediaType: MediaType, val year: Int?, val rating: Float?, val region: String?,
    val genres: List<String>, val progressLabel: String? = null)
data class TvHomeCatalog(val rows: List<TvHomeRow> = emptyList(), val loading: Boolean = true)
sealed interface TvHomeLoadResult {
    data object Loading : TvHomeLoadResult
    data class Ready(val catalog: TvHomeCatalog) : TvHomeLoadResult
    data class Failed(val message: String) : TvHomeLoadResult
}
enum class TvRailDestination(val label: String) {
    Home("首页"),
    Live("直播"),
    Vod("点播"),
    Music("音乐"),
    Mine("我的"),
    Following("追更"),
    Settings("设置"),
    ;
    companion object { val visibleEntries: List<TvRailDestination> = listOf(Home, Live, Vod, Music, Settings) }
}
object TvHomeCopy {
    const val LOADING = "正在找片"
    const val LOAD_FAILED = "没找到片"
    const val RETRY = "重试"
    const val EMPTY_TITLE = "暂无内容"
    const val EMPTY_DETAIL = "点播目录为空，重试一次"
    const val RAIL_HINT = "左键入轨 · OK 切换"
}
object TvHomeLogic {
    fun rowsFromHomeUi(rows: List<VodHomeRowUi>): List<TvHomeRow> = rows.filter { it.items.isNotEmpty() }.map { row -> TvHomeRow(
                id = row.id,
                title = row.title,
                items = row.items.distinctBy { it.stableKey }.map(::itemFrom),)
        }
    fun itemFrom(summary: MediaSummary): TvHomeItem = TvHomeItem(
        stableKey = summary.stableKey,
        title = summary.title,
        cover = summary.cover?.takeIf { it.isNotBlank() },
        mediaType = summary.mediaType,
        year = summary.year,
        rating = summary.rating,
        region = summary.region,
        genres = summary.genres,)
    fun heroItem(rows: List<TvHomeRow>): TvHomeItem? = rows.firstOrNull { it.items.isNotEmpty() }?.items?.firstOrNull()
    fun heroSubtitle(item: TvHomeItem): String {
        val parts = mutableListOf<String>()
        item.year?.let { parts += it.toString() }
        val genres = item.genres.filter { it.isNotBlank() }
        if (genres.isNotEmpty()) parts += genres.joinToString(" / ")
        item.region?.takeIf { it.isNotBlank() }?.let { parts += it }
        item.rating?.takeIf { it > 0f }?.let { parts += String.format("%.1f分", it) }
        return parts.joinToString(" · ")
    }
    fun enterTarget(rows: List<TvHomeRow>, row: Int, index: Int): TvHomeItem? = rows.getOrNull(row)?.items?.getOrNull(index)
    fun TvHomeItem.toDetailRequest(): TvDetailRequest = TvDetailRequest(stableKey = stableKey, title = title, mediaType = mediaType, year = year, region = region, genres = genres, cover = cover, rating = rating)
    fun heroFocusRow(rows: Int): Int? = if (rows > 0) HERO_FOCUS_ROW else null
    const val HERO_FOCUS_ROW: Int = -1
}
@Stable class TvRailFocusState(val destinations: List<TvRailDestination> = TvRailDestination.visibleEntries) {
    var railIndex by mutableStateOf(-1)
        private set
    var selectedIndex by mutableStateOf(0)
        private set
    val onRail: Boolean get() = railIndex >= 0
    fun moveVertical(delta: Int): Boolean {
        val size = destinations.size
        if (size == 0) return false
        val next = if (onRail) {
            (railIndex + delta).coerceIn(0, size - 1)
        } else if (delta > 0) {
            0
        } else { size - 1 }
        if (next == railIndex) return false
        railIndex = next
        return true
    }
    fun leave(): Boolean {
        if (!onRail) return false
        railIndex = -1
        return true
    }
    fun activate(): TvRailDestination? {
        if (!onRail) return null
        val dest = destinations.getOrNull(railIndex) ?: return null
        selectedIndex = destinations.indexOf(dest)
        return dest
    }
}
