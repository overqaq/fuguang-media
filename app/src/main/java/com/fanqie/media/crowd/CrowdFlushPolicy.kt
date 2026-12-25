package com.fanqie.media.crowd
object CrowdFlushPolicy {
    const val BATCH_TARGET = 20
    const val INTERVAL_MS = 30L * 60L * 1_000L
    const val MAX_BATCH = 100
    const val REASON_GATE = "gate"
    const val REASON_EMPTY = "empty"
    const val REASON_NOT_DUE = "not_due"
    fun decide(allowed: Boolean, pending: Int, lastSuccessAtMs: Long?, nowMs: Long, background: Boolean): CrowdFlushDecision {
        if (!allowed) return CrowdFlushDecision.Skip(REASON_GATE)
        if (pending <= 0) return CrowdFlushDecision.Skip(REASON_EMPTY)
        if (background) return CrowdFlushDecision.Send(batchSize(pending))
        if (pending >= BATCH_TARGET) return CrowdFlushDecision.Send(batchSize(pending))
        val due = lastSuccessAtMs == null || nowMs - lastSuccessAtMs >= INTERVAL_MS
        if (due) return CrowdFlushDecision.Send(batchSize(pending))
        return CrowdFlushDecision.Skip(REASON_NOT_DUE)
    }
    fun batchSize(pending: Int): Int = pending.coerceIn(0, MAX_BATCH)
}
sealed interface CrowdFlushDecision {
    data class Send(val batchSize: Int) : CrowdFlushDecision
    data class Skip(val reason: String) : CrowdFlushDecision
}
