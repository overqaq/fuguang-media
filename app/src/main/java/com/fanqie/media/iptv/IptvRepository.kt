package com.fanqie.media.iptv
import android.content.Context
import android.util.Log
import com.fanqie.media.core.*
import com.fanqie.media.source.*
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject
data class IptvAsset(val channels: List<IptvChannel>, val subscription: IptvSubscription)
class IptvRepository(private val context: Context) {
    fun loadBundled(): IptvAsset = load(null)
    fun load(subscriptionOverride: IptvSubscription?): IptvAsset {
        IoGuard.warnIfMainThread(TAG, "subscription.json + iptv/cn_prefiltered.m3u")
        val requested = subscriptionOverride ?: loadSubscription()
        val remoteRequested = !SourceM3uPolicy.isBundled(requested.assetUrl)
        val subscription = if (remoteRequested) {
            Log.w(TAG, "IPTV_M3U_REMOTE_IGNORED host=" + "${SourceM3uPolicy.hostOf(requested.assetUrl) ?: "unknown"} " + "fallback=${SourceM3uPolicy.BUNDLED_M3U}")
            requested.copy(assetUrl = SourceM3uPolicy.BUNDLED_M3U)
        } else { requested }
        val cached = parsedCache[subscription.assetUrl]
        val (channels, parsedCount) = if (cached != null) {
            cached
        } else {
            val text = readSource(subscription.assetUrl)
            val entries = IptvParser.parse(text, "prefilter")
            val parsedChannels = groupEntries(entries)
            val filtered = LiveScope.filter(parsedChannels)
            val pair = filtered to parsedChannels.size
            parsedCache[subscription.assetUrl] = pair
            pair
        }
        Log.i(
            TAG,
            "IPTV_ASSET channels=${channels.size} urls=${channels.sumOf { it.urls.size }} " + "source=${subscription.assetUrl} scope_kept=${channels.size} " + "scope_dropped=${parsedCount - channels.size}" + if (remoteRequested) " requested_remote_ignored=true" else ""
        )
        return IptvAsset(channels, subscription)
    }
    fun groupEntries(entries: List<ParsedEntry>): List<IptvChannel> {
        val grouped = LinkedHashMap<String, MutableList<ParsedEntry>>()
        for (entry in entries) {
            if (entry.url.isBlank()) continue
            val key = ChannelNormalizer.normalize(entry.name)
            if (key.isBlank()) continue
            grouped.getOrPut(key) { mutableListOf() }.add(entry)
        }
        val channels = grouped.map { (key, rows) ->
            val ordered = rows.distinctBy { it.url }.sortedBy { it.rank }
            IptvChannel(
                id = key,
                name = displayName(key, ordered),
                group = rows.map { it.group }.filter { it.isNotBlank() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "其他",
                logo = ordered.firstNotNullOfOrNull { it.logo },
                urls = ordered.map { StreamUrl(url = it.url, headers = it.headers, source = it.source, rank = it.rank) },
                hot = when {
                    ordered.any { it.hot == true } -> true
                    ordered.any { it.hot == false } -> false
                    else -> null
                },)
        }
        return IptvChannelSorter.sort(channels)
    }
    private fun displayName(normalized: String, rows: List<ParsedEntry>): String {
        if (CCTV_NAME_REGEX.matches(normalized)) { return normalized.uppercase().replace("CCTV", "CCTV-") }
        return rows.map { it.name.trim() }.filter { it.isNotBlank() }.minByOrNull { it.length } ?: normalized
    }
    private fun loadSubscription(): IptvSubscription {
        val fallback = IptvSubscription("asset://iptv/cn_prefiltered.m3u", SourceContract.DEFAULT_IPTV.epgUrl)
        return runCatching {
            val text = context.assets.open("subscription.json").bufferedReader().use { it.readText() }
            val root = JSONObject(text)
            val iptv = root.optJSONObject("categories")?.optJSONObject("iptv") ?: return@runCatching fallback
            val mirrors = mutableListOf<String>()
            iptv.optJSONArray("mirrors")?.let { array ->
                for (i in 0 until array.length()) { val value = array.optString(i); if (value.isNotBlank()) mirrors += value }
            }
            IptvSubscription(
                assetUrl = SourceM3uPolicy.effectiveAssetUrl(
                    iptv.optString("url").ifBlank { fallback.assetUrl },),
                epgUrl = iptv.optString("epg").takeIf { it.isNotBlank() } ?: SourceContract.DEFAULT_IPTV.epgUrl,
                mirrors = mirrors,)
        }.getOrElse {
            Log.w(TAG, "SUBSCRIPTION_FALLBACK err=${it.message}")
            fallback
        }
    }
    private fun readSource(url: String): String {
        require(url.startsWith("asset://")) { "IPTV m3u must be a bundled asset: $url" }
        val path = url.removePrefix("asset://")
        return context.assets.open(path).bufferedReader().use { it.readText() }
    }
    companion object {
        const val TAG = "FanqieRoute"
        private val CCTV_NAME_REGEX = Regex("cctv\\d+\\+?")
        private val parsedCache = ConcurrentHashMap<String, Pair<List<IptvChannel>, Int>>()
    }
}
object IptvChannelSorter {
    private val CCTV_NUM_REGEX = Regex("cctv(\\d+)\\+?")
    fun sort(channels: List<IptvChannel>): List<IptvChannel> = channels.sortedWith(
            compareByDescending<IptvChannel> { priority(it) }.thenBy { it.name },)
    private fun priority(channel: IptvChannel): Int {
        val id = channel.id
        if (id == "cctv1") return 10_000
        val cctv = CCTV_NUM_REGEX.matchEntire(id)
        if (cctv != null) { val number = cctv.groupValues[1].toIntOrNull() ?: 99; return 9_000 + (100 - number).coerceIn(0, 99) }
        if (id.contains("卫视")) return 8_000
        if (channel.group.contains("央视")) return 8_500
        if (channel.group.contains("卫视")) return 7_000
        if (channel.name.any { it in '一'..'鿿' } || channel.group.any { it in '一'..'鿿' }) { return 6_000 }
        return 5_000
    }
}
