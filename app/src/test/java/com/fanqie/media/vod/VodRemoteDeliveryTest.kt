package com.fanqie.media.vod

import com.fanqie.media.consent.ConsentState
import com.fanqie.media.source.SourceCache
import com.fanqie.media.source.SourceConfig
import com.fanqie.media.source.SourceContract
import com.fanqie.media.source.SourceFetchTransport
import com.fanqie.media.source.SourceHttpResponse
import com.fanqie.media.source.SourceOrigin
import com.fanqie.media.source.TieredFetcher
import com.fanqie.media.source.CachedSource
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V2 remote delivery: the shared three-tier loader applied to VOD, with the
 * independent `vod_version` namespace and the untouched built-in path.
 */
class VodRemoteDeliveryTest {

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
        var writes: Int = 0

        override fun read(): CachedSource? = body?.let {
            CachedSource(it, elapsedMs, true, version, "boot-A")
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
            writes += 1
        }

        override fun clear() {
            body = null
        }
    }

    private val logs = mutableListOf<String>()

    private fun remoteJson(
        vodVersion: Int? = 777,
        manifestVersion: Int = 20260034,
        sources: String = """{"id":"src-remote","name":"远端站","api_base":"https://remote.example/api.php/provide/vod/","type_map":{"movie":1,"tv":2},"priority":99}""",
        minClient: String = "0.4.0",
    ): String {
        val versionField = if (vodVersion == null) "" else """"vod_version":$vodVersion,"""
        return """{$versionField"version":$manifestVersion,"min_client_version":"$minClient",""" +
            """"categories":{"vod":{"protocol":"maccms","sources":[$sources],""" +
            """"probe":{"hit_probes":["https://remote.example"]},""" +
            """"home":{"sections":[{"id":"r1","title":"远端推荐","source":"src-remote","category":"movie"}]}}}}"""
    }

    private fun builtinJson(): String {
        val candidates = listOf(
            File("src/main/assets/subscription.json"),
            File("app/src/main/assets/subscription.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("subscription.json not found from ${File(".").absolutePath}", file)
        return file!!.readText()
    }

    private fun loader(
        transport: FakeTransport,
        cache: MemoryCache,
        builtin: String = builtinJson(),
        consent: ConsentState = FakeConsent(),
    ) = TieredFetcher(
        config = SourceConfig(
            baseUrl = "https://sources.example",
            hmacKey = "",
            clientVersion = "0.4.3",
            path = SourceContract.VOD_PATH,
        ),
        consent = consent,
        transport = transport,
        cache = cache,
        builtinJson = { builtin },
        parser = VodWireParser,
        elapsedClock = { 10_000L },
        bootMarker = { "boot-A" },
        logger = { logs += it },
        logPrefix = "VOD",
        versionLabel = "vod_version",
    )

    private fun load(loader: TieredFetcher<VodRemotePayload>) =
        runBlocking { loader.load() }

    @Test
    fun tier1RemoteSuccessUsesVodVersionNotManifestVersion() {
        val transport = FakeTransport(Result.success(SourceHttpResponse(remoteJson(), emptyMap())))
        val cache = MemoryCache()
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("https://sources.example" + SourceContract.VOD_PATH, transport.lastUrl)
        // Independent namespace: manifest version 20260034 is ignored.
        assertEquals("777", result.document.version)
        assertEquals("777", result.document.subscription.version.toString())
        assertEquals("src-remote", result.document.subscription.sources.single().id)
        // Cache is keyed by vod_version, not the list version.
        assertEquals("777", cache.version)
        assertEquals(1, cache.writes)
        assertTrue(logs.any { it.startsWith("VOD_FETCH ok=true") && it.contains("vod_version=777") })
        assertFalse(logs.any { it.contains("vod_version=20260034") })
    }

    @Test
    fun tier2TimeoutFallsBackToVodCache() {
        val cache = MemoryCache().apply {
            body = remoteJson(vodVersion = 555)
            elapsedMs = 4_000L
            version = "555"
        }
        val transport = FakeTransport(Result.failure(IOException("timeout after 5000ms")))
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.CACHE, result.origin)
        assertEquals("cache:fetch_failed", result.reason)
        assertEquals("555", result.document.version)
        assertEquals("src-remote", result.document.subscription.sources.single().id)
        assertTrue(logs.any { it.startsWith("VOD_CACHE ok=true") && it.contains("vod_version=555") })
    }

    @Test
    fun tier3NoNetworkNoCacheUsesBundledAssetUnchanged() {
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val cache = MemoryCache()
        val result = load(loader(transport, cache))

        val builtin = VodSubscription.parse(builtinJson())
        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertEquals(builtin, result.document.subscription)
        assertEquals(builtin.version, result.document.subscription.version)
        assertTrue(result.document.subscription.sources.size >= 5)
        assertTrue(logs.any { it.startsWith("VOD_BUILTIN ok=true") && it.contains("reason=fetch_failed") })
    }

    @Test
    fun missingVodVersionRejectsRemoteAndFallsBack() {
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(remoteJson(vodVersion = null), emptyMap())),
        )
        val cache = MemoryCache()
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.contains("reason=bad_payload") && it.contains("vod_version missing") })
        assertEquals(0, cache.writes)
    }

    @Test
    fun emptyRemoteRegistryRejectsRemoteAndFallsBack() {
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(remoteJson(sources = ""), emptyMap())),
        )
        val cache = MemoryCache()
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.contains("reason=bad_payload") })
    }

    @Test
    fun liveEndpointPathIsNotUsedByVod() {
        val transport = FakeTransport(Result.success(SourceHttpResponse(remoteJson(), emptyMap())))
        val cache = MemoryCache()
        load(loader(transport, cache))

        assertTrue(transport.lastUrl.endsWith("/v1/vod/sources"))
        assertFalse(transport.lastUrl.endsWith(SourceContract.PATH))
    }

    @Test
    fun builtinParserKeepsLegacySubscriptionParseResultBitForBit() {
        val legacy = VodSubscription.parse(builtinJson())
        val viaLoader = VodWireParser.parseBuiltin(builtinJson()).subscription

        assertEquals(legacy.version, viaLoader.version)
        assertEquals(legacy.sources, viaLoader.sources)
        assertEquals(legacy.hitProbes, viaLoader.hitProbes)
        assertEquals(legacy.homeSections, viaLoader.homeSections)
        assertEquals(legacy.proxyBase, viaLoader.proxyBase)
    }
}
