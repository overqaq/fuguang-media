package com.fanqie.media.vod
object VodPlayUrlParser {
    const val LINE_SEPARATOR = "$$$"
    const val EPISODE_SEPARATOR = "#"
    const val URL_SEPARATOR = '$'
    data class Result(val lines: List<Line>, val lineMismatch: Int)
    fun parse(
        playFrom: String?,
        playUrl: String?,
        sourceId: String,
        episodeKey: (Int) -> String = { "" },
    ): Result {
        if (playUrl.isNullOrBlank()) return Result(emptyList(), 0)
        val urlParts = playUrl.split(LINE_SEPARATOR)
        val fromParts = if (playFrom.isNullOrBlank()) {
            List(urlParts.size) { "" }
        } else { playFrom.split(LINE_SEPARATOR) }
        val lineCount = minOf(fromParts.size, urlParts.size)
        val mismatch = if (playFrom.isNullOrBlank()) 0 else kotlin.math.abs(fromParts.size - urlParts.size)
        val lines = (0 until lineCount).map { lineIndex ->
            val lineName = fromParts[lineIndex].trim().ifBlank { "线路${lineIndex + 1}" }
            val ref = LineRef(sourceId, lineName)
            val episodes = mutableListOf<Episode>()
            var skipped = 0
            for (segment in urlParts[lineIndex].split(EPISODE_SEPARATOR)) {
                val separator = segment.indexOf(URL_SEPARATOR)
                if (separator < 0) { skipped += 1; continue }
                val rawName = segment.substring(0, separator).trim()
                val rawUrl = segment.substring(separator + 1).trim()
                if (rawUrl.isBlank()) { skipped += 1; continue }
                val index = episodes.size + 1
                val name = rawName.ifBlank { "第${index}集" }
                episodes += Episode(stableKey = episodeKey(index), index = index, name = name, playUrl = rawUrl, lineRef = ref)
            }
            Line(sourceId = sourceId, lineName = lineName, episodes = episodes, skippedSegments = skipped)
        }
        return Result(lines = lines, lineMismatch = mismatch)
    }
}
