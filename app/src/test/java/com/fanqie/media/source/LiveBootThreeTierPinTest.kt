package com.fanqie.media.source

import com.fanqie.media.consent.ConsentState
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavior pins for the LIVE first-boot path (taskbook_vod_prelaunch §二 V2
 * red line ① + §六 conditional clause).
 *
 * The VOD remote-delivery work generalises [SubscriptionLoader] so the same
 * three-tier algorithm serves both live IPTV and VOD.  These tests pin the live
 * contract field by field *before* that refactor: network tier first, disk
 * cache second, bundled asset last, and no request before consent.  Any later
 * change to the shared loader must keep this file green unchanged.
 */
class LiveBootThreeTierPinTest {

    private class FakeConsent(private val granted: Boolean = true) : ConsentState {
        override suspend fun consentGranted(): Boolean = granted
        override suspend fun crowdReportEnabled(): Boolean = granted
    }

    private class FakeTransport(
        var response: Result<SourceHttpResponse> = Result.failure(IOException("offline")),
    ) : SourceFetchTransport {
        var calls = 0
        var lastUrl = ""

        override fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> {
            calls += 1
            lastUrl = url
            return response
        }
    }

    private class MemoryCache : SourceCache {
        var body: String? = null
        var elapsedMs: Long = 0L
        var version: String = ""
        var boot: String = "boot-A"
        var writes: Int = 0

        override fun read(): CachedSource? = body?.let {
            CachedSource(it, elapsedMs, true, version, boot)
        }

        override fun write(
            body: String,
            fetchedElapsedMs: Long,
            version: String,
            verified: Boolean,
            bootMarker: String,
        ) {
            this.body = body
            this.elapsedMs = fetchedElapsedMs
            this.version = version
            this.boot = bootMarker
            writes += 1
        }

        override fun clear() {
            body = null
        }
    }

    private val logs = mutableListOf<String>()

    private fun networkIptv(version: Int = 20261209) =
        """{"version":$version,"min_client_version":"0.4.0","categories":{"iptv":{""" +
            """"url":"asset://iptv/cn_prefiltered.m3u","epg":"http://epg.example/e.xml",""" +
            """"sources":[{"sourceId":"live-a","url":"http://a.example/live.m3u8"}]}}}"""

    private fun builtinIptv() =
        """{"version":20261206,"categories":{"iptv":{""" +
            """"url":"asset://iptv/cn_prefiltered.m3u","epg":"http://epg.example/e.xml","sources":[]}}}"""

    private fun loader(
        transport: FakeTransport,
        cache: MemoryCache,
        consent: ConsentState = FakeConsent(),
        builtin: String = builtinIptv(),
    ) = SubscriptionLoader(
        config = SourceConfig(baseUrl = "http://mock.local", hmacKey = "", clientVersion = "0.4.3"),
        consent = consent,
        transport = transport,
        cache = cache,
        builtinJson = { builtin },
        elapsedClock = { 10_000L },
        bootMarker = { "boot-A" },
        logger = { logs += it },
    )

    private fun load(loader: SubscriptionLoader): SourceLoadResult = runBlocking { loader.load() }

    @Test
    fun tier1NetworkSuccessWinsAndWritesCache() {
        val transport = FakeTransport(Result.success(SourceHttpResponse(networkIptv(), emptyMap())))
        val cache = MemoryCache()
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("network", result.reason)
        assertEquals("http://mock.local" + SourceContract.PATH, transport.lastUrl)
        assertEquals("20261209", result.payload.version)
        assertEquals(listOf("live-a"), result.payload.sources.map { it.sourceId })
        assertNotNull(cache.body)
        assertEquals("20261209", cache.version)
        assertFalse(result.sameVersionAsCache)
        // Tier order: a successful network fetch must never touch cache/builtin first.
        assertTrue(logs.any { it.startsWith("SRC_FETCH ok=true") })
        assertFalse(logs.any { it.startsWith("SRC_CACHE ok=true") })
        assertFalse(logs.any { it.startsWith("SRC_BUILTIN") })
    }

    @Test
    fun tier2NetworkFailureFallsBackToDiskCache() {
        val cache = MemoryCache().apply {
            body = networkIptv(version = 20261201)
            elapsedMs = 8_000L
            version = "20261201"
        }
        val transport = FakeTransport(Result.failure(IOException("timeout after 5000ms")))
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertEquals("cache:fetch_failed", result.reason)
        assertEquals(8_000L, result.fetchedElapsedMs)
        assertEquals("20261201", result.payload.version)
        assertEquals(listOf("live-a"), result.payload.sources.map { it.sourceId })
        // Cache wins over the bundled asset: builtin must not be consulted.
        assertTrue(logs.any { it.startsWith("SRC_CACHE ok=true") })
        assertFalse(logs.any { it.startsWith("SRC_BUILTIN") })
    }

    @Test
    fun tier3NoNetworkNoCacheUsesBundledAsset() {
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val cache = MemoryCache()
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertEquals("20261206", result.payload.version)
        assertEquals("asset://iptv/cn_prefiltered.m3u", result.payload.subscription.assetUrl)
        assertTrue(result.payload.sources.isEmpty())
        assertTrue(logs.any { it.startsWith("SRC_BUILTIN ok=true") && it.contains("reason=fetch_failed") })
    }

    @Test
    fun consentGateMakesZeroRequestsBeforeEitherFallback() {
        val transport = FakeTransport(Result.success(SourceHttpResponse(networkIptv(), emptyMap())))
        val cache = MemoryCache()
        val result = load(loader(transport, cache, consent = FakeConsent(granted = false)))

        assertEquals(0, transport.calls)
        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.contains("reason=gate") })
    }
}
