package com.fanqie.media.core
import android.content.Context
import android.provider.Settings
import com.fanqie.media.BuildConfig
object ColdStartConfig {
    const val LAZY_VOD_SETTING = "fanqie_cold_start_lazy_vod"
    const val RAPID_SWITCH_AGGRESSIVE_SETTING = "fanqie_rapid_switch_aggressive"
    const val RAPID_SWITCH_WINDOW_SETTING = "fanqie_rapid_switch_window_ms"
    const val RAPID_SWITCH_PARALLEL_SETTING = "fanqie_rapid_switch_parallel"
    const val RAPID_SWITCH_WINDOW_MS = 1_500L
    const val RAPID_RANK1_TIMEOUT_MS = 3_000L
    const val RAPID_RANK2_GRACE_MS = 3_000L
    data class Decision(
        val lazyVod: Boolean, val rapidSwitchAggressive: Boolean, val rapidSwitchWindowMs: Long, val rapidSwitchParallel: Boolean, val source: String,
        val rapidSwitchSource: String)
    fun decision(context: Context): Decision {
        val raw = if (BuildConfig.DEBUG) readSetting(context, LAZY_VOD_SETTING) else null
        val override = parseLazyVodOrNull(raw)
        val rapidRaw = if (BuildConfig.DEBUG) readSetting(context, RAPID_SWITCH_AGGRESSIVE_SETTING) else null
        val rapidOverride = parseLazyVodOrNull(rapidRaw)
        val windowRaw = if (BuildConfig.DEBUG) readSetting(context, RAPID_SWITCH_WINDOW_SETTING) else null
        val windowOverride = parseWindowMsOrNull(windowRaw)
        val parallelRaw = if (BuildConfig.DEBUG) readSetting(context, RAPID_SWITCH_PARALLEL_SETTING) else null
        val parallelOverride = parseLazyVodOrNull(parallelRaw)
        return Decision(
            lazyVod = override ?: BuildConfig.COLD_START_LAZY_VOD,
            rapidSwitchAggressive = rapidOverride ?: BuildConfig.RAPID_SWITCH_AGGRESSIVE,
            rapidSwitchWindowMs = windowOverride ?: RAPID_SWITCH_WINDOW_MS,
            rapidSwitchParallel = parallelOverride ?: true,
            source = when {
                !BuildConfig.DEBUG -> "build_default"
                override == null -> "build_default"
                else -> "debug_setting:$raw"
            },
            rapidSwitchSource = when {
                !BuildConfig.DEBUG -> "build_default"
                rapidOverride == null -> "build_default"
                else -> "debug_setting:$rapidRaw"
            },)
    }
    fun parseLazyVod(raw: String?, fallback: Boolean): Boolean = parseLazyVodOrNull(raw) ?: fallback
    fun parseLazyVodOrNull(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        null, "" -> null
        "1", "true", "on", "yes" -> true
        "0", "false", "off", "no" -> false
        else -> null
    }
    fun parseWindowMsOrNull(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0L }
    private fun readSetting(context: Context, key: String): String? = runCatching {
        Settings.Global.getString(context.contentResolver, key)
    }.getOrNull()
}
