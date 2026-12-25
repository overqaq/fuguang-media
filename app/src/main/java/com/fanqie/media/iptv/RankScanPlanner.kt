package com.fanqie.media.iptv
import com.fanqie.media.core.CoreConstants
data class RankScanPlan(val hotChannels: Int, val coldChannels: Int, val targets: List<Pair<IptvChannel, StreamUrl>>, val skippedFresh: Int) {
    val isEmpty: Boolean get() = targets.isEmpty()
    val channelCount: Int get() = targets.map { it.first.id }.distinct().size
}
object RankScanPlanner {
    fun plan(
        channels: List<IptvChannel>, snapshot: RankingSnapshot, nowMs: Long, ttlMs: Long = CoreConstants.RANK_PROBE_TTL_MS,
        hotPredicate: (IptvChannel) -> Boolean = HotChannels::isHot
    ): RankScanPlan {
        var hotChannels = 0
        var coldChannels = 0
        var skippedFresh = 0
        val targets = mutableListOf<Pair<IptvChannel, StreamUrl>>()
        channels.forEach { channel ->
            if (!hotPredicate(channel)) { coldChannels += 1; return@forEach }
            hotChannels += 1
            val measured = snapshot.channels[channel.id]?.sources?.associateBy { it.url }.orEmpty()
            channel.urls.forEach { stream -> val measuredAt = measured[stream.url]?.measuredAt ?: 0L
                if (RankingPolicy.needsProbe(measuredAt, nowMs, ttlMs)) {
                    targets += channel to stream
                } else { skippedFresh += 1 }
            }
        }
        return RankScanPlan(hotChannels = hotChannels, coldChannels = coldChannels, targets = targets, skippedFresh = skippedFresh)
    }
}
