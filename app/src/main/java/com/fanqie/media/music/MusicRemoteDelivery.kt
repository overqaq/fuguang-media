package com.fanqie.media.music
import android.content.Context
import android.os.Build
import android.util.Log
import com.fanqie.media.FanqieApp
import com.fanqie.media.consent.ConsentState
import com.fanqie.media.music.lx.LxSourceStore
import com.fanqie.media.source.*
import kotlinx.coroutines.*
import org.json.JSONObject
data class MusicScriptEntry(val url: String, val name: String, val version: String, val sha256: String, val platforms: List<String>, val qualities: List<String>, val health: Double)
data class MusicRemotePayload(
    override val version: String, override val minClientVersion: String, val scripts: List<MusicScriptEntry>,
    override val generatedAt: Long = 0L, val subscription: MusicSubscription? = null,
) : TieredDocument {
    override val entryCount: Int get() = scripts.size + (subscription?.sources?.size ?: 0)
}
object MusicWireParser : TieredWireParser<MusicRemotePayload> {
    override fun parseNetwork(json: String): Result<MusicRemotePayload> = runCatching {
        val root = JSONObject(json)
        val musicBlock = root.optJSONObject("categories")?.optJSONObject("music")
        val subscription = musicBlock?.let { MusicSubscription.parseBlock(it) }?.takeIf { it.sources.isNotEmpty() }
        val array = musicBlock?.optJSONArray(FIELD_SCRIPTS) ?: root.optJSONArray(FIELD_SCRIPTS)
        val scripts = if (array == null) emptyList() else (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            val url = obj.optString("url").trim()
            if (!url.startsWith("http")) return@mapNotNull null
            MusicScriptEntry(
                url = url,
                name = obj.optString("name"),
                version = obj.optString("version"),
                sha256 = obj.optString("sha256").lowercase(),
                platforms = obj.optJSONArray("platforms").let { list ->
                    list?.let { (0 until it.length()).map { n -> it.optString(n) } } ?: emptyList()
                },
                qualities = obj.optJSONArray("qualities").let { list ->
                    list?.let { (0 until it.length()).map { n -> it.optString(n) } } ?: emptyList()
                },
                health = obj.optDouble("health", 0.0),)
        }
        check(scripts.isNotEmpty() || subscription != null) { "$FIELD_SCRIPTS 与 categories.music.sources 均为空" }
        val ver = musicBlock?.optString(FIELD_MUSIC_VERSION).orEmpty()
            .ifBlank { root.optString(FIELD_MUSIC_VERSION) }
            .ifBlank { root.optString("version") }
            .ifBlank { subscription?.version?.takeIf { it > 0 }?.toString().orEmpty() }
        MusicRemotePayload(
            version = ver,
            minClientVersion = root.optString("min_client_version").ifBlank { root.optString("min_client") }.trim(),
            scripts = scripts,
            generatedAt = root.optLong("generatedAt", 0L),
            subscription = subscription,)
    }
    override fun parseBuiltin(json: String?): MusicRemotePayload = MusicRemotePayload(version = "", minClientVersion = "", scripts = emptyList())
    private const val FIELD_SCRIPTS = "scripts"
    private const val FIELD_MUSIC_VERSION = "music_version"
}
class MusicRemoteDelivery(private val context: Context) {
    private val appContext = context.applicationContext
    private var fetcher: TieredFetcher<MusicRemotePayload>? = null
    private var unifiedFetcher: TieredFetcher<MusicRemotePayload>? = null
    suspend fun refresh(store: LxSourceStore): Int = refreshUnified(store).first
    suspend fun refreshUnified(store: LxSourceStore): Pair<Int, MusicSubscription?> = withContext(Dispatchers.IO) {
        val loaded = loadFromUnifiedOrDedicated() ?: return@withContext (0 to null)
        val payload = loaded.document
        val applied = if (loaded.origin != SourceOrigin.BUILTIN) apply(payload, store) else 0
        val remoteSub = if (loaded.origin != SourceOrigin.BUILTIN) payload.subscription else null
        Log.i(
            TAG,
            "MUSIC_DISPATCH_APPLY tier=${loaded.origin.wire} music_version=${payload.version} " +
                "sources=${remoteSub?.sources?.size ?: 0} scripts=${payload.scripts.size} applied=$applied reason=${loaded.reason}"
        )
        applied to remoteSub
    }
    private suspend fun loadFromUnifiedOrDedicated(): TieredLoadResult<MusicRemotePayload>? {
        val unified = runCatching { unifiedLoader().load() }.getOrNull()
        if (unified != null && unified.origin != SourceOrigin.BUILTIN && unified.document.entryCount > 0) {
            return unified
        }
        return runCatching { loader().load() }.getOrElse { error ->
            Log.i(TAG, "MUSIC_DISPATCH_FAIL reason=${error.javaClass.simpleName}")
            null
        }
    }
    private suspend fun apply(payload: MusicRemotePayload, store: LxSourceStore): Int {
        val have = store.all().map { it.sha256 }.filter { it.isNotBlank() }.toSet()
        var applied = 0
        payload.scripts.sortedByDescending { it.health }.take(MAX_APPLY).forEach { entry ->
                if (entry.sha256.isNotBlank() && entry.sha256 in have) return@forEach
                val saved = store.addDispatched(entry.url, entry.sha256).getOrNull()
                if (saved == null) {
                    Log.i(TAG, "MUSIC_DISPATCH_SKIP url=${entry.url.take(80)}")
                } else {
                    applied++
                    Log.i(TAG, "MUSIC_DISPATCH_ADD id=${saved.id} name=${saved.name} " + "version=${saved.version} health=${"%.2f".format(entry.health)}")
                }
            }
        return applied
    }
    private fun unifiedLoader(): TieredFetcher<MusicRemotePayload> {
        unifiedFetcher?.let { return it }
        return synchronized(this) {
            unifiedFetcher ?: TieredFetcher(
                config = SourceBuildConfig.current(),
                consent = (appContext as? FanqieApp)?.consentStore ?: DenyConsent,
                transport = LazyTransport(),
                cache = FileSourceCache(appContext),
                builtinJson = { null },
                parser = MusicWireParser,
                elapsedClock = { android.os.SystemClock.elapsedRealtime() },
                bootMarker = { com.fanqie.media.source.BootMarker.current(appContext) },
                logger = { line -> Log.i(TAG, line) },
                logPrefix = "MUSIC_UNIFIED",
                versionLabel = "music_version",
            ).also { unifiedFetcher = it }
        }
    }
    private fun loader(): TieredFetcher<MusicRemotePayload> {
        fetcher?.let { return it }
        return synchronized(this) {
            fetcher ?: TieredFetcher(
                config = SourceBuildConfig.currentMusic(),
                consent = (appContext as? FanqieApp)?.consentStore ?: DenyConsent,
                transport = LazyTransport(),
                cache = FileSourceCache(appContext, bodyFileName = SourceContract.MUSIC_CACHE_FILE, metaFileName = SourceContract.MUSIC_CACHE_META_FILE),
                builtinJson = { null },
                parser = MusicWireParser,
                elapsedClock = { android.os.SystemClock.elapsedRealtime() },
                bootMarker = { com.fanqie.media.source.BootMarker.current(appContext) },
                logger = { line -> Log.i(TAG, line) },
                logPrefix = "MUSIC_DISPATCH",
                versionLabel = "music_version",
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
    private companion object { const val TAG = "FanqieRoute"; const val MAX_APPLY = 6 }
}
