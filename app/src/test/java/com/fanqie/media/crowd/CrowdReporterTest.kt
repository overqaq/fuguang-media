package com.fanqie.media.crowd

import com.fanqie.media.consent.ConsentState
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The reporter is the compliance surface: no request may leave the device
 * before consent, and a broken network must degrade to "keep the queue", never
 * to a crash or a lost sample. Fake transport, temp files, no device.
 */
class CrowdReporterTest {

    private lateinit var dir: File
    private lateinit var queue: CrowdQueue
    private lateinit var state: FileCrowdLastSuccessStore

    private val now = 1_796_600_000_000L

    private class FakeConsent(var granted: Boolean, var enabled: Boolean) : ConsentState {
        override suspend fun consentGranted(): Boolean = granted

        override suspend fun crowdReportEnabled(): Boolean = enabled
    }

    private class FakeTransport(
        var reportResult: Result<Int> = Result.success(1),
        var rankingResult: Result<String> = Result.failure(IOException("offline")),
    ) : CrowdReportTransport {
        val payloads = mutableListOf<String>()
        var rankingCalls = 0

        override fun postReports(payloadJson: String): Result<Int> {
            payloads += payloadJson
            return reportResult
        }

        override fun fetchRanking(): Result<String> {
            rankingCalls += 1
            return rankingResult
        }
    }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("crowd-reporter").toFile()
        queue = CrowdQueue(File(dir, "queue.jsonl"))
        state = FileCrowdLastSuccessStore(File(dir, "state.json"))
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun reporter(
        consent: ConsentState,
        transport: CrowdReportTransport,
        onRanking: (CrowdRanking?) -> Unit = {},
    ) = CrowdReporter(
        consent = consent,
        queue = queue,
        state = state,
        transport = transport,
        scope = CoroutineScope(Dispatchers.Unconfined),
        ioContext = Dispatchers.Unconfined,
        clock = { now },
        onRanking = onRanking,
    )

    private val allowAll = CrowdRanking(
        generatedAt = now / 1_000L,
        province = "江苏",
        carrier = "telecom",
        items = listOf(
            CrowdRankingItem("src-modu", 138, 9),
            CrowdRankingItem("src-jinying", 301, 6),
        ),
    )

    // --- consent gate -------------------------------------------------------

    @Test
    fun beforeConsentSamplesQueueUpAndNothingIsSent() = runBlocking {
        val consent = FakeConsent(granted = false, enabled = true)
        val transport = FakeTransport()
        val reporter = reporter(consent, transport)

        repeat(25) { index -> reporter.record("src-$index", ok = true, measuredMs = 150) }

        assertEquals(25, queue.size())
        assertTrue("no upload before consent", transport.payloads.isEmpty())
        assertNull("nothing stored as a successful upload", state.lastSuccessAtMs())

        // Even the background trigger, which ignores the batch size, is gated.
        assertEquals(
            CrowdFlushDecision.Skip(CrowdFlushPolicy.REASON_GATE),
            reporter.flush(background = true),
        )
        assertTrue(transport.payloads.isEmpty())
    }

    @Test
    fun withConsentTheFirstEverSampleGoesOutImmediately() = runBlocking {
        val transport = FakeTransport(reportResult = Result.success(1))
        val reporter = reporter(FakeConsent(granted = true, enabled = true), transport)

        reporter.record("src-first", ok = true, measuredMs = 150)

        // Never succeeded before, so the 30-minute rule is already satisfied:
        // one sample is enough for the very first upload.
        assertEquals(1, transport.payloads.size)
        assertEquals(0, queue.size())
        assertEquals(now, state.lastSuccessAtMs()!!)
    }

    @Test
    fun twentySamplesGoOutAsOneBatch() = runBlocking {
        // A recent success means only the batch trigger can fire.
        state.setLastSuccessAtMs(now - 60_000L)
        val transport = FakeTransport(reportResult = Result.success(20))
        val reporter = reporter(FakeConsent(granted = true, enabled = true), transport)

        repeat(19) { index -> reporter.record("src-$index", ok = true, measuredMs = 150L + index) }
        assertTrue("19 rows must not upload yet", transport.payloads.isEmpty())
        assertEquals(19, queue.size())

        reporter.record("src-19", ok = true, measuredMs = 169)

        assertEquals(1, transport.payloads.size)
        assertTrue(transport.payloads.first().contains("\"sourceId\":\"src-19\""))
        assertEquals(0, queue.size())
        assertEquals(now, state.lastSuccessAtMs()!!)
    }

    @Test
    fun theSettingsSwitchBlocksUploadsAfterConsent() = runBlocking {
        val consent = FakeConsent(granted = true, enabled = false)
        val transport = FakeTransport()
        val reporter = reporter(consent, transport)

        repeat(30) { index -> reporter.record("src-$index", ok = false, measuredMs = 200) }
        reporter.flush(background = true)

        assertEquals(30, queue.size())
        assertTrue(transport.payloads.isEmpty())
    }

    @Test
    fun reEnablingTheSwitchLetsTheBacklogGoOut() = runBlocking {
        val consent = FakeConsent(granted = true, enabled = false)
        val transport = FakeTransport(reportResult = Result.success(3))
        val reporter = reporter(consent, transport)

        repeat(3) { index -> reporter.record("src-$index", ok = true, measuredMs = 120) }
        assertEquals(3, queue.size())

        consent.enabled = true
        reporter.flush(background = true)
        assertEquals(1, transport.payloads.size)
        assertEquals(0, queue.size())
    }

    // --- network degradation ------------------------------------------------

    @Test
    fun aFailedUploadKeepsTheQueueAndTheNextTryResendsIt() = runBlocking {
        state.setLastSuccessAtMs(now - 60_000L)
        val transport = FakeTransport(reportResult = Result.failure(IOException("offline")))
        val reporter = reporter(FakeConsent(granted = true, enabled = true), transport)

        repeat(20) { index -> reporter.record("src-$index", ok = true, measuredMs = 150) }

        assertEquals(1, transport.payloads.size)
        assertEquals("failed upload must not lose samples", 20, queue.size())
        // A failed upload must not look like a success to the 30-minute trigger.
        assertEquals(now - 60_000L, state.lastSuccessAtMs()!!)

        // Network back: the same 20 rows are retried, not re-measured.
        transport.reportResult = Result.success(20)
        assertEquals(CrowdFlushDecision.Send(20), reporter.flush(background = true))
        assertEquals(2, transport.payloads.size)
        assertEquals(0, queue.size())
        assertEquals(now, state.lastSuccessAtMs()!!)
    }

    @Test
    fun anOfflineRankingFetchIsADegradationNotACrash() = runBlocking {
        val transport = FakeTransport(rankingResult = Result.failure(IOException("offline")))
        var rankingSeen: CrowdRanking? = allowAll
        val reporter = reporter(
            consent = FakeConsent(granted = true, enabled = true),
            transport = transport,
            onRanking = { rankingSeen = it },
        )

        assertFalse(reporter.refreshRanking())
        assertEquals(1, transport.rankingCalls)
        // The previous cache is left alone: no "clear" call on a network error.
        assertEquals(allowAll, rankingSeen)
    }

    @Test
    fun anEmptyBoardClearsThePrior() = runBlocking {
        val empty = """{"region":{"province":"unknown","carrier":"unknown"},"generatedAt":1,"items":[]}"""
        val transport = FakeTransport(rankingResult = Result.success(empty))
        var rankingSeen: CrowdRanking? = allowAll
        val reporter = reporter(
            consent = FakeConsent(granted = true, enabled = true),
            transport = transport,
            onRanking = { rankingSeen = it },
        )

        assertTrue(reporter.refreshRanking())
        assertNull("an empty board must fall back to local ordering", rankingSeen)
    }

    @Test
    fun aSuccessfulFetchHandsTheBoardToTheStore() = runBlocking {
        val body = """{"region":{"province":"江苏","carrier":"telecom"},"generatedAt":1796600000,
            "items":[{"sourceId":"src-modu","medianMs":138,"sampleCount":9}]}"""
        val transport = FakeTransport(rankingResult = Result.success(body))
        var rankingSeen: CrowdRanking? = null
        val reporter = reporter(
            consent = FakeConsent(granted = true, enabled = true),
            transport = transport,
            onRanking = { rankingSeen = it },
        )

        assertTrue(reporter.refreshRanking())
        assertEquals(1, rankingSeen?.items?.size)
        assertEquals(138L, rankingSeen?.medianMs("src-modu"))
    }

    @Test
    fun theRankingFetchIsGatedToo() = runBlocking {
        val transport = FakeTransport(rankingResult = Result.success("{}"))
        var rankingSeen: CrowdRanking? = allowAll
        val reporter = reporter(
            consent = FakeConsent(granted = false, enabled = true),
            transport = transport,
            onRanking = { rankingSeen = it },
        )

        assertFalse(reporter.refreshRanking())
        assertEquals("no request may be issued before consent", 0, transport.rankingCalls)
        assertEquals(allowAll, rankingSeen)
    }
}
