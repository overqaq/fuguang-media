package com.fanqie.media.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class RaceTest {
    @Test
    fun raceParamsArePrintedVerbatim() {
        println(CoreConstants.raceParamsLine())
        println(CoreConstants.streamProbeParamsLine())
        assertEquals(
            "race_params concurrency=3 target_timeout_ms=15000 total_timeout_ms=30000",
            CoreConstants.raceParamsLine(),
        )
        assertEquals(
            "stream_probe_params concurrency=3 target_timeout_ms=3000 total_timeout_ms=8000",
            CoreConstants.streamProbeParamsLine(),
        )
        assertEquals(3, CoreConstants.ADDRESS_RACE_CONCURRENCY)
        assertEquals(15_000L, CoreConstants.ADDRESS_RACE_TARGET_TIMEOUT_MS)
        assertEquals(30_000L, CoreConstants.ADDRESS_RACE_TOTAL_TIMEOUT_MS)
        assertEquals(3, CoreConstants.STREAM_PROBE_CONCURRENCY)
        assertEquals(3_000L, CoreConstants.STREAM_PROBE_TARGET_TIMEOUT_MS)
        assertEquals(8_000L, CoreConstants.STREAM_PROBE_TOTAL_TIMEOUT_MS)
    }

    @Test
    fun raceHonoursConcurrencyAndReportsFirstSuccess() = runBlocking {
        val engine = RaceEngine()
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val firstId = AtomicReference<String?>(null)
        val results = engine.race(
            targets = (1..9).map { RaceTarget("target-$it", it) },
            concurrency = 3,
            targetTimeoutMillis = 2_000,
            totalTimeoutMillis = 8_000,
            probe = { value ->
                val current = active.incrementAndGet()
                maxActive.updateAndGet { maxOf(it, current) }
                delay(20L + (value % 3) * 10L)
                active.decrementAndGet()
                true
            },
            onFirstSuccess = { firstId.set(it.id) },
        )
        assertEquals(3, maxActive.get())
        assertNotNull(firstId.get())
        assertEquals(9, results.size)
        assertTrue(results.all { it.ok })
        assertTrue(results.zipWithNext().all { (a, b) -> a.latencyMs <= b.latencyMs })
    }

    @Test
    fun totalTimeoutStopsSlowTargets() = runBlocking {
        val engine = RaceEngine()
        val started = System.currentTimeMillis()
        val results = engine.race(
            targets = (1..6).map { RaceTarget("slow-$it", it) },
            concurrency = 3,
            targetTimeoutMillis = 200,
            totalTimeoutMillis = 300,
            probe = {
                delay(5_000)
                true
            },
        )
        val elapsed = System.currentTimeMillis() - started
        assertTrue("elapsed=$elapsed", elapsed < 2_000)
        assertTrue(results.all { !it.ok })
    }
}
