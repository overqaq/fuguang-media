package com.fanqie.media.vod
data class PlaySourceCandidate(
    val id: String, val name: String, val priority: Int = 0, val enabled: Boolean, val breakerOpen: Boolean, val healthScore: Double,
    val healthMeasured: Boolean = true, val startsOk: Int = 0, val mediaLatencyMs: Long = Long.MAX_VALUE)
object VodPlayPlanner {
    fun rankSources(candidates: List<PlaySourceCandidate>): List<PlaySourceCandidate> = candidates.filter {
                VodSourceOrder.passesGate(enabled = it.enabled, breakerOpen = it.breakerOpen, healthScore = it.healthScore, healthMeasured = it.healthMeasured)
            }.sortedWith(
                compareBy<PlaySourceCandidate> { it.mediaLatencyMs }.thenByDescending { it.startsOk }.thenBy { it.id },)
    fun pickDetail(pages: List<VodDetailPage>, summary: MediaSummary): VodDetailPage? = pages.firstOrNull { it.detail.summary.stableKey == summary.stableKey }
            ?: pages.firstOrNull {
                it.detail.summary.mergeKey == summary.mergeKey && (summary.year == null || it.detail.summary.year == summary.year)
            } ?: pages.firstOrNull { it.detail.summary.title == summary.title } ?: pages.firstOrNull {
                looseTitle(it.detail.summary.title) == looseTitle(summary.title) &&
                    (summary.year == null || it.detail.summary.year == null || it.detail.summary.year == summary.year)
            }
    fun looseTitle(title: String): String = title.filter { it.isLetterOrDigit() }.lowercase()
    fun pickLine(lines: List<Line>): Line? {
        val playable = lines.filter { it.episodes.isNotEmpty() }
        return playable.firstOrNull { line -> line.episodes.any { isDirectMedia(it.playUrl) } } ?: playable.firstOrNull()
    }
    fun pickEpisode(mediaType: MediaType, episodes: List<Episode>, rememberedIndex: Int?): Episode? {
        if (episodes.isEmpty()) return null
        if (mediaType == MediaType.MOVIE) return episodes.first()
        val remembered = rememberedIndex?.let { index ->
            episodes.firstOrNull { it.index == index }
        }
        return remembered ?: episodes.first()
    }
    fun searchKeywords(summary: MediaSummary): List<String> {
        val raw = summary.title.trim()
        val withoutYear = raw.replace(TRAILING_YEAR, "").trim()
        val normalized = summary.mergeKey.substringBeforeLast(':').trim()
        return listOf(withoutYear, normalized, raw).filter { it.isNotBlank() }.distinct()
    }
    fun searchKeyword(summary: MediaSummary): String = searchKeywords(summary).first()
    fun isDirectMedia(url: String): Boolean {
        val lower = url.lowercase()
        val path = lower.substringBefore('?')
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".ts") || path.contains("/index.m3u8")
    }
    private val TRAILING_YEAR = Regex("[\\s:：·\\-—_]+(?:19|20)\\d{2}$")
}
