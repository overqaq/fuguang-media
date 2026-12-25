package com.fanqie.media.core
import java.util.concurrent.ConcurrentHashMap
class BreakerRegistry(
    private val clock: () -> Long = { System.currentTimeMillis() },) {
    private val breakers = ConcurrentHashMap<String, CircuitBreaker>()
    fun get(url: String): CircuitBreaker = breakers.getOrPut(url) { CircuitBreaker(clock = clock) }
    fun snapshot(): Map<String, BreakerState> = breakers.mapValues { it.value.state }
}
