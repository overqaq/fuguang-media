package com.fanqie.media.vod
import android.content.Context
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.*
class VodHttpDiskCache(context: Context, private val maxBodyBytes: Int = MAX_BODY_BYTES, private val maxTotalBytes: Long = MAX_BYTES) {
    private val dir = File(context.applicationContext.cacheDir, DIR_NAME).apply { mkdirs() }
    private val dirKey = dir.absolutePath
    private val approxBytes = dirApproxBytes.getOrPut(dirKey) { AtomicLong(-1L) }
    private val writeCounter = dirWriteCounter.getOrPut(dirKey) { AtomicInteger(0) }
    fun load(url: String, maxAgeMs: Long = MAX_AGE_MS): String? {
        val now = System.currentTimeMillis()
        memGet(dirKey, url, now, maxAgeMs)?.let { return it }
        return runCatching {
            val file = file(url)
            if (!file.isFile) return null
            val lastMod = file.lastModified()
            val age = now - lastMod
            if (age > maxAgeMs) return null
            val text = file.readText()
            if (text.isBlank()) {
                null
            } else { memPut(dirKey, url, text, lastMod); text }
        }.onFailure { Log.w(TAG, "CACHE_LOAD_FAIL ${url.take(70)} ${it.message}") }.getOrNull()
    }
    fun save(url: String, body: String) {
        if (body.length > maxBodyBytes) return
        val now = System.currentTimeMillis()
        memPut(dirKey, url, body, now)
        runCatching {
            val file = file(url)
            file.parentFile?.mkdirs()
            val oldLen = if (file.isFile) file.length() else 0L
            file.writeText(body)
            val newLen = file.length()
            val prev = approxBytes.get()
            val cur = if (prev >= 0L) {
                approxBytes.addAndGet((newLen - oldLen).coerceAtLeast(-prev))
            } else { -1L }
            val writes = writeCounter.incrementAndGet()
            if (cur < 0L || cur > maxTotalBytes || writes % EVICT_CHECK_INTERVAL == 0) { evict() }
        }.onFailure { Log.w(TAG, "CACHE_SAVE_FAIL ${url.take(70)} ${it.message}") }
    }
    fun clear() {
        memClearDir(dirKey)
        approxBytes.set(0L)
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }
    fun sizeBytes(): Long = sizeBytes(dir)
    fun trimTo(budget: Long) {
        if (budget <= 0L) memClearDir(dirKey) else memTrimHalf()
        trimTo(dir, budget)
    }
    private fun evict() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxTotalBytes) { approxBytes.set(total); return }
        var evicted = 0
        files.sortedBy { it.lastModified() }.forEach { file ->
            if (total <= maxTotalBytes) return@forEach
            total -= file.length()
            file.delete()
            evicted++
        }
        approxBytes.set(total.coerceAtLeast(0L))
        Log.i(TAG, "CACHE_EVICT evicted=$evicted bytes_left=$total budget=$maxTotalBytes")
    }
    private fun file(url: String): File = File(dir, sha1(url) + ".body")
    private fun sha1(text: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(chars)
    }
    private data class MemEntry(val body: String, val savedAtMs: Long, val weightChars: Int)
    companion object {
        const val DIR_NAME = "vod_http"
        const val TAG = "FanqieVodCache"
        const val MAX_BYTES = 32L * 1024L * 1024L
        const val MAX_AGE_MS = 7L * 24L * 60L * 60L * 1_000L
        const val MAX_BODY_BYTES = 512 * 1024
        private const val MEM_MAX_CHARS = 3 * 1024 * 1024
        private const val EVICT_CHECK_INTERVAL = 24
        private val HEX = "0123456789abcdef".toCharArray()
        private val memLock = Any()
        private val memLru = LinkedHashMap<String, MemEntry>(64, 0.75f, true)
        private var memTotalChars = 0
        private val dirApproxBytes = ConcurrentHashMap<String, AtomicLong>()
        private val dirWriteCounter = ConcurrentHashMap<String, AtomicInteger>()
        private fun memKey(dirKey: String, url: String): String = "$dirKey\u0000$url"
        private fun memGet(dirKey: String, url: String, nowMs: Long, maxAgeMs: Long): String? {
            val key = memKey(dirKey, url)
            synchronized(memLock) {
                val entry = memLru[key] ?: return null
                if (nowMs - entry.savedAtMs > maxAgeMs) {
                    memLru.remove(key)?.let { memTotalChars -= it.weightChars }
                    return null
                }
                return entry.body
            }
        }
        private fun memPut(dirKey: String, url: String, body: String, savedAtMs: Long) {
            val weight = body.length
            if (weight > MEM_MAX_CHARS / 2) return
            val key = memKey(dirKey, url)
            synchronized(memLock) {
                memLru.remove(key)?.let { memTotalChars -= it.weightChars }
                memLru[key] = MemEntry(body, savedAtMs, weight)
                memTotalChars += weight
                val iter = memLru.entries.iterator()
                while (memTotalChars > MEM_MAX_CHARS && iter.hasNext()) {
                    val eldest = iter.next()
                    memTotalChars -= eldest.value.weightChars
                    iter.remove()
                }
            }
        }
        private fun memClearDir(dirKey: String) {
            val prefix = "$dirKey\u0000"
            synchronized(memLock) {
                val iter = memLru.entries.iterator()
                while (iter.hasNext()) {
                    val entry = iter.next()
                    if (entry.key.startsWith(prefix)) { memTotalChars -= entry.value.weightChars; iter.remove() }
                }
            }
        }
        private fun memTrimHalf() {
            synchronized(memLock) {
                val target = MEM_MAX_CHARS / 2
                val iter = memLru.entries.iterator()
                while (memTotalChars > target && iter.hasNext()) {
                    val eldest = iter.next()
                    memTotalChars -= eldest.value.weightChars
                    iter.remove()
                }
            }
        }
        fun trimMemory(clearAll: Boolean) {
            synchronized(memLock) {
                if (clearAll) {
                    memLru.clear()
                    memTotalChars = 0
                } else {
                    val target = MEM_MAX_CHARS / 2
                    val iter = memLru.entries.iterator()
                    while (memTotalChars > target && iter.hasNext()) {
                        val eldest = iter.next()
                        memTotalChars -= eldest.value.weightChars
                        iter.remove()
                    }
                }
            }
        }
        private fun dirFor(context: Context): File = File(context.applicationContext.cacheDir, DIR_NAME)
        fun sizeBytes(context: Context): Long = sizeBytes(dirFor(context))
        fun trimTo(context: Context, budget: Long) { trimMemory(clearAll = budget <= 0L); trimTo(dirFor(context), budget) }
        private fun sizeBytes(dir: File): Long = dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
        private fun trimTo(dir: File, budget: Long) {
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            if (total <= budget) { dirApproxBytes[dir.absolutePath]?.set(total); return }
            var evicted = 0
            files.sortedBy { it.lastModified() }.forEach { file ->
                if (total <= budget) return@forEach
                total -= file.length()
                file.delete()
                evicted++
            }
            dirApproxBytes[dir.absolutePath]?.set(total.coerceAtLeast(0L))
            Log.i(TAG, "CACHE_TRIM budget=$budget evicted=$evicted bytes_left=$total")
        }
    }
}
