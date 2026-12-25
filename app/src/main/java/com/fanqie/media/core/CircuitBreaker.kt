package com.fanqie.media.core
import java.util.concurrent.atomic.AtomicBoolean
enum class BreakerState { CLOSED, OPEN, HALF_OPEN }
class CircuitBreaker(
    private val failureThreshold: Int = CoreConstants.FAILURE_THRESHOLD,
    private val cooldownMillis: Long = CoreConstants.COOLDOWN_MILLIS,
    private val clock: () -> Long = { System.currentTimeMillis() },) {
    private val lock = Any()
    private val probeInFlight = AtomicBoolean(false)
    @Volatile private var rawState: BreakerState = BreakerState.CLOSED
    @Volatile var consecutiveFailures: Int = 0
        private set
    @Volatile var openUntilMs: Long = 0L
        private set
    val state: BreakerState
        get() = synchronized(lock) {
            if (rawState == BreakerState.OPEN && clock() >= openUntilMs) {
                BreakerState.HALF_OPEN
            } else { rawState }
        }
    fun isOpen(): Boolean = state == BreakerState.OPEN
    fun isAvailable(): Boolean = state != BreakerState.OPEN
    fun onSuccess() {
        synchronized(lock) {
            rawState = BreakerState.CLOSED
            consecutiveFailures = 0
            openUntilMs = 0L
            probeInFlight.set(false)
        }
    }
    fun onFailure(): BreakerState {
        synchronized(lock) {
            val now = clock()
            when (val current = state) {
                BreakerState.CLOSED -> {
                    consecutiveFailures += 1
                    if (consecutiveFailures >= failureThreshold) { rawState = BreakerState.OPEN; openUntilMs = now + cooldownMillis }
                }
                BreakerState.HALF_OPEN -> {
                    rawState = BreakerState.OPEN
                    openUntilMs = now + cooldownMillis
                    probeInFlight.set(false)
                }
                BreakerState.OPEN -> { openUntilMs = now + cooldownMillis }
            }
            return state
        }
    }
    fun tryAcquireProbe(): Boolean {
        synchronized(lock) {
            val now = clock()
            if (rawState == BreakerState.OPEN && now >= openUntilMs) { rawState = BreakerState.HALF_OPEN }
            if (state != BreakerState.HALF_OPEN) return false
            return probeInFlight.compareAndSet(false, true)
        }
    }
    fun hasProbeInFlight(): Boolean = probeInFlight.get()
    fun reset() {
        synchronized(lock) {
            rawState = BreakerState.CLOSED
            consecutiveFailures = 0
            openUntilMs = 0L
            probeInFlight.set(false)
        }
    }
}
