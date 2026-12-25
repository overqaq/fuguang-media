package com.fanqie.media
import android.app.Application
import android.util.Log
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.fanqie.media.consent.ConsentStore
import com.fanqie.media.core.*
import com.fanqie.media.crowd.CrowdRankingStore
import com.fanqie.media.data.FanqieDatabase
import com.fanqie.media.ui.phone.ChannelLogoAssets
import com.fanqie.media.vod.*
import com.fanqie.media.vod.tvbox.DexClassLoaderLoadAssertion
import java.io.File
import kotlinx.coroutines.*
class FanqieApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database: FanqieDatabase by lazy { FanqieDatabase.build(this) }
    val consentStore: ConsentStore by lazy { ConsentStore(this) }
    val spiderLoadAssertion: (java.io.File) -> com.fanqie.media.vod.tvbox.SpiderJarAdmission.LoadResult by lazy { DexClassLoaderLoadAssertion.wire(this) }
    fun admitSpiderJar(jar: java.io.File, whitelist: Set<String>):
        com.fanqie.media.vod.tvbox.SpiderJarAdmission.Verdict = com.fanqie.media.vod.tvbox.SpiderJarAdmission.admit(jar, whitelist, spiderLoadAssertion)
    companion object { const val IMAGE_CACHE_BYTES = 64L * 1024L * 1024L; const val API_CACHE_BYTES = VodHttpDiskCache.MAX_BYTES }
    override fun onCreate() {
        super.onCreate()
        ColdStartTrace.mark("application_create")
        Coil.setImageLoader(
            ImageLoader.Builder(this).okHttpClient { SharedHttpClient.imageClient }.memoryCache {
                    MemoryCache.Builder(this).maxSizePercent(0.25).build()
                }.diskCache {
                    DiskCache.Builder().directory(File(cacheDir, "image_cache")).maxSizeBytes(IMAGE_CACHE_BYTES).build()
                }.allowHardware(true).allowRgb565(true).respectCacheHeaders(false).crossfade(120).build(),)
        DexClassLoaderLoadAssertion.appContext = this
        spiderLoadAssertion
        val app = this
        appScope.launch { runCatching { CrowdRankingStore.load(app) } }
        appScope.launch { runCatching { ChannelLogoAssets.load(app) } }
        appScope.launch { runCatching { VodSubscriptionCache.get(app) } }
        appScope.launch { runCatching { database } }
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching { Coil.imageLoader(this).memoryCache?.trimMemory(level) }
        val budget = when {
            level >= TRIM_MEMORY_COMPLETE -> 0L
            level >= TRIM_MEMORY_RUNNING_CRITICAL -> API_CACHE_BYTES / 2
            else -> return
        }
        val before = VodHttpDiskCache.sizeBytes(this)
        VodHttpDiskCache.trimTo(this, budget)
        Log.i("FanqieCache", "TRIM level=$level budget=$budget before_bytes=$before")
    }
}
