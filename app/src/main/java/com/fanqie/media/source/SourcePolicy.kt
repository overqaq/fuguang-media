package com.fanqie.media.source
import com.fanqie.media.iptv.*
class SourcePolicy(
    val version: String, val fetchedElapsedMs: Long, entries: Collection<SourceEntry>, val bootMarker: String = "",
    val currentBootMarker: String = "", private val locallyAliveUrls: Set<String> = emptySet()) {
    private val byUrl: Map<String, SourceEntry> = entries.associateBy { it.url }
    val size: Int get() = byUrl.size
    fun entry(url: String): SourceEntry? = byUrl[url]
    fun sourceId(url: String): String = byUrl[url]?.sourceId.orEmpty()
    fun isLocallyRevived(url: String): Boolean {
        val state = byUrl[url]?.state
        return url in locallyAliveUrls && (state == SourceState.DEAD || state == SourceState.DEGRADED)
    }
    fun withLocallyAlive(overrides: Set<String>): SourcePolicy = SourcePolicy(
        version = version, fetchedElapsedMs = fetchedElapsedMs, entries = byUrl.values, bootMarker = bootMarker,
        currentBootMarker = currentBootMarker, locallyAliveUrls = overrides)
    fun stateOf(url: String, nowElapsedMs: Long): SourceState {
        val entry = byUrl[url] ?: return SourceState.ALIVE
        return when (entry.state) {
            SourceState.ALIVE -> SourceState.ALIVE
            SourceState.DEGRADED -> SourceState.DEGRADED
            SourceState.DEAD -> SourceState.DEAD
            SourceState.FROZEN -> {
                if (bootMarker != currentBootMarker) return SourceState.ALIVE
                val window = entry.retryAfterMs.coerceIn(0L, SourceContract.MAX_FREEZE_MS)
                if (window <= 0L) return SourceState.ALIVE
                if (nowElapsedMs < fetchedElapsedMs) return SourceState.ALIVE
                if (nowElapsedMs - fetchedElapsedMs < window) {
                    SourceState.FROZEN
                } else { SourceState.ALIVE }
            }
        }
    }
    fun isActivelyFrozen(url: String, nowElapsedMs: Long): Boolean = stateOf(url, nowElapsedMs) == SourceState.FROZEN
    fun autoCandidates(streams: List<StreamUrl>, nowElapsedMs: Long, bypass: Boolean = false): List<StreamUrl> {
        if (bypass || streams.isEmpty() || byUrl.isEmpty()) return streams
        val alive = mutableListOf<StreamUrl>()
        val degraded = mutableListOf<StreamUrl>()
        val dead = mutableListOf<StreamUrl>()
        val frozen = mutableListOf<StreamUrl>()
        streams.forEach { stream ->
            when {
                isLocallyRevived(stream.url) -> alive += stream
                else -> when (stateOf(stream.url, nowElapsedMs)) {
                    SourceState.ALIVE -> alive += stream
                    SourceState.DEGRADED -> degraded += stream
                    SourceState.DEAD -> dead += stream
                    SourceState.FROZEN -> frozen += stream
                }
            }
        }
        val tail = degraded + dead
        return when {
            alive.isNotEmpty() -> alive + tail
            tail.isNotEmpty() -> tail
            frozen.isNotEmpty() -> frozen
            else -> streams
        }
    }
    fun advisedState(url: String, nowElapsedMs: Long): SourceState? {
        if (isLocallyRevived(url)) return null
        return when (val state = stateOf(url, nowElapsedMs)) { SourceState.DEAD, SourceState.DEGRADED -> state; else -> null }
    }
    fun frozenUrls(streams: List<StreamUrl>, nowElapsedMs: Long): List<String> = streams.filter { isActivelyFrozen(it.url, nowElapsedMs) }.map { it.url }
    fun deadUrls(streams: List<StreamUrl>, nowElapsedMs: Long): List<String> = streams.filter { stateOf(it.url, nowElapsedMs) == SourceState.DEAD }.map { it.url }
    fun degradedUrls(streams: List<StreamUrl>, nowElapsedMs: Long): List<String> =
        streams.filter { stateOf(it.url, nowElapsedMs) == SourceState.DEGRADED }.map { it.url }
    fun metaByUrl(): Map<String, SourceMeta> = byUrl.values.associate { it.url to it.meta() }
    companion object { val NONE = SourcePolicy(version = "", fetchedElapsedMs = 0L, entries = emptyList()) }
}
object SourceSelection {
    fun order(streams: List<StreamUrl>, policy: SourcePolicy, nowElapsedMs: Long, bypass: Boolean): List<StreamUrl> = policy.autoCandidates(streams, nowElapsedMs, bypass)
    fun bypassesFreeze(requestGeneration: Long, bypassGeneration: Long, channelId: String, bypassChannelId: String?): Boolean = requestGeneration == bypassGeneration && channelId == bypassChannelId
}
object SourceMapping {
    fun channelSources(channels: List<IptvChannel>, policy: SourcePolicy): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        channels.forEach { channel -> val ids = channel.urls.mapNotNull { stream -> policy.entry(stream.url) }.sortedBy { it.rank }.map { it.sourceId }
                .filter { it.isNotBlank() }.distinct()
            if (ids.isNotEmpty()) result[channel.id] = ids
        }
        return result
    }
}
object SourceFailover {
    fun next(
        ordered: List<StreamUrl>,
        currentUrl: String?,
        eligible: (StreamUrl) -> Boolean = { true },
    ): StreamUrl? {
        val start = ordered.indexOfFirst { it.url == currentUrl }
        return if (start < 0) {
            ordered.firstOrNull { it.url != currentUrl && eligible(it) }
        } else {
            ordered.drop(start + 1).firstOrNull { it.url != currentUrl && eligible(it) }
        }
    }
}
