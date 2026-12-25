package com.fanqie.media.source

import com.fanqie.media.consent.ConsentState
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 防重放（第九轮）。
 *
 * 下发体是签过名的，但走的是明文 HTTP：中间人拦到一份**合法签名**的旧响应，原样重发
 * 就能把端上永久钉在旧清单上——签名验得过，可它不新鲜。
 *
 * 新鲜度看 `generatedAt`（服务器生成时刻），**不看 `version`**：线上 version 是
 * `20260000 + crc32(...) % 1231 + 1` 这种内容哈希，本来就会往回跳（今天实测
 * 20260693 → 20260559 → 20260401），拿它比大小会把真更新挡掉。
 * 这里同时钉住：版本号倒退但生成时间往前走的更新，必须照常应用。
 */
class SourceReplayGuardTest {

    private val key = "unit-test-hmac-key-20261222"
    private val sampleGeneratedAt = 1796805427L

    private class FakeConsent : ConsentState {
        override suspend fun consentGranted(): Boolean = true
        override suspend fun crowdReportEnabled(): Boolean = true
    }

    private class FakeTransport(var response: Result<SourceHttpResponse>) : SourceFetchTransport {
        override fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> = response
    }

    private class MemoryCache : SourceCache {
        var body: String? = null
        var version: String = ""
        var writes = 0

        override fun read(): CachedSource? = body?.let { CachedSource(it, 1_000L, true, version, "boot-A") }
        override fun write(body: String, fetchedElapsedMs: Long, version: String,
                           verified: Boolean, bootMarker: String) {
            this.body = body
            this.version = version
            writes += 1
        }
        override fun clear() { body = null; version = "" }
    }

    private val logs = mutableListOf<String>()

    private fun vpsBody(): String {
        val file = listOf(
            File("src/test/resources/item18_vps_payload_sample.json"),
            File("app/src/test/resources/item18_vps_payload_sample.json"),
        ).firstOrNull { it.isFile }
        assertNotNull("item18_vps_payload_sample.json not found", file)
        return file!!.readText()
    }

    private fun builtinJson(): String {
        val file = listOf(
            File("src/main/assets/subscription.json"),
            File("app/src/main/assets/subscription.json"),
        ).firstOrNull { it.isFile }
        assertNotNull("subscription.json not found", file)
        return file!!.readText()
    }

    private fun loader(transport: FakeTransport, cache: SourceCache) = SubscriptionLoader(
        config = SourceConfig(baseUrl = "http://sources.example", hmacKey = key, clientVersion = "0.4.3"),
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

    private fun withGeneratedAt(body: String, epoch: Long) =
        body.replace("\"generatedAt\": $sampleGeneratedAt", "\"generatedAt\": $epoch")

    // ------------------------------------------------------ 判据本身

    @Test
    fun olderGeneratedAtIsRejectedAgainstLastApplied() {
        assertEquals("stale_payload", SourceVersionPolicy.staleReject(1_000L, 2_000L))
    }

    @Test
    fun newerAndEqualTimestampsAreAccepted() {
        assertNull(SourceVersionPolicy.staleReject(3_000L, 2_000L))
        assertNull("同一秒生成也算新货（同版本走缓存复用）",
            SourceVersionPolicy.staleReject(2_000L, 2_000L))
    }

    @Test
    fun unknownTimestampsNeverLockTheClientOut() {
        // 首装没有参照、老格式没这个字段：判不了就当新货，绝不能把用户锁在更新之外
        assertNull(SourceVersionPolicy.staleReject(1_000L, 0L))
        assertNull(SourceVersionPolicy.staleReject(0L, 2_000L))
        assertNull(SourceVersionPolicy.staleReject(0L, 0L))
    }

    // -------------------------------------------------------- 整条链路

    @Test
    fun replayedOlderPayloadFallsBackToCacheInsteadOfDowngrading() {
        val fresh = vpsBody()
        val cache = MemoryCache()
        load(loader(FakeTransport(Result.success(SourceHttpResponse(fresh, signed(fresh)))), cache))
        assertEquals(1, cache.writes)

        // 中间人把更早那份合法签名的响应重发（签名是真的，generatedAt 倒退）
        val stale = withGeneratedAt(fresh, sampleGeneratedAt - 3600)
        logs.clear()
        val result = load(loader(FakeTransport(Result.success(SourceHttpResponse(stale, signed(stale)))), cache))

        assertEquals("旧货不能覆盖新清单", SourceOrigin.CACHE, result.origin)
        assertEquals(sampleGeneratedAt, cachedGeneratedAt(cache))
        assertTrue(
            "要留拒收日志，不然线上根本看不出被重放过",
            logs.any { it.contains("reason=stale_payload") && it.contains("last_generated_at=$sampleGeneratedAt") },
        )
    }

    @Test
    fun lowerVersionWithNewerTimestampStillApplies() {
        // 版本号往回跳是常态（crc32 派生），只要生成时间往前走就必须应用
        val fresh = vpsBody()
        val cache = MemoryCache()
        load(loader(FakeTransport(Result.success(SourceHttpResponse(fresh, signed(fresh)))), cache))

        val newer = withGeneratedAt(fresh, sampleGeneratedAt + 60)
            .replace("\"version\": 20260034", "\"version\": 20260001")   // 版本倒退
        val result = load(loader(FakeTransport(Result.success(SourceHttpResponse(newer, signed(newer)))), cache))

        assertEquals(SourceOrigin.NETWORK, result.origin)
        assertEquals("20260001", result.payload.version)
        assertEquals(sampleGeneratedAt + 60, cachedGeneratedAt(cache))
    }

    private fun cachedGeneratedAt(cache: MemoryCache): Long =
        SourceParser.parseNetwork(cache.body!!).getOrThrow().generatedAt
}
