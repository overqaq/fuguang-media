package com.fanqie.media.ui.phone
import android.content.Context
class ModulePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun enabled(): Set<FanqieTab> = synchronized(LOCK) {
        val off = disabled()
        ModulePlan.MODULES.filterNot { it.name in off }.toSet() + FanqieTab.PROFILE
    }
    fun setEnabled(tab: FanqieTab, enabled: Boolean) = synchronized(LOCK) {
        if (tab !in ModulePlan.MODULES) return@synchronized
        val next = disabled().toMutableSet()
        if (enabled) next.remove(tab.name) else next.add(tab.name)
        prefs.edit().putStringSet(KEY_DISABLED, next).apply()
    }
    fun entry(): FanqieTab? = synchronized(LOCK) {
        prefs.getString(KEY_ENTRY, null)?.let { name ->
            ModulePlan.MODULES.firstOrNull { it.name == name }
        }
    }
    fun setEntry(tab: FanqieTab?) = synchronized(LOCK) {
        prefs.edit().apply {
            if (tab == null) remove(KEY_ENTRY) else putString(KEY_ENTRY, tab.name)
        }.apply()
    }
    private fun disabled(): Set<String> = prefs.getStringSet(KEY_DISABLED, emptySet())?.toSet() ?: emptySet()
    companion object {
        private val LOCK = Any()
        private const val NAME = "modules"
        private const val KEY_DISABLED = "disabled_tabs"
        private const val KEY_ENTRY = "entry_tab"
    }
}
