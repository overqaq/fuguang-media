package com.fanqie.media.iptv
import com.fanqie.media.core.ColdStartConfig
data class RapidSwitchEvent(val rapid: Boolean, val gapMs: Long)
class RapidSwitchTracker(enabled: Boolean = false, windowMs: Long = ColdStartConfig.RAPID_SWITCH_WINDOW_MS) {
    var enabled: Boolean = enabled
        private set
    var windowMs: Long = windowMs.coerceAtLeast(1L)
        private set
    private var lastSwitchAtMs: Long? = null
    fun configure(enabled: Boolean, windowMs: Long) {
        val toggled = this.enabled != enabled
        this.enabled = enabled
        this.windowMs = windowMs.coerceAtLeast(1L)
        if (!enabled || toggled) lastSwitchAtMs = null
    }
    fun onUserSwitch(nowElapsedMs: Long): RapidSwitchEvent {
        val previous = lastSwitchAtMs
        lastSwitchAtMs = nowElapsedMs
        if (!enabled || previous == null || nowElapsedMs < previous) { return RapidSwitchEvent(rapid = false, gapMs = -1L) }
        val gap = nowElapsedMs - previous
        return RapidSwitchEvent(rapid = gap <= windowMs, gapMs = gap)
    }
    fun reset() { lastSwitchAtMs = null }
}
