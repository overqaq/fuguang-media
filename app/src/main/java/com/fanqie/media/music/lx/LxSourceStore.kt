package com.fanqie.media.music.lx
import android.content.Context
import android.util.Log
import com.fanqie.media.core.SharedHttpClient
import kotlinx.coroutines.*
import okhttp3.*
import org.json.*
import java.io.File
import java.util.concurrent.TimeUnit
class LxSourceStore(private val context: Context) {
    private val dir = File(context.filesDir, "lx")
    private val prefs = context.getSharedPreferences("lx_sources", Context.MODE_PRIVATE)
    private val client = SharedHttpClient.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    data class Entry(
        val id: String, val name: String, val version: String, val url: String, val builtin: Boolean, val enabled: Boolean, val sources: List<String>,
        val dispatched: Boolean = false, val sha256: String = "")
    fun enabled(): List<Entry> = all().filter { it.enabled }
    fun all(): List<Entry> {
        val user = readIndex()
        val disabled = prefs.getStringSet(KEY_DISABLED, emptySet()).orEmpty()
        val builtin = builtinNames().mapNotNull { name ->
            val raw = runCatching { context.assets.open("$ASSET_DIR/$name").reader().readText() }.getOrNull() ?: return@mapNotNull null
            val script = LxScript.parse(name.removeSuffix(".js"), raw) ?: return@mapNotNull null
            Entry(id = script.id, name = script.name, version = script.version, url = "", builtin = true, enabled = script.id !in disabled, sources = script.sources)
        }
        return builtin + user.map { entry -> entry.copy(enabled = entry.id !in disabled) }
    }
    suspend fun addDispatched(url: String, expectedSha: String): Result<Entry> = withContext(Dispatchers.IO) {
        val existing = readIndex().firstOrNull { it.url == url && expectedSha.isNotBlank() && it.sha256 == expectedSha }
        if (existing != null) return@withContext Result.success(existing)
        val text = runCatching {
            val request = Request.Builder().url(url).header(UA_HEADER, UA_VALUE).build()
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                response.body?.string().orEmpty()
            }
        }.getOrElse { error ->
            return@withContext Result.failure(IllegalStateException("派发下载失败：${error.message}", error))
        }
        val sha = sha256Of(text)
        if (expectedSha.isNotBlank() && !sha.equals(expectedSha, ignoreCase = true)) {
            Log.i(TAG, "MUSIC_LX_DISPATCH sha 不匹配 url=${url.take(80)} want=$expectedSha got=$sha")
            return@withContext Result.failure(IllegalStateException("sha256 不匹配"))
        }
        saveText(text, url, dispatched = true, sha = sha)
    }
    suspend fun addFromUrl(url: String): Result<Entry> = withContext(Dispatchers.IO) {
        val text = runCatching {
            val request = Request.Builder().url(url.trim()).header(UA_HEADER, UA_VALUE).build()
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                response.body?.string().orEmpty()
            }
        }.getOrElse { error ->
            Log.i(TAG, "MUSIC_LX_STORE add_url 失败 ${error.message} url=${url.take(90)}")
            return@withContext Result.failure(IllegalStateException("下载失败：${error.message}", error))
        }
        saveText(text, url.trim())
    }
    suspend fun addFromText(text: String): Result<Entry> = withContext(Dispatchers.IO) {
        runCatching { saveText(text, "").getOrThrow() }
    }
    fun remove(id: String) {
        val kept = readIndex().filterNot { it.id == id }
        writeIndex(kept)
        runCatching { File(dir, "$id.js").delete() }
        Log.i(TAG, "MUSIC_LX_STORE remove id=$id left=${kept.size}")
    }
    fun setEnabled(id: String, enabled: Boolean) {
        val disabled = prefs.getStringSet(KEY_DISABLED, emptySet()).orEmpty().toMutableSet()
        if (enabled) disabled.remove(id) else disabled.add(id)
        prefs.edit().putStringSet(KEY_DISABLED, disabled).apply()
        Log.i(TAG, "MUSIC_LX_STORE enable id=$id on=${if (enabled) 1 else 0}")
    }
    fun rawOf(entry: Entry): String? = if (entry.builtin) {
        runCatching { context.assets.open("$ASSET_DIR/${entry.id}.js").reader().readText() }.getOrNull()
    } else {
        runCatching { File(dir, "${entry.id}.js").readText() }.getOrNull()
    }
    private fun saveText(text: String, url: String, dispatched: Boolean = false, sha: String = ""): Result<Entry> {
        val script = LxScript.parse("user-${System.currentTimeMillis() / 1000}", text)
            ?: return Result.failure(IllegalStateException("这不是洛雪音源脚本（没找到 globalThis.lx）"))
        if (script.id.isBlank()) return Result.failure(IllegalStateException("脚本缺 @name"))
        dir.mkdirs()
        File(dir, "${script.id}.js").writeText(text)
        val entry = Entry(
            id = script.id,
            name = script.name,
            version = script.version,
            url = url,
            builtin = false,
            enabled = true,
            sources = script.sources,
            dispatched = dispatched,
            sha256 = sha.ifBlank { sha256Of(text) },)
        writeIndex(readIndex().filterNot { it.id == script.id } + entry)
        Log.i(
            TAG,
            "MUSIC_LX_STORE add id=${script.id} name=${script.name} version=${script.version} " + "sources=${script.sources.joinToString(",")} bytes=${text.length}",
        )
        return Result.success(entry)
    }
    private fun readIndex(): List<Entry> {
        val raw = prefs.getString(KEY_INDEX, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> val obj = array.optJSONObject(i) ?: return@mapNotNull null
            Entry(
                id = obj.optString("id"),
                name = obj.optString("name"),
                version = obj.optString("version"),
                url = obj.optString("url"),
                builtin = false,
                enabled = obj.optBoolean("enabled", true),
                sources = obj.optJSONArray("sources").let { list ->
                    list?.let { (0 until it.length()).map { n -> it.optString(n) } } ?: emptyList()
                },
                dispatched = obj.optBoolean("dispatched", false),
                sha256 = obj.optString("sha256"),)
        }.filter { it.id.isNotBlank() }
    }
    private fun writeIndex(entries: List<Entry>) {
        val array = JSONArray()
        entries.forEach { entry -> array.put(
                JSONObject().put("id", entry.id).put("name", entry.name).put("version", entry.version).put("url", entry.url).put("enabled", entry.enabled)
                    .put("dispatched", entry.dispatched).put("sha256", entry.sha256).put("sources", JSONArray(entry.sources)),)
        }
        prefs.edit().putString(KEY_INDEX, array.toString()).apply()
    }
    private fun sha256Of(text: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun builtinNames(): List<String> = (runCatching { context.assets.list(ASSET_DIR)?.toList() }.getOrNull() ?: emptyList())
            .filter { it.endsWith(".js") && !it.startsWith(SMOKE_PREFIX) }.sorted()
    private companion object {
        const val TAG = "FanqieRoute"
        const val ASSET_DIR = "lx"
        const val KEY_INDEX = "index"
        const val KEY_DISABLED = "disabled"
        const val SMOKE_PREFIX = "smoke"
        const val UA_HEADER = "User-Agent"
        const val UA_VALUE = "Mozilla/5.0 (Linux; Android 10) lx-music"
    }
}
