package com.fanqie.media.crowd
import android.content.Context
import android.util.Log
import java.io.File
object CrowdRankingStore {
    const val FILE_NAME = "crowd_ranking.json"
    private const val TAG = "FanqieCrowd"
    private val lock = Any()
    @Volatile private var ranking: CrowdRanking? = null
    fun load(context: Context) {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        val cached = file.takeIf { it.isFile }?.let { runCatching { CrowdRankingCache.read(it) }.getOrNull() }
        synchronized(lock) { ranking = cached }
        if (cached != null) {
            Log.i(TAG, "VOD_RANK_CACHE source=disk items=${cached.items.size}" + " region=${cached.regionLabel} generated_at=${cached.generatedAt}")
        }
    }
    fun install(context: Context, value: CrowdRanking?) {
        synchronized(lock) { ranking = value }
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        runCatching {
            if (value == null) {
                if (file.exists()) file.delete()
            } else { file.parentFile?.mkdirs(); file.writeText(CrowdPayload.encodeRanking(value)) }
        }.onFailure { error ->
            Log.w(TAG, "VOD_RANK_CACHE write_failed err=${error.message}")
        }
    }
    fun priorMs(sourceId: String): Long? = ranking?.medianMs(sourceId)
    fun current(): CrowdRanking? = ranking
    fun clear() = synchronized(lock) { ranking = null }
    object CrowdRankingCache {
        fun read(file: File): CrowdRanking? = CrowdPayload.parseRanking(file.readText())
        fun write(file: File, value: CrowdRanking?) {
            if (value == null) {
                if (file.exists()) file.delete()
                return
            }
            file.parentFile?.mkdirs()
            file.writeText(CrowdPayload.encodeRanking(value))
        }
    }
}
