package com.fanqie.media.vod
import android.content.Context
class VodSourcePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun isEnabled(sourceId: String): Boolean = synchronized(LOCK) { sourceId !in disabled() }
    fun setEnabled(sourceId: String, enabled: Boolean) = synchronized(LOCK) {
        val next = disabled().toMutableSet()
        if (enabled) next.remove(sourceId) else next.add(sourceId)
        prefs.edit().putStringSet(KEY_DISABLED, next).apply()
    }
    fun disabledIds(): Set<String> = synchronized(LOCK) { disabled() }
    private fun disabled(): Set<String> = prefs.getStringSet(KEY_DISABLED, emptySet())?.toSet() ?: emptySet()
    companion object {
        private val LOCK = Any()
        private const val NAME = "vod_sources"
        private const val KEY_DISABLED = "disabled_ids"
    }
}
