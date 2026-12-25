package com.fanqie.media.vod
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import java.util.concurrent.ConcurrentHashMap
object VodLatencyRegistry {
    private val values = ConcurrentHashMap<String, Long>()
    fun record(sourceId: String, latencyMs: Long) { if (sourceId.isNotBlank() && latencyMs > 0L) values[sourceId] = latencyMs }
    fun seed(sourceId: String, latencyMs: Long) { if (sourceId.isNotBlank() && latencyMs > 0L) values.putIfAbsent(sourceId, latencyMs) }
    fun mediaLatency(sourceId: String): Long? = values[sourceId]
    fun snapshot(): Map<String, Long> = values.toMap()
    fun clear() = values.clear()
}
object VodDetailCache {
    private data class Key(val category: String, val stableKey: String, val sourceId: String)
    private data class Entry(val page: VodDetailPage, val atMs: Long)
    private val entries = ConcurrentHashMap<Key, Entry>()
    fun put(category: String, stableKey: String, sourceId: String, page: VodDetailPage) {
        if (stableKey.isBlank() || sourceId.isBlank()) return
        if (entries.size >= MAX_ENTRIES) entries.clear()
        entries[Key(category, stableKey, sourceId)] = Entry(page, SystemClock.elapsedRealtime())
    }
    fun get(category: String, stableKey: String, sourceId: String): VodDetailPage? {
        val key = Key(category, stableKey, sourceId)
        val entry = entries[key] ?: return null
        if (SystemClock.elapsedRealtime() - entry.atMs > TTL_MS) { entries.remove(key); return null }
        return entry.page
    }
    fun clear() = entries.clear()
    private const val TTL_MS = 300_000L
    private const val MAX_ENTRIES = 40
}
object VodMediaWarmup {
    private const val TAG = "FanqieRoute"
    private const val DEFAULT_TIMEOUT_MS = 2_000
    private const val PLAYLIST_BYTES = 8_192
    private const val SEGMENT_BYTES = 4_096
    data class Warmup(val ok: Boolean, val masterMs: Long?, val firstSegmentMs: Long?, val segmentUrl: String?)
    fun measureTtfB(url: String, headers: Map<String, String>, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Long? = runCatching {
        readStream(url, headers, timeoutMs, 1).first
    }.getOrNull()
    fun prefetch(url: String, headers: Map<String, String>, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Warmup = runCatching {
        val (masterMs, master) = readStream(url, headers, timeoutMs, PLAYLIST_BYTES)
        val text = master.toString(Charsets.UTF_8)
        if (!isPlaylist(text)) { return@runCatching Warmup(ok = master.isNotEmpty(), masterMs, null, null) }
        val first = firstUri(text, url) ?: return@runCatching Warmup(false, masterMs, null, null)
        val (firstMs, firstBytes) = readStream(first, headers, timeoutMs, SEGMENT_BYTES)
        val firstText = firstBytes.toString(Charsets.UTF_8)
        if (!isPlaylist(firstText)) { return@runCatching Warmup(ok = firstBytes.isNotEmpty(), masterMs = masterMs, firstSegmentMs = firstMs, segmentUrl = first) }
        val segment = firstUri(firstText, first) ?: return@runCatching Warmup(true, masterMs, null, null)
        val segmentMs = runCatching {
            readStream(segment, headers, timeoutMs, SEGMENT_BYTES).first
        }.getOrNull()
        Warmup(ok = segmentMs != null, masterMs, segmentMs, segment)
    }.getOrElse { Warmup(false, null, null, null) }
    fun warmMaster(url: String, headers: Map<String, String>, timeoutMs: Int = DEFAULT_TIMEOUT_MS) {
        runCatching { readStream(url, headers, timeoutMs, PLAYLIST_BYTES) }
    }
    fun logPrefetch(sourceId: String, rank: Int, warmup: Warmup) {
        Log.i(
            TAG,
            "VOD_PREFETCH source=$sourceId rank=$rank via=player_stack" + " master_ms=${warmup.masterMs ?: -1}" + " segment_ms=${warmup.firstSegmentMs ?: -1} ok=${warmup.ok}"
        )
    }
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun readStream(url: String, headers: Map<String, String>, timeoutMs: Int, maxBytes: Int): Pair<Long, ByteArray> {
        val factory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers).setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(timeoutMs)
            .setReadTimeoutMs((timeoutMs * 3) / 4)
        val dataSource = factory.createDataSource()
        val spec = DataSpec.Builder().setUri(Uri.parse(url)).setLength(maxBytes.toLong()).build()
        val started = SystemClock.elapsedRealtime()
        val deadline = started + timeoutMs + timeoutMs / 2
        try {
            dataSource.open(spec)
            val buffer = ByteArray(maxBytes)
            var total = 0
            var firstByteAt = -1L
            while (total < maxBytes) {
                if (SystemClock.elapsedRealtime() > deadline) break
                val read = dataSource.read(buffer, total, maxBytes - total)
                if (read <= 0) break
                if (firstByteAt < 0L) firstByteAt = SystemClock.elapsedRealtime()
                total += read
            }
            val elapsed = if (firstByteAt >= 0L) {
                (firstByteAt - started).coerceAtLeast(1L)
            } else { (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L) }
            return elapsed to buffer.copyOf(total)
        } finally {
            runCatching { dataSource.close() }
        }
    }
    private fun isPlaylist(text: String): Boolean = text.startsWith("#EXTM3U") || text.contains("#EXT-X-")
    private fun firstUri(playlist: String, base: String): String? {
        val media = playlist.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return null
        return runCatching { java.net.URI(base).resolve(media).toString() }.getOrNull()
    }
}
