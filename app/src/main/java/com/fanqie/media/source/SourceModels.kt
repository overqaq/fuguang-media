package com.fanqie.media.source
import com.fanqie.media.iptv.IptvSubscription
object SourceContract {
    const val TAG = "FanqieSource"
    const val PATH = "/v1/sources"
    const val TIMEOUT_MS = 5_000L
    const val VOD_PATH = "/v1/vod/sources"
    const val VOD_CACHE_FILE = "vod_sources_cache.json"
    const val VOD_CACHE_META_FILE = "vod_sources_cache_meta.json"
    const val MUSIC_PATH = "/v1/music/sources"
    const val MUSIC_CACHE_FILE = "music_sources_cache.json"
    const val MUSIC_CACHE_META_FILE = "music_sources_cache_meta.json"
    const val MANGA_PATH = "/v1/manga/sources"
    const val MANGA_CACHE_FILE = "manga_sources_cache.json"
    const val MANGA_CACHE_META_FILE = "manga_sources_cache_meta.json"
    const val MAX_FREEZE_MS = 6L * 60L * 60L * 1_000L
    const val CACHE_FILE = "sources_cache.json"
    const val CACHE_META_FILE = "sources_cache_meta.json"
    const val SIGNATURE_HEADER = "X-Fuguang-Signature"
    const val SIGNATURE_PREFIX = "hmac-sha256="
    const val REPORT_KEY_HEADER = "X-Report-Key"
    val DEFAULT_IPTV = IptvSubscription(
        assetUrl = "asset://iptv/cn_prefiltered.m3u",
        epgUrl = "${com.fanqie.media.BuildConfig.SOURCES_BASE_URL.trimEnd('/')}/epg/index.json",
        mirrors = emptyList(),)
}
enum class SourceState(val wire: String) {
    ALIVE("alive"),
    FROZEN("frozen"),
    DEGRADED("degraded"),
    DEAD("dead"),
    ;
    companion object {
        fun parse(raw: String?, onUnknown: (String) -> Unit = {}): SourceState {
            if (raw == null || raw.isBlank()) return ALIVE
            val trimmed = raw.trim()
            return entries.firstOrNull { it.wire.equals(trimmed, ignoreCase = true) } ?: ALIVE.also { onUnknown(trimmed) }
        }
    }
}
data class SourceEntry(
    val sourceId: String, val url: String, val name: String = "", val channelId: String = "", val rank: Int = 0,
    val state: SourceState = SourceState.ALIVE, val retryAfterMs: Long = 0L, val retryAt: Long = 0L, val regionMedianMs: Long? = null,
    val sampleCount: Int = 0, val lastVerifiedAt: Long = 0L, val hot: Boolean? = null
) { fun meta(): SourceMeta = SourceMeta(sourceId, regionMedianMs, sampleCount) }
data class SourceMeta(val sourceId: String, val regionMedianMs: Long?, val samples: Int)
data class SourcePayload(
    override val version: String, override val minClientVersion: String, val subscription: IptvSubscription, val sources: List<SourceEntry>,
    val hotChannelIds: Set<String> = emptySet(), override val generatedAt: Long = 0L, val expiresAt: Long = 0L, val region: String = "",
    val alive: Int = -1, val deadCount: Int = -1
) : TieredDocument { override val entryCount: Int get() = sources.size }
enum class SourceOrigin(val wire: String) {
    NETWORK("network"),
    CACHE("cache"),
    BUILTIN("builtin"),
}
data class SourceLoadResult(
    val payload: SourcePayload, val origin: SourceOrigin, val fetchedElapsedMs: Long, val reason: String, val bootMarker: String = "",
    val currentBootMarker: String = "", val sameVersionAsCache: Boolean = false) {
    val policy: SourcePolicy
        get() = SourcePolicy(version = payload.version, fetchedElapsedMs = fetchedElapsedMs, entries = payload.sources, bootMarker = bootMarker, currentBootMarker = currentBootMarker)
}
data class SourceConfig(
    val baseUrl: String, val hmacKey: String, val clientVersion: String, val timeoutMs: Long = SourceContract.TIMEOUT_MS,
    val path: String = SourceContract.PATH) {
    val enabled: Boolean get() = baseUrl.isNotBlank()
    val signatureEnabled: Boolean get() = hmacKey.isNotBlank()
    val endpoint: String get() = baseUrl.trim().trimEnd('/') + path
}
