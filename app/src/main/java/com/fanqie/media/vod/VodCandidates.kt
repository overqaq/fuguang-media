package com.fanqie.media.vod
import com.fanqie.media.core.BreakerState
object VodCandidates {
    const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
    fun build(
        sources: List<VodSourceConfig>,
        rows: Map<String, VodSourceRow>,
        isEnabled: (String) -> Boolean,
        breakerState: (String) -> BreakerState,
        prior: (String) -> Long? = { null },
    ): List<PlaybackCandidate> = sources.map { source -> val row = rows[source.id]
        val local = measuredLatency(source.id, row)
        PlaybackCandidate(
            id = source.id,
            name = source.name,
            priority = source.priority,
            enabled = isEnabled(source.id),
            breakerOpen = breakerState(source.id) == BreakerState.OPEN,
            healthScore = row?.healthScore ?: 0.0,
            healthMeasured = (row?.probes ?: 0) > 0,
            startsOk = row?.startsOk ?: 0,
            mediaLatencyMs = local,
            priorLatencyMs = if (local == Long.MAX_VALUE) {
                prior(source.id)?.takeIf { it > 0L }
            } else { null },
            proxyDefault = source.proxyDefault,)
    }
    fun measuredLatency(sourceId: String, row: VodSourceRow?): Long = VodLatencyRegistry.mediaLatency(sourceId) ?: row?.mediaLatencyMs?.takeIf { it > 0L }
            ?: Long.MAX_VALUE
    fun headers(source: VodSourceConfig): Map<String, String> = buildMap {
        put("User-Agent", source.headers["User-Agent"] ?: DEFAULT_UA)
        if (source.needsReferer) put("Referer", source.apiBase)
        source.headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", ignoreCase = true)) put(key, value)
        }
    }
    fun facts(
        sources: List<VodSourceConfig>,
        rows: Map<String, VodSourceRow>,
        breakerState: (String) -> BreakerState,
        isEnabled: (String) -> Boolean = { true },
        prior: (String) -> Long? = { null },
        hasAd: (String, Boolean?) -> Boolean = { _, server -> server ?: true },
        adKnown: (String, Boolean?) -> Boolean = { _, server -> server != null },
    ): List<DetailSourceFacts> = sources.map { source -> val row = rows[source.id]
        val local = measuredLatency(source.id, row).takeIf { it != Long.MAX_VALUE }
        DetailSourceFacts(
            sourceId = source.id,
            sourceName = source.name,
            priority = source.priority,
            healthScore = (row?.healthScore ?: 0.0).toFloat(),
            probed = (row?.probes ?: 0) > 0,
            enabled = isEnabled(source.id),
            startsOk = row?.startsOk ?: 0,
            latencyMs = local,
            priorLatencyMs = if (local == null) prior(source.id)?.takeIf { it > 0L } else null,
            breakerOpen = breakerState(source.id) == BreakerState.OPEN,
            hasAd = hasAd(source.name, source.hasAd),
            adKnown = adKnown(source.name, source.hasAd),)
    }
}
