package com.fanqie.media.vod
import android.util.Log
import com.fanqie.media.data.*
interface LiveMemoryStore {
    suspend fun remember(displayName: String, cover: String? = null)
    suspend fun lastChannel(currentChannelNames: List<String>): String?
}
class RoomLiveMemoryStore(private val historyDao: HistoryDao?, private val nowMs: () -> Long = System::currentTimeMillis) : LiveMemoryStore {
    override suspend fun remember(displayName: String, cover: String?) {
        val dao = historyDao ?: return
        val entity = LiveMemoryStation.entity(displayName = displayName, cover = cover, updatedAt = nowMs())
        runCatching {
            dao.clearLiveMemoryExcept(entity.stableKey)
            dao.upsert(entity)
        }.onSuccess { Log.i(TAG, LiveMemoryStation.rememberLine(entity.stableKey, entity.title)) }
    }
    override suspend fun lastChannel(currentChannelNames: List<String>): String? {
        val dao = historyDao ?: return null
        val row: HistoryEntity? = runCatching { dao.lastLiveMemory() }.getOrNull()
        val title = LiveMemoryStation.resolve(row, currentChannelNames)
        Log.i(TAG, LiveMemoryStation.readLine(stableKey = row?.stableKey ?: "-", hit = title != null,))
        return title?.takeIf { it.isNotEmpty() }
    }
    private companion object { const val TAG = "FanqieRoute" }
}
