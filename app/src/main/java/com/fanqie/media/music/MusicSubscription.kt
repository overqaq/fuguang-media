package com.fanqie.media.music
import android.content.Context
import com.fanqie.media.core.IoGuard
import org.json.*
data class MusicSubscription(val version: Int, val sources: List<MusicSourceConfig>, val hitProbes: List<String>, val charts: List<MusicChart>) {
    fun source(id: String): MusicSourceConfig? = sources.firstOrNull { it.id == id }
    fun enabledSources(enabledIds: Set<String>?): List<MusicSourceConfig> = sources
            .filter { source -> if (enabledIds == null) source.enabledByDefault else source.id in enabledIds }.sortedByDescending { it.priority }
    companion object {
        const val PROTOCOL = "fanqie_music_v1"
        private const val TAG = "FanqieRoute"
        fun parse(root: JSONObject): MusicSubscription {
            val music = root.optJSONObject("categories")?.optJSONObject("music") ?: return MusicSubscription(0, emptyList(), emptyList(), emptyList())
            return parseBlock(music)
        }
        fun parseBlock(music: JSONObject): MusicSubscription {
            val protocol = music.optString("protocol")
            if (protocol.isNotEmpty() && protocol != PROTOCOL) {
                android.util.Log.w(TAG, "MUSIC_PROTOCOL_UNSUPPORTED $protocol")
                return MusicSubscription(0, emptyList(), emptyList(), emptyList())
            }
            val sources = music.optJSONArray("sources").orEmpty().let { array ->
                (0 until array.length()).mapNotNull { index ->
                    runCatching { parseSource(array.optJSONObject(index) ?: return@mapNotNull null) }
                        .onFailure { android.util.Log.w(TAG, "MUSIC_SOURCE_BAD ${it.message}") }.getOrNull()
                }
            }
            val charts = music.optJSONArray("charts").orEmpty().let { array ->
                (0 until array.length()).mapNotNull { index -> val obj = array.optJSONObject(index) ?: return@mapNotNull null
                    val sourceId = obj.optString("source")
                    val chartId = obj.optString("chart_id")
                    if (sourceId.isBlank() || chartId.isBlank()) return@mapNotNull null
                    MusicChart(
                        id = obj.optString("id").ifBlank { chartId },
                        name = obj.optString("name").ifBlank { "榜单" },
                        sourceId = sourceId,
                        upstreamId = chartId,)
                }
            }
            val probes = music.optJSONArray("hit_probes").orEmpty().let { array ->
                (0 until array.length()).mapNotNull { index -> array.optString(index)?.takeIf { it.isNotBlank() } }
            }
            return MusicSubscription(version = music.optInt("version", 0), sources = sources, hitProbes = probes, charts = charts)
        }
        fun parseSource(obj: JSONObject): MusicSourceConfig {
            val id = obj.optString("id").requireName("id")
            val rawBase = obj.optString("base").ifBlank {
                obj.optJSONArray("urls")?.optJSONObject(0)?.optString("url").orEmpty()
            }
            val base = rawBase.requireName("base")
            val caps = obj.optJSONArray("caps").orEmpty().let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optString(index)?.uppercase()?.let { name ->
                        runCatching { MusicCapability.valueOf(name) }.getOrNull()
                    }
                }
            }.toSet()
            val endpoints = mutableMapOf<MusicCapability, MusicEndpoint>()
            obj.optJSONObject("endpoints")?.let { block ->
                block.keys().forEach { key ->
                    val capability = runCatching { MusicCapability.valueOf(key.uppercase()) }.getOrNull() ?: return@forEach
                    val endpoint = block.optJSONObject(key) ?: return@forEach
                    endpoints[capability] = parseEndpoint(capability, endpoint)
                }
            }
            val qualities = obj.optJSONArray("qualities").orEmpty().let { array ->
                (0 until array.length()).mapNotNull { index -> MusicQuality.fromWire(array.optString(index)) }
            }.toSet().ifEmpty { setOf(MusicQuality.LOW, MusicQuality.HIGH) }
            return MusicSourceConfig(
                id = id,
                name = obj.optString("name").ifBlank { id },
                base = base.trimEnd('/'),
                priority = obj.optInt("priority", 0),
                headers = obj.optJSONObject("headers").toStringMap(),
                capabilities = caps,
                endpoints = endpoints,
                qualities = qualities,
                enabledByDefault = obj.optBoolean("enabled", true),)
        }
        private fun parseEndpoint(capability: MusicCapability, obj: JSONObject): MusicEndpoint {
            val query = obj.optJSONObject("query").toStringMap()
            val fields = obj.optJSONObject("fields").toStringMap()
            val meta = obj.optJSONObject("meta").toStringMap()
            return MusicEndpoint(
                path = obj.optString("path").trim(),
                method = obj.optString("method").ifBlank { "GET" }.uppercase(),
                query = query,
                list = obj.optString("list").trim(),
                fields = fields,
                capability = capability,
                meta = meta,)
        }
        private fun JSONArray?.orEmpty(): JSONArray = this ?: JSONArray()
        private fun JSONObject?.toStringMap(): Map<String, String> {
            if (this == null) return emptyMap()
            return buildMap { keys().forEach { key -> put(key, optString(key)) } }
        }
        private fun String.requireName(field: String): String {
            require(trim().isNotEmpty()) { "missing $field" }
            return trim()
        }
    }
}
class MusicSourceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    fun userSources(): List<MusicSourceConfig> = synchronized(LOCK) {
        val raw = prefs.getString(KEY_SOURCES, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index -> val obj = array.optJSONObject(index) ?: return@mapNotNull null
                runCatching { MusicSubscription.parseSource(obj) }.getOrNull()?.copy(userAdded = true)
            }
        }.getOrDefault(emptyList())
    }
    fun merge(builtin: List<MusicSourceConfig>): List<MusicSourceConfig> {
        val user = userSources()
        val userIds = user.map { it.id }.toSet()
        return (builtin.filterNot { it.id in userIds } + user).sortedByDescending { it.priority }
    }
    fun add(source: MusicSourceConfig): Result<Unit> = synchronized(LOCK) {
        runCatching {
            val current = userSources().toMutableList()
            current.removeAll { it.id == source.id }
            current += source.copy(userAdded = true)
            val array = JSONArray()
            current.forEach { array.put(serialize(it)) }
            prefs.edit().putString(KEY_SOURCES, array.toString()).apply()
        }
    }
    fun remove(id: String): Unit = synchronized(LOCK) {
        val current = userSources().filterNot { it.id == id }
        val array = JSONArray()
        current.forEach { array.put(serialize(it)) }
        prefs.edit().putString(KEY_SOURCES, array.toString()).apply()
    }
    private fun serialize(source: MusicSourceConfig): JSONObject = JSONObject().apply {
        put("id", source.id)
        put("name", source.name)
        put("base", source.base)
        put("priority", source.priority)
        put("caps", JSONArray(source.capabilities.map { it.name.lowercase() }))
        put("qualities", JSONArray(source.qualities.map { it.wire }))
        put("headers", JSONObject(source.headers))
        put("endpoints", JSONObject().apply {
            source.endpoints.forEach { (capability, endpoint) ->
                put(capability.name.lowercase(), JSONObject().apply {
                    put("path", endpoint.path)
                    put("method", endpoint.method)
                    put("list", endpoint.list)
                    put("query", JSONObject(endpoint.query))
                    put("fields", JSONObject(endpoint.fields))
                    if (endpoint.meta.isNotEmpty()) put("meta", JSONObject(endpoint.meta))
                })
            }
        })
    }
    companion object {
        private val LOCK = Any()
        private const val NAME = "music_sources"
        private const val KEY_SOURCES = "user_sources"
    }
}
