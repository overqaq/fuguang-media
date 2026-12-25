package com.fanqie.media.source
object SourceM3uPolicy {
    const val BUNDLED_M3U = "asset://iptv/cn_prefiltered.m3u"
    fun isBundled(url: String): Boolean = url.startsWith("asset://")
    fun effectiveAssetUrl(requested: String): String = if (isBundled(requested)) requested else BUNDLED_M3U
    fun hostOf(url: String): String? = runCatching { java.net.URI(url).host }.getOrNull()
}
