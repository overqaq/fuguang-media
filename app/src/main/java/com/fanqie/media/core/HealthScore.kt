package com.fanqie.media.core
object HealthScore {
    fun latencyScore(p95Ms: Long): Double {
        val raw = 1.0 - (p95Ms.toDouble() - CoreConstants.LATENCY_SCORE_BASE_MS) /
            CoreConstants.LATENCY_SCORE_SPAN_MS
        return raw.coerceIn(0.0, 1.0)
    }
    fun compute(hitRate: Double, p95Ms: Long, successRate24h: Double): Double = CoreConstants.HEALTH_HIT_RATE_WEIGHT * hitRate.coerceIn(0.0, 1.0) +
            CoreConstants.HEALTH_LATENCY_WEIGHT * latencyScore(p95Ms) + CoreConstants.HEALTH_SUCCESS_RATE_WEIGHT * successRate24h.coerceIn(0.0, 1.0)
    fun rankScore(healthScore: Double, priorityWeight: Double): Double = healthScore * priorityWeight
}
