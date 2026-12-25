package com.fanqie.media.vod
import java.net.URLEncoder
import java.util.Locale
data class PlaybackCandidate(
    val id: String, val name: String, val priority: Int = 0, val enabled: Boolean, val breakerOpen: Boolean, val healthScore: Double,
    val healthMeasured: Boolean = true, val startsOk: Int = 0, val mediaLatencyMs: Long = Long.MAX_VALUE, val priorLatencyMs: Long? = null,
    val proxyDefault: Boolean = false) {
    val measuredLocally: Boolean get() = mediaLatencyMs != Long.MAX_VALUE
    val orderingLatencyMs: Long get() = if (measuredLocally) mediaLatencyMs else { priorLatencyMs ?: Long.MAX_VALUE }
}
data class CandidateRef(val sourceId: String, val sourceName: String, val lineName: String, val rank: Int)
data class PlaybackTicket(
    val stableKey: String, val episodeKey: String?, val url: String, val via: String, val headers: Map<String, String>, val mimeType: String?,
    val sourceId: String, val lineName: String, val pickedAt: Long, val ttlMs: Long, val alternates: List<CandidateRef>,
    val proxySkipped: Boolean = false
) { fun expiredAt(nowMs: Long): Boolean = nowMs - pickedAt >= ttlMs }
data class PlaybackPlan(val primary: PlaybackCandidate?, val alternates: List<PlaybackCandidate>) {
    val ordered: List<PlaybackCandidate> = listOfNotNull(primary) + alternates
    val size: Int get() = ordered.size
}
object VodSourceOrder {
    const val MIN_HEALTH_SCORE = 0.30
    fun passesGate(enabled: Boolean, breakerOpen: Boolean, healthScore: Double, healthMeasured: Boolean): Boolean = enabled && !breakerOpen &&
        !(healthMeasured && healthScore < MIN_HEALTH_SCORE)
    val CANDIDATE_ORDER: Comparator<PlaybackCandidate> = compareBy<PlaybackCandidate> { if (it.measuredLocally) 0 else 1 }.thenBy { it.orderingLatencyMs }
            .thenByDescending { it.startsOk }.thenBy { it.id }
    val FACT_ORDER: Comparator<DetailSourceFacts> = compareBy<DetailSourceFacts> { if (it.latencyMs != null) 0 else 1 }.thenBy { it.orderingLatencyMs }
            .thenByDescending { it.startsOk }.thenBy { it.sourceId }
    fun orderKey(candidate: PlaybackCandidate): Pair<Int, Long> = (if (candidate.measuredLocally) 0 else 1) to candidate.orderingLatencyMs
    fun leads(candidate: PlaybackCandidate, head: PlaybackCandidate): Boolean {
        val left = orderKey(candidate)
        val right = orderKey(head)
        return left.first < right.first || (left.first == right.first && left.second < right.second)
    }
}
object VodPlaybackResolver {
    const val MAX_CANDIDATES = 3
    const val TICKET_TTL_MS = 300_000L
    val ORDER: Comparator<PlaybackCandidate> = VodSourceOrder.CANDIDATE_ORDER
    fun rank(candidates: List<PlaybackCandidate>): List<PlaybackCandidate> = candidates.filter {
                VodSourceOrder.passesGate(enabled = it.enabled, breakerOpen = it.breakerOpen, healthScore = it.healthScore, healthMeasured = it.healthMeasured)
            }.sortedWith(ORDER)
    fun preferredFirst(plan: List<PlaybackCandidate>, preferred: PlaybackCandidate?, explicit: Boolean = false): List<PlaybackCandidate> {
        if (preferred == null || plan.isEmpty()) return plan
        val head = plan.first()
        if (preferred.id == head.id) return plan
        val leads = explicit || VodSourceOrder.leads(preferred, head)
        if (!leads) return plan
        return (listOf(preferred) + plan.filter { it.id != preferred.id }).take(MAX_CANDIDATES)
    }
    fun plan(candidates: List<PlaybackCandidate>): PlaybackPlan {
        val ranked = rank(candidates).take(MAX_CANDIDATES)
        return PlaybackPlan(primary = ranked.firstOrNull(), alternates = ranked.drop(1))
    }
    fun alternates(plan: List<PlaybackCandidate>, currentSourceId: String): List<CandidateRef> = plan.filter { it.id != currentSourceId }.take(MAX_CANDIDATES - 1)
            .mapIndexed { index, candidate -> CandidateRef(sourceId = candidate.id, sourceName = candidate.name, lineName = "", rank = index + 2)
            }
    fun buildTicket(
        summary: MediaSummary, episode: Episode, line: Line, candidate: PlaybackCandidate, headers: Map<String, String>, pickedAt: Long,
        proxyBase: String?, alternates: List<CandidateRef> = emptyList()
    ): PlaybackTicket {
        val proxy = if (candidate.proxyDefault && !proxyBase.isNullOrBlank()) {
            rewriteForProxy(episode.playUrl, proxyBase)
        } else { null }
        return PlaybackTicket(
            stableKey = summary.stableKey, episodeKey = episode.stableKey, url = proxy ?: episode.playUrl,
            via = if (proxy != null) VIA_PROXIED else VIA_DIRECT, headers = headers, mimeType = mimeTypeFor(episode.playUrl), sourceId = candidate.id,
            lineName = line.lineName, pickedAt = pickedAt, ttlMs = TICKET_TTL_MS, alternates = alternates,
            proxySkipped = candidate.proxyDefault && proxy == null)
    }
    fun rewriteForProxy(url: String, proxyBase: String): String {
        val base = proxyBase.trimEnd('/')
        val encoded = URLEncoder.encode(url, "UTF-8")
        return "$base/api/v1/stream?url=$encoded&proxy=1"
    }
    fun mimeTypeFor(url: String): String? {
        val path = url.lowercase(Locale.US).substringBefore('?')
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") || path.contains("/index.m3u8") -> MIME_HLS
            path.endsWith(".mp4") -> MIME_MP4
            path.endsWith(".mkv") -> MIME_MKV
            path.endsWith(".ts") -> MIME_TS
            else -> null
        }
    }
    const val VIA_DIRECT = "direct"
    const val VIA_PROXIED = "proxied"
    const val MIME_HLS = "application/x-mpegURL"
    const val MIME_MP4 = "video/mp4"
    const val MIME_MKV = "video/x-matroska"
    const val MIME_TS = "video/mp2t"
}
data class SwitchStep(val tried: Int, val from: String, val to: String, val reason: String)
object VodSwitchPlan {
    const val MAX_TRIED = VodPlaybackResolver.MAX_CANDIDATES
    const val REASON_TIMEOUT = "startup_timeout"
    const val REASON_ERROR = "player_error"
    const val REASON_MANUAL = "manual"
    fun next(plan: List<PlaybackCandidate>, attempted: List<String>, reason: String): SwitchStep? {
        if (attempted.size >= MAX_TRIED) return null
        val current = attempted.lastOrNull()
        val next = plan.firstOrNull { it.id !in attempted } ?: return null
        return SwitchStep(tried = attempted.size + 1, from = current ?: plan.firstOrNull()?.id.orEmpty(), to = next.id, reason = reason)
    }
    fun line(category: String, step: SwitchStep): String = "SWITCH category=$category from=${step.from} to=${step.to}" + " reason=${step.reason} tried=${step.tried}"
}
