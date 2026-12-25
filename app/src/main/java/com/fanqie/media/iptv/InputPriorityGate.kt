package com.fanqie.media.iptv
import android.os.SystemClock
import com.fanqie.media.core.CoreConstants
import java.util.concurrent.atomic.*
import kotlinx.coroutines.delay
class InputPriorityGate(
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val quietMs: Long = CoreConstants.INPUT_PRIORITY_QUIET_MS,
    private val floor: Int = CoreConstants.INPUT_PRIORITY_PROBE_FLOOR,) {
    @Volatile private var lastInputAt = NEVER
    @Volatile private var busySinceAt = NEVER
    private val active = AtomicInteger(0)
    private val parkedTotalMs = AtomicLong(0L)
    private val parkedPermitTotalMs = AtomicLong(0L)
    private val parkedIdleTotalMs = AtomicLong(0L)
    @Synchronized
    fun notifyInput() {
        val now = clock()
        if (now - lastInputAt >= quietMs) busySinceAt = now
        lastInputAt = now
    }
    fun isBusy(): Boolean = clock() - lastInputAt < quietMs
    fun concurrencyCap(baseCap: Int): Int { val base = baseCap.coerceAtLeast(1); return if (isBusy()) floor.coerceIn(1, base) else base }
    fun activeProbes(): Int = active.get()
    fun parkedMs(): Long = parkedTotalMs.get()
    fun parkedPermitMs(): Long = parkedPermitTotalMs.get()
    fun parkedIdleMs(): Long = parkedIdleTotalMs.get()
    @Synchronized
    fun permitParkedMs(queuedAt: Long, acquiredAt: Long): Long {
        if (acquiredAt <= queuedAt) return 0L
        val since = busySinceAt
        if (since == NEVER) return 0L
        val inputUntil = lastInputAt + quietMs
        val from = maxOf(queuedAt, since)
        val to = minOf(acquiredAt, inputUntil)
        return (to - from).coerceAtLeast(0L)
    }
    suspend fun awaitIdle(pollMs: Long = 50L): Long {
        var waitedMs = 0L
        while (isBusy()) { delay(pollMs); waitedMs += pollMs }
        parkedIdleTotalMs.addAndGet(waitedMs)
        parkedTotalMs.addAndGet(waitedMs)
        return waitedMs
    }
    suspend fun <T> withProbeSlot(baseCap: Int, block: suspend () -> T): T {
        val queuedAt = clock()
        while (true) {
            val current = active.get()
            if (current < concurrencyCap(baseCap) && active.compareAndSet(current, current + 1)) { break }
            delay(PROBE_SLOT_POLL_MS)
        }
        val permitWaitMs = permitParkedMs(queuedAt, clock())
        parkedPermitTotalMs.addAndGet(permitWaitMs)
        parkedTotalMs.addAndGet(permitWaitMs)
        try {
            awaitIdle()
            return block()
        } finally { active.decrementAndGet() }
    }
    private companion object { const val PROBE_SLOT_POLL_MS = 25L; const val NEVER = Long.MIN_VALUE / 4 }
}
