package com.fanqie.media.music
import android.content.Context
import android.util.Log
import com.fanqie.media.core.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
class MusicPoolCoordinator(
    context: Context, private val scope: CoroutineScope, private val repository: MusicRepository, private val prefs: MusicPrefs,
    private val hitProbes: List<String>) {
    private val breakers = BreakerRegistry()
    private val probeClient = SharedHttpClient.newBuilder().connectTimeout(CoreConstants.STREAM_PROBE_TARGET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(CoreConstants.STREAM_PROBE_TARGET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CoreConstants.STREAM_PROBE_TARGET_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    private val _state = MutableStateFlow(MusicPoolState())
    val state: StateFlow<MusicPoolState> = _state.asStateFlow()
    @Volatile private var started = false
    fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        scope.launch { probeAll() }
    }
    fun setSourceEnabled(id: String, enabled: Boolean) {
        prefs.setSourceEnabled(id, enabled)
        _state.update { state ->
            state.copy(rows = state.rows.map { if (it.id == id) it.copy(enabled = enabled) else it })
        }
    }
    fun breakerState(id: String): BreakerState = _state.value.rows.firstOrNull { it.id == id }?.breaker ?: BreakerState.CLOSED
    fun availableSourceIds(): Set<String> = _state.value.rows.filter { it.enabled && it.breaker != BreakerState.OPEN }.map { it.id }.toSet()
    fun onPlayFailure(sourceId: String) {
        val breaker = breakers.get("music:$sourceId")
        breaker.onFailure()
        _state.update { state ->
            state.copy(rows = state.rows.map { row ->
                if (row.id == sourceId) row.copy(breaker = breaker.state) else row
            })
        }
    }
    fun onPlaySuccess(sourceId: String) { breakers.get("music:$sourceId").onSuccess() }
    private suspend fun probeAll() {
        val sources = repository.sources().filter { it.id !in prefs.disabledSources() }
        val rows = sources.map { config -> val started = System.currentTimeMillis()
            val probeResults: List<List<MusicTrack>> = hitProbes.map { probe -> repository.search(config, probe, limit = 3).getOrNull().orEmpty()
            }
            val hitCount = probeResults.count { it.isNotEmpty() }
            val latency = System.currentTimeMillis() - started
            val hitRate = if (hitProbes.isEmpty()) 0.0 else hitCount.toDouble() / hitProbes.size
            var attempted = 0
            val startOk = probeResults.count { candidates -> candidates.asSequence().map { it }.take(START_PROBE_CANDIDATES_PER_PROBE).any { track -> attempted++
                        val target = repository.playTarget(config, track, MusicQuality.HIGH)
                        val ok = target != null && probePlayable(config.id, target.url)
                        if (!ok) {
                            Log.i(TAG, "MUSIC_START_ITEM source=${config.id} track=${track.title} 起播失败")
                        }
                        ok
                    }
            }
            val health = HealthScore.compute(hitRate, latency, if (startOk > 0) 1.0 else 0.0)
            val breaker = breakers.get("music:${config.id}")
            if (startOk == 0 && hitCount > 0) breaker.onFailure() else if (startOk > 0) breaker.onSuccess()
            Log.i(
                TAG,
                "MUSIC_PROBE_SOURCE source=${config.id} hits=$hitCount/${hitProbes.size} " + "hit_rate=$hitRate latency_ms=$latency health=$health breaker=${breaker.state}"
            )
            Log.i(TAG, "MUSIC_START source=${config.id} ok=$startOk/${hitProbes.size} tried=$attempted " + "(每探针≤$START_PROBE_CANDIDATES_PER_PROBE 候选)")
            MusicSourceRow(
                id = config.id, name = config.name, host = hostOf(config.base), enabled = true, latencyMs = latency, health = health,
                breaker = breaker.state, probeHits = hitCount, probeTotal = hitProbes.size, startOk = startOk, startTotal = START_PROBE_PER_SOURCE,
                userAdded = config.userAdded)
        }
        val playable = rows.count { it.startOk > 0 }
        _state.update {
            it.copy(rows = rows.sortedByDescending { row -> row.health }, probed = true, playable = playable)
        }
        Log.i(
            TAG,
            "MUSIC_POOL sources=${rows.size} hit_rate_min=${
                rows.minOfOrNull { it.probeHits.toDouble() / it.probeTotal.coerceAtLeast(1) }
            } playable=$playable",)
    }
    private suspend fun probePlayable(sourceId: String, url: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).header("Range", "bytes=0-1023").header("Accept", "*/*").get().build()
            probeClient.newCall(request).execute().use { response -> val ok = response.isSuccessful || response.code == 206
                if (!ok) {
                    Log.i(TAG, "MUSIC_PROBE_URL source=$sourceId ok=0 code=${response.code} host=${url.substringAfter("://").substringBefore('/')}")
                }
                ok
            }
        }.getOrElse { error ->
            Log.i(TAG, "MUSIC_PROBE_URL source=$sourceId ok=0 err=${error.javaClass.simpleName} host=${url.substringAfter("://").substringBefore('/')}")
            false
        }
    }
    companion object {
        private const val TAG = "FanqieRoute"
        const val START_PROBE_PER_SOURCE = 2
        const val START_PROBE_CANDIDATES_PER_PROBE = 2
        fun hostOf(base: String): String =
            base.substringAfter("://").substringBefore('/').substringBefore(':')
    }
}
data class MusicSourceRow(
    val id: String, val name: String, val host: String, val enabled: Boolean, val latencyMs: Long, val health: Double, val breaker: BreakerState,
    val probeHits: Int, val probeTotal: Int, val startOk: Int, val startTotal: Int, val userAdded: Boolean = false)
data class MusicPoolState(val rows: List<MusicSourceRow> = emptyList(), val probed: Boolean = false, val playable: Int = 0)
