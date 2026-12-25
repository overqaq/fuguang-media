package com.fanqie.media.ui
import android.content.Context
import com.fanqie.media.vod.*
import kotlinx.coroutines.*
import org.json.JSONObject
internal data class FollowEntry(val item: MediaSummary, val acknowledged: Int, val latest: Int, val checked: Long) {
    fun observed(count: Int, opened: Boolean): FollowEntry = copy(latest = maxOf(latest, count), acknowledged = if (opened) maxOf(acknowledged, count) else acknowledged)
    val changed get() = latest > acknowledged
    val label get() = if (changed) "更新至第 ${latest} 集" else "已收录 ${latest} 集"
}
internal class FollowShelf(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("series_follow_v1", Context.MODE_PRIVATE)
    private fun key(item: MediaSummary) = item.mediaType.wire + ":" + item.stableKey
    fun contains(item: MediaSummary) = prefs.contains(key(item))
    private fun decode(value: Any?): FollowEntry? = runCatching {
            val o = JSONObject(value as String)
            val summary = MediaSummary(
                o.getString("key"), o.getString("merge"), o.getString("title"),
                o.optInt("year").takeIf { it > 0 }, MediaType.valueOf(o.getString("type")),
                o.optString("cover").ifBlank { null }, null, o.optString("region").ifBlank { null },
                null, 1, null, emptyList(),)
            FollowEntry(summary, o.getInt("seen"), o.getInt("latest"), o.optLong("checked"))
        }.getOrNull()
    fun entries(): List<FollowEntry> = prefs.all.values.mapNotNull(::decode).sortedWith(compareByDescending<FollowEntry> { it.changed }.thenBy { it.item.title })
    private fun save(entry: FollowEntry) {
        val item = entry.item
        val data = JSONObject().put("key", item.stableKey).put("merge", item.mergeKey)
            .put("title", item.title).put("year", item.year).put("type", item.mediaType.name)
            .put("cover", item.cover).put("region", item.region).put("seen", entry.acknowledged).put("latest", entry.latest).put("checked", entry.checked)
        prefs.edit().putString(key(item), data.toString()).apply()
    }
    fun toggle(item: MediaSummary, count: Int): Boolean = synchronized(lock) {
        if (contains(item)) {
            prefs.edit().remove(key(item)).apply()
            false
        } else { save(FollowEntry(item, count, count, 0)); true }
    }
    fun acknowledge(item: MediaSummary, count: Int) = synchronized(lock) {
        val old = decode(prefs.getString(key(item), null)) ?: return@synchronized
        save(old.observed(count, opened = true))
    }
    suspend fun refresh(force: Boolean = false): Int = withContext(Dispatchers.IO) {
        val pending = entries().filter { force || System.currentTimeMillis() - it.checked !in 0L..1_800_000L }
        if (pending.isEmpty()) return@withContext 0
        val subscription = VodSubscriptionCache.get(app) ?: return@withContext pending.size
        val repo = VodCatalogRepository(subscription)
        val sourcePrefs = VodSourcePrefs(app)
        val sources = repo.sources().filter { sourcePrefs.isEnabled(it.id) }.take(3)
        var misses = 0
        for (entry in pending) {
            ensureActive()
            val item = entry.item
            var latest = 0
            for (source in sources) {
                val result = try {
                    withTimeoutOrNull(4500) {
                        repo.searchDetails(source, item.title, item.mediaType).filter { it.detail.summary.stableKey == item.stableKey }
                            .flatMap { it.detail.lines }.maxOfOrNull { it.episodes.size }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) { null }
                latest = maxOf(latest, result ?: 0)
            }
            if (latest == 0) { misses++; continue }
            synchronized(lock) {
                if (entry == decode(prefs.getString(key(item), null))) { save(entry.observed(latest, opened = false).copy(checked = System.currentTimeMillis())) }
            }
        }
        misses
    }
    companion object { private val lock = Any() }
}
