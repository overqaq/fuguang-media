package com.fanqie.media.manga
import android.util.Log
import org.json.*
data class MangaSourceConfig(
    val id: String, val name: String, val protocol: String, val apiBase: String, val mirrors: List<String>, val headers: Map<String, String>,
    val rateIntervalMs: Long, val imageResolution: String, val priority: Int, val nsfw: Boolean, val enabledByDefault: Boolean) {
    val primaryHost: String
        get() = mirrors.firstOrNull() ?: apiBase.substringAfter("://").substringBefore("/")
    companion object {
        const val PROTOCOL_COPYMANGA = "copymanga_v3"
        val COPYMANGA_DEFAULTS = mapOf(
            "Version" to "2026.08.21",
            "Origin" to "https://2025copy.com",
            "Region" to "0",
            "Webp" to "0",
            "platform" to "1",)
        const val DEFAULT_RATE_MS = 600L
        const val DEFAULT_RESOLUTION = "1500"
    }
}
data class MangaSubscription(val version: Int, val sources: List<MangaSourceConfig>, val titleProbes: List<String>, val cacheHours: Int) {
    fun source(id: String): MangaSourceConfig? = sources.firstOrNull { it.id == id }
    fun enabledSources(): List<MangaSourceConfig> = sources.filter { it.enabledByDefault }.sortedByDescending { it.priority }
    companion object {
        const val PROTOCOL = "fanqie_manga_v1"
        private const val TAG = "FanqieRoute"
        private const val DEFAULT_CACHE_HOURS = 6
        fun parse(root: JSONObject): MangaSubscription {
            val manga = root.optJSONObject("categories")?.optJSONObject("manga") ?: return MangaSubscription(0, emptyList(), emptyList(), DEFAULT_CACHE_HOURS)
            return parseBlock(manga)
        }
        fun parseBlock(manga: JSONObject): MangaSubscription {
            val protocol = manga.optString("protocol")
            if (protocol.isNotEmpty() && protocol != PROTOCOL) {
                Log.w(TAG, "MANGA_PROTOCOL_UNSUPPORTED $protocol")
                return MangaSubscription(0, emptyList(), emptyList(), DEFAULT_CACHE_HOURS)
            }
            val sources = manga.optJSONArray("sources").orEmpty().let { array ->
                (0 until array.length()).mapNotNull { index ->
                    runCatching { parseSource(array.optJSONObject(index) ?: return@mapNotNull null) }.onFailure { Log.w(TAG, "MANGA_SOURCE_BAD ${it.message}") }
                        .getOrNull()
                }
            }
            val probes = manga.optJSONObject("probe")?.optJSONArray("title_probes").orEmpty()
                .let { array -> (0 until array.length()).mapNotNull { idx -> array.optString(idx)?.takeIf { it.isNotBlank() } } }
            return MangaSubscription(
                version = manga.optInt("version", 0), sources = sources, titleProbes = probes,
                cacheHours = manga.optInt("cache_hours", DEFAULT_CACHE_HOURS).coerceIn(1, 24 * 7))
        }
        fun parseSource(obj: JSONObject): MangaSourceConfig {
            val id = obj.optString("id").requireNotBlank("id")
            val name = obj.optString("name").requireNotBlank("name")
            val protocol = obj.optString("protocol").requireNotBlank("protocol")
            val apiBase = obj.optString("api_base").requireNotBlank("api_base")
            require(apiBase.startsWith("https://") || apiBase.startsWith("http://")) { "api_base 必须是 http(s) 绝对地址: $apiBase" }
            val mirrors = obj.optJSONArray("mirrors").orEmpty().let { array -> (0 until array.length())
                    .mapNotNull { array.optString(it)?.trim()?.removePrefix("https://")?.removePrefix("http://")?.trimEnd('/') }
                    .filter { it.isNotBlank() }
            }.ifEmpty {
                listOf(apiBase.substringAfter("://").substringBefore("/"))
            }
            val headers = obj.optJSONObject("headers")?.let { o ->
                buildMap { o.keys().forEach { k -> put(k, o.optString(k)) } }
            }.orEmpty()
            return MangaSourceConfig(
                id = id,
                name = name,
                protocol = protocol,
                apiBase = apiBase.trimEnd('/'),
                mirrors = mirrors,
                headers = headers,
                rateIntervalMs = obj.optLong("rate_interval_ms", MangaSourceConfig.DEFAULT_RATE_MS).coerceIn(0L, 60_000L),
                imageResolution = obj.optString("image_resolution").takeIf { it.isNotBlank() } ?: MangaSourceConfig.DEFAULT_RESOLUTION,
                priority = obj.optInt("priority", 0),
                nsfw = obj.optBoolean("nsfw", false),
                enabledByDefault = obj.optBoolean("enabled_by_default", true),)
        }
        private fun String?.requireNotBlank(field: String): String {
            val value = this?.trim().orEmpty()
            require(value.isNotEmpty()) { "缺字段 $field" }
            return value
        }
        private fun JSONArray?.orEmpty(): JSONArray = this ?: JSONArray()
    }
}
