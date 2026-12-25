package com.fanqie.media.iptv
import com.fanqie.media.BuildConfig
import java.net.URI
object StallTestInjection {
    const val EXTRA_URLS = "stall_test_urls"
    const val CHANNEL_ID = "stall_test"
    const val MAX_URLS = 16
    fun parse(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',', '\n', '\r', ';', '\t', ' ').asSequence().map { it.trim() }.filter { it.isNotEmpty() && isHttpUrl(it) }.distinct().take(MAX_URLS)
            .toList()
    }
    fun parse(raw: Array<String>?): List<String> = parse(raw?.joinToString(","))
    fun isHttpUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }
    fun createChannel(urls: List<String>): IptvChannel? {
        if (!BuildConfig.DEBUG) return null
        val valid = urls.asSequence().map { it.trim() }.filter { isHttpUrl(it) }.distinct().take(MAX_URLS).toList()
        if (valid.isEmpty()) return null
        return IptvChannel(
            id = CHANNEL_ID,
            name = "STALL 测试台",
            group = "调试",
            urls = valid.mapIndexed { index, url -> StreamUrl(url = url, source = "stall-test", rank = index + 1)
            },
            hot = true,)
    }
}
