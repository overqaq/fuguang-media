package com.fanqie.media.ui.tv
import com.fanqie.media.vod.Episode
data class TvPlayTrack(val sourceId: String, val sourceLabel: String, val lineIndex: Int, val lineName: String?, val episodes: List<Episode>)
object TvPlaySourcePlan {
    fun tracks(content: TvDetailContent): List<TvPlayTrack> {
        val out = mutableListOf<TvPlayTrack>()
        if (content.sources.isNotEmpty()) {
            content.sources.forEach { source -> val lines = content.sourceLines[source.sourceId]
                    ?: if (source.sourceId == content.selectedSourceId) content.lines else emptyList()
                lines.forEachIndexed { index, line ->
                    if (line.episodes.isNotEmpty()) {
                        out += TvPlayTrack(sourceId = source.sourceId, sourceLabel = source.label, lineIndex = index, lineName = line.lineName, episodes = line.episodes)
                    }
                }
            }
            if (out.isEmpty() && content.episodes.isNotEmpty()) {
                out += TvPlayTrack(
                    sourceId = content.selectedSourceId.orEmpty(), sourceLabel = content.selectedSource?.label.orEmpty(),
                    lineIndex = content.selectedLineIndex, lineName = content.lines.getOrNull(content.selectedLineIndex)?.lineName,
                    episodes = content.episodes)
            }
            return out
        }
        val lines = content.lines.filter { it.episodes.isNotEmpty() }
        if (lines.isNotEmpty()) {
            content.lines.forEachIndexed { index, line ->
                if (line.episodes.isNotEmpty()) {
                    out += TvPlayTrack(
                        sourceId = content.selectedSourceId.orEmpty(), sourceLabel = content.selectedSource?.label.orEmpty(), lineIndex = index,
                        lineName = line.lineName, episodes = line.episodes)
                }
            }
            return out
        }
        if (content.episodes.isNotEmpty()) {
            out += TvPlayTrack(
                sourceId = content.selectedSourceId.orEmpty(), sourceLabel = content.selectedSource?.label.orEmpty(),
                lineIndex = content.selectedLineIndex, lineName = content.lines.getOrNull(content.selectedLineIndex)?.lineName,
                episodes = content.episodes)
        }
        return out
    }
    fun currentIndex(tracks: List<TvPlayTrack>, content: TvDetailContent): Int {
        val exact = tracks.indexOfFirst {
            it.sourceId == content.selectedSourceId.orEmpty() && it.lineIndex == content.selectedLineIndex && it.episodes == content.episodes
        }
        if (exact >= 0) return exact
        val bySourceLine = tracks.indexOfFirst { it.sourceId == content.selectedSourceId.orEmpty() && it.lineIndex == content.selectedLineIndex }
        if (bySourceLine >= 0) return bySourceLine
        val bySource = tracks.indexOfFirst { it.sourceId == content.selectedSourceId.orEmpty() }
        if (bySource >= 0) return bySource
        return tracks.indexOfFirst { it.episodes == content.episodes }.coerceAtLeast(0)
    }
    fun next(content: TvDetailContent, tracks: List<TvPlayTrack>): TvPlayTrack? {
        if (tracks.size <= 1) return null
        val current = currentIndex(tracks, content)
        return tracks[(current + 1) % tracks.size]
    }
    fun apply(content: TvDetailContent, track: TvPlayTrack): TvDetailContent {
        val lines = content.sourceLines[track.sourceId]
            ?: content.lines.takeIf { track.sourceId.isNotEmpty() && track.sourceId == content.selectedSourceId } ?: content.lines
        return content.copy(
            selectedSourceId = track.sourceId.takeIf { it.isNotEmpty() } ?: content.selectedSourceId,
            lines = lines,
            selectedLineIndex = track.lineIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0)),
            episodes = track.episodes,)
    }
    fun episodeFor(track: TvPlayTrack, episodeIndex: Int): Episode? = track.episodes.firstOrNull { it.index == episodeIndex } ?: track.episodes.firstOrNull()
}
