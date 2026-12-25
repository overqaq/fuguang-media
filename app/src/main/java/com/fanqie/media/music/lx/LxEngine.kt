package com.fanqie.media.music.lx
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
class LxEngine(private val store: LxSourceStore) {
    private val mutex = Mutex()
    private val runtimes = mutableMapOf<String, LxRuntime>()
    private val failures = mutableMapOf<String, Int>()
    private val cooledUntil = mutableMapOf<String, Long>()
    data class Hit(val scriptId: String, val scriptName: String, val url: String, val quality: String)
    suspend fun musicUrl(title: String, artist: String, album: String, platform: String, extId: String, quality: String, albumId: String = ""): Hit? {
        val entries = withContext(Dispatchers.IO) { store.enabled() }
        if (entries.isEmpty()) return null
        val now = System.currentTimeMillis()
        for (entry in entries) {
            if ((failures[entry.id] ?: 0) >= SKIP_AFTER && (cooledUntil[entry.id] ?: 0L) > now) continue
            val hit = runCatching {
                withContext(Dispatchers.IO) { resolve(entry, title, artist, album, platform, extId, quality, albumId) }
            }.getOrNull()
            if (hit != null) {
                failures[entry.id] = 0
                Log.i(TAG, "MUSIC_LX_ENGINE hit script=${entry.id} platform=$platform quality=$quality " + "url=${hit.url.take(90)}")
                return hit
            }
            val count = (failures[entry.id] ?: 0) + 1
            failures[entry.id] = count
            if (count >= SKIP_AFTER) {
                cooledUntil[entry.id] = now + COOLDOWN_MS
                Log.i(TAG, "MUSIC_LX_ENGINE cooldown script=${entry.id} fails=$count ms=$COOLDOWN_MS")
            }
        }
        Log.i(TAG, "MUSIC_LX_ENGINE miss track=$title platform=$platform scripts=${entries.size}")
        return null
    }
    private suspend fun resolve(entry: LxSourceStore.Entry, title: String, artist: String, album: String, platform: String, extId: String, quality: String, albumId: String): Hit? {
        val runtime = runtimeOf(entry) ?: return null
        val musicInfo = JSONObject().put("name", title).put("singer", artist).put("albumName", album).put("source", platform).put("id", extId).put("mid", "")
        // 酷狗系脚本优先读 musicInfo.hash（星海/星澜/杰翔）；不给 hash 时有些脚本直接判缺参。
        if (platform == "kg") musicInfo.put("hash", extId).put("songmid", extId)
        if (albumId.isNotBlank()) musicInfo.put("albumId", albumId)
        val info = JSONObject().put("type", quality).put("quality", quality).put("source", platform)
            .put("musicInfo", musicInfo)
            .toString()
        val outcome = runtime.musicUrl(platform, info).getOrNull() ?: return null
        val url = outcome.musicUrl() ?: return null
        return Hit(entry.id, entry.name, url, outcome.qualityOf().ifBlank { quality })
    }
    private suspend fun runtimeOf(entry: LxSourceStore.Entry): LxRuntime? = mutex.withLock {
        runtimes[entry.id]?.let { return it }
        val raw = store.rawOf(entry) ?: return null
        val script = LxScript.parse(entry.id, raw) ?: return null
        val runtime = LxRuntime(script)
        val ok = runCatching { runtime.init().getOrThrow() }.isSuccess
        if (!ok) {
            runCatching { runtime.close() }
            Log.i(TAG, "MUSIC_LX_ENGINE init失败 script=${entry.id}")
            return null
        }
        runtimes[entry.id] = runtime
        runtime
    }
    suspend fun release() = mutex.withLock {
        runtimes.values.forEach { runCatching { it.close() } }
        runtimes.clear()
        failures.clear()
        cooledUntil.clear()
    }
    private companion object {
        const val TAG = "FanqieRoute"
        const val SKIP_AFTER = 2
        const val COOLDOWN_MS = 5 * 60_000L
    }
}
