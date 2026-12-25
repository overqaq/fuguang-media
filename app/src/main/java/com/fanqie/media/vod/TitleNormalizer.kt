package com.fanqie.media.vod
import com.fanqie.media.core.ChannelNormalizer
import java.security.MessageDigest
data class TitleInfo(val title: String, val year: Int?, val mergeKey: String, val stableKey: String)
data class TitleEntry(val name: String, val marker: String)
data class TitleMergeStats(val input: Int, val groups: Int, val dedup: Int) {
    fun line(): String = "MERGE input=$input groups=$groups dedup=$dedup"
}
object TitleNormalizer {
    private val yearSuffix = Regex("(?:19|20)\\d{2}$")
    private val seasonSuffix = Regex("(?:第[一二三四五六七八九十百零〇两\\d]+季|season\\d+|s\\d{1,2})$", RegexOption.IGNORE_CASE)
    fun normalize(raw: String): String {
        var text = ChannelNormalizer.normalize(raw)
        while (true) {
            val next = seasonSuffix.replace(text, "")
            if (next == text) break
            text = next
        }
        return text.trim()
    }
    fun parse(rawTitle: String, yearHint: String? = null, category: String = "movie"): TitleInfo {
        var title = normalize(rawTitle).ifBlank { rawTitle.trim().lowercase() }
        var year = fourDigitYear(yearHint)
        var changed = true
        while (changed) {
            changed = false
            val season = seasonSuffix.find(title)
            if (season != null && season.range.first > 0) {
                title = title.substring(0, season.range.first)
                changed = true
                continue
            }
            val yearMatch = yearSuffix.find(title)
            if (yearMatch != null) {
                val stripped = title.substring(0, yearMatch.range.first)
                if (stripped.isNotBlank()) {
                    if (year == null) year = yearMatch.value.toInt()
                    title = stripped
                    changed = true
                }
            }
        }
        if (title.isBlank()) title = "untitled"
        val mergeKey = "$title:${year ?: ""}"
        return TitleInfo(title = title, year = year, mergeKey = mergeKey, stableKey = stableKey(category, title, year))
    }
    fun stableKey(category: String, title: String, year: Int?): String = sha1("$category|$title|${year ?: ""}").take(12)
    fun episodeKey(category: String, title: String, year: Int?, index: Int): String = sha1("$category|$title|${year ?: ""}|$index").take(12)
    fun merge(entries: List<TitleEntry>): TitleMergeStats {
        val pairs = entries.map { parse(it.name).mergeKey to it.marker }
        return TitleMergeStats(
            input = entries.size,
            groups = pairs.map { it.first }.toSet().size,
            dedup = pairs.distinct().size,)
    }
    private fun fourDigitYear(hint: String?): Int? {
        val text = hint?.trim().orEmpty()
        return if (Regex("\\d{4}").matches(text)) text.toInt() else null
    }
    private fun sha1(value: String): String = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
