package com.fanqie.media.vod
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fanqie.media.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.*
import java.net.URI
import java.util.Locale
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlin.random.Random
data class VodSourceRow(
    val id: String, val name: String, val host: String, val enabled: Boolean, val latencyMs: Long, val mediaLatencyMs: Long, val healthScore: Double,
    val hitRate: Double, val hits: Int, val probes: Int, val startsOk: Int, val starts: Int, val breakerState: BreakerState)
data class VodPoolState(val phase: String = "loading", val sources: List<VodSourceRow> = emptyList(), val poolSize: Int = 0, val breakerOpen: Int = 0, val probeLine: String = "")
private data class SourceStat(
    val config: VodSourceConfig, val hits: Int = 0, val probes: Int = 0, val latencyMs: Long = 0L, val mediaLatencyMs: Long = 0L,
    val health: Double = 0.0, val startsOk: Int = 0, val starts: Int = 0
) { val hitRate: Double; get() = if (probes == 0) 0.0 else hits.toDouble() / probes }
class VodPoolCoordinator(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val prefs = VodSourcePrefs(app)
    private val started = AtomicBoolean(false)
    private val breakers = BreakerRegistry()
    private val stats = ConcurrentHashMap<String, SourceStat>()
    private val _state = MutableStateFlow(VodPoolState())
    val state: StateFlow<VodPoolState> = _state
    private val apiClient = SharedHttpClient.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true).build()
    private val mediaClient = apiClient.newBuilder().callTimeout(CoreConstants.STREAM_PROBE_TARGET_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            val subscription = VodSubscriptionCache.get(app)
            if (subscription == null || subscription.sources.isEmpty()) {
                Log.w(TAG, "VOD_SUB_FAIL sources=0")
                _state.update { it.copy(phase = "error") }
                ColdStartTrace.mark("vod_pool_ready", "phase=error sources=0")
                return@launch
            }
            Log.i(TAG, "VOD_SUB sources=${subscription.sources.size} probes=${subscription.hitProbes.size}")
            subscription.sources.forEach { source -> stats[source.id] = SourceStat(source, probes = subscription.hitProbes.size)
            }
            publish("probing")
            val mediaSlots = Semaphore(CoreConstants.RANK_SCAN_CONCURRENCY)
            val sourceJobs = subscription.sources.map { source ->
                async { processSource(source, subscription.hitProbes, mediaSlots) }
            }
            sourceJobs.awaitAll()
            logCandidatePool()
            finish(subscription)
        }
    }
    private suspend fun processSource(source: VodSourceConfig, probes: List<String>, mediaSlots: Semaphore) = coroutineScope {
        val fetcher = HttpFetcher(apiClient, source)
        val adapter = MaccmsAdapter(fetcher)
        val breaker = breakers.get(key(source))
        val urls = runHitProbes(source, probes, adapter, breaker)
        stats[source.id]?.let { runSourceStarts(it, urls, mediaSlots) }
    }
    private suspend fun runHitProbes(source: VodSourceConfig, probes: List<String>, adapter: MaccmsAdapter, breaker: CircuitBreaker): List<String> = coroutineScope {
        val probeResults = probes.map { probe ->
            async {
                val startedAt = SystemClock.elapsedRealtime()
                val items = runCatching {
                    adapter.search(source.apiBase, source.id, probe, MediaType.MOVIE)
                }.getOrNull().orEmpty()
                val latency = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1L)
                val ok = items.isNotEmpty()
                if (ok) breaker.onSuccess() else breaker.onFailure()
                val urls = items.flatMap { it.detail.lines.flatMap { line -> line.episodes } }.map { it.playUrl }.filter(::isDirectMedia)
                Triple(ok, latency, urls)
            }
        }.awaitAll()
        val latencies = probeResults.map { it.second }
        val hits = probeResults.count { it.first }
        val p95 = latencies.sorted().lastOrNull() ?: 0L
        val hitRate = if (probes.isEmpty()) 0.0 else hits.toDouble() / probes.size
        val health = HealthScore.compute(hitRate, p95, successRate24h = 1.0)
        updateStat(source.id) { old -> old.copy(hits = hits, latencyMs = p95, health = health)
        }
        publish("probing")
        Log.i(
            TAG,
            "VOD_PROBE_SOURCE source=${source.id} hits=$hits/${probes.size}" + " hit_rate=${rate(hitRate)} latency_ms=$p95" + " health=${String.format(Locale.US, "%.3f", health)}" + " breaker=${breaker.state}"
        )
        val urls = probeResults.flatMap { it.third }
        Log.i(TAG, "VOD_SAMPLE source=${source.id} urls=${urls.size}")
        urls
    }
    private suspend fun runSourceStarts(stat: SourceStat, urls: List<String>, semaphore: Semaphore) {
        if (urls.isEmpty()) return
        val perSource = Semaphore(PER_SOURCE_CONCURRENCY)
        val successSeen = AtomicBoolean(false)
        val timeoutBudget = AtomicInteger(TIMEOUT_RETRY_BUDGET)
        val mediaSamples = java.util.Collections.synchronizedList(mutableListOf<Long>())
        coroutineScope {
            (0 until STARTS_PER_SOURCE).map {
                async {
                    perSource.withPermit {
                        semaphore.withPermit {
                            val attempt = runCatching {
                                probeStart(urls, stat.config, successSeen, timeoutBudget)
                            }.getOrDefault(ProbeAttempt(false, null))
                            attempt.mediaLatencyMs?.let(mediaSamples::add)
                            updateStat(stat.config.id) { old -> old.copy(starts = old.starts + 1, startsOk = old.startsOk + if (attempt.ok) 1 else 0)
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        val median = medianOf(mediaSamples)
        updateStat(stat.config.id) { old -> old.copy(mediaLatencyMs = median)
        }
        val updated = stats[stat.config.id]
        Log.i(TAG, "VOD_START source=${stat.config.id} ok=${updated?.startsOk}/${updated?.starts}" + " media_ms=$median samples=${mediaSamples.size}")
    }
    private inline fun updateStat(id: String, transform: (SourceStat) -> SourceStat) {
        var current = stats[id] ?: return
        while (true) {
            if (stats.replace(id, current, transform(current))) return
            current = stats[id] ?: return
        }
    }
    private fun medianOf(samples: List<Long>): Long {
        if (samples.isEmpty()) return 0L
        val sorted = samples.sorted()
        return sorted[sorted.size / 2]
    }
    private fun probeStart(urls: List<String>, source: VodSourceConfig, successSeen: AtomicBoolean, timeoutBudget: AtomicInteger): ProbeAttempt {
        val first = probeMedia(urls[Random.nextInt(urls.size)], source)
        if (first.state == MediaProbe.OK) { successSeen.set(true); return ProbeAttempt(true, first.elapsedMs) }
        if (successSeen.get()) return ProbeAttempt(false, null)
        if (first.state == MediaProbe.TIMEOUT && timeoutBudget.getAndDecrement() <= 0) { return ProbeAttempt(false, null) }
        val second = probeMedia(urls[Random.nextInt(urls.size)], source)
        if (second.state == MediaProbe.OK) { successSeen.set(true); return ProbeAttempt(true, second.elapsedMs) }
        return ProbeAttempt(false, null)
    }
    private data class ProbeAttempt(val ok: Boolean, val mediaLatencyMs: Long?)
    private enum class MediaProbe { OK, REJECTED, TIMEOUT }
    private data class MediaProbeResult(val state: MediaProbe, val elapsedMs: Long)
    private fun isDirectMedia(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        if (!lower.startsWith("http")) return false
        val path = lower.substringBefore('?')
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.contains("/index.m3u8") || path.endsWith(".mkv")
    }
    private fun probeMedia(url: String, source: VodSourceConfig): MediaProbeResult {
        val builder = Request.Builder().url(url).header("User-Agent", source.headers["User-Agent"] ?: DEFAULT_UA).header("Range", "bytes=0-1023")
        if (source.needsReferer) builder.header("Referer", source.apiBase)
        source.headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", ignoreCase = true)) builder.header(key, value)
        }
        val started = SystemClock.elapsedRealtime()
        fun elapsed(): Long = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1L)
        return try {
            mediaClient.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return MediaProbeResult(MediaProbe.REJECTED, elapsed())
                val bytes = response.peekBody(1024).bytes()
                if (bytes.isEmpty()) return MediaProbeResult(MediaProbe.REJECTED, elapsed())
                val contentType = response.header("Content-Type")?.lowercase(Locale.US).orEmpty()
                val ok = when {
                    contentType.contains("mpegurl") || contentType.startsWith("video/") || contentType.contains("octet-stream") -> true
                    else -> { val head = String(bytes, Charsets.UTF_8); head.startsWith("#EXTM3U") || head.contains("#EXT-X-") }
                }
                MediaProbeResult(if (ok) MediaProbe.OK else MediaProbe.REJECTED, elapsed())
            }
        } catch (e: java.io.InterruptedIOException) {
            MediaProbeResult(MediaProbe.TIMEOUT, elapsed())
        } catch (e: Exception) { MediaProbeResult(MediaProbe.REJECTED, elapsed()) }
    }
    private fun logCandidatePool() {
        val pool = stats.values.map { stat -> val breaker = breakers.get(key(stat.config))
                Candidate(
                    kind = CandidateKind.VOD, categoryId = "movie", stableKey = "movie", sourceId = stat.config.id, url = stat.config.apiBase,
                    headers = stat.config.headers, needsReferer = stat.config.needsReferer, lineName = stat.config.name, healthScore = stat.health,
                    breakerState = breaker.state, priorityWeight = stat.config.priority / 100.0)
            }.filter { it.isPlayable() }.sortedByDescending { it.rankScore }
        val open = stats.values.count { breakers.get(key(it.config)).state == BreakerState.OPEN }
        Log.i(TAG, "CANDIDATE_POOL category=movie n=${pool.size} breaker_open=$open" + " concurrency=${CoreConstants.ADDRESS_RACE_CONCURRENCY}")
    }
    private fun finish(subscription: VodSubscription) {
        val rows = stats.values.map(::toRow).sortedByDescending { it.healthScore }
        rows.filter { it.mediaLatencyMs > 0L }.forEach { VodLatencyRegistry.seed(it.id, it.mediaLatencyMs) }
        val rates = rows.map { it.hitRate }
        val minRate = rates.minOrNull() ?: 0.0
        val maxRate = rates.maxOrNull() ?: 0.0
        val playable = rows.count { it.startsOk > 0 }
        val open = rows.count { it.breakerState == BreakerState.OPEN }
        val line = "sources=${rows.size} hit_rate_min=${rate(minRate)}" + " hit_rate_max=${rate(maxRate)} playable=$playable"
        Log.i(TAG, "VOD_PROBE $line")
        Log.i(
            TAG,
            "VOD_MEDIA_LATENCY " + rows.joinToString(" ") { row ->
                "${row.id}=${row.mediaLatencyMs}/api=${row.latencyMs}/starts=${row.startsOk}/${row.starts}"
            },)
        _state.update { it.copy(phase = "ready", sources = rows, poolSize = rows.size - open, breakerOpen = open, probeLine = line) }
        Log.i(TAG, "VOD_POOL_READY sources=${subscription.sources.size} rows=${rows.size}" + " playable=$playable open=$open")
        ColdStartTrace.mark("vod_pool_ready", "phase=ready sources=${subscription.sources.size} rows=${rows.size} playable=$playable")
    }
    fun tripBreaker(sourceId: String) {
        val stat = stats[sourceId] ?: return
        val breaker = breakers.get(key(stat.config))
        repeat(CoreConstants.FAILURE_THRESHOLD) { breaker.onFailure() }
        publish(if (_state.value.phase == "ready") "ready" else _state.value.phase)
        Log.i(TAG, "VOD_BREAKER source=$sourceId state=${breaker.state}")
    }
    fun breakerState(sourceId: String): BreakerState { val stat = stats[sourceId] ?: return BreakerState.CLOSED; return breakers.get(key(stat.config)).state }
    fun setSourceEnabled(sourceId: String, enabled: Boolean) {
        prefs.setEnabled(sourceId, enabled)
        if (stats[sourceId] != null) { publish(if (_state.value.phase == "ready") "ready" else _state.value.phase) }
        Log.i(TAG, "VOD_SOURCE_TOGGLE source=$sourceId enabled=$enabled")
    }
    private fun publish(phase: String) {
        val rows = stats.values.map(::toRow).sortedByDescending { it.healthScore }
        val open = rows.count { it.breakerState == BreakerState.OPEN }
        val withProbe = rows.count { it.probes > 0 && it.breakerState != BreakerState.OPEN }
        _state.update {
            it.copy(
                phase = phase,
                sources = rows,
                poolSize = if (it.phase == "ready") {
                    rows.count { row -> row.breakerState != BreakerState.OPEN }
                } else { withProbe },
                breakerOpen = open,)
        }
    }
    private fun toRow(stat: SourceStat): VodSourceRow = VodSourceRow(
        id = stat.config.id,
        name = stat.config.name,
        host = runCatching { URI(stat.config.apiBase).host }.getOrNull() ?: stat.config.apiBase,
        enabled = prefs.isEnabled(stat.config.id),
        latencyMs = stat.latencyMs,
        mediaLatencyMs = stat.mediaLatencyMs,
        healthScore = stat.health,
        hitRate = stat.hitRate,
        hits = stat.hits,
        probes = stat.probes,
        startsOk = stat.startsOk,
        starts = stat.starts,
        breakerState = breakers.get(key(stat.config)).state,)
    private fun key(source: VodSourceConfig): String = "vod:${source.id}"
    private fun rate(value: Double): String = when {
        value >= 1.0 -> "1.0"
        value <= 0.0 -> "0.0"
        else -> String.format(Locale.US, "%.3f", value)
    }
    private class HttpFetcher(private val client: OkHttpClient, private val source: VodSourceConfig) : MaccmsFetcher {
        override fun get(url: String): String {
            val builder = Request.Builder().url(url).header("User-Agent", source.headers["User-Agent"] ?: DEFAULT_UA)
            if (source.needsReferer) builder.header("Referer", source.apiBase)
            source.headers.forEach { (key, value) ->
                if (!key.equals("User-Agent", ignoreCase = true)) builder.header(key, value)
            }
            client.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                return response.body?.string() ?: error("empty body")
            }
        }
    }
    companion object {
        const val TAG = "FanqieRoute"
        private const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 14) Fuguang/0.5"
        private const val STARTS_PER_SOURCE = 10
        private const val PER_SOURCE_CONCURRENCY = 10
        private const val TIMEOUT_RETRY_BUDGET = 4
    }
}
