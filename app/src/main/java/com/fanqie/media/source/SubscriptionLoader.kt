package com.fanqie.media.source
import android.util.Log
import com.fanqie.media.consent.ConsentState
class SubscriptionLoader(
    private val config: SourceConfig,
    private val consent: ConsentState,
    private val transport: SourceFetchTransport,
    private val cache: SourceCache,
    private val builtinJson: () -> String?,
    private val elapsedClock: () -> Long,
    private val bootMarker: () -> String = { BootMarker.current(null) },
    private val logger: (String) -> Unit = { line -> Log.i(SourceContract.TAG, line) },) {
    private val fetcher = TieredFetcher(
        config = config, consent = consent, transport = transport, cache = cache, builtinJson = builtinJson, parser = IptvWireParser,
        elapsedClock = elapsedClock, bootMarker = bootMarker, logger = logger)
    suspend fun load(): SourceLoadResult {
        val loaded = fetcher.load()
        return SourceLoadResult(
            payload = loaded.document, origin = loaded.origin, fetchedElapsedMs = loaded.fetchedElapsedMs, reason = loaded.reason,
            bootMarker = loaded.bootMarker, currentBootMarker = loaded.currentBootMarker, sameVersionAsCache = loaded.sameVersionAsCache)
    }
    fun loadLocal(reason: String = "deferred"): SourceLoadResult {
        val loaded = fetcher.loadLocal(reason)
        return SourceLoadResult(
            payload = loaded.document, origin = loaded.origin, fetchedElapsedMs = loaded.fetchedElapsedMs, reason = loaded.reason,
            bootMarker = loaded.bootMarker, currentBootMarker = loaded.currentBootMarker, sameVersionAsCache = loaded.sameVersionAsCache)
    }
}
