package com.fanqie.media.core
object CoreConstants {
    const val FAILURE_THRESHOLD = 3
    const val COOLDOWN_MILLIS = 600_000L
    const val HALF_OPEN_PROBES = 1
    const val HEALTH_HIT_RATE_WEIGHT = 0.5
    const val HEALTH_LATENCY_WEIGHT = 0.3
    const val HEALTH_SUCCESS_RATE_WEIGHT = 0.2
    const val LATENCY_SCORE_BASE_MS = 500.0
    const val LATENCY_SCORE_SPAN_MS = 4_500.0
    const val HEALTH_FORMULA = "0.5*hit_rate + 0.3*latency_score + 0.2*success_rate_24h"
    const val ADDRESS_RACE_CONCURRENCY = 3
    const val ADDRESS_RACE_TARGET_TIMEOUT_MS = 15_000L
    const val ADDRESS_RACE_TOTAL_TIMEOUT_MS = 30_000L
    const val STREAM_PROBE_CONCURRENCY = 3
    const val STREAM_PROBE_TARGET_TIMEOUT_MS = 3_000L
    const val STREAM_PROBE_TOTAL_TIMEOUT_MS = 8_000L
    const val STREAM_PROBE_MIN_LENGTH_BYTES = 1_000_000L
    const val PLAYBACK_FAILOVER_MAX_ATTEMPTS = 3
    const val PLAYBACK_FIRST_FRAME_TIMEOUT_MS = 8_000L
    const val FREEZE_TIMEOUT_MS = 5_000L
    const val FIRST_FRAME_BUDGET_MS = 30_000L
    const val EPG_LOAD_TIMEOUT_MS = 8_000L
    const val BOOT_PROBE_FAST_WINDOW_CHANNELS = 8
    const val STREAM_PROBE_SCAN_CONCURRENCY = 6
    const val RANK_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1_000L
    const val RANK_CHECK_INTERVAL_MS = 30L * 60L * 1_000L
    const val RANK_SCAN_CONCURRENCY = 12
    const val RANK_TARGET_CANDIDATES = 3
    const val RANK_LOG_TOP_CHANNELS = 12
    const val RANK_STORE_FILE = "iptv_ranks.json"
    const val RANK_PROBE_TTL_MS = 12L * 60L * 60L * 1_000L
    const val STALL_BUFFERING_TIMEOUT_MS = 8_000L
    const val STALL_SWITCH_MAX = 3
    const val PRECONNECT_ENABLED = true
    const val PRECONNECT_DWELL_MS = 300L
    const val PRECONNECT_TCP_TIMEOUT_MS = 1_500
    const val PRECONNECT_TOTAL_TIMEOUT_MS = 2_500L
    const val PRECONNECT_TTL_MS = 30_000L
    const val INPUT_PRIORITY_QUIET_MS = 500L
    const val INPUT_PRIORITY_PROBE_FLOOR = 2
    fun raceParamsLine(): String = "race_params concurrency=$ADDRESS_RACE_CONCURRENCY " + "target_timeout_ms=$ADDRESS_RACE_TARGET_TIMEOUT_MS " +
            "total_timeout_ms=$ADDRESS_RACE_TOTAL_TIMEOUT_MS"
    fun streamProbeParamsLine(): String = "stream_probe_params concurrency=$STREAM_PROBE_CONCURRENCY " + "target_timeout_ms=$STREAM_PROBE_TARGET_TIMEOUT_MS " +
            "total_timeout_ms=$STREAM_PROBE_TOTAL_TIMEOUT_MS"
    fun breakerParamsLine(): String = "breaker_params failure_threshold=$FAILURE_THRESHOLD " + "cooldown_millis=$COOLDOWN_MILLIS half_open_probes=$HALF_OPEN_PROBES"
}
