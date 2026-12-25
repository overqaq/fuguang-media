package com.fanqie.media.crowd
import org.json.*
object CrowdPayload {
    fun encode(samples: List<CrowdSample>): String = JSONArray().apply {
        samples.forEach { sample -> put(JSONObject().put("sourceId", sample.sourceId).put("latencyMs", sample.latencyMs).put("ts", sample.ts))
        }
    }.toString()
    fun parseRanking(json: String): CrowdRanking? = runCatching {
        val root = JSONObject(json)
        val region = root.optJSONObject("region")
        val items = mutableListOf<CrowdRankingItem>()
        val array = root.optJSONArray("items")
        if (array != null) {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val sourceId = item.optString("sourceId").trim()
                val median = medianOf(item)
                if (sourceId.isEmpty() || median == null) continue
                val samples = item.optInt("sampleCount", item.optInt("samples", 0))
                items += CrowdRankingItem(sourceId, median, samples)
            }
        }
        CrowdRanking(
            generatedAt = root.optLong("generatedAt", 0L), province = region?.optString("province").orEmpty(),
            carrier = region?.optString("carrier").orEmpty(), items = items)
    }.getOrNull()
    fun encodeRanking(ranking: CrowdRanking): String {
        val items = JSONArray()
        ranking.items.forEach { item -> items.put(JSONObject().put("sourceId", item.sourceId).put("medianMs", item.medianMs).put("samples", item.samples))
        }
        return JSONObject().put("generatedAt", ranking.generatedAt).put("region", JSONObject().put("province", ranking.province).put("carrier", ranking.carrier))
            .put("items", items).toString()
    }
    private fun medianOf(item: JSONObject): Long? {
        if (!item.has("medianMs")) return null
        val value = item.optDouble("medianMs", -1.0)
        if (value.isNaN() || value <= 0.0) return null
        return Math.round(value).coerceAtLeast(1L)
    }
}
