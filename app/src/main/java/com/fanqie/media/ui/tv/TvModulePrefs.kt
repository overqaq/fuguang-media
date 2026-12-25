package com.fanqie.media.ui.tv
import android.content.Context
class TvModulePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun enabled(): Set<TvRailDestination> = synchronized(LOCK) {
        val off = disabled()
        TvModulePlan.CONTENTS.filterNot { it.name in off }.toSet() + TvModulePlan.SETTINGS
    }
    fun setEnabled(dest: TvRailDestination, enabled: Boolean) = synchronized(LOCK) {
        if (dest !in TvModulePlan.CONTENTS) return@synchronized
        val next = disabled().toMutableSet()
        if (enabled) next.remove(dest.name) else next.add(dest.name)
        prefs.edit().putStringSet(KEY_DISABLED, next).apply()
    }
    fun order(): List<TvRailDestination> = synchronized(LOCK) {
        val saved = prefs.getString(KEY_ORDER, null)?.split(',')?.mapNotNull { name -> TvModulePlan.CONTENTS.firstOrNull { it.name == name } }.orEmpty()
        val rest = TvModulePlan.CONTENTS.filterNot { it in saved }
        saved + rest
    }
    fun setOrder(order: List<TvRailDestination>) = synchronized(LOCK) {
        prefs.edit().putString(KEY_ORDER, order.joinToString(",") { it.name }).apply()
    }
    fun entry(): TvRailDestination? = synchronized(LOCK) {
        prefs.getString(KEY_ENTRY, null)?.let { name ->
            TvModulePlan.CONTENTS.firstOrNull { it.name == name }
        }
    }
    fun setEntry(dest: TvRailDestination?) = synchronized(LOCK) {
        prefs.edit().apply {
            if (dest == null) remove(KEY_ENTRY) else putString(KEY_ENTRY, dest.name)
        }.apply()
    }
    private fun disabled(): Set<String> = prefs.getStringSet(KEY_DISABLED, emptySet())?.toSet() ?: emptySet()
    companion object {
        private val LOCK = Any()
        private const val NAME = "tv_modules"
        private const val KEY_DISABLED = "disabled_dests"
        private const val KEY_ORDER = "rail_order"
        private const val KEY_ENTRY = "entry_dest"
    }
}
