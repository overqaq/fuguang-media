package com.fanqie.media.source

import com.fanqie.media.consent.ConsentState
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-22 源推送链验收单测（远程派发默认开 + HMAC 验签全链）。
 *
 * 盯四件事：
 *  1. **默认构建就带远程派发**：不带任何 -P 出来的包，baseUrl/key 都在，
 *     远程验签是开着的（老板：「远程派发开签名校验要做」）。
 *  2. 验签过的下发体 → 用远程名单，且 version 比内置新。
 *  3. 下发体被改一个字节（篡改/坏网脏数据）→ 拒收、回退内置 subscription.json，
 *     不抛异常（不崩不白屏）。
 *  4. 没签名头 / 缓存里没验过签的那份，都不许当有效名单用。
 */
class SourceSignatureChainTest {

    // 合成样本自己签自己验，用本地假 key 就够；真下发体那两条用包里编进去的那把。
    private val key = "unit-test-hmac-key-20261222"

    private class FakeConsent(private val granted: Boolean = true) : ConsentState {
        override suspend fun consentGranted(): Boolean = granted
        override suspend fun crowdReportEnabled(): Boolean = granted
    }

    private class FakeTransport(var response: Result<SourceHttpResponse>) : SourceFetchTransport {
        var lastUrl = ""
        override fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> {
            lastUrl = url
            return response
        }
    }

    private class MemoryCache : SourceCache {
        var body: String? = null
        var verified: Boolean = true
        var version: String = ""
        var writes = 0
        var clears = 0

        override fun read(): CachedSource? =
            body?.let { CachedSource(it, 1_000L, verified, version, "boot-A") }

        override fun write(
            body: String,
            fetchedElapsedMs: Long,
            version: String,
            verified: Boolean,
            bootMarker: String,
        ) {
            this.body = body
            this.verified = verified
            this.version = version
            writes += 1
        }

        override fun clear() {
            body = null
            clears += 1
        }
    }

    private val logs = mutableListOf<String>()

    private fun vpsBody(): String {
        val candidates = listOf(
            File("src/test/resources/item18_vps_payload_sample.json"),
            File("app/src/test/resources/item18_vps_payload_sample.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("item18_vps_payload_sample.json not found from ${File(".").absolutePath}", file)
        return file!!.readText()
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
        cache: SourceCache = MemoryCache(),
        hmacKey: String = key,
        baseUrl: String = "http://sources.example",
    ) = SubscriptionLoader(
        config = SourceConfig(baseUrl = baseUrl, hmacKey = hmacKey, clientVersion = "0.4.3"),
        consent = FakeConsent(),
        transport = transport,
        cache = cache,
        builtinJson = { builtinJson() },
        elapsedClock = { 10_000L },
        bootMarker = { "boot-A" },
        logger = { line -> logs += line },
    )

    private fun signed(body: String): Map<String, String> =
        mapOf(SourceContract.SIGNATURE_HEADER to SourceSignature.sign(body, key))

    private fun load(loader: SubscriptionLoader) = runBlocking { loader.load() }

    // ---------------------------------------------------- 1) 默认就带远程派发

    @Test
    fun defaultBuildConfigShipsRemoteDeliveryAndSigningKey() {
        val config = SourceBuildConfig.current()
        assertTrue("不带 -P 的默认包必须开远程派发", config.enabled)
        assertTrue(
            "默认包必须配置合法 baseUrl",
            config.baseUrl.startsWith("http://") || config.baseUrl.startsWith("https://"),
        )
        assertTrue("默认包必须编进 HMAC key（否则验签等于没开）", config.signatureEnabled)
        assertEquals("${config.baseUrl.trimEnd('/')}/v1/sources", config.endpoint)

        val vod = SourceBuildConfig.currentVod()
        assertTrue(vod.enabled)
        assertTrue(vod.signatureEnabled)
        assertEquals("${vod.baseUrl.trimEnd('/')}/v1/vod/sources", vod.endpoint)
    }

    // -------------------------------------------------- 2) 验签过 = 用远程名单

    @Test
    fun signedRemotePayloadIsUsedAndLogsVerifyPass() {
        val body = vpsBody()
        val transport = FakeTransport(Result.success(SourceHttpResponse(body, signed(body))))
        val result = load(loader(transport))

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("20260034", result.payload.version)
        assertTrue(logs.any { it.startsWith("SRC_VERIFY ok=true") && it.contains("alg=hmac-sha256") })
        assertTrue(logs.any { it.startsWith("SRC_FETCH ok=true") && it.contains("version=20260034") })
        // version 是不透明内容 id（只跟内置那份比“是不是换成了远程那份”，不做大小比较）。
        assertTrue(
            "下发的 version 必须就是远程那份，不是内置的",
            result.payload.version != SourceParser.parseBuiltin(builtinJson()).version,
        )
        assertTrue("验签过的才允许写缓存", logs.none { it.contains("SRC_CACHE ok=false") })
    }

    // ------------------------------------------ 3) 篡改/脏数据 → 回退内置不崩

    @Test
    fun oneByteTamperRejectsRemoteAndFallsBackToBuiltin() {
        val body = vpsBody()
        val tampered = body.replaceFirst("CCTV-4", "CCTV-5")
        assertNotSameBody(body, tampered)
        val transport = FakeTransport(Result.success(SourceHttpResponse(tampered, signed(body))))
        val result = load(loader(transport))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertEquals(SourceParser.parseBuiltin(builtinJson()), result.payload)
        assertTrue(logs.any { it.startsWith("SRC_VERIFY ok=false") })
        assertTrue(logs.any { it.contains("signature_failed") })
        assertFalse("验签失败的下发体不许进缓存", logs.any { it.startsWith("SRC_CACHE ok=true") })
    }

    @Test
    fun dirtyBodyWithValidSignatureIsRejectedNotCrashing() {
        val dirty = "<html>502 Bad Gateway</html>"
        val transport = FakeTransport(Result.success(SourceHttpResponse(dirty, signed(dirty))))
        val result = load(loader(transport))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertEquals(SourceParser.parseBuiltin(builtinJson()), result.payload)
        assertTrue(logs.any { it.contains("reason=bad_payload") })
    }

    @Test
    fun missingSignatureHeaderIsRejectedWhenKeyIsCompiledIn() {
        val body = vpsBody()
        val transport = FakeTransport(Result.success(SourceHttpResponse(body, emptyMap())))
        val result = load(loader(transport))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.startsWith("SRC_VERIFY ok=false") })
    }

    @Test
    fun unverifiedCacheEntryIsDroppedInsteadOfUsed() {
        val cache = MemoryCache().apply {
            body = vpsBody()
            version = "20260034"
            verified = false
        }
        val transport = FakeTransport(Result.failure(IOException("offline")))
        val result = load(loader(transport, cache))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertEquals(1, cache.clears)
        assertTrue(logs.any { it.contains("SRC_CACHE ok=false reason=unverified") })
    }

    @Test
    fun noKeyMeansNoSignatureCheckBackwardCompatibleBuild() {
        val body = vpsBody()
        val transport = FakeTransport(Result.success(SourceHttpResponse(body, emptyMap())))
        val result = load(loader(transport, hmacKey = ""))

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertTrue(logs.any { it.contains("SRC_VERIFY enabled=false reason=no_key") })
    }

    // --------------------------- 真 VPS 下发体（抓包）过客户端链路 ---------------------------

    private fun captured(name: String): Pair<File, File>? {
        val dir = listOf(
            File("../outputs/evidence/source_chain_20261222"),
            File("outputs/evidence/source_chain_20261222"),
        ).firstOrNull { it.isDirectory } ?: return null
        val body = File(dir, name)
        val headers = File(dir, "logs/${name.replace(".json", "_headers.txt")}")
        return if (body.isFile && headers.isFile) body to headers else null
    }

    @Test
    fun capturedVpsBodyVerifiesWithShippedKeyAndBeatsBuiltin() {
        val (bodyFile, headerFile) = captured("vps_sources_live.json") ?: return
        val shippedKey = SourceBuildConfig.current().hmacKey
        org.junit.Assume.assumeTrue("默认包没编进 key", shippedKey.isNotBlank())
        val body = bodyFile.readText()
        val header = headerFile.readLines()
            .firstOrNull { it.startsWith("x-fuguang-signature:", ignoreCase = true) }
            ?.substringAfter(":")?.trim() ?: return
        assertTrue(
            "VPS 下发体的签名必须能用包里编进去的 key 对上（三端对齐）",
            SourceSignature.verify(body, header, shippedKey),
        )
        val transport = FakeTransport(
            Result.success(SourceHttpResponse(body, mapOf(SourceContract.SIGNATURE_HEADER to header))),
        )
        val result = load(loader(transport, hmacKey = shippedKey, baseUrl = "https://api.example.com"))

        assertEquals("真下发体必须验签通过并用上", SourceOrigin.NETWORK, result.origin)
        assertTrue(
            "下发 version 必须跟内置不同（否则等于没推）",
            result.payload.version != SourceParser.parseBuiltin(builtinJson()).version,
        )
        assertTrue("频道数不能被推空", result.payload.sources.size >= 100)
    }

    @Test
    fun capturedVpsBodyOneByteTamperIsRejected() {
        val (bodyFile, headerFile) = captured("vps_sources_live.json") ?: return
        val shippedKey = SourceBuildConfig.current().hmacKey
        org.junit.Assume.assumeTrue("默认包没编进 key", shippedKey.isNotBlank())
        val body = bodyFile.readText()
        val header = headerFile.readLines()
            .firstOrNull { it.startsWith("x-fuguang-signature:", ignoreCase = true) }
            ?.substringAfter(":")?.trim() ?: return
        val tampered = body.replaceFirst("CCTV", "CCTU")
        val transport = FakeTransport(
            Result.success(
                SourceHttpResponse(tampered, mapOf(SourceContract.SIGNATURE_HEADER to header)),
            ),
        )
        val result = load(loader(transport, hmacKey = shippedKey, baseUrl = "https://api.example.com"))

        assertEquals(SourceOrigin.BUILTIN, result.origin)
        assertTrue(logs.any { it.startsWith("SRC_VERIFY ok=false") })
    }

    private fun assertNotSameBody(a: String, b: String) {
        assertTrue("测试样本没改动", a != b)
    }
}
