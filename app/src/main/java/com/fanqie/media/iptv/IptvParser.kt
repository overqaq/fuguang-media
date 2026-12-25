package com.fanqie.media.iptv
import org.json.*
object IptvParser {
    private val attrRegex = Regex("([\\w-]+)=\"([^\"]*)\"")
    private val extInfNameRegex = Regex(",(.*)$")
    fun detect(text: String): String {
        val head = text.trimStart()
        if (head.startsWith("#EXTM3U") || text.contains("#EXTINF")) return "m3u"
        if (head.startsWith("{") || head.startsWith("[")) return "json"
        if (text.contains("#genre#") || text.lineSequence().any { it.contains(",") && it.contains("http") }) return "txt"
        return "m3u"
    }
    fun parse(text: String, sourceName: String): List<ParsedEntry> = when (detect(text)) {
        "json" -> parseJson(text, sourceName)
        "txt" -> parseTxt(text, sourceName)
        else -> parseM3u(text, sourceName)
    }
    private fun parseM3u(text: String, sourceName: String): List<ParsedEntry> {
        val entries = mutableListOf<ParsedEntry>()
        var name = ""
        var group = ""
        var logo: String? = null
        var rank = 1
        var entrySource = sourceName
        var headers = mutableMapOf<String, String>()
        var hot: Boolean? = null
        var active = false
        fun emit(rawUrl: String) {
            val (url, inlineHeaders) = splitUrlHeaders(rawUrl)
            if (url.isBlank()) return
            val allHeaders = LinkedHashMap<String, String>()
            allHeaders.putAll(headers)
            allHeaders.putAll(inlineHeaders)
            entries += ParsedEntry(
                name = name.ifBlank { sourceName },
                group = group,
                url = url,
                headers = allHeaders,
                source = entrySource,
                rank = rank,
                logo = logo,
                hot = hot,)
            rank += 1
        }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF") -> {
                    val attrs = attrRegex.findAll(line).associate { it.groupValues[1] to it.groupValues[2] }
                    name = attrs["tvg-name"] ?: attrs["tvg-id"] ?: extInfNameRegex.find(line)?.groupValues?.get(1)?.trim().orEmpty()
                    group = attrs["group-title"].orEmpty()
                    logo = attrs["tvg-logo"]
                    rank = attrs["x-rank"]?.toIntOrNull() ?: 1
                    entrySource = attrs["x-source"]?.takeIf { it.isNotBlank() } ?: sourceName
                    hot = parseHotFlag(attrs["x-hot"] ?: attrs["hot"])
                    headers = mutableMapOf()
                    active = true
                }
                line.startsWith("#EXTVLCOPT:") -> {
                    val opt = line.substringAfter(":").trim()
                    if (opt.contains("=")) {
                        val key = opt.substringBefore("=").trim().lowercase()
                        val value = opt.substringAfter("=").trim()
                        when (key) {
                            "http-user-agent" -> headers["User-Agent"] = value
                            "http-referrer", "http-referer" -> headers["Referer"] = value
                            "http-origin" -> headers["Origin"] = value
                        }
                    }
                }
                !line.startsWith("#") && active -> emit(line)
            }
        }
        return entries
    }
    private fun parseTxt(text: String, sourceName: String): List<ParsedEntry> {
        val entries = mutableListOf<ParsedEntry>()
        var group = ""
        val hasGenre = text.contains("#genre#")
        for (raw in text.lineSequence()) {
            val line = raw.trim().replace('，', ',')
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(",")
            if (parts.size >= 2 && parts[1].trim() == "#genre#") { group = parts[0].trim(); continue }
            if (!line.contains(",")) continue
            val name = line.substringBefore(",").trim()
            val rest = line.substringAfter(",")
            if (!hasGenre && !rest.trim().lowercase().startsWith("http") && !rest.trim().lowercase().startsWith("rtsp")) { continue }
            rest.split("#").forEachIndexed { index, piece -> val (url, headers) = splitUrlHeaders(piece)
                if (url.isNotBlank()) { entries += ParsedEntry(name, group, url, headers, sourceName, index + 1, null) }
            }
        }
        return entries
    }
    private fun parseJson(text: String, sourceName: String): List<ParsedEntry> {
        val entries = mutableListOf<ParsedEntry>()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return entries
        val groups: JSONArray = root.optJSONArray("groups") ?: return entries
        for (i in 0 until groups.length()) {
            val group = groups.optJSONObject(i) ?: continue
            val groupName = group.optString("name")
            val channels = group.optJSONArray("channel") ?: group.optJSONArray("channels") ?: continue
            for (j in 0 until channels.length()) {
                val channel = channels.optJSONObject(j) ?: continue
                val name = channel.optString("name")
                val hot = if (channel.has("hot")) channel.optBoolean("hot", false) else null
                val urls = channel.optJSONArray("urls")
                if (urls != null) {
                    for (k in 0 until urls.length()) {
                        val (url, headers) = splitUrlHeaders(urls.optString(k))
                        if (url.isNotBlank()) { entries += ParsedEntry(name, groupName, url, headers, sourceName, k + 1, null, hot) }
                    }
                } else {
                    val (url, headers) = splitUrlHeaders(channel.optString("url"))
                    if (url.isNotBlank()) { entries += ParsedEntry(name, groupName, url, headers, sourceName, 1, null, hot) }
                }
            }
        }
        return entries
    }
    private fun parseHotFlag(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        null, "" -> null
        "1", "true", "yes", "hot" -> true
        "0", "false", "no", "cold" -> false
        else -> null
    }
    private fun splitUrlHeaders(raw: String): Pair<String, Map<String, String>> {
        var url = raw.trim()
        var headers: Map<String, String> = emptyMap()
        if (url.contains("|")) { headers = parseHeaderBlob(url.substringAfter("|")); url = url.substringBefore("|").trim() }
        if (url.contains("$")) {
            val head = url.substringBefore("$")
            val blob = url.substringAfter("$")
            if (head.startsWith("http") && (blob.contains("=") || blob.contains("@"))) { url = head; headers = headers + parseHeaderBlob(blob) }
        }
        return url to headers
    }
    private fun parseHeaderBlob(blob: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        blob.split("&", "|").forEach { part ->
            if (part.isBlank()) return@forEach
            val key: String
            val value: String
            if (part.contains("@")) {
                key = part.substringBefore("@").trim()
                value = part.substringAfter("@").trim()
            } else if (part.contains("=")) {
                key = part.substringBefore("=").trim()
                value = part.substringAfter("=").trim()
            } else { return@forEach }
            if (key.isNotEmpty()) headers[key] = value
        }
        return headers
    }
}
