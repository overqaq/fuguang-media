package com.fanqie.media.vod
data class DetailSourceFacts(
    val sourceId: String, val sourceName: String, val priority: Int = 0, val healthScore: Float, val probed: Boolean = true,
    val enabled: Boolean = true, val startsOk: Int = 0, val latencyMs: Long?, val priorLatencyMs: Long? = null, val breakerOpen: Boolean,
    val hasAd: Boolean = true, val adKnown: Boolean = true
) { val orderingLatencyMs: Long get() = latencyMs ?: priorLatencyMs ?: Long.MAX_VALUE }
data class VodDetailSourceUi(
    val sourceId: String, val sourceName: String, val lineName: String, val episodeCount: Int, val skippedSegments: Int, val latencyMs: Long?,
    val healthScore: Float, val breakerOpen: Boolean, val label: String, val warning: String? = null, val hasAd: Boolean = true,
    val adMarked: Boolean = false)
data class VodDetailMergeResult(val sources: List<VodDetailSourceUi>, val selectedSourceId: String?, val episodes: List<Episode>, val lines: Map<String, Line>)
object VodDetailMerge {
    fun label(name: String, latencyMs: Long?): String {
        val safeName = VodTextSanitizer.clean(name, maxChars = 24).orEmpty().ifBlank { "采集源" }
        val latency = when {
            latencyMs == null || latencyMs <= 0L -> null
            latencyMs < 1_000L -> "${latencyMs}ms"
            else -> "${latencyMs / 1_000}s"
        }
        return if (latency == null) safeName else "$safeName · $latency"
    }
    fun merge(facts: List<DetailSourceFacts>, pages: Map<String, VodDetailPage>, preferredSourceId: String? = null, stableKey: String? = null): VodDetailMergeResult {
        val rows = mutableListOf<VodDetailSourceUi>()
        val lines = mutableMapOf<String, Line>()
        facts.forEach { fact -> val page = pages[fact.sourceId] ?: return@forEach
            val line = VodPlayPlanner.pickLine(page.detail.lines) ?: return@forEach
            lines[fact.sourceId] = line
            rows += VodDetailSourceUi(
                sourceId = fact.sourceId, sourceName = fact.sourceName, lineName = line.lineName, episodeCount = line.episodes.size,
                skippedSegments = line.skippedSegments, latencyMs = fact.latencyMs, healthScore = fact.healthScore, breakerOpen = fact.breakerOpen,
                label = label(fact.sourceName, fact.latencyMs) + adSuffix(fact), hasAd = fact.hasAd)
        }
        val bySource = rows.associateBy { it.sourceId }
        val gatePassed = facts.filter { fact -> bySource.containsKey(fact.sourceId) &&
                VodSourceOrder.passesGate(enabled = fact.enabled, breakerOpen = fact.breakerOpen, healthScore = fact.healthScore.toDouble(), healthMeasured = fact.probed)
        }.map { it.sourceId }.toSet()
        val cached = VodDetailOrderCache.orderOf(stableKey)
        val ranked = facts.sortedWith(
            compareBy<DetailSourceFacts> { if (it.hasAd) 1 else 0 }.thenBy { if (it.sourceId in gatePassed) 0 else 1 }.thenBy { id ->
                    cached?.indexOf(id.sourceId)?.takeIf { it >= 0 } ?: Int.MAX_VALUE
                }.then(VodSourceOrder.FACT_ORDER),)
        val sorted = ranked.map { fact -> bySource[fact.sourceId] ?: VodDetailSourceUi(
            sourceId = fact.sourceId, sourceName = fact.sourceName, lineName = "", episodeCount = 0, skippedSegments = 0, latencyMs = fact.latencyMs,
            healthScore = fact.healthScore, breakerOpen = fact.breakerOpen, label = label(fact.sourceName, fact.latencyMs) + adSuffix(fact),
            warning = UNRESOLVED_WARNING, hasAd = fact.hasAd)
        }
        val playable = sorted.filter { it.episodeCount > 0 }
        val visible = if (HIDE_UNAVAILABLE && playable.isNotEmpty()) playable else sorted
        val selected = visible.firstOrNull { it.sourceId == preferredSourceId && it.sourceId in gatePassed }?.sourceId
            ?: visible.firstOrNull { it.sourceId in gatePassed }?.sourceId ?: visible.firstOrNull()?.sourceId
        VodDetailOrderCache.put(stableKey, sorted.map { it.sourceId })
        return VodDetailMergeResult(
            sources = visible,
            selectedSourceId = selected,
            episodes = selected?.let { lines[it]?.episodes }.orEmpty(),
            lines = lines,)
    }
    fun metadataVisible(rating: Float?, director: String?, actors: List<String>): Boolean =
        (rating != null && rating > 0f) || !director.isNullOrBlank() || actors.isNotEmpty()
    fun introExpandable(intro: String?, collapsedChars: Int = 120): Boolean = (intro?.length ?: 0) > collapsedChars
    fun ratingLabel(rating: Float?): String? = rating?.takeIf { it > 0f }?.let { "${(it * 10).toInt() / 10.0}" }
    const val NO_LATENCY = "延迟待测"
    const val NO_SOURCE_TEXT = "暂无可播源"
    const val UNRESOLVED_WARNING = "线路无响应"
    const val HIDE_UNAVAILABLE = true
    fun adSuffix(fact: DetailSourceFacts): String = if (fact.hasAd && !fact.adKnown) "（未确认）" else ""
}
