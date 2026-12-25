package com.fanqie.media.iptv
import android.content.Context
import android.util.Log
import com.fanqie.media.core.CoreConstants
import com.fanqie.media.source.SourceMeta
import org.json.*
import java.io.File
class RankingStore internal constructor(private val file: File, private val clock: NowClock) {
    constructor(
        context: Context,
        clock: NowClock = NowClock { System.currentTimeMillis() },
    ) : this(File(context.filesDir, CoreConstants.RANK_STORE_FILE), clock)
    private val lock = Any()
    @Volatile private var snapshotCache: RankingSnapshot? = null
    private fun currentSnapshot(): RankingSnapshot {
        snapshotCache?.let { return it }
        return synchronized(lock) {
            snapshotCache ?: readSnapshot().also { snapshotCache = it }
        }
    }
    fun load(): RankingSnapshot = currentSnapshot()
    fun lastScanAt(): Long = currentSnapshot().updatedAt
    fun channel(channelId: String): ChannelRanking? = currentSnapshot().channels[channelId]
    fun merge(rankings: Collection<ChannelRanking>, fullScan: Boolean) {
        if (rankings.isEmpty() && !fullScan) return
        synchronized(lock) {
            val snapshot = currentSnapshot()
            val now = clock.nowMs()
            val merged = LinkedHashMap(snapshot.channels)
            rankings.forEach { merged[it.channelId] = it }
            val next = RankingSnapshot(version = SNAPSHOT_VERSION, updatedAt = if (fullScan) now else snapshot.updatedAt, channels = merged, channelSources = snapshot.channelSources)
            writeSnapshot(next)
            snapshotCache = next
            Log.i(TAG, "RANK_STORE channels=${next.channels.size} updated_at=${next.updatedAt} " + "full_scan=$fullScan file=${file.name}")
        }
    }
    fun annotateSources(meta: Map<String, SourceMeta>, channelSources: Map<String, List<String>>): Boolean {
        if (meta.isEmpty() && channelSources.isEmpty()) return false
        synchronized(lock) {
            val snapshot = currentSnapshot()
            val annotated = RankingEngine.annotateSnapshot(snapshot, meta)
            val nextMap = if (channelSources.isEmpty()) snapshot.channelSources else channelSources
            val next = annotated.copy(channelSources = nextMap)
            if (next == snapshot) return false
            writeSnapshot(next)
            snapshotCache = next
            Log.i(TAG, "RANK_SOURCE_MAP channels=${channelSources.size} " + "ranked_sources=${next.channels.values.sumOf { it.sources.size }} " + "file=${file.name}")
            return true
        }
    }
    fun markScanned(scannedAt: Long = clock.nowMs()) {
        synchronized(lock) {
            val next = currentSnapshot().copy(updatedAt = scannedAt)
            writeSnapshot(next)
            snapshotCache = next
            Log.i(TAG, "RANK_STORE_SCAN_ONLY channels=${next.channels.size} updated_at=$scannedAt")
        }
    }
    fun markSourceAlive(channelId: String, channelName: String, url: String, measuredAt: Long = clock.nowMs()): Boolean {
        synchronized(lock) {
            val snapshot = currentSnapshot()
            val ranking = snapshot.channels[channelId] ?: ChannelRanking(channelId = channelId, channelName = channelName, sources = emptyList(), updatedAt = measuredAt)
            val index = ranking.sources.indexOfFirst { it.url == url }
            val updatedSources = ranking.sources.toMutableList()
            if (index < 0) {
                updatedSources += RankedSource(url = url, ok = true, latencyMs = 0L, measuredAt = measuredAt, origin = RankOrigin.NONE)
            } else {
                val current = ranking.sources[index]
                if (current.ok && current.measuredAt > 0L) return false
                updatedSources[index] = current.copy(ok = true, measuredAt = measuredAt, origin = if (current.latencyMs > 0L) RankOrigin.LOCAL else RankOrigin.NONE)
            }
            val updatedRanking = ranking.copy(sources = updatedSources)
            val next = snapshot.copy(channels = snapshot.channels + (channelId to updatedRanking))
            writeSnapshot(next)
            snapshotCache = next
            Log.i(TAG, "RANK_LOCAL_ALIVE channel=$channelId url=$url measured_at=$measuredAt")
            return true
        }
    }
    fun markSourceDead(channelId: String, channelName: String, url: String, measuredAt: Long = clock.nowMs()): Boolean {
        synchronized(lock) {
            val snapshot = currentSnapshot()
            val ranking = snapshot.channels[channelId] ?: ChannelRanking(channelId = channelId, channelName = channelName, sources = emptyList(), updatedAt = measuredAt)
            val index = ranking.sources.indexOfFirst { it.url == url }
            val updatedSources = ranking.sources.toMutableList()
            if (index < 0) {
                updatedSources += RankedSource(url = url, ok = false, latencyMs = 0L, measuredAt = measuredAt, origin = RankOrigin.NONE)
            } else {
                val current = ranking.sources[index]
                if (!current.ok && current.measuredAt == measuredAt) return false
                updatedSources[index] = current.copy(ok = false, measuredAt = measuredAt, origin = if (current.latencyMs > 0L) RankOrigin.LOCAL else current.origin)
            }
            val updatedRanking = ranking.copy(sources = updatedSources)
            val next = snapshot.copy(channels = snapshot.channels + (channelId to updatedRanking))
            writeSnapshot(next)
            snapshotCache = next
            Log.i(TAG, "RANK_LOCAL_DEAD channel=$channelId url=$url measured_at=$measuredAt")
            return true
        }
    }
    private fun readSnapshot(): RankingSnapshot {
        if (!file.isFile) return RankingSnapshot()
        return runCatching {
            val root = JSONObject(file.readText())
            val channelsJson = root.optJSONObject("channels") ?: JSONObject()
            val channels = LinkedHashMap<String, ChannelRanking>()
            val keys = channelsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val ch = channelsJson.optJSONObject(key) ?: continue
                val sourcesJson = ch.optJSONArray("sources") ?: JSONArray()
                val sources = mutableListOf<RankedSource>()
                for (i in 0 until sourcesJson.length()) {
                    val row = sourcesJson.optJSONObject(i) ?: continue
                    val url = row.optString("url")
                    if (url.isBlank()) continue
                    val latency = row.optLong("latency_ms", 0L)
                    val measuredAt = row.optLong("measured_at", 0L)
                    sources += RankedSource(
                        url = url,
                        ok = row.optBoolean("ok", false),
                        latencyMs = latency,
                        measuredAt = measuredAt,
                        sourceId = row.optString("source_id", ""),
                        origin = RankOrigin.parse(row.optString("origin", ""), latency, measuredAt),
                        samples = row.optInt("samples", 0),
                        regionMedianMs = if (row.has("region_median_ms") && !row.isNull("region_median_ms")) {
                            row.optLong("region_median_ms", 0L)
                        } else { null },)
                }
                channels[key] = ChannelRanking(channelId = ch.optString("channel_id", key), channelName = ch.optString("channel_name", key), sources = sources, updatedAt = ch.optLong("updated_at", 0L))
            }
            RankingSnapshot(
                version = root.optInt("version", SNAPSHOT_VERSION), updatedAt = root.optLong("updated_at", 0L), channels = channels,
                channelSources = readChannelSources(root.optJSONObject("channel_sources")))
        }.onFailure {
            Log.w(TAG, "RANK_STORE_READ_FAIL err=${it.message}")
        }.getOrDefault(RankingSnapshot())
    }
    private fun readChannelSources(json: JSONObject?): Map<String, List<String>> {
        if (json == null) return emptyMap()
        val result = LinkedHashMap<String, List<String>>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val channelId = keys.next()
            val array = json.optJSONArray(channelId) ?: continue
            val ids = (0 until array.length()).mapNotNull { index ->
                array.optString(index).trim().takeIf { it.isNotEmpty() }
            }.distinct()
            if (ids.isNotEmpty()) result[channelId] = ids
        }
        return result
    }
    private fun writeSnapshot(next: RankingSnapshot) {
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            root.put("version", next.version)
            root.put("updated_at", next.updatedAt)
            val channelsJson = JSONObject()
            next.channels.forEach { (key, ranking) -> val ch = JSONObject()
                ch.put("channel_id", ranking.channelId)
                ch.put("channel_name", ranking.channelName)
                ch.put("updated_at", ranking.updatedAt)
                val sourcesJson = JSONArray()
                ranking.sources.forEach { source -> sourcesJson.put(
                        JSONObject().apply {
                            put("url", source.url)
                            put("ok", source.ok)
                            put("latency_ms", source.latencyMs)
                            put("measured_at", source.measuredAt)
                            put("source_id", source.sourceId)
                            put("origin", source.origin)
                            put("samples", source.samples)
                            put("region_median_ms", source.regionMedianMs ?: JSONObject.NULL)
                        },)
                }
                ch.put("sources", sourcesJson)
                channelsJson.put(key, ch)
            }
            root.put("channels", channelsJson)
            val mapJson = JSONObject()
            next.channelSources.forEach { (channelId, ids) -> mapJson.put(channelId, JSONArray(ids))
            }
            root.put("channel_sources", mapJson)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) { file.writeText(root.toString()); tmp.delete() }
        }.onFailure {
            Log.w(TAG, "RANK_STORE_WRITE_FAIL err=${it.message}")
        }
    }
    companion object { const val TAG = "FanqieRoute"; const val SNAPSHOT_VERSION = 1 }
}
