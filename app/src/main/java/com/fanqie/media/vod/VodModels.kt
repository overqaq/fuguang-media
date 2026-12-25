package com.fanqie.media.vod
enum class MediaType(val wire: String) {
    MOVIE("movie"),
    TV("tv"),
    ANIME("anime"),
    SHORT("shortdrama");
    companion object {
        fun fromWire(value: String?): MediaType? = entries.firstOrNull { it.wire == value }
        private val SHORT_NAME_MARKS = listOf("短剧", "爽剧", "爽文", "女频", "男频", "擦边", "反转", "脑洞", "年代穿越", "穿越年代", "古装仙侠", "现代都市", "现代言情", "言情总裁", "重生民国", "都市脑洞")
        fun fromTypeName(name: String): MediaType? {
            val text = name.trim()
            if (text.isEmpty()) return null
            return when {
                SHORT_NAME_MARKS.any { text.contains(it) } && !text.contains("漫剧") -> SHORT
                text.contains("动漫") || text.contains("动画") -> ANIME
                text.contains("电视剧") || text.contains("连续剧") || text.contains("剧集") -> TV
                text.contains("电影") || text.contains("影片") -> MOVIE
                else -> null
            }
        }
    }
}
data class LineRef(val sourceId: String, val lineName: String)
data class Episode(val stableKey: String, val index: Int, val name: String, val playUrl: String, val lineRef: LineRef)
data class Line(
    val sourceId: String, val lineName: String, val episodes: List<Episode>, val latencyMs: Long? = null, val healthScore: Float = 0f,
    val breakerState: String = "closed", val skippedSegments: Int = 0)
data class MediaSummary(
    val stableKey: String, val mergeKey: String, val title: String, val year: Int?, val mediaType: MediaType, val cover: String?, val rating: Float?,
    val region: String?, val remarks: String?, val sourceCount: Int, val bestLine: String?, val genres: List<String>)
data class MediaDetail(
    val summary: MediaSummary, val intro: String?, val actors: List<String>, val director: String?, val doubanId: String?, val metaSource: String,
    val lines: List<Line>)
data class VodCategory(val typeId: Int, val typeName: String, val parentId: Int?, val mediaType: MediaType?)
data class VodListItem(val vodId: String, val summary: MediaSummary)
data class VodListPage(val categories: List<VodCategory>, val items: List<VodListItem>, val page: Int, val pageCount: Int, val total: Int)
data class VodDetailPage(val detail: MediaDetail, val lineMismatch: Int, val skippedSegments: Int)
