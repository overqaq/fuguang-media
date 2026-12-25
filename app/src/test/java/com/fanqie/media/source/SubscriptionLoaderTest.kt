package com.fanqie.media.source

import com.fanqie.media.consent.ConsentState
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 18 three-tier fallback: network → cache → bundled asset.
 * Every scenario is a fake transport, so this is a plain JVM test.
 */
class SubscriptionLoaderTest {

    private class FakeConsent(
        private val granted: Boolean = true,
        private val reportEnabled: Boolean = true,
    ) : ConsentState {
        override suspend fun consentGranted(): Boolean = granted
        override suspend fun crowdReportEnabled(): Boolean = reportEnabled
    }

    private class FakeTransport(
        var response: Result<SourceHttpResponse> = Result.failure(IOException("not configured")),
        private val headers: Map<String, String> = emptyMap(),
    ) : SourceFetchTransport {
        var calls = 0
        var lastUrl = ""

        override fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> {
            calls += 1
            lastUrl = url
            return response.map { SourceHttpResponse(it.body, headers + it.headers) }
        }
    }

    private class MemoryCache : SourceCache {
        var body: String? = null
        var elapsedMs: Long = 0L
        var verified: Boolean = false
        var cleared: Boolean = false
        var writes: Int = 0
        var boot: String = "boot-A"
        var version: String = ""

        override fun read(): CachedSource? = body?.let {
            CachedSource(it, elapsedMs, verified, version, boot)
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
            this.verified = verified
            this.boot = bootMarker
            writes += 1
        }

        override fun clear() {
            body = null
            cleared = true
        }
    }

    private var elapsed = 10_000L
    private var boot = "boot-A"
    private val logs = mutableListOf<String>()

    private fun config(
        baseUrl: String = "http://mock.local",
        hmacKey: String = "",
        clientVersion: String = "0.4.3",
    ) = SourceConfig(
        baseUrl = baseUrl,
        hmacKey = hmacKey,
        clientVersion = clientVersion,
    )

    private fun source(
        id: String = "src-a",
        url: String = "http://a.example/1.m3u8",
        extra: String = "",
    ) = """{"sourceId":"$id","url":"$url"$extra}"""

    private fun networkJson(
        version: Int = 20261209,
        minClient: String = "0.4.0",
        sources: String = source(),
    ) = """{"version":$version,"min_client_version":"$minClient","categories":{"iptv":{"url":"asset://iptv/cn_prefiltered.m3u","epg":"http://epg.example/e.xml","sources":[$sources]}}}"""

    private fun builtinJson() =
        """{"version":20261206,"min_client":"0.5.0","categories":{"iptv":{"url":"asset://iptv/cn_prefiltered.m3u","epg":"http://epg.example/e.xml","sources":[]}}}"""

    private fun loader(
        cfg: SourceConfig = config(),
        transport: FakeTransport = FakeTransport(),
        cache: MemoryCache = MemoryCache(),
        consent: ConsentState = FakeConsent(),
    ) = SubscriptionLoader(
        config = cfg,
        consent = consent,
        transport = transport,
        cache = cache,
        builtinJson = ::builtinJson,
        elapsedClock = { elapsed },
        bootMarker = { boot },
        logger = { logs += it },
    )

    private fun run(
        loader: SubscriptionLoader,
        transport: FakeTransport,
        cache: MemoryCache,
    ): SourceLoadResult = runBlocking { loader.load() }

    @Test
    fun networkSuccessAppliesNewListAndWritesCache() {
        val transport = FakeTransport(Result.success(SourceHttpResponse(networkJson(), emptyMap())))
        val cache = MemoryCache()
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("20261209", result.payload.version)
        assertEquals(1, result.payload.sources.size)
        assertEquals("src-a", result.payload.sources[0].sourceId)
        assertEquals("http://mock.local/v1/sources", transport.lastUrl)
        assertNotNull(cache.body)
        assertTrue(logs.any { it.startsWith("SRC_FETCH ok=true") })
        assertTrue(logs.any { it == "SRC_VERIFY enabled=false reason=no_key" })
    }

    @Test
    fun headerMismatchLogsButPayloadVersionWins() {
        val body = networkJson(version = 20261209)
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(body, emptyMap())),
            headers = mapOf("x-fuguang-version" to "99999999"),
        )
        val result = run(loader(transport = transport), transport, MemoryCache())

        assertEquals("20261209", result.payload.version)
        assertTrue(logs.any { it.contains("SRC_VERSION_HEADER") && it.contains("use=payload") })
    }

    @Test
    fun sameVersionSkipsRedundantCacheWrite() {
        val body = networkJson(version = 20261209)
        val cache = MemoryCache().apply {
            this.body = body
            elapsedMs = 5_000L
            version = "20261209"
            boot = "boot-A"
        }
        val transport = FakeTransport(Result.success(SourceHttpResponse(body, emptyMap())))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertTrue(result.sameVersionAsCache)
        assertEquals(0, cache.writes)
        assertTrue(logs.any { it.contains("same_version=true") && it.contains("cache_write=skip") })
    }

    @Test
    fun lowerVersionThanCacheStillAppliesFromNetwork() {
        // Wire `version` is a content-hash-derived id (server sources.py:
        // 20260000 + crc32(...) % 1231 + 1) and is NOT monotonic by design.
        // A payload whose version is numerically smaller than the cached one
        // but whose content differs must still be applied and cached — a
        // future "version must be greater" check would silently block every
        // such update.
        val cachedBody = networkJson(version = 20261209)
        val cache = MemoryCache().apply {
            body = cachedBody
            elapsedMs = 5_000L
            version = "20261209"
            boot = "boot-A"
        }
        val freshBody = networkJson(version = 20260034, sources = source(id = "src-b"))
        val transport = FakeTransport(Result.success(SourceHttpResponse(freshBody, emptyMap())))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("network", result.reason)
        assertFalse(result.sameVersionAsCache)
        assertEquals("20260034", result.payload.version)
        assertEquals("src-b", result.payload.sources.single().sourceId)
        // Cache is replaced with the new content, not frozen on the bigger version.
        assertEquals(1, cache.writes)
        assertEquals(freshBody, cache.body)
        assertEquals("20260034", cache.version)
        assertFalse(logs.any { it.contains("version_reject") })
        assertTrue(logs.any { it.contains("same_version=false") && it.contains("cache_write=yes") })
    }

    @Test
    fun sameVersionDifferentContentStillAppliesFromNetwork() {
        // same_version is only an anti-redundant-write hint: it requires the
        // cached body to parse AND the loader applies the network payload
        // regardless of content equality. A crc32 collision (same version,
        // different content) must never be turned into a "keep the cache"
        // rejection.
        val cachedBody = networkJson(version = 20261209, sources = source(id = "src-a"))
        val cache = MemoryCache().apply {
            body = cachedBody
            elapsedMs = 5_000L
            version = "20261209"
            boot = "boot-A"
        }
        val freshBody = networkJson(version = 20261209, sources = source(id = "src-b"))
        val transport = FakeTransport(Result.success(SourceHttpResponse(freshBody, emptyMap())))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("network_same_version", result.reason)
        assertTrue(result.sameVersionAsCache)
        // The network payload wins even though the version string is equal.
        assertEquals("src-b", result.payload.sources.single().sourceId)
        // Existing behavior: no redundant cache write on same version.
        assertEquals(0, cache.writes)
        assertEquals(cachedBody, cache.body)
        assertTrue(logs.any { it.contains("same_version=true") && it.contains("cache_write=skip") })
    }

    @Test
    fun http500FallsBackToCache() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261201)
            elapsedMs = 9_000L
        }
        val transport = FakeTransport(Result.failure(IOException("HTTP 500")))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertEquals("20261201", result.payload.version)
        assertTrue(logs.any { it.startsWith("SRC_CACHE ok=true") })
    }

    @Test
    fun timeoutFallsBackToCache() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261202)
            elapsedMs = 8_000L
        }
        val transport = FakeTransport(Result.failure(IOException("timeout after 5000ms")))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertTrue(logs.any { it.contains("fetch_failed") || it.contains("timeout") })
    }

    @Test
    fun badJsonFallsBackToCache() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261203)
            elapsedMs = 7_000L
        }
        val transport = FakeTransport(Result.success(SourceHttpResponse("{not json", emptyMap())))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertEquals("20261203", result.payload.version)
        assertTrue(logs.any { it.contains("reason=bad_payload") })
    }

    @Test
    fun largeNumericVersionIsAcceptedAsContentHash() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261204)
            elapsedMs = 6_000L
        }
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(version = 20279999), emptyMap())),
        )
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("20279999", result.payload.version)
        assertFalse(logs.any { it.contains("version_too_high") })
    }

    @Test
    fun largeNumericVersionWithoutCacheUsesNetwork() {
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(version = 20279999), emptyMap())),
        )
        val cache = MemoryCache()
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("20279999", result.payload.version)
        assertEquals(1, result.payload.sources.size)
    }

    @Test
    fun minClientTooNewFallsBackToCache() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261205)
            elapsedMs = 5_000L
        }
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(minClient = "9.0.0"), emptyMap())),
        )
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertTrue(logs.any { it.contains("min_client_too_high") })
    }

    @Test
    fun tamperedSignedBodyFallsBackToCache() {
        val key = "dev-secret"
        val original = networkJson(version = 20261209)
        val signature = SourceSignature.sign(original, key)
        val tampered = original.replace("src-a", "src-evil")
        val transport = FakeTransport(
            response = Result.success(SourceHttpResponse(tampered, emptyMap())),
            headers = mapOf(SourceContract.SIGNATURE_HEADER to signature),
        )
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261206)
            elapsedMs = 4_000L
            verified = true
        }
        val result = run(
            loader(config(hmacKey = key), transport = transport, cache = cache),
            transport,
            cache,
        )

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertTrue(logs.any { it.contains("SRC_VERIFY ok=false") })
        // The digest is valid for the original bytes, not for the tampered body.
        assertTrue(signature.startsWith(SourceContract.SIGNATURE_PREFIX))
    }

    @Test
    fun validSignatureAppliesAndMarksCacheVerified() {
        val key = "dev-secret"
        val body = networkJson(version = 20261209)
        val transport = FakeTransport(
            Result.success(
                SourceHttpResponse(
                    body,
                    mapOf(SourceContract.SIGNATURE_HEADER to SourceSignature.sign(body, key)),
                ),
            ),
        )
        val cache = MemoryCache()
        val result = run(
            loader(config(hmacKey = key), transport = transport, cache = cache),
            transport,
            cache,
        )

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertTrue(cache.verified)
        assertTrue(logs.any { it.contains("SRC_VERIFY ok=true") })
    }

    @Test
    fun missingSignatureFallsBackWhenKeyConfigured() {
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(version = 20261209), emptyMap())),
        )
        val cache = MemoryCache()
        val result = run(
            loader(config(hmacKey = "dev-secret"), transport = transport, cache = cache),
            transport,
            cache,
        )

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.contains("SRC_VERIFY ok=false") })
    }

    @Test
    fun noConsentMakesZeroRequests() {
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(), emptyMap())),
        )
        val cache = MemoryCache()
        val result = run(
            loader(transport = transport, cache = cache, consent = FakeConsent(granted = false)),
            transport,
            cache,
        )

        assertEquals(0, transport.calls)
        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.contains("reason=gate") })
    }

    @Test
    fun consentButCrowdToggleOffAlsoMakesZeroRequests() {
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(), emptyMap())),
        )
        val cache = MemoryCache()
        run(
            loader(
                transport = transport,
                cache = cache,
                consent = FakeConsent(granted = true, reportEnabled = false),
            ),
            transport,
            cache,
        )
        assertEquals(0, transport.calls)
    }

    @Test
    fun cacheAnchorFromAnotherBootExpiresFrozenPolicy() {
        val frozen = source(extra = ""","state":"frozen","retryAfterMs":21600000""")
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261202, sources = frozen)
            elapsedMs = 1_000L
            boot = "boot-old"
        }
        boot = "boot-new"
        elapsed = 2_000L
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertFalse(result.policy.isActivelyFrozen("http://a.example/1.m3u8", elapsed))
        assertTrue(logs.any { it.contains("boot_marker_ok=false") })
    }

    @Test
    fun emptyNetworkRegistryFallsBackToCache() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261203)
            elapsedMs = 7_000L
        }
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(sources = ""), emptyMap())),
        )
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertEquals("20261203", result.payload.version)
        assertTrue(logs.any { it.contains("reason=bad_payload") })
    }

    @Test
    fun noNetworkAndNoCacheUsesBuiltin() {
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val cache = MemoryCache()
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertEquals("20261206", result.payload.version)
        assertEquals("asset://iptv/cn_prefiltered.m3u", result.payload.subscription.assetUrl)
        assertTrue(logs.any { it.contains("reason=fetch_failed") })
    }

    @Test
    fun unknownStateKeepsTheWholePackageInsteadOfFallingBack() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261201, sources = source())
            elapsedMs = 3_000L
        }
        val twoRows = listOf(
            source(id = "src-a", url = "http://a.example/1.m3u8"),
            source(id = "src-b", url = "http://b.example/1.m3u8", extra = ""","state":"zombie""""),
        ).joinToString(",")
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(networkJson(sources = twoRows), emptyMap())),
        )
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        // A server-added state is forward-compatible: apply the network list
        // (with the unknown row as ALIVE) instead of falling back to cache.
        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("20261209", result.payload.version)
        assertEquals(2, result.payload.sources.size)
        assertEquals(SourceState.ALIVE, result.payload.sources.single { it.sourceId == "src-b" }.state)
        assertFalse(logs.any { it.contains("reason=bad_payload") })
    }

    @Test
    fun futurePayloadUnknownsApplyFromNetworkInsteadOfFallingBackToCache() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261201, sources = source())
            elapsedMs = 3_000L
        }
        val fire = checkNotNull(
            javaClass.classLoader?.getResource("state_compat_future_payload.json"),
        ) { "missing future payload fixture" }.readText()
        val transport = FakeTransport(Result.success(SourceHttpResponse(fire, emptyMap())))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("20300101", result.payload.version)
        assertEquals(50, result.payload.sources.size)
        assertEquals(SourceState.ALIVE, result.payload.sources.single { it.rank == 1 }.state)
        assertEquals(SourceState.DEGRADED, result.payload.sources.single { it.rank == 2 }.state)
        assertFalse(logs.any { it.contains("reason=bad_payload") })
    }

    @Test
    fun samplesFallbackNameIsAccepted() {
        val transport = FakeTransport(
            Result.success(
                SourceHttpResponse(
                    networkJson(
                        sources = source(extra = ""","samples":7,"medianMs":138"""),
                    ),
                    emptyMap(),
                ),
            ),
        )
        val result = run(loader(transport = transport), transport, MemoryCache())

        assertEquals(7, result.payload.sources[0].sampleCount)
        assertEquals(138L, result.payload.sources[0].regionMedianMs)
    }

    @Test
    fun missingStateAndRetryAfterMeanAlive() {
        val transport = FakeTransport(
            Result.success(
                SourceHttpResponse(
                    networkJson(sources = source(extra = ""","sampleCount":3""")),
                    emptyMap(),
                ),
            ),
        )
        val result = run(loader(transport = transport), transport, MemoryCache())
        val entry = result.payload.sources[0]

        assertEquals(SourceState.ALIVE, entry.state)
        assertEquals(0L, entry.retryAfterMs)
        assertEquals(SourceState.ALIVE, result.policy.stateOf(entry.url, elapsed + 999_999L))
    }

    @Test
    fun disabledEndpointUsesCacheWithoutRequest() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261202)
            elapsedMs = 2_000L
        }
        val transport = FakeTransport(Result.success(SourceHttpResponse(networkJson(), emptyMap())))
        val result = run(loader(config(baseUrl = ""), transport, cache), transport, cache)

        assertEquals(0, transport.calls)
        assertEquals(SourceOrigin.CACHE, result.origin)
        assertTrue(logs.any { it.contains("reason=no_endpoint") })
    }

    @Test
    fun corruptCacheFallsBackToBuiltinAndIsCleared() {
        val cache = MemoryCache().apply { body = "{broken"; elapsedMs = 1_000L }
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(cache.cleared)
        assertNull(cache.body)
    }

    @Test
    fun cacheWithLargeNumericVersionIsAccepted() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20279999)
            elapsedMs = 1_000L
        }
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val result = run(loader(transport = transport, cache = cache), transport, cache)

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertEquals("20279999", result.payload.version)
    }

    @Test
    fun unverifiedCacheIsRejectedWhenKeyIsConfigured() {
        val cache = MemoryCache().apply {
            body = networkJson(version = 20261202)
            elapsedMs = 1_000L
            verified = false
        }
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val result = run(
            loader(config(hmacKey = "dev-secret"), transport = transport, cache = cache),
            transport,
            cache,
        )

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.contains("reason=unverified") })
    }
}
