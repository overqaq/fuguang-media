package com.fanqie.media.core
import java.security.MessageDigest
enum class CandidateKind { VOD, LIVE_TV, LIVE_ANCHOR }
data class Candidate(
    val kind: CandidateKind, val categoryId: String, val stableKey: String, val sourceId: String, val url: String, val headers: Map<String,
    String> = emptyMap(), val needsReferer: Boolean = false, val lineName: String = "", val healthScore: Double = 0.0,
    val breakerState: BreakerState = BreakerState.CLOSED, val priorityWeight: Double = 1.0) {
    val rankScore: Double
        get() = HealthScore.rankScore(healthScore, priorityWeight)
    fun isPlayable(): Boolean = breakerState != BreakerState.OPEN
}
object StableKey {
    fun of(category: String, normalizedTitle: String, year: Int?): String {
        val digest = MessageDigest.getInstance("SHA-1").digest("$category|$normalizedTitle|${year ?: ""}".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(12)
    }
}
