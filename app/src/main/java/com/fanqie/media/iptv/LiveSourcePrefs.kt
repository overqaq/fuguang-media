package com.fanqie.media.iptv
import android.content.Context
class LiveSourcePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun manualUrl(channelId: String): String? = synchronized(LOCK) {
        prefs.getString(KEY_PREFIX + channelId, null)?.takeIf { it.isNotBlank() }
    }
    fun setManualUrl(channelId: String, url: String?) = synchronized(LOCK) {
        val editor = prefs.edit()
        if (url.isNullOrBlank()) {
            editor.remove(KEY_PREFIX + channelId)
        } else { editor.putString(KEY_PREFIX + channelId, url) }
        editor.apply()
    }
    fun all(): Map<String, String> = synchronized(LOCK) {
        prefs.all.entries.mapNotNull { (key, value) ->
            if (key.startsWith(KEY_PREFIX) && value is String && value.isNotBlank()) {
                key.removePrefix(KEY_PREFIX) to value
            } else { null }
        }.toMap()
    }
    private companion object {
        private val LOCK = Any()
        const val NAME = "live_source_prefs"
        const val KEY_PREFIX = "manual_"
    }
}
