package com.fanqie.media.ui.tv
import android.content.Context
import android.util.Log
import com.fanqie.media.iptv.*
import com.fanqie.media.source.SourceContract
import com.fanqie.media.ui.tv.epg.EpgGuideLogic
import kotlinx.coroutines.*
fun interface TvLiveCatalogSource { suspend fun load(): TvLiveCatalog }
class IptvLiveCatalogSource(context: Context) : TvLiveCatalogSource {
    private val app = context.applicationContext
    override suspend fun load(): TvLiveCatalog = withContext(Dispatchers.IO) {
        val asset = IptvRepository(app).loadBundled()
        val snapshot = RankingStore(app).load()
        val ranked = RankingEngine.apply(asset.channels, snapshot)
        val epgStore = EpgIndexStore(app)
        runCatching {
            EpgLoader().load(asset.subscription.epgUrl).getOrNull()?.let { epgStore.save(it) }
        }
        val index = epgStore.load()
        val epgChannelIds = EpgGuideLogic.epgIdsForChannels(
            index = index,
            channelIds = ranked.map { it.id },
            channelNames = ranked.associate { it.id to it.name },)
        val today = index?.let { EpgGuideLogic.today(it.timezone) }
        val timezone = index?.timezone?.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
        val manualSourceUrls = runCatching { LiveSourcePrefs(app).all() }.getOrDefault(emptyMap())
        val favoriteKeys = withContext(Dispatchers.IO) {
            runCatching {
                val db = (app as? com.fanqie.media.FanqieApp)?.database ?: com.fanqie.media.data.FanqieDatabase.build(app)
                com.fanqie.media.vod.LiveFavoriteStore(db.favoriteDao()).favoriteKeys()
            }.getOrNull()
        }.orEmpty()
        val favoriteIds = ranked.filter { com.fanqie.media.vod.LiveFavorite.stableKey(it.name) in favoriteKeys }.map { it.id }.toSet()
        val baseCatalog = TvLiveCatalogLogic.build(
            channels = ranked, ranking = snapshot, favoriteIds = favoriteIds,
            sourceLine = "共 ${asset.channels.size} 台 · 已测 ${snapshot.channels.size} 台", epgChannelIds = epgChannelIds,
            manualSourceUrls = manualSourceUrls)
        val realSchedules = if (index != null && today != null) {
            val indexUrl = asset.subscription.epgUrl ?: SourceContract.DEFAULT_IPTV.epgUrl
            runCatching {
                EpgProgramRepository(app).loadDay(indexUrl = indexUrl, epgIds = epgChannelIds.values.distinct(), date = today, timezone = timezone)
            }.getOrNull().orEmpty()
        } else { emptyMap() }
        val nowMs = System.currentTimeMillis()
        val catalog = baseCatalog.copy(
            channels = baseCatalog.channels.map { channel ->
                val programs = channel.epgChannelId?.let { realSchedules[it]?.programs }.orEmpty()
                val current = EpgProgramGuide.current(programs, nowMs)
                val next = EpgProgramGuide.next(programs, nowMs)
                val line = current?.title ?: next?.let {
                        "接下来 ${EpgProgramGuide.clock(it.startMs, timezone)} ${it.title}"
                    }
                if (line == null) channel else channel.copy(epgProgram = line)
            },)
        val withEpg = catalog.channels.count { !it.epgProgram.isNullOrBlank() }
        Log.i(
            TAG,
            "TVLIVE_LOAD channels=${catalog.channels.size} ranked=${snapshot.channels.size} " + "favorites=${catalog.favoriteIds.size} epg_matched=$withEpg " + "epg_programs=${realSchedules.values.count { it.programs.isNotEmpty() }} " + "manual=${manualSourceUrls.size} " + "epg_index=${if (index == null) "none" else "ok"}"
        )
        catalog
    }
    private companion object { const val TAG = "FanqieTv" }
}
