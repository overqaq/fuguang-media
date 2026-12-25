package com.fanqie.media.vod
import android.content.Context
object VodSearchHistory {
    const val LIMIT: Int = 8
    const val QUERY_MAX_CHARS: Int = 40
    val DEFAULT_HOT: List<String> = listOf("狂飙", "繁花", "庆余年")
    fun normalizeQuery(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(QUERY_MAX_CHARS)
    fun remember(history: List<String>, raw: String, limit: Int = LIMIT): List<String> {
        val trimmed = normalizeQuery(raw)
        if (trimmed.isEmpty()) {
            return history.map(::normalizeQuery).filter { it.isNotEmpty() }.distinct().take(limit)
        }
        val next = listOf(trimmed) + history.map(::normalizeQuery).filter { it.isNotEmpty() && it != trimmed }
        return next.distinct().take(limit.coerceAtLeast(0))
    }
    fun fromText(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return text.lineSequence().map(::normalizeQuery).filter { it.isNotEmpty() }.distinct().take(LIMIT).toList()
    }
    fun toText(history: List<String>): String = history.map(::normalizeQuery).filter { it.isNotEmpty() }.distinct().take(LIMIT).joinToString("\n")
}
class VodSearchHistoryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    fun load(): List<String> = runCatching { VodSearchHistory.fromText(prefs.getString(KEY_HISTORY, null)) }.getOrDefault(emptyList())
    fun add(raw: String): List<String> {
        val next = VodSearchHistory.remember(load(), raw)
        runCatching { prefs.edit().putString(KEY_HISTORY, VodSearchHistory.toText(next)).apply() }
        return next
    }
    fun clear(): List<String> {
        runCatching { prefs.edit().remove(KEY_HISTORY).apply() }
        return emptyList()
    }
    private companion object { const val PREFS_NAME = "vod_search_history"; const val KEY_HISTORY = "history" }
}
