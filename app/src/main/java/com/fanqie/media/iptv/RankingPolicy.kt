package com.fanqie.media.iptv
import com.fanqie.media.core.CoreConstants
fun interface NowClock { fun nowMs(): Long }
object RankingPolicy {
    fun needsRefresh(lastScanAt: Long, nowMs: Long, intervalMs: Long = CoreConstants.RANK_REFRESH_INTERVAL_MS): Boolean {
        if (lastScanAt <= 0L) return true
        if (nowMs < lastScanAt) return true
        return nowMs - lastScanAt >= intervalMs
    }
    fun ageMs(lastScanAt: Long, nowMs: Long): Long = if (lastScanAt <= 0L) 0L else (nowMs - lastScanAt).coerceAtLeast(0L)
    fun needsProbe(measuredAt: Long, nowMs: Long, ttlMs: Long = CoreConstants.RANK_PROBE_TTL_MS): Boolean {
        if (measuredAt <= 0L) return true
        if (nowMs < measuredAt) return true
        return nowMs - measuredAt >= ttlMs
    }
    fun isFresh(measuredAt: Long, nowMs: Long, ttlMs: Long = CoreConstants.RANK_PROBE_TTL_MS): Boolean = !needsProbe(measuredAt, nowMs, ttlMs)
    fun policyLine(lastScanAt: Long, nowMs: Long): String {
        val refresh = needsRefresh(lastScanAt, nowMs)
        return "RANK_POLICY last_scan_at=$lastScanAt age_ms=${ageMs(lastScanAt, nowMs)} " + "interval_ms=${CoreConstants.RANK_REFRESH_INTERVAL_MS} refresh=$refresh"
    }
}
