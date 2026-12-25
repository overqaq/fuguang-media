package com.fanqie.media.vod
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.fanqie.media.FanqieApp
import com.fanqie.media.consent.ConsentState
import com.fanqie.media.source.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
object VodSubscriptionCache {
    private const val TAG = "FanqieVodConfig"
    private const val REMOTE_REFRESH_DELAY_MS = 1_200L
    @Volatile private var cached: VodSubscription? = null
    private val mutex = Mutex()
    @Volatile private var remoteStarted = false
    @Volatile private var fetcher: TieredFetcher<VodRemotePayload>? = null
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun peek(): VodSubscription? = cached
    suspend fun get(context: Context): VodSubscription? {
        val app = context.applicationContext
        cached?.let { ensureRemoteRefresh(app); return it }
        val local = mutex.withLock {
            cached ?: withContext(Dispatchers.IO) { loadLocalTier(app) }?.also { cached = it }
        }
        ensureRemoteRefresh(app)
        return local
    }
    internal suspend fun get(loader: suspend () -> VodSubscription?): VodSubscription? {
        cached?.let { return it }
        return mutex.withLock {
            cached ?: withContext(Dispatchers.IO) { loader() }?.also { cached = it }
        }
    }
    internal fun resetForTest() {
        cached = null
        remoteStarted = false
        fetcher = null
    }
    private fun loadLocalTier(app: Context): VodSubscription? {
        val loaded = runCatching { remoteLoader(app).loadLocal("cold_start") }.getOrNull() ?: return null
        val subscription = loaded.document.subscription
        if (loaded.origin == SourceOrigin.BUILTIN && subscription.sources.isEmpty()) return null
        return subscription
    }
    private fun ensureRemoteRefresh(app: Context) {
        if (remoteStarted) return
        synchronized(this) {
            if (remoteStarted) return
            remoteStarted = true
        }
        refreshScope.launch {
            delay(REMOTE_REFRESH_DELAY_MS)
            val loaded = runCatching { remoteLoader(app).load() }.getOrNull() ?: return@launch
            val subscription = loaded.document.subscription
            val applied = loaded.origin != SourceOrigin.BUILTIN && subscription.sources.isNotEmpty()
            if (applied) { cached = subscription }
            val versionField = if (loaded.origin == SourceOrigin.BUILTIN) {
                "asset_version=${subscription.version}"
            } else {
                "vod_version=${subscription.version}"
            }
            Log.i(
                TAG,
                "VOD_APPLY tier=${loaded.origin.wire} $versionField" + " sources=${subscription.sources.size} reason=${loaded.reason}" + " same_version=${loaded.sameVersionAsCache} apply=$applied"
            )
        }
    }
    private fun remoteLoader(app: Context): TieredFetcher<VodRemotePayload> {
        fetcher?.let { return it }
        return synchronized(this) {
            fetcher ?: buildLoader(app).also { fetcher = it }
        }
    }
    private fun buildLoader(app: Context): TieredFetcher<VodRemotePayload> {
        val consent = (app as? FanqieApp)?.consentStore ?: DenyConsent
        return TieredFetcher(
            config = SourceBuildConfig.currentVod(),
            consent = consent,
            transport = LazyOkHttpTransport(),
            cache = FileSourceCache(app, bodyFileName = SourceContract.VOD_CACHE_FILE, metaFileName = SourceContract.VOD_CACHE_META_FILE),
            builtinJson = {
                runCatching {
                    app.assets.open(VodSubscription.ASSET).bufferedReader().use { it.readText() }
                }.getOrNull()
            },
            parser = VodWireParser,
            elapsedClock = SystemClock::elapsedRealtime,
            bootMarker = { BootMarker.current(app) },
            logger = { line -> Log.i(TAG, line) },
            logPrefix = "VOD",
            versionLabel = "vod_version",)
    }
    private class LazyOkHttpTransport : SourceFetchTransport {
        private val delegate by lazy { OkHttpSourceTransport() }
        override fun fetch(url: String, timeoutMs: Long): Result<SourceHttpResponse> = delegate.fetch(url, timeoutMs)
    }
    private object DenyConsent : ConsentState {
        override suspend fun consentGranted(): Boolean = false
        override suspend fun crowdReportEnabled(): Boolean = false
    }
}
