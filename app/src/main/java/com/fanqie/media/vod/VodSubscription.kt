package com.fanqie.media.vod
import android.content.Context
import com.fanqie.media.core.IoGuard
import org.json.JSONObject
data class VodSourceConfig(
    val id: String, val name: String, val apiBase: String, val mirrors: List<String> = emptyList(), val typeMap: Map<MediaType, Int> = emptyMap(),
    val shortDramaTypes: List<Int> = emptyList(), val searchEnabled: Boolean = true, val priority: Int = 0, val needsReferer: Boolean = false,
    val headers: Map<String, String> = emptyMap(), val proxyDefault: Boolean = false, val hasAd: Boolean? = null
) { fun typeId(type: MediaType): Int? = typeMap[type] }
data class HomeSection(val id: String, val title: String, val category: MediaType, val sourceId: String, val sort: String = "time", val page: Int = 1, val limit: Int = 20)
data class VodSubscription(
    val version: Int, val sources: List<VodSourceConfig>, val hitProbes: List<String>, val homeSections: List<HomeSection> = emptyList(),
    val proxyBase: String? = null) {
    companion object {
        const val ASSET = "subscription.json"
        private const val TAG = "FanqieRoute"
        fun load(context: Context): VodSubscription {
            IoGuard.warnIfMainThread(TAG, ASSET)
            return context.assets.open(ASSET).bufferedReader().use { parse(it.readText()) }
        }
        fun parse(json: String): VodSubscription {
            val root = JSONObject(json)
            val vod = root.optJSONObject("categories")?.optJSONObject("vod") ?: return VodSubscription(root.optInt("version", 0), emptyList(), emptyList())
            return parseVod(vod, root.optInt("version", 0))
        }
        fun parseRemote(json: String): VodSubscription {
            val root = JSONObject(json)
            if (!root.has("vod_version") || root.isNull("vod_version")) { throw IllegalArgumentException("vod_version missing") }
            val version = root.optInt("vod_version", 0)
            require(version > 0) { "vod_version invalid" }
            val vod = root.optJSONObject("categories")?.optJSONObject("vod") ?: throw IllegalArgumentException("categories.vod missing")
            val parsed = parseVod(vod, version)
            require(parsed.sources.isNotEmpty()) { "categories.vod.sources empty" }
            return parsed
        }
        private fun parseVod(vod: JSONObject, version: Int): VodSubscription {
            val sources = vod.optJSONArray("sources").let { array ->
                if (array == null) emptyList() else (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let(::parseSource)
                }
            }
            val probes = vod.optJSONObject("probe")?.optJSONArray("hit_probes").let { array ->
                    if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optString(it).trim().takeIf(String::isNotEmpty) }
                }
            val sections = vod.optJSONObject("home")?.optJSONArray("sections").let { array ->
                    if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::parseSection) }
                }
            val proxy = vod.optJSONObject("proxy")
            val proxyBase = proxy?.optString("base")?.trim()?.takeIf { it.isNotEmpty() } ?: vod.optString("proxy_base").trim().takeIf { it.isNotEmpty() }
            return VodSubscription(version = version, sources = sources, hitProbes = probes, homeSections = sections, proxyBase = proxyBase)
        }
        private fun parseSection(item: JSONObject): HomeSection? {
            val id = item.optString("id").trim()
            val title = item.optString("title").trim()
            val sourceId = item.optString("source").trim()
            val category = MediaType.fromWire(item.optString("category").trim()) ?: return null
            if (id.isEmpty() || title.isEmpty() || sourceId.isEmpty()) return null
            val sort = item.optString("sort").trim().takeIf { it.isNotEmpty() } ?: "time"
            val page = item.optInt("pg", 1).coerceAtLeast(1)
            val limit = item.optInt("n", 20).coerceIn(1, 60)
            return HomeSection(id = id, title = title, category = category, sourceId = sourceId, sort = sort, page = page, limit = limit)
        }
        private fun parseSource(item: JSONObject): VodSourceConfig? {
            val id = item.optString("id").trim()
            val apiBase = item.optString("api_base").trim()
            if (id.isEmpty() || apiBase.isEmpty()) return null
            val typeMap = buildMap {
                val map = item.optJSONObject("type_map") ?: return@buildMap
                MediaType.entries.forEach { type -> val value = map.optInt(type.wire, -1)
                    if (value > 0) put(type, value)
                }
            }
            val headers = buildMap {
                val map = item.optJSONObject("headers") ?: return@buildMap
                map.keys().forEach { key -> put(key, map.optString(key)) }
            }
            val mirrors = item.optJSONArray("mirrors").let { array ->
                if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optString(it).trim().takeIf(String::isNotEmpty) }
            }
            return VodSourceConfig(
                id = id,
                name = item.optString("name").trim().ifEmpty { id },
                apiBase = apiBase,
                mirrors = mirrors,
                typeMap = typeMap,
            shortDramaTypes = item.optJSONArray("shortdrama_types").let { array ->
                if (array == null) emptyList()
                else (0 until array.length()).mapNotNull { index ->
                    array.optInt(index, -1).takeIf { it > 0 }
                }.distinct()
            },
            searchEnabled = if (item.has("search")) item.optBoolean("search") else true,
                priority = item.optInt("priority", 0),
                needsReferer = item.optBoolean("needs_referer", false),
                headers = headers,
                proxyDefault = item.optBoolean("proxy_default", false),
                hasAd = if (item.has("has_ad")) item.optBoolean("has_ad") else null,)
        }
    }
}
