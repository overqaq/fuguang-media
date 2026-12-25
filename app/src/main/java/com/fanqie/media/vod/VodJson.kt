package com.fanqie.media.vod
import org.json.*
object VodJson {
    fun episodesToJson(episodes: List<Episode>): String {
        val array = JSONArray()
        for (episode in episodes) {
            array.put(JSONObject().put("stableKey", episode.stableKey).put("index", episode.index).put("name", episode.name).put("playUrl", episode.playUrl))
        }
        return array.toString()
    }
    fun episodesFromJson(json: String?, sourceId: String, lineName: String): List<Episode> {
        if (json.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val ref = LineRef(sourceId, lineName)
        return (0 until array.length()).mapNotNull { index -> val item = array.optJSONObject(index) ?: return@mapNotNull null
            val playUrl = item.optString("playUrl").trim()
            if (playUrl.isEmpty()) return@mapNotNull null
            val episodeIndex = item.optInt("index", index + 1)
            Episode(
                stableKey = item.optString("stableKey"),
                index = episodeIndex,
                name = item.optString("name").ifBlank { "第${episodeIndex}集" },
                playUrl = playUrl,
                lineRef = ref,)
        }
    }
}
