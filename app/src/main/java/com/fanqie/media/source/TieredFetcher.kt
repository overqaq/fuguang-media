package com.fanqie.media.source
import com.fanqie.media.consent.ConsentState
import com.fanqie.media.consent.CrowdReportGate
import kotlinx.coroutines.CancellationException
interface TieredDocument {
    val version: String
    val minClientVersion: String
    val entryCount: Int
    val generatedAt: Long
}
interface TieredWireParser<T : TieredDocument> {
    fun parseNetwork(json: String): Result<T>
    fun parseBuiltin(json: String?): T
}
data class TieredLoadResult<out T : TieredDocument>(
    val document: T, val origin: SourceOrigin, val fetchedElapsedMs: Long, val reason: String, val bootMarker: String = "",
    val currentBootMarker: String = "", val sameVersionAsCache: Boolean = false)
class TieredFetcher<T : TieredDocument>(
    private val config: SourceConfig, private val consent: ConsentState, private val transport: SourceFetchTransport, private val cache: SourceCache,
    private val builtinJson: () -> String?, private val parser: TieredWireParser<T>, private val elapsedClock: () -> Long,
    private val bootMarker: () -> String, private val logger: (String) -> Unit, private val logPrefix: String = "SRC",
    private val versionLabel: String = "version") {
    suspend fun load(): TieredLoadResult<T> {
        return try {
            loadOrFallback()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            log("${logPrefix}_FETCH ok=false reason=loader_error err=${error.message}")
            cachedOrBuiltin("loader_error")
        }
    }
    fun loadLocal(reason: String = "deferred"): TieredLoadResult<T> = cachedOrBuiltin(reason)
    private suspend fun loadOrFallback(): TieredLoadResult<T> {
        if (!config.enabled) {
            log("${logPrefix}_FETCH ok=false enabled=false reason=no_endpoint")
            return cachedOrBuiltin("no_endpoint")
        }
        if (!CrowdReportGate.mayReport(consent)) {
            log("${logPrefix}_FETCH ok=false allowed=false reason=gate")
            return cachedOrBuiltin("gate")
        }
        val startedAt = elapsedClock()
        val response = runCatching { transport.fetch(config.endpoint, config.timeoutMs) }.getOrElse { Result.failure(it) }
        val http = response.getOrElse { error ->
            log("${logPrefix}_FETCH ok=false url=${config.endpoint} err=${error.message}" + " elapsed_ms=${elapsedClock() - startedAt}")
            return cachedOrBuiltin("fetch_failed")
        }
        val tookMs = elapsedClock() - startedAt
        val signature = header(http.headers, SourceContract.SIGNATURE_HEADER)
        val verified = SourceSignature.verify(http.body, signature, config.hmacKey)
        if (config.signatureEnabled) {
            log("${logPrefix}_VERIFY ok=$verified alg=hmac-sha256" + " header=${SourceContract.SIGNATURE_HEADER}" + " bytes=${http.body.toByteArray(Charsets.UTF_8).size}")
            if (!verified) return cachedOrBuiltin("signature_failed")
        } else {
            log("${logPrefix}_VERIFY enabled=false reason=no_key")
        }
        val document = parser.parseNetwork(http.body).getOrElse { error ->
            log("${logPrefix}_FETCH ok=false reason=bad_payload err=${error.message}" + " elapsed_ms=$tookMs")
            return cachedOrBuiltin("bad_payload")
        }
        val headerVersion = header(http.headers, "x-fuguang-version")?.trim().orEmpty()
        if (headerVersion.isNotEmpty() && headerVersion != document.version) {
            log("${logPrefix}_VERSION_HEADER $versionLabel=${document.version}" + " header=$headerVersion use=payload")
        }
        val reject = SourceVersionPolicy.rejectReason(version = document.version, minClientVersion = document.minClientVersion, clientVersion = config.clientVersion)
        if (reject != null) {
            log(
                "${logPrefix}_VERSION_REJECT $versionLabel=${document.version}" + " min_client=${document.minClientVersion.ifBlank { "-" }}" +
                    " client=${config.clientVersion} reason=$reject",)
            return cachedOrBuiltin("version_reject")
        }
        val cachedBefore = runCatching { cache.read() }.getOrNull()
        val cachedGeneratedAt = cachedBefore?.let { cached ->
            runCatching { parser.parseNetwork(cached.body).getOrNull() }.getOrNull()?.generatedAt ?: 0L
        } ?: 0L
        val stale = SourceVersionPolicy.staleReject(document.generatedAt, cachedGeneratedAt)
        if (stale != null) {
            log(
                "${logPrefix}_VERSION_REJECT $versionLabel=${document.version}" +
                    " generated_at=${document.generatedAt} last_generated_at=$cachedGeneratedAt reason=$stale",)
            return cachedOrBuiltin(stale)
        }
        val sameVersion = cachedBefore != null && cachedBefore.version.isNotBlank() && cachedBefore.version == document.version &&
            parser.parseNetwork(cachedBefore.body).isSuccess
        val fetchedElapsed = elapsedClock()
        val boot = bootMarker()
        if (!sameVersion) {
            runCatching {
                cache.write(body = http.body, fetchedElapsedMs = fetchedElapsed, version = document.version, verified = config.signatureEnabled, bootMarker = boot)
            }.onFailure {
                log("${logPrefix}_CACHE ok=false reason=write_error err=${it.message}")
            }
        }
        log(
            "${logPrefix}_FETCH ok=true url=${config.endpoint} $versionLabel=${document.version}" +
                " sources=${document.entryCount} bytes=${http.body.toByteArray(Charsets.UTF_8).size}" + " generated_at=${document.generatedAt} elapsed_ms=$tookMs" +
                " verified=${config.signatureEnabled} same_version=$sameVersion" + " cache_write=${if (sameVersion) "skip" else "yes"}",)
        return TieredLoadResult(
            document = document, origin = SourceOrigin.NETWORK, fetchedElapsedMs = fetchedElapsed,
            reason = if (sameVersion) "network_same_version" else "network", bootMarker = boot, currentBootMarker = boot,
            sameVersionAsCache = sameVersion)
    }
    private fun cachedOrBuiltin(reason: String): TieredLoadResult<T> {
        readCache(reason)?.let { return it }
        return readBuiltin(reason)
    }
    private fun readCache(reason: String): TieredLoadResult<T>? {
        val cached = runCatching { cache.read() }.getOrElse { error ->
            log("${logPrefix}_CACHE ok=false reason=read_error err=${error.message}")
            return null
        } ?: return null
        if (config.signatureEnabled && !cached.verified) {
            log("${logPrefix}_CACHE ok=false reason=unverified")
            cache.clear()
            return null
        }
        val document = parser.parseNetwork(cached.body).getOrElse { error ->
            log("${logPrefix}_CACHE ok=false reason=bad_cache err=${error.message}")
            cache.clear()
            return null
        }
        val reject = SourceVersionPolicy.rejectReason(version = document.version, minClientVersion = document.minClientVersion, clientVersion = config.clientVersion)
        if (reject != null) {
            log(
                "${logPrefix}_VERSION_REJECT origin=cache $versionLabel=${document.version}" + " min_client=${document.minClientVersion.ifBlank { "-" }}" +
                    " client=${config.clientVersion} reason=$reject",)
            cache.clear()
            return null
        }
        val currentBoot = bootMarker()
        val cachedBoot = cached.bootMarker.ifEmpty { "legacy" }
        val sameBoot = cachedBoot == currentBoot
        log(
            "${logPrefix}_CACHE ok=true $versionLabel=${document.version}" + " sources=${document.entryCount}" +
                " fetched_elapsed_ms=${cached.fetchedElapsedMs} boot_marker_ok=$sameBoot reason=$reason",)
        return TieredLoadResult(
            document = document, origin = SourceOrigin.CACHE, fetchedElapsedMs = cached.fetchedElapsedMs, reason = "cache:$reason",
            bootMarker = cachedBoot, currentBootMarker = currentBoot)
    }
    private fun readBuiltin(reason: String): TieredLoadResult<T> {
        val text = runCatching { builtinJson() }.getOrElse { error ->
            log("${logPrefix}_BUILTIN ok=false reason=read_error err=${error.message}")
            null
        }
        val document = parser.parseBuiltin(text)
        log("${logPrefix}_BUILTIN ok=${!text.isNullOrBlank()} version=${document.version}" + " sources=${document.entryCount} reason=$reason")
        val boot = bootMarker()
        return TieredLoadResult(
            document = document, origin = SourceOrigin.BUILTIN, fetchedElapsedMs = elapsedClock(), reason = "builtin:$reason", bootMarker = boot,
            currentBootMarker = boot)
    }
    private fun header(headers: Map<String, String>, name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    private fun log(line: String) = logger(line)
}
object IptvWireParser : TieredWireParser<SourcePayload> {
    override fun parseNetwork(json: String): Result<SourcePayload> = SourceParser.parseNetwork(json)
    override fun parseBuiltin(json: String?): SourcePayload = SourceParser.parseBuiltin(json)
}
