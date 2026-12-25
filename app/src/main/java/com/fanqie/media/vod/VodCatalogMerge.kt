package com.fanqie.media.vod
object VodCatalogMerge {
    fun merge(items: List<MediaSummary>): List<MediaSummary> {
        val merged = LinkedHashMap<String, MediaSummary>()
        items.forEach { item ->
            val key = item.stableKey.ifBlank { item.mergeKey }
            val previous = merged[key]
            merged[key] = if (previous == null) {
                item.copy(sourceCount = item.sourceCount.coerceAtLeast(1))
            } else {
                previous.copy(
                    cover = previous.cover ?: item.cover, rating = maxRating(previous.rating, item.rating), year = previous.year ?: item.year,
                    region = previous.region ?: item.region, remarks = previous.remarks ?: item.remarks,
                    bestLine = previous.bestLine ?: item.bestLine, genres = (previous.genres + item.genres).distinct().take(8),
                    sourceCount = previous.sourceCount + item.sourceCount.coerceAtLeast(1))
            }
        }
        return merged.values.toList()
    }
    fun searchLine(query: String, fanout: Int, returned: Int, partial: Boolean, errors: Int, tookMs: Long): String = "SEARCH q=$query fanout=$fanout returned=$returned" +
        " partial=$partial errors=$errors took_ms=$tookMs"
    private fun maxRating(a: Float?, b: Float?): Float? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }
}
