package com.fanqie.media.crowd
import android.util.Log
import com.fanqie.media.consent.ConsentState
import com.fanqie.media.consent.CrowdReportGate
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.atomic.AtomicBoolean
class CrowdReporter(
    private val consent: ConsentState,
    private val queue: CrowdQueue,
    private val state: CrowdLastSuccessStore,
    private val transport: CrowdReportTransport,
    private val scope: CoroutineScope,
    private val ioContext: kotlin.coroutines.CoroutineContext = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onRanking: (CrowdRanking?) -> Unit = {},
) : CrowdSampleSink {
    private val started = AtomicBoolean(false)
    private val flushLock = Mutex()
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch(ioContext) {
            Log.i(TAG, "VOD_CROWD_START pending=${queue.size()}")
            refreshRanking()
            flush(background = false)
        }
    }
    fun onBackground() {
        scope.launch(ioContext) { flush(background = true) }
    }
    override fun onPlaybackAttempt(sourceId: String, ok: Boolean, measuredMs: Long) {
        if (sourceId.isBlank()) return
        scope.launch(ioContext) { record(sourceId, ok, measuredMs) }
    }
    internal suspend fun record(sourceId: String, ok: Boolean, measuredMs: Long): CrowdFlushDecision? {
        val sample = queue.record(sourceId = sourceId, ok = ok, measuredMs = measuredMs, tsSec = clock() / 1_000L) ?: return null
        Log.i(TAG, "VOD_CROWD_SAMPLE source=$sourceId ok=$ok latency_ms=${sample.latencyMs}" + " pending=${queue.size()}")
        return flush(background = false)
    }
    internal suspend fun flush(background: Boolean): CrowdFlushDecision {
        val decision = CrowdFlushPolicy.decide(allowed = CrowdReportGate.mayReport(consent), pending = queue.size(), lastSuccessAtMs = state.lastSuccessAtMs(), nowMs = clock(), background = background)
        if (decision is CrowdFlushDecision.Skip) {
            if (decision.reason == CrowdFlushPolicy.REASON_GATE) {
                Log.i(TAG, "VOD_REPORT_SKIP reason=gate pending=${queue.size()}")
            }
            return decision
        }
        val send = decision as CrowdFlushDecision.Send
        if (!flushLock.tryLock()) return CrowdFlushDecision.Skip(REASON_BUSY)
        try {
            val batch = queue.peek(send.batchSize)
            if (batch.isEmpty()) return CrowdFlushDecision.Skip(CrowdFlushPolicy.REASON_EMPTY)
            val payload = CrowdPayload.encode(batch)
            return transport.postReports(payload).fold(
                onSuccess = { accepted -> val acked = queue.ack(batch.size)
                    state.setLastSuccessAtMs(clock())
                    Log.i(TAG, "VOD_REPORT_SENT batch=${batch.size} accepted=$accepted acked=$acked" + " pending=${queue.size()}")
                    decision
                },
                onFailure = { error ->
                    Log.w(TAG, "VOD_REPORT_FAIL batch=${batch.size} err=${error.message}" + " pending=${queue.size()}")
                    CrowdFlushDecision.Skip(REASON_NETWORK)
                },)
        } finally { flushLock.unlock() }
    }
    internal suspend fun refreshRanking(): Boolean {
        if (!CrowdReportGate.mayReport(consent)) { Log.i(TAG, "VOD_RANK_FETCH allowed=false reason=gate"); return false }
        val began = clock()
        return transport.fetchRanking().fold(
            onSuccess = { body -> val took = clock() - began
                val ranking = CrowdPayload.parseRanking(body)
                when {
                    ranking == null -> { Log.w(TAG, "VOD_RANK_FETCH ok=false reason=bad_payload took_ms=$took"); false }
                    ranking.items.isEmpty() -> {
                        onRanking(null)
                        Log.i(TAG, "VOD_RANK_FETCH ok=true region=${ranking.regionLabel}" + " items=0 local_only=true took_ms=$took")
                        true
                    }
                    else -> {
                        onRanking(ranking)
                        Log.i(TAG, "VOD_RANK_FETCH ok=true region=${ranking.regionLabel}" + " items=${ranking.items.size} top=${ranking.summary()}" + " took_ms=$took")
                        true
                    }
                }
            },
            onFailure = { error ->
                Log.w(TAG, "VOD_RANK_FETCH ok=false err=${error.message} took_ms=${clock() - began}")
                false
            },)
    }
    private companion object {
        const val TAG = "FanqieCrowd"
        const val REASON_BUSY = "busy"
        const val REASON_NETWORK = "network"
    }
}
