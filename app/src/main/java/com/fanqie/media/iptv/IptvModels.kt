package com.fanqie.media.iptv
data class StreamUrl(
    val url: String, val headers: Map<String, String> = emptyMap(), val source: String = "iptv", val rank: Int = 0, val mimeType: String? = null,
    val latencyMs: Long = 0L, val sourceId: String = "") {
    val host: String
        get() = runCatching { java.net.URI(url).host }.getOrNull() ?: url
    val sourceTag: String
        get() = "$host#$rank"
}
data class IptvChannel(val id: String, val name: String, val group: String, val logo: String? = null, val urls: List<StreamUrl>, val hot: Boolean? = null) {
    val firstUrl: StreamUrl? get() = urls.firstOrNull()
}
data class ParsedEntry(
    val name: String, val group: String, val url: String, val headers: Map<String, String>, val source: String, val rank: Int, val logo: String?,
    val hot: Boolean? = null)
data class IptvSubscription(val assetUrl: String, val epgUrl: String?, val mirrors: List<String> = emptyList())
data class ProbeOutcome(val ok: Boolean, val code: Int, val contentType: String, val contentLength: Long, val latencyMs: Long, val error: String? = null)
