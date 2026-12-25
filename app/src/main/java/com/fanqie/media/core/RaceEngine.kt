package com.fanqie.media.core
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
data class RaceTarget<T>(val id: String, val payload: T)
data class RaceResult<T>(val id: String, val payload: T, val ok: Boolean, val latencyMs: Long, val error: String? = null)
class RaceEngine(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },) {
    suspend fun <T> race(
        targets: List<RaceTarget<T>>, concurrency: Int, targetTimeoutMillis: Long, totalTimeoutMillis: Long, probe: suspend (T) -> Boolean,
        onFirstSuccess: ((RaceResult<T>) -> Unit)? = null
    ): List<RaceResult<T>> = coroutineScope {
        if (targets.isEmpty()) return@coroutineScope emptyList()
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))
        val results = Collections.synchronizedList(mutableListOf<RaceResult<T>>())
        val firstSeen = AtomicBoolean(false)
        val jobs = targets.map { target ->
            async {
                semaphore.withPermit {
                    val startedAt = clock()
                    val ok = try {
                        withTimeoutOrNull(targetTimeoutMillis) { probe(target.payload) } ?: false
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { false }
                    val latency = (clock() - startedAt).coerceAtLeast(0L)
                    val result = RaceResult(id = target.id, payload = target.payload, ok = ok, latencyMs = latency, error = if (ok) null else "timeout_or_failure")
                    results.add(result)
                    if (ok && firstSeen.compareAndSet(false, true)) { onFirstSuccess?.invoke(result) }
                    result
                }
            }
        }
        withTimeoutOrNull(totalTimeoutMillis) { jobs.joinAll() }
        jobs.forEach { it.cancel() }
        results.sortedWith(compareBy({ !it.ok }, { it.latencyMs }))
    }
}
