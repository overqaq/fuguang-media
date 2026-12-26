package com.fanqie.media.manga
import android.content.Context
import android.util.Log
import com.fanqie.media.consent.ConsentState
import com.fanqie.media.source.*
import kotlinx.coroutines.*
import org.json.JSONObject
data class MangaRemotePayload(
    override val version: String, override val minClientVersion: String, val sources: List<MangaSourceConfig>, val titleProbes: List<String>,
    override val generatedAt: Long = 0L
) : TieredDocument { override val entryCount: Int get() = sources.size }
object MangaWireParser : TieredWireParser<MangaRemotePayload> {
    override fun parseNetwork(json: String): Result<MangaRemotePayload> = runCatching {
        val root = JSONObject(json)
        val block = root.optJSONObject("categories")?.optJSONObject(FIELD_MANGA) ?: root
        val parsed = MangaSubscription.parseBlock(block)
        check(parsed.sources.isNotEmpty()) { "sources 为空" }
        val ver = block.optString(FIELD_MANGA_VERSION)
            .ifBlank { root.optString(FIELD_MANGA_VERSION) }
            .ifBlank { root.optString("version") }
            .ifBlank { parsed.version.toString() }
        MangaRemotePayload(
            version = ver,
            minClientVersion = root.optString("min_client_version").ifBlank { root.optString("min_client") }.trim(),
            sources = parsed.sources,
            titleProbes = parsed.titleProbes,
            generatedAt = root.optLong("generatedAt", 0L),)
    }
    override fun parseBuiltin(json: String?): MangaRemotePayload = MangaRemotePayload(version = "", minClientVersion = "", sources = emptyList(), titleProbes = emptyList())
    private const val FIELD_MANGA = "manga"
    private const val FIELD_MANGA_VERSION = "manga_version"
}
data class MangaDispatchResult(val sources: List<MangaSourceConfig>, val titleProbes: List<String>, val version: String, val tier: String, val applied: Boolean)
class MangaRemoteDelivery(private val context: Context) {
    private val appContext = context.applicationContext
    private var fetcher: TieredFetcher<MangaRemotePayload>? = null
    private var unifiedFetcher: TieredFetcher<MangaRemotePayload>? = null
    suspend fun refresh(): MangaDispatchResult = withContext(Dispatchers.IO) {
        val unified = runCatching { unifiedLoader().load() }.getOrNull()
        val loaded = if (unified != null && unified.origin != SourceOrigin.BUILTIN && unified.document.sources.isNotEmpty()) {
            unified
        } else {
            runCatching { loader().load() }.getOrElse { error ->
                Log.i(TAG, "MANGA_DISPATCH_FAIL reason=${error.javaClass.simpleName}")
                return@withContext MangaDispatchResult(emptyList(), emptyList(), "", "none", false)
            }
        }
        val payload = loaded.document
        val applied = payload.sources.isNotEmpty() && loaded.origin != SourceOrigin.BUILTIN
        Log.i(
            TAG,
            "MANGA_DISPATCH_APPLY tier=${loaded.origin.wire} manga_version=${payload.version} " + "sources=${payload.sources.size} applied=$applied reason=${loaded.reason}"
        )
        MangaDispatchResult(
            sources = if (applied) payload.sources else emptyList(), titleProbes = payload.titleProbes, version = payload.version,
            tier = loaded.origin.wire, applied = applied)
    }
    private fun unifiedLoader(): TieredFetcher<MangaRemotePayload> {
        unifiedFetcher?.let { return it }
        return synchronized(this) {
            unifiedFetcher ?: TieredFetcher(
                config = SourceBuildConfig.current(),
                consent = (appContext as? com.fanqie.media.FanqieApp)?.consentStore ?: DenyConsent,
                transport = LazyTransport(),
                cache = FileSourceCache(appContext),
                builtinJson = { null },
                parser = MangaWireParser,
                elapsedClock = { android.os.SystemClock.elapsedRealtime() },
                bootMarker = { com.fanqie.media.source.BootMarker.current(appContext) },
                logger = { line -> Log.i(TAG, line) },
                logPrefix = "MANGA_UNIFIED",
                versionLabel = "manga_version",
            ).also { unifiedFetcher = it }
        }
    }
    private fun loader(): TieredFetcher<MangaRemotePayload> {
        fetcher?.let { return it }
        return synchronized(this) {
            fetcher ?: TieredFetcher(
                config = SourceBuildConfig.currentManga(),
                consent = (appContext as? com.fanqie.media.FanqieApp)?.consentStore ?: DenyConsent,
                transport = LazyTransport(),
                cache = FileSourceCache(appContext, bodyFileName = SourceContract.MANGA_CACHE_FILE, metaFileName = SourceContract.MANGA_CACHE_META_FILE),
                builtinJson = { null },
                parser = MangaWireParser,
                elapsedClock = { android.os.SystemClock.elapsedRealtime() },
                bootMarker = { com.fanqie.media.source.BootMarker.current(appContext) },
                logger = { line -> Log.i(TAG, line) },
                logPrefix = "MANGA_DISPATCH",
                versionLabel = "manga_version",
            ).also { fetcher = it }
        }
    }
    private object DenyConsent : ConsentState {
        override suspend fun consentGranted(): Boolean = false
        override suspend fun crowdReportEnabled(): Boolean = false
    }
    private class LazyTransport : SourceFetchTransport {
        private val delegate by lazy { OkHttpSourceTransport() }
        override fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> = delegate.fetch(url, timeoutMs)
    }
    private companion object { const val TAG = "FanqieRoute" }
}
