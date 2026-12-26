package com.fanqie.media.source
import android.util.Log
import com.fanqie.media.iptv.IptvSubscription
import java.security.MessageDigest
import org.json.*
object SourceParser {
    fun parseNetwork(
        json: String,
        onUnknownState: (String) -> Unit = { warnUnknownState(it) },
        onUnknownField: (String, String) -> Unit = { scope, name -> warnUnknownField(scope, name) },
    ): Result<SourcePayload> = runCatching {
        val root = JSONObject(json)
        warnUnknownFields(root, "root", ROOT_FIELDS, onUnknownField)
        val version = versionValue(root) ?: throw IllegalArgumentException("version missing")
        val categories = root.optJSONObject("categories")
        categories?.let { warnUnknownFields(it, "categories", CATEGORY_FIELDS, onUnknownField) }
        val iptv = categories?.optJSONObject("iptv")
        iptv?.let { warnUnknownFields(it, "categories.iptv", IPTV_FIELDS, onUnknownField) }
        val sourcesArray = iptv?.optJSONArray("sources") ?: root.optJSONArray("sources")
        val channelsArray = iptv?.optJSONArray("channels") ?: root.optJSONArray("channels")
        val parsed = when {
            sourcesArray != null && sourcesArray.length() > 0 -> {
                val entries = parseEntries(sourcesArray, onUnknownState, onUnknownField)
                Parsed(entries, hotFromEntries(entries))
            }
            channelsArray != null && channelsArray.length() > 0 -> parseChannels(channelsArray, onUnknownState, onUnknownField)
            else -> throw IllegalArgumentException("categories.iptv.sources/channels empty")
        }
        require(parsed.entries.isNotEmpty()) { "categories.iptv.sources/channels empty" }
        SourcePayload(
            version = version, minClientVersion = firstString(root, "min_client_version", "min_client"),
            subscription = parseSubscription(iptv) ?: SourceContract.DEFAULT_IPTV, sources = parsed.entries, hotChannelIds = parsed.hotChannelIds,
            generatedAt = longValue(root, "generatedAt") ?: 0L, expiresAt = longValue(root, "expiresAt") ?: 0L,
            region = regionLabel(root.optJSONObject("region")), alive = intValue(root, "alive") ?: -1, deadCount = intValue(root, "deadCount") ?: -1)
    }
    fun parseBuiltin(
        json: String?,
        onUnknownState: (String) -> Unit = { warnUnknownState(it) },
        onUnknownField: (String, String) -> Unit = { scope, name -> warnUnknownField(scope, name) },
    ): SourcePayload {
        val fallback = SourcePayload(version = "0", minClientVersion = "", subscription = SourceContract.DEFAULT_IPTV, sources = emptyList())
        if (json.isNullOrBlank()) return fallback
        return runCatching {
            val root = JSONObject(json)
            warnUnknownFields(root, "root", ROOT_FIELDS, onUnknownField)
            val categories = root.optJSONObject("categories")
            categories?.let { warnUnknownFields(it, "categories", CATEGORY_FIELDS, onUnknownField) }
            val iptv = categories?.optJSONObject("iptv")
            iptv?.let { warnUnknownFields(it, "categories.iptv", IPTV_FIELDS, onUnknownField) }
            val sourcesArray = iptv?.optJSONArray("sources")
            val channelsArray = iptv?.optJSONArray("channels")
            val parsed = when {
                sourcesArray != null && sourcesArray.length() > 0 -> {
                    val entries = parseEntries(sourcesArray, onUnknownState, onUnknownField)
                    Parsed(entries, hotFromEntries(entries))
                }
                channelsArray != null && channelsArray.length() > 0 -> parseChannels(channelsArray, onUnknownState, onUnknownField)
                else -> Parsed(emptyList(), emptySet())
            }
            SourcePayload(
                version = versionValue(root) ?: "0", minClientVersion = firstString(root, "min_client_version", "min_client"),
                subscription = parseSubscription(iptv) ?: SourceContract.DEFAULT_IPTV, sources = parsed.entries, hotChannelIds = parsed.hotChannelIds,
                generatedAt = longValue(root, "generatedAt") ?: 0L, expiresAt = longValue(root, "expiresAt") ?: 0L,
                region = regionLabel(root.optJSONObject("region")), alive = intValue(root, "alive") ?: -1,
                deadCount = intValue(root, "deadCount") ?: -1)
        }.getOrDefault(fallback)
    }
    fun parseEntries(
        array: JSONArray,
        onUnknownState: (String) -> Unit = { warnUnknownState(it) },
        onUnknownField: (String, String) -> Unit = { scope, name -> warnUnknownField(scope, name) },
    ): List<SourceEntry> {
        val rows = mutableListOf<SourceEntry>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: fail("sources[$index] is not an object")
            warnUnknownFields(item, "sources[$index]", URL_FIELDS, onUnknownField)
            val url = item.optString("url").trim()
            if (url.isEmpty() || !url.contains("://")) {
                fail("sources[$index].url invalid")
            }
            val rawState = if (item.has("state") && !item.isNull("state")) {
                item.optString("state")
            } else { null }
            val state = SourceState.parse(rawState, onUnknownState)
            val retryAfter = longValue(item, "retryAfterMs") ?: 0L
            if (retryAfter < 0L) fail("sources[$index].retryAfterMs<0")
            val retryAt = longValue(item, "retryAt") ?: 0L
            if (retryAt < 0L) fail("sources[$index].retryAt<0")
            val sampleCount = intValue(item, "sampleCount") ?: intValue(item, "samples") ?: 0
            if (sampleCount < 0) fail("sources[$index].sampleCount<0")
            val median = longValue(item, "regionMedianMs") ?: longValue(item, "medianMs")
            if (median != null && median < 0L) fail("sources[$index].medianMs<0")
            val sourceId = firstString(item, "sourceId", "source_id", "id").ifBlank { "src-" + shortHash(url) }
            val hot = if (item.has("hot")) item.optBoolean("hot") else null
            rows += SourceEntry(
                sourceId = sourceId, url = url, name = item.optString("name").trim(),
                channelId = firstString(item, "channelId", "channel_id", "channel"), rank = intValue(item, "rank") ?: 0, state = state,
                retryAfterMs = retryAfter, retryAt = retryAt, regionMedianMs = median, sampleCount = sampleCount,
                lastVerifiedAt = longValue(item, "lastVerifiedAt") ?: 0L, hot = hot)
        }
        return rows
    }
    private fun parseChannels(array: JSONArray, onUnknownState: (String) -> Unit, onUnknownField: (String, String) -> Unit): Parsed {
        val rows = mutableListOf<SourceEntry>()
        val hotChannels = linkedSetOf<String>()
        val channelIds = HashSet<String>()
        for (index in 0 until array.length()) {
            val channel = array.optJSONObject(index) ?: fail("channels[$index] is not an object")
            warnUnknownFields(channel, "channels[$index]", CHANNEL_FIELDS, onUnknownField)
            val channelId = channel.optString("id").trim()
            if (channelId.isEmpty()) fail("channels[$index].id missing")
            if (!channelIds.add(channelId)) fail("channels[$index] duplicate id=$channelId")
            val hot = channel.optBoolean("hot", false)
            if (hot) hotChannels += channelId
            val urls = channel.optJSONArray("urls") ?: fail("channels[$index].urls missing")
            if (urls.length() == 0) fail("channels[$index].urls empty")
            val ranks = HashSet<Int>()
            for (urlIndex in 0 until urls.length()) {
                val item = urls.optJSONObject(urlIndex) ?: fail("channels[$index].urls[$urlIndex] is not an object")
                warnUnknownFields(item, "channels[$index].urls[$urlIndex]", URL_FIELDS, onUnknownField)
                val url = item.optString("url").trim()
                if (url.isEmpty() || !url.contains("://")) {
                    fail("channels[$index].urls[$urlIndex].url invalid")
                }
                val rank = intValue(item, "rank") ?: (urlIndex + 1)
                if (rank < 1) fail("channels[$index].urls[$urlIndex].rank invalid")
                if (!ranks.add(rank)) { fail("channels[$index].urls duplicate rank=$rank") }
                val rawState = if (item.has("state") && !item.isNull("state")) {
                    item.optString("state")
                } else { null }
                val state = SourceState.parse(rawState, onUnknownState)
                val retryAfter = longValue(item, "retryAfterMs") ?: 0L
                if (retryAfter < 0L) fail("channels[$index].urls[$urlIndex].retryAfterMs<0")
                val retryAt = longValue(item, "retryAt") ?: 0L
                if (retryAt < 0L) fail("channels[$index].urls[$urlIndex].retryAt<0")
                val sampleCount = intValue(item, "sampleCount") ?: intValue(item, "samples") ?: 0
                if (sampleCount < 0) fail("channels[$index].urls[$urlIndex].sampleCount<0")
                val median = longValue(item, "regionMedianMs") ?: longValue(item, "medianMs")
                if (median != null && median < 0L) { fail("channels[$index].urls[$urlIndex].medianMs<0") }
                rows += SourceEntry(
                    sourceId = "$channelId#$rank", url = url, name = item.optString("source").trim(), channelId = channelId, rank = rank,
                    state = state, retryAfterMs = retryAfter, retryAt = retryAt, regionMedianMs = median, sampleCount = sampleCount,
                    lastVerifiedAt = longValue(item, "lastVerifiedAt") ?: 0L, hot = hot)
            }
        }
        return Parsed(rows, hotChannels)
    }
    private fun parseSubscription(iptv: JSONObject?): IptvSubscription? {
        if (iptv == null) return null
        val mirrors = mutableListOf<String>()
        iptv.optJSONArray("mirrors")?.let { array ->
            for (index in 0 until array.length()) { val value = array.optString(index).trim(); if (value.isNotEmpty()) mirrors += value }
        }
        val url = iptv.optString("url").trim().ifEmpty { SourceContract.DEFAULT_IPTV.assetUrl }
        return IptvSubscription(
            assetUrl = url,
            epgUrl = iptv.optString("epg").trim().takeIf { it.isNotEmpty() } ?: SourceContract.DEFAULT_IPTV.epgUrl,
            mirrors = mirrors,)
    }
    private fun hotFromEntries(entries: List<SourceEntry>): Set<String> = entries.asSequence().filter { it.hot == true && it.channelId.isNotBlank() }
            .map { it.channelId }.toSet()
    private fun regionLabel(region: JSONObject?): String {
        if (region == null) return ""
        val province = region.optString("province").trim()
        val carrier = region.optString("carrier").trim()
        return when {
            province.isEmpty() && carrier.isEmpty() -> ""
            carrier.isEmpty() -> province
            province.isEmpty() -> carrier
            else -> "$province/$carrier"
        }
    }
    private fun versionValue(root: JSONObject): String? {
        if (!root.has("version") || root.isNull("version")) return null
        return when (val value = root.opt("version")) {
            is Number -> {
                val asDouble = value.toDouble()
                if (asDouble == value.toLong().toDouble()) {
                    value.toLong().toString()
                } else { value.toString() }
            }
            is String -> value.trim().takeIf { it.isNotEmpty() } else -> null
        }
    }
    private fun longValue(obj: JSONObject, key: String): Long? = when {
        !obj.has(key) || obj.isNull(key) -> null
        else -> when (val value = obj.opt(key)) {
            is Number -> value.toLong()
            is String -> value.trim().toLongOrNull()
            else -> null
        }
    }
    private fun intValue(obj: JSONObject, key: String): Int? = longValue(obj, key)?.let { value ->
            if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) null else value.toInt()
        }
    private fun firstString(obj: JSONObject, vararg keys: String): String {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.optString(key).trim()
            if (value.isNotEmpty()) return value
        }
        return ""
    }
    private fun warnUnknownState(raw: String) { Log.w(SourceContract.TAG, "SRC_STATE_WARN unknown_state=$raw action=alive reason=forward_compat") }
    private fun warnUnknownField(scope: String, name: String) {
        Log.w(SourceContract.TAG, "SRC_SCHEMA_WARN unknown_field=$name scope=$scope action=ignore" + " reason=forward_compat")
    }
    private fun warnUnknownFields(obj: JSONObject, scope: String, known: Set<String>, onUnknownField: (String, String) -> Unit) {
        val names = obj.keys()
        while (names.hasNext()) { val name = names.next(); if (name !in known) onUnknownField(scope, name) }
    }
    private val ROOT_FIELDS = setOf("version", "min_client_version", "min_client", "categories", "sources", "channels", "generatedAt", "expiresAt", "region", "alive", "deadCount")
    private val CATEGORY_FIELDS = setOf("iptv", "vod", "music", "manga")
    private val IPTV_FIELDS = setOf("url", "epg", "mirrors", "sources", "channels", "max_channels_per_group")
    private val CHANNEL_FIELDS = setOf("id", "urls", "hot", "group", "name", "logo")
    private val URL_FIELDS = setOf(
        "url", "rank", "source", "state", "retryAfterMs", "retryAt", "sampleCount", "samples", "regionMedianMs", "medianMs", "lastVerifiedAt", "hot",
        "sourceId", "source_id", "id", "name", "channelId", "channel_id", "channel", "evidence")
    private fun fail(reason: String): Nothing = throw IllegalArgumentException(reason)
    private fun shortHash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
    private data class Parsed(val entries: List<SourceEntry>, val hotChannelIds: Set<String>)
}
