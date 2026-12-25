package com.fanqie.media.crowd

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The queue is the offline guarantee: a sample measured without network must
 * survive a process death, stay bounded, and never poison the upload with an
 * invalid row. Driven through a real temp file, exactly as on device.
 */
class CrowdQueueTest {

    private lateinit var dir: File
    private lateinit var file: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("crowd-queue").toFile()
        file = File(dir, "queue.jsonl")
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun samplesSurviveAProcessDeath() {
        val first = CrowdQueue(file)
        first.record("src-modu", ok = true, measuredMs = 138, tsSec = 1_796_600_000)
        first.record("src-hongniu", ok = false, measuredMs = 90, tsSec = 1_796_600_060)
        assertEquals(2, first.size())

        val reopened = CrowdQueue(file)
        val rows = reopened.snapshot()
        assertEquals(2, rows.size)
        assertEquals("src-modu", rows[0].sourceId)
        assertEquals(138L, rows[0].latencyMs)
        assertEquals(1_796_600_000L, rows[0].ts)
        // A failed attempt is stored as the observed upper bound, never as the
        // 90ms it took to fail.
        assertEquals(CrowdSamplePolicy.FAILURE_PENALTY_MS, rows[1].latencyMs)
    }

    @Test
    fun ackDropsOnlyTheUploadedBatch() {
        val queue = CrowdQueue(file)
        repeat(25) { index ->
            queue.record("src-$index", ok = true, measuredMs = 100L + index, tsSec = 1_796_600_000)
        }
        val batch = queue.peek(CrowdFlushPolicy.MAX_BATCH)
        assertEquals(25, batch.size)
        assertEquals(20, queue.ack(CrowdFlushPolicy.BATCH_TARGET))
        assertEquals(5, queue.size())
        assertEquals("src-20", queue.peek(1).first().sourceId)
        // Persisted immediately, so a kill after the ack cannot re-send them.
        assertEquals(5, CrowdQueue(file).size())
    }

    @Test
    fun queueIsBoundedOldestFirst() {
        val queue = CrowdQueue(file, maxSamples = 5)
        repeat(8) { index ->
            queue.record("src-$index", ok = true, measuredMs = 100, tsSec = 1_796_600_000)
        }
        assertEquals(5, queue.size())
        assertEquals("src-3", queue.peek(1).first().sourceId)
    }

    @Test
    fun malformedLinesAreSkippedOnLoad() {
        file.writeText(
            listOf(
                """{"sourceId":"src-ok","latencyMs":120,"ts":1796600000}""",
                "not json at all",
                """{"sourceId":"","latencyMs":120,"ts":1796600000}""",
                """{"sourceId":"src-bad","latencyMs":0,"ts":1796600000}""",
                """{"sourceId":"src-far","latencyMs":999999,"ts":1796600000}""",
                """{"sourceId":"src-no-ts","latencyMs":100}""",
            ).joinToString("\n"),
        )
        val queue = CrowdQueue(file)
        assertEquals(1, queue.size())
        assertEquals("src-ok", queue.peek(1).first().sourceId)
    }

    @Test
    fun blankSourceIsIgnored() {
        val queue = CrowdQueue(file)
        assertNull(queue.record("  ", ok = true, measuredMs = 120, tsSec = 1_796_600_000))
        assertEquals(0, queue.size())
    }

    @Test
    fun latencyIsClampedToTheServerContract() {
        assertEquals(1L, CrowdSamplePolicy.latencyFor(ok = true, measuredMs = 0))
        assertEquals(60_000L, CrowdSamplePolicy.latencyFor(ok = true, measuredMs = 90_000))
        assertEquals(8_000L, CrowdSamplePolicy.latencyFor(ok = false, measuredMs = 120))
        assertEquals(12_500L, CrowdSamplePolicy.latencyFor(ok = false, measuredMs = 12_500))
    }

    @Test
    fun payloadCarriesOnlyTheThreeWireFields() {
        val queue = CrowdQueue(file)
        queue.record("src-jinying", ok = true, measuredMs = 219, tsSec = 1_796_600_123)
        val json = CrowdPayload.encode(queue.snapshot())
        assertTrue(json.startsWith("["))
        assertTrue(json.contains("""{"sourceId":"src-jinying","latencyMs":219,"ts":1796600123}"""))
        assertTrue(!json.contains("ok"))
        assertTrue(!json.contains("province"))
        assertTrue(!json.contains("carrier"))
    }
}
