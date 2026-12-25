package com.fanqie.media.ui.tv
import androidx.compose.runtime.Immutable
import com.fanqie.media.vod.*
@Immutable data class TvDetailRequest(
    val stableKey: String, val title: String, val mediaType: MediaType = MediaType.MOVIE, val year: Int? = null, val region: String? = null,
    val genres: List<String> = emptyList(), val cover: String? = null, val rating: Float? = null, val remarks: String? = null) {
    fun toSummary(sourceCount: Int = 1): MediaSummary = MediaSummary(
        stableKey = stableKey, mergeKey = stableKey, title = title, year = year, mediaType = mediaType, cover = cover, rating = rating,
        region = region, remarks = remarks, sourceCount = sourceCount, bestLine = null, genres = genres)
    companion object {
        fun demo(): TvDetailRequest = TvDetailRequest(stableKey = "tv-detail-demo", title = "狂飙", mediaType = MediaType.TV, year = 2023, region = "中国大陆", genres = listOf("剧情", "犯罪"))
    }
}
@Immutable data class TvDetailSourceRow(
    val sourceId: String, val label: String, val episodeCount: Int, val latencyMs: Long?, val healthScore: Float? = null, val sourceName: String = "",
    val hasAd: Boolean = false)
@Immutable
data class TvDetailLineRow(val lineName: String?, val episodeCount: Int, val healthScore: Float?, val latencyMs: Long?, val episodes: List<Episode> = emptyList())
@Immutable data class TvDetailContent(
    val request: TvDetailRequest, val title: String, val mediaType: MediaType, val year: Int?, val region: String?, val genres: List<String>,
    val intro: String?, val cover: String?, val sources: List<TvDetailSourceRow>, val selectedSourceId: String?, val episodes: List<Episode>,
    val related: List<MediaSummary>, val notice: String? = null, val lines: List<TvDetailLineRow> = emptyList(), val selectedLineIndex: Int = 0,
    val sourceLines: Map<String, List<TvDetailLineRow>> = emptyMap(), val favorite: Boolean = false) {
    val hasEpisodes: Boolean get() = episodes.isNotEmpty()
    val selectedSource: TvDetailSourceRow?
        get() = sources.firstOrNull { it.sourceId == selectedSourceId }
    val introExpandable: Boolean get() = TvDetailLogic.introExpandable(intro)
    fun playableEpisode(selectedIndex: Int?): Episode? = episodes.firstOrNull { it.index == selectedIndex } ?: episodes.firstOrNull()
}
sealed interface TvDetailLoadResult {
    data object Loading : TvDetailLoadResult
    data class Failed(val message: String) : TvDetailLoadResult
    data class Ready(val content: TvDetailContent) : TvDetailLoadResult
}
@Immutable data class TvDetailEmpty(val title: String, val hint: String, val actionLabel: String)
object TvDetailCopy {
    const val PAGE = "详情"
    const val LOADING = "正在找这部"
    const val LOAD_FAILED = "没找到这部"
    const val NO_SUBSCRIPTION = "片源暂时连不上"
    const val NO_SOURCE = "暂无可播源"
    const val NO_EPISODES = "暂无可播剧集"
    const val NO_EPISODES_HINT = "当前片源没有可播剧集，可重试或返回"
    const val NO_INTRO = "暂无简介"
    const val NO_RELATED = "暂无相关推荐"
    const val RETRY = "重试"
    const val PLAY = "播放"
    const val EXPAND_INTRO = "展开简介"
    const val COLLAPSE_INTRO = "收起简介"
    const val EPISODES = "选集"
    const val RELATED = "相关推荐"
    const val SELECT_LINE = "换个源"
    const val FAVORITE = "收藏"
    const val FAVORITED = "已收藏"
    const val AD_MARK_HINT = "菜单键：标记/取消有广告源"
    const val EPISODE_ALL = "全部"
    const val SOURCE = "片源"
    const val PARTIAL = "还有 %d 个源在找…"
}
object TvDetailLogic {
    const val INTRO_COLLAPSED_LINES: Int = 3
    const val RELATED_LIMIT: Int = 5
    const val META_SEPARATOR: String = " · "
    const val INTRO_EXPAND_THRESHOLD: Int = 90
    fun mediaTypeLabel(type: MediaType): String = when (type) {
        MediaType.MOVIE -> "电影"
        MediaType.TV -> "剧集"
        MediaType.ANIME -> "动漫"
        MediaType.SHORT -> "短剧"
    }
    fun metaLine(year: Int?, region: String?, mediaType: MediaType, genres: List<String>): String? {
        val parts = buildList {
            year?.takeIf { it > 0 }?.let { add(it.toString()) }
            VodTextSanitizer.clean(region, maxChars = 12)?.let { add(it) }
            add(mediaTypeLabel(mediaType))
            val cleanedGenres = genres.mapNotNull { VodTextSanitizer.clean(it, maxChars = 12) }.distinct().take(3)
            if (cleanedGenres.isNotEmpty()) add(cleanedGenres.joinToString(" / "))
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(META_SEPARATOR)
    }
    fun introText(intro: String?): String = VodTextSanitizer.clean(intro, maxChars = 600) ?: TvDetailCopy.NO_INTRO
    fun introExpandable(intro: String?, collapsedChars: Int = INTRO_EXPAND_THRESHOLD): Boolean {
        val cleaned = VodTextSanitizer.clean(intro, maxChars = 600) ?: return false
        return cleaned.length > collapsedChars
    }
    fun introMaxLines(expanded: Boolean): Int = if (expanded) Int.MAX_VALUE else INTRO_COLLAPSED_LINES
    fun introToggleLabel(expanded: Boolean): String = if (expanded) TvDetailCopy.COLLAPSE_INTRO else TvDetailCopy.EXPAND_INTRO
    fun episodeLabel(episode: Episode): String = VodTextSanitizer.clean(episode.name, maxChars = 16) ?: "第${episode.index}集"
    fun lineLabel(lineName: String?, index: Int, episodeCount: Int): String {
        val name = VodTextSanitizer.clean(lineName, maxChars = 16) ?: "线路$index"
        return "$name$META_SEPARATOR${episodeCountLine(episodeCount)}"
    }
    fun episodeCountLine(count: Int): String = "共 $count 集"
    fun sourceLine(content: TvDetailContent): String {
        val source = content.selectedSource ?: return TvDetailCopy.NO_SOURCE
        return buildString {
            append(source.label)
            if (source.hasAd) append(" · 有广告")
            append(META_SEPARATOR)
            append(episodeCountLine(content.episodes.size))
        }
    }
    fun partialNotice(partial: Int): String? = partial.takeIf { it > 0 }?.let { TvDetailCopy.PARTIAL.format(it) }
    fun emptyFor(load: TvDetailLoadResult): TvDetailEmpty? = when (load) {
        TvDetailLoadResult.Loading -> null
        is TvDetailLoadResult.Failed -> TvDetailEmpty(
            title = TvDetailCopy.LOAD_FAILED,
            hint = load.message.ifBlank { TvDetailCopy.NO_SOURCE },
            actionLabel = TvDetailCopy.RETRY,)
        is TvDetailLoadResult.Ready -> {
            if (load.content.hasEpisodes) {
                null
            } else {
                TvDetailEmpty(
                    title = TvDetailCopy.NO_EPISODES,
                    hint = if (load.content.sources.isEmpty()) {
                        TvDetailCopy.NO_SOURCE
                    } else { TvDetailCopy.NO_EPISODES_HINT },
                    actionLabel = TvDetailCopy.RETRY,)
            }
        }
    }
}
object TvDetailFocusPath {
    const val ACTION_ROW: Int = 0
    const val RETRY_ROW: Int = 0
    const val ACTION_LINE_INDEX: Int = 2
    fun lineActionIndex(introExpandable: Boolean): Int = if (introExpandable) ACTION_LINE_INDEX else ACTION_LINE_INDEX - 1
    fun actionCount(introExpandable: Boolean): Int = if (introExpandable) 3 else 2
    fun actionCount(introExpandable: Boolean, multiLine: Boolean): Int = actionCount(introExpandable) + if (multiLine) 1 else 0
    fun favoriteActionIndex(introExpandable: Boolean, multiLine: Boolean = false): Int = actionCount(introExpandable, multiLine) - 1
    fun episodeRows(episodeCount: Int, columns: Int): List<Int> {
        val cols = columns.coerceAtLeast(1)
        if (episodeCount <= 0) return emptyList()
        return List((episodeCount + cols - 1) / cols) { row -> minOf(cols, episodeCount - row * cols)
        }
    }
    fun showEpisodes(content: TvDetailContent): Boolean =
        content.hasEpisodes && !(content.mediaType == com.fanqie.media.vod.MediaType.MOVIE && content.episodes.size == 1)
    fun episodeAllRow(load: TvDetailLoadResult, columns: Int): Int? {
        val content = (load as? TvDetailLoadResult.Ready)?.content ?: return null
        if (!showEpisodes(content)) return null
        return 1 + episodeRows(content.episodes.size, columns).size
    }
    fun relatedSize(relatedCount: Int): Int = minOf(relatedCount, TvDetailLogic.RELATED_LIMIT)
    fun rows(load: TvDetailLoadResult, columns: Int): List<Int> = when (load) {
        TvDetailLoadResult.Loading -> emptyList()
        is TvDetailLoadResult.Failed -> listOf(1)
        is TvDetailLoadResult.Ready -> {
            val content = load.content
            val episodeRows = episodeRows(content.episodes.size, columns)
            if (episodeRows.isEmpty()) {
                listOf(1)
            } else {
                buildList {
                    add(actionCount(content.introExpandable, TvDetailSwitchLogic.canSwitch(content)))
                    if (showEpisodes(content)) {
                        addAll(episodeRows)
                        add(1)
                    }
                    val related = relatedSize(content.related.size)
                    if (related > 0) add(related)
                }
            }
        }
    }
    fun hasActions(load: TvDetailLoadResult): Boolean = load is TvDetailLoadResult.Ready && load.content.hasEpisodes
    fun isRetryRow(load: TvDetailLoadResult, row: Int): Boolean = row == RETRY_ROW && when (load) {
            TvDetailLoadResult.Loading -> false
            is TvDetailLoadResult.Failed -> true
            is TvDetailLoadResult.Ready -> !load.content.hasEpisodes
        }
    fun episodeRowCount(load: TvDetailLoadResult, columns: Int): Int = ((load as? TvDetailLoadResult.Ready)?.let {
            episodeRows(it.content.episodes.size, columns).size
        } ?: 0)
    fun episodeIndexAt(load: TvDetailLoadResult, row: Int, column: Int, columns: Int): Int? {
        val content = (load as? TvDetailLoadResult.Ready)?.content ?: return null
        if (!showEpisodes(content) || row < 1) return null
        val rows = episodeRows(content.episodes.size, columns)
        val localRow = row - 1
        if (localRow !in rows.indices) return null
        if (column !in 0 until rows[localRow]) return null
        return localRow * columns.coerceAtLeast(1) + column
    }
    fun relatedRow(load: TvDetailLoadResult, columns: Int): Int? {
        val content = (load as? TvDetailLoadResult.Ready)?.content ?: return null
        if (!content.hasEpisodes) return null
        if (relatedSize(content.related.size) <= 0) return null
        if (!showEpisodes(content)) return 1
        return 2 + episodeRowCount(load, columns)
    }
    fun relatedIndexAt(load: TvDetailLoadResult, row: Int, column: Int, columns: Int): Int? {
        if (relatedRow(load, columns) != row) return null
        val content = (load as? TvDetailLoadResult.Ready)?.content ?: return null
        if (column !in 0 until relatedSize(content.related.size)) return null
        return column
    }
    fun flatIndex(rows: List<Int>, row: Int, column: Int): Int {
        if (row !in rows.indices) return -1
        val size = rows[row]
        if (size <= 0 || column !in 0 until size) return -1
        var offset = 0
        for (index in 0 until row) offset += rows[index]
        return offset + column
    }
    fun pageItemForRow(load: TvDetailLoadResult, row: Int, columns: Int): Int {
        val rows = rows(load, columns)
        if (rows.isEmpty()) return 0
        if (!hasActions(load)) return 1
        if (row <= 0) return 0
        if (episodeAllRow(load, columns) == null) return 1
        val episodeRows = episodeRowCount(load, columns)
        if (row <= episodeRows) return 1 + row
        if (row == episodeAllRow(load, columns)) return 2 + episodeRows
        return 3 + episodeRows
    }
}
sealed interface TvDetailSwitchTarget {
    data class Source(val sourceId: String) : TvDetailSwitchTarget
    data class Line(val lineIndex: Int) : TvDetailSwitchTarget
}
object TvDetailSwitchLogic {
    fun canSwitch(content: TvDetailContent?): Boolean = content != null && targets(content).isNotEmpty()
    fun targets(content: TvDetailContent): List<TvDetailSwitchTarget> = buildList {
        if (content.sources.size > 1) {
            content.sources.sortedBy { if (it.hasAd) 1 else 0 }.forEach { source -> val lines = content.sourceLines[source.sourceId]
                    ?: if (source.sourceId == content.selectedSourceId) content.lines else emptyList()
                if (lines.any { it.episodes.isNotEmpty() }) { add(TvDetailSwitchTarget.Source(source.sourceId)) }
            }
        }
        if (content.lines.size > 1) {
            content.lines.forEachIndexed { index, _ -> add(TvDetailSwitchTarget.Line(index))
            }
        }
    }
    fun initialIndex(content: TvDetailContent, targets: List<TvDetailSwitchTarget>): Int {
        if (targets.isEmpty()) return 0
        val sourceIndex = targets.indexOfFirst { it is TvDetailSwitchTarget.Source && it.sourceId == content.selectedSourceId }
        if (sourceIndex >= 0) return sourceIndex
        val lineIndex = targets.indexOfFirst { it is TvDetailSwitchTarget.Line && it.lineIndex == content.selectedLineIndex }
        return lineIndex.coerceAtLeast(0)
    }
    fun apply(content: TvDetailContent, target: TvDetailSwitchTarget): TvDetailContent? {
        return when (target) {
            is TvDetailSwitchTarget.Source -> {
                val lines = content.sourceLines[target.sourceId] ?: content.lines.takeIf { target.sourceId == content.selectedSourceId } ?: return null
                val playable = lines.indexOfFirst { it.episodes.isNotEmpty() }
                if (playable < 0) return null
                content.copy(selectedSourceId = target.sourceId, lines = lines, selectedLineIndex = playable, episodes = lines[playable].episodes)
            }
            is TvDetailSwitchTarget.Line -> {
                val line = content.lines.getOrNull(target.lineIndex) ?: return null
                if (line.episodes.isEmpty()) return null
                content.copy(selectedLineIndex = target.lineIndex, episodes = line.episodes)
            }
        }
    }
}
fun MediaSummary.toTvDetailRequest(): TvDetailRequest = TvDetailRequest(
    stableKey = stableKey, title = title, mediaType = mediaType, year = year, region = region, genres = genres, cover = cover, rating = rating,
    remarks = remarks)
