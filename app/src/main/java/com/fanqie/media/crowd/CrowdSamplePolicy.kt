package com.fanqie.media.crowd
object CrowdSamplePolicy {
    const val FAILURE_PENALTY_MS = 8_000L
    const val MIN_LATENCY_MS = 1L
    const val MAX_LATENCY_MS = 60_000L
    fun latencyFor(ok: Boolean, measuredMs: Long): Long {
        val measured = measuredMs.coerceIn(MIN_LATENCY_MS, MAX_LATENCY_MS)
        return if (ok) measured else maxOf(measured, FAILURE_PENALTY_MS)
    }
}
