package com.fanqie.media.crowd
data class CrowdSample(val sourceId: String, val latencyMs: Long, val ts: Long, val ok: Boolean = true)
data class CrowdRankingItem(val sourceId: String, val medianMs: Long, val samples: Int = 0)
data class CrowdRanking(val generatedAt: Long = 0L, val province: String = "", val carrier: String = "", val items: List<CrowdRankingItem> = emptyList()) {
    fun medianMs(sourceId: String): Long? = items.firstOrNull { it.sourceId == sourceId }?.medianMs?.takeIf { it > 0L }
    val regionLabel: String
        get() = "${province.ifBlank { UNKNOWN }}/${carrier.ifBlank { UNKNOWN }}"
    fun summary(limit: Int = 5): String = items.take(limit).joinToString(",") { "${it.sourceId}:${it.medianMs}/${it.samples}" }
    companion object { const val UNKNOWN = "unknown" }
}
interface CrowdSampleSink {
    fun onPlaybackAttempt(sourceId: String, ok: Boolean, measuredMs: Long)
}
