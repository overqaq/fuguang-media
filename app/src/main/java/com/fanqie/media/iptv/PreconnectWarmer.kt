package com.fanqie.media.iptv
import android.os.SystemClock
import android.util.Log
import com.fanqie.media.core.CoreConstants
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
data class WarmTarget(val host: String, val port: Int) {
    val key: String get() = "$host:$port"
}
private data class WarmResult(val dnsMs: Long, val tcpMs: Long)
class PreconnectWarmer(
    private val scope: CoroutineScope,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val enabled: Boolean = CoreConstants.PRECONNECT_ENABLED,
    private val dwellMs: Long = PreconnectPolicy.DWELL_MS,
    private val totalTimeoutMs: Long = PreconnectPolicy.TOTAL_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val resolver: suspend (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val connector: suspend (InetAddress, Int) -> Unit = { address, port ->
        Socket().use { socket -> socket.connect(InetSocketAddress(address, port), PreconnectPolicy.TCP_TIMEOUT_MS)
        }
    },) {
    private var job: Job? = null
    private val generation = AtomicLong(0L)
    private val warmed = ConcurrentHashMap<String, Long>()
    fun onFocus(
        channel: IptvChannel,
        isWarmable: (StreamUrl) -> Boolean = { true },
        isDead: (StreamUrl) -> Boolean = { false },
        maxDead: Int = PreconnectPolicy.MAX_DEAD_CANDIDATES,) {
        if (!enabled) return
        val candidates = PreconnectPolicy.candidates(channel = channel, isWarmable = isWarmable, isDead = isDead, maxDead = maxDead)
        val targets = candidates.mapNotNull { PreconnectPolicy.target(it) }
        if (targets.isEmpty()) { cancel(); return }
        val attempt = generation.incrementAndGet()
        job?.cancel()
        job = scope.launch(ioDispatcher) {
            delay(dwellMs)
            if (!isActive || generation.get() != attempt) return@launch
            val deadCandidates = candidates.filter(isDead)
            Log.i(
                TAG,
                "PRECONNECT_CANDIDATES channel=${channel.id} targets=${targets.size} " + "hosts=${targets.joinToString(",") { it.key }} " + "dead_targets=${deadCandidates.size} " + "dead_hosts=${deadCandidates.joinToString(",") { it.host }}"
            )
            warmAll(targets, channel.id, attempt)
        }
    }
    fun cancel() {
        generation.incrementAndGet()
        job?.cancel()
        job = null
    }
    fun consume(stream: StreamUrl?): Long? {
        val target = PreconnectPolicy.target(stream) ?: return null
        val warmedAt = warmed.remove(target.key) ?: return null
        val age = (clock() - warmedAt).coerceAtLeast(0L)
        return age.takeIf { it <= PreconnectPolicy.TTL_MS }
    }
    private suspend fun warmAll(targets: List<WarmTarget>, channelId: String, attempt: Long) {
        coroutineScope {
            targets.map { target ->
                async { warm(target, channelId, attempt) }
            }.awaitAll()
        }
    }
    private suspend fun warm(target: WarmTarget, channelId: String, attempt: Long) {
        val startedAt = SystemClock.elapsedRealtime()
        try {
            val result = withTimeoutOrNull(totalTimeoutMs) {
                async(ioDispatcher) {
                    val dnsStarted = clock()
                    val addresses = resolver(target.host)
                    val dnsMs = clock() - dnsStarted
                    val address = addresses.firstOrNull() ?: throw UnknownHostException("empty DNS answer for ${target.host}")
                    val tcpStarted = clock()
                    connector(address, target.port)
                    WarmResult(dnsMs = dnsMs, tcpMs = clock() - tcpStarted)
                }.await()
            }
            if (result == null) {
                Log.i(TAG, "PRECONNECT_TIMEOUT channel=$channelId host=${target.host} " + "port=${target.port} budget_ms=$totalTimeoutMs")
                return
            }
            if (generation.get() != attempt) {
                Log.i(TAG, "PRECONNECT_CANCEL channel=$channelId host=${target.host} stale=$attempt")
                return
            }
            warmed[target.key] = clock()
            Log.i(
                TAG,
                "PRECONNECT_OK channel=$channelId host=${target.host} port=${target.port} " + "dns_ms=${result.dnsMs} tcp_ms=${result.tcpMs} " + "elapsed_ms=${SystemClock.elapsedRealtime() - startedAt}"
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.i(TAG, "PRECONNECT_FAIL channel=$channelId host=${target.host} port=${target.port} " + "err=${error.javaClass.simpleName}")
        }
    }
    companion object { const val TAG = "FanqieRoute" }
}
object PreconnectPolicy {
    const val DWELL_MS = CoreConstants.PRECONNECT_DWELL_MS
    const val TCP_TIMEOUT_MS = CoreConstants.PRECONNECT_TCP_TIMEOUT_MS
    const val TOTAL_TIMEOUT_MS = CoreConstants.PRECONNECT_TOTAL_TIMEOUT_MS
    const val TTL_MS = CoreConstants.PRECONNECT_TTL_MS
    const val MAX_CANDIDATES = 2
    const val MAX_DEAD_CANDIDATES = 1
    fun candidates(
        channel: IptvChannel,
        isWarmable: (StreamUrl) -> Boolean = { true },
        limit: Int = MAX_CANDIDATES,
        isDead: (StreamUrl) -> Boolean = { false },
        maxDead: Int = MAX_DEAD_CANDIDATES,
    ): List<StreamUrl> {
        if (limit <= 0) return emptyList()
        val selected = mutableListOf<StreamUrl>()
        val seenTargets = mutableSetOf<String>()
        var deadSelected = 0
        for (stream in channel.urls) {
            if (selected.size >= limit) break
            val target = target(stream) ?: continue
            if (!isWarmable(stream)) continue
            if (!seenTargets.add(target.key)) continue
            if (isDead(stream)) {
                if (deadSelected >= maxDead) continue
                deadSelected += 1
            }
            selected += stream
        }
        return selected
    }
    fun target(stream: StreamUrl?): WarmTarget? {
        val raw = stream?.url?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val port = when {
            uri.port in 1..65_535 -> uri.port
            uri.scheme.equals("https", ignoreCase = true) -> 443
            else -> 80
        }
        return WarmTarget(host, port)
    }
}
