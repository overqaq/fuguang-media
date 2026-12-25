package com.fanqie.media.vod
import android.content.Context
class VodAdPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun hasAd(sourceName: String, serverValue: Boolean? = null): Boolean = synchronized(LOCK) {
        val key = key(sourceName)
        val marked = if (prefs.contains(key)) prefs.getBoolean(key, true) else null
        VodSourceAds.hasAd(sourceName, marked ?: serverValue)
    }
    fun isKnown(sourceName: String, serverValue: Boolean? = null): Boolean = synchronized(LOCK) {
        prefs.contains(key(sourceName)) || serverValue != null || VodSourceAds.known(sourceName)
    }
    fun setHasAd(sourceName: String, hasAd: Boolean) = synchronized(LOCK) { prefs.edit().putBoolean(key(sourceName), hasAd).apply() }
    fun isMarked(sourceName: String): Boolean = synchronized(LOCK) { prefs.contains(key(sourceName)) }
    fun clearMark(sourceName: String) = synchronized(LOCK) { prefs.edit().remove(key(sourceName)).apply() }
    private fun key(name: String) = "ad::${name.trim()}"
    private companion object { val LOCK = Any(); const val NAME = "vod_line_ads" }
}
object VodSourceAds {
    val CLEAN_KEYS = listOf("百度", "极速", "魔都", "西瓜")
    val AD_KEYS = listOf("金鹰", "红牛")
    fun hasAd(sourceName: String, marked: Boolean? = null): Boolean {
        marked?.let { return it }
        val name = sourceName.trim()
        if (CLEAN_KEYS.any { name.contains(it) }) return false
        return true
    }
    fun known(sourceName: String, marked: Boolean = false): Boolean {
        if (marked) return true
        val name = sourceName.trim()
        return (CLEAN_KEYS + AD_KEYS).any { name.contains(it) }
    }
}
object VodDetailOrderCache {
    private const val TTL_MS = 30L * 60L * 1_000L
    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    private data class Entry(val ids: List<String>, val at: Long)
    fun orderOf(stableKey: String?): List<String>? {
        if (stableKey.isNullOrBlank()) return null
        val entry = entries[stableKey] ?: return null
        if (System.currentTimeMillis() - entry.at > TTL_MS) { entries.remove(stableKey); return null }
        return entry.ids
    }
    fun put(stableKey: String?, ids: List<String>) {
        if (stableKey.isNullOrBlank()) return
        entries[stableKey] = Entry(ids.toList(), System.currentTimeMillis())
    }
    fun clear() = entries.clear()
}
