package com.fanqie.media.source
import android.content.Context
import android.util.Log
import java.io.File
import org.json.JSONObject
data class CachedSource(val body: String, val fetchedElapsedMs: Long, val verified: Boolean, val version: String = "", val bootMarker: String = "")
interface SourceCache {
    fun read(): CachedSource?
    fun write(body: String, fetchedElapsedMs: Long, version: String, verified: Boolean, bootMarker: String)
    fun clear()
}
class FileSourceCache(context: Context, bodyFileName: String = SourceContract.CACHE_FILE, metaFileName: String = SourceContract.CACHE_META_FILE) : SourceCache {
    private val bodyFile = File(context.applicationContext.filesDir, bodyFileName)
    private val metaFile = File(context.applicationContext.filesDir, metaFileName)
    override fun read(): CachedSource? {
        if (!bodyFile.isFile || !metaFile.isFile) return null
        return runCatching {
            val meta = JSONObject(metaFile.readText())
            val elapsed = meta.optLong("fetched_elapsed_ms", -1L)
            if (elapsed < 0L) return null
            CachedSource(
                body = bodyFile.readText(), fetchedElapsedMs = elapsed, verified = meta.optBoolean("verified", false),
                version = meta.optString("version", ""), bootMarker = meta.optString("boot_marker", ""))
        }.onFailure {
            Log.w(SourceContract.TAG, "SRC_CACHE ok=false reason=read_error err=${it.message}")
        }.getOrNull()
    }
    override fun write(body: String, fetchedElapsedMs: Long, version: String, verified: Boolean, bootMarker: String) {
        runCatching {
            bodyFile.parentFile?.mkdirs()
            writeAtomic(bodyFile, body)
            val meta = JSONObject().put("fetched_elapsed_ms", fetchedElapsedMs).put("saved_at", System.currentTimeMillis()).put("version", version)
                .put("verified", verified).put("boot_marker", bootMarker)
            writeAtomic(metaFile, meta.toString())
        }.onFailure {
            Log.w(SourceContract.TAG, "SRC_CACHE ok=false reason=write_error err=${it.message}")
        }
    }
    override fun clear() {
        runCatching {
            if (bodyFile.exists()) bodyFile.delete()
            if (metaFile.exists()) metaFile.delete()
        }
    }
    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) { target.writeText(text); tmp.delete() }
    }
}
