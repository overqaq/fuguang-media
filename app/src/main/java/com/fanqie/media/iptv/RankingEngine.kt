package com.fanqie.media.iptv
import com.fanqie.media.source.SourceMeta
object RankOrigin {
    const val LOCAL = "local"
    const val REGION = "region"
    const val NONE = "none"
    fun parse(raw: String?, latencyMs: Long, measuredAt: Long): String = when {
        raw == LOCAL || raw == REGION || raw == NONE -> raw
        latencyMs > 0L || measuredAt > 0L -> LOCAL
        else -> NONE
    }
}
data class RankedSource(
    val url: String, val ok: Boolean, val latencyMs: Long, val measuredAt: Long, val sourceId: String = "", val origin: String = RankOrigin.NONE,
    val samples: Int = 0, val regionMedianMs: Long? = null)
data class ChannelRanking(val channelId: String, val channelName: String, val sources: List<RankedSource>, val updatedAt: Long)
data class RankingSnapshot(
    val version: Int = 1, val updatedAt: Long = 0L, val channels: Map<String, ChannelRanking> = emptyMap(), val channelSources: Map<String,
    List<String>> = emptyMap())
object RankingEngine {
    fun rank(channel: IptvChannel, outcomes: Map<String, ProbeOutcome>, measuredAt: Long, meta: Map<String, SourceMeta> = emptyMap()): ChannelRanking {
        val ordered = channel.urls.withIndex().sortedWith(
            compareBy<IndexedValue<StreamUrl>>(
                { if (outcomes[it.value.url]?.ok == true) 0 else 1 },
                { outcomes[it.value.url]?.latencyMs ?: Long.MAX_VALUE },
                { it.index },),)
        val sources = ordered.map { (_, stream) -> val outcome = outcomes[stream.url]
            val sourceMeta = meta[stream.url]
            RankedSource(
                url = stream.url,
                ok = outcome?.ok == true,
                latencyMs = outcome?.latencyMs ?: 0L,
                measuredAt = measuredAt,
                sourceId = sourceMeta?.sourceId.orEmpty(),
                origin = when {
                    outcome != null -> RankOrigin.LOCAL
                    sourceMeta?.regionMedianMs != null && sourceMeta.regionMedianMs > 0L -> RankOrigin.REGION
                    else -> RankOrigin.NONE
                },
                samples = sourceMeta?.samples ?: 0,
                regionMedianMs = sourceMeta?.regionMedianMs,)
        }
        return ChannelRanking(channelId = channel.id, channelName = channel.name, sources = sources, updatedAt = measuredAt)
    }
    fun rankMeasured(channel: IptvChannel, previous: ChannelRanking?, outcomes: Map<String, ProbeOutcome>, measuredAt: Long, meta: Map<String, SourceMeta> = emptyMap()): ChannelRanking {
        val byUrl = previous?.sources?.associateBy { it.url }.orEmpty()
        val sources = channel.urls.map { stream -> val outcome = outcomes[stream.url]
            val before = byUrl[stream.url]
            val sourceMeta = meta[stream.url]
            val base = when {
                outcome != null -> RankedSource(url = stream.url, ok = outcome.ok, latencyMs = outcome.latencyMs, measuredAt = measuredAt, origin = RankOrigin.LOCAL)
                before != null -> before
                else -> RankedSource(url = stream.url, ok = false, latencyMs = 0L, measuredAt = 0L, origin = RankOrigin.NONE)
            }
            base.copy(
                sourceId = if (sourceMeta != null && sourceMeta.sourceId.isNotBlank()) {
                    sourceMeta.sourceId
                } else { base.sourceId },
                samples = if (sourceMeta != null) sourceMeta.samples else base.samples,
                regionMedianMs = if (sourceMeta != null) {
                    sourceMeta.regionMedianMs
                } else { base.regionMedianMs },
                origin = when {
                    outcome != null -> RankOrigin.LOCAL
                    base.origin == RankOrigin.LOCAL -> RankOrigin.LOCAL
                    sourceMeta?.regionMedianMs != null && sourceMeta.regionMedianMs > 0L -> RankOrigin.REGION
                    else -> RankOrigin.NONE
                },)
        }
        val ordered = sources.withIndex().sortedWith(
            compareBy<IndexedValue<RankedSource>>(
                { if (it.value.ok) 0 else 1 },
                { if (it.value.latencyMs > 0L) it.value.latencyMs else Long.MAX_VALUE },
                { it.index },),
        ).map { it.value }
        return ChannelRanking(channelId = channel.id, channelName = channel.name, sources = ordered, updatedAt = measuredAt)
    }
    fun apply(channels: List<IptvChannel>, snapshot: RankingSnapshot): List<IptvChannel> = channels.map { applyChannel(it, snapshot.channels[it.id]) }
    fun applyChannel(channel: IptvChannel, ranking: ChannelRanking?): IptvChannel {
        if (ranking == null || ranking.sources.isEmpty()) return channel
        val byUrl = ranking.sources.associateBy { it.url }
        val ordered = orderStreams(channel.urls, ranking)
        return channel.copy(
            urls = ordered.mapIndexed { index, stream ->
                stream.copy(rank = index + 1, latencyMs = byUrl[stream.url]?.latencyMs ?: 0L, sourceId = byUrl[stream.url]?.sourceId ?: stream.sourceId)
            },)
    }
    fun orderStreams(urls: List<StreamUrl>, ranking: ChannelRanking?): List<StreamUrl> {
        if (ranking == null || ranking.sources.isEmpty()) return urls
        return urls.sortedWith(compareChannelOrder(ranking.sources.associateBy { it.url }))
    }
    internal fun compareChannelOrder(byUrl: Map<String, RankedSource>): Comparator<StreamUrl> = compareBy<StreamUrl> { stream -> val row = byUrl[stream.url]
        when {
            isLocalProof(row) -> 0
            row == null -> 3
            row.ok -> 1
            else -> 2
        }
    }.thenBy { byUrl[it.url]?.latencyMs?.takeIf { latency -> latency > 0L } ?: Long.MAX_VALUE }.thenByDescending { byUrl[it.url]?.measuredAt ?: 0L }
        .thenBy { it.rank }
    internal fun isLocalProof(row: RankedSource?): Boolean {
        if (row == null) return false
        if (row.origin == RankOrigin.REGION) return false
        if (!row.ok) return false
        return row.origin == RankOrigin.LOCAL || row.latencyMs > 0L || row.measuredAt > 0L
    }
    fun annotateSnapshot(snapshot: RankingSnapshot, meta: Map<String, SourceMeta>): RankingSnapshot {
        if (meta.isEmpty()) return snapshot
        var changed = false
        val channels = snapshot.channels.mapValues { (_, ranking) ->
            val sources = ranking.sources.map { row -> val sourceMeta = meta[row.url]
                if (sourceMeta == null) {
                    row
                } else {
                    val localMeasurement = row.origin == RankOrigin.LOCAL || row.latencyMs > 0L || row.measuredAt > 0L
                    val origin = when {
                        localMeasurement -> RankOrigin.LOCAL
                        sourceMeta.regionMedianMs != null && sourceMeta.regionMedianMs > 0L -> RankOrigin.REGION
                        else -> RankOrigin.NONE
                    }
                    row.copy(
                        sourceId = sourceMeta.sourceId.ifBlank { row.sourceId },
                        samples = sourceMeta.samples,
                        regionMedianMs = sourceMeta.regionMedianMs,
                        origin = origin,
                    ).also { if (it != row) changed = true }
                }
            }
            ranking.copy(sources = sources)
        }
        return if (changed) snapshot.copy(channels = channels) else snapshot
    }
    fun rankLine(channel: IptvChannel): String {
        val parts = channel.urls.take(3).mapIndexed { index, stream ->
            "rank${index + 1}=${stream.url} latency${index + 1}=${stream.latencyMs}ms"
        }
        return "RANK category=iptv channel=${channel.name} " + parts.joinToString(" ")
    }
}
