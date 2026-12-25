package com.fanqie.media.iptv
data class ChannelListDiff(val channels: List<IptvChannel>, val changedIds: Set<String>, val removedIds: Set<String>, val reused: Int) {
    val changedCount: Int get() = changedIds.size + removedIds.size
    val isNoOp: Boolean get() = changedIds.isEmpty() && removedIds.isEmpty()
}
object ChannelListDiffer {
    fun diff(previous: List<IptvChannel>, next: List<IptvChannel>): ChannelListDiff {
        if (previous.isEmpty()) {
            return ChannelListDiff(
                channels = next,
                changedIds = next.mapTo(LinkedHashSet()) { it.id },
                removedIds = emptySet(),
                reused = 0,)
        }
        val previousById = previous.associateBy { it.id }
        val nextIds = next.mapTo(HashSet()) { it.id }
        val changed = LinkedHashSet<String>()
        var reused = 0
        val merged = ArrayList<IptvChannel>(next.size)
        next.forEach { candidate -> val old = previousById[candidate.id]
            if (old != null && old == candidate) {
                merged += old
                reused += 1
            } else {
                if (old != null || candidate.urls.isNotEmpty()) changed += candidate.id
                merged += candidate
            }
        }
        val removed = previous.asSequence().map { it.id }.filter { it !in nextIds }.toCollection(LinkedHashSet())
        val sameList = removed.isEmpty() && previous.size == merged.size && previous.indices.all { previous[it] === merged[it] }
        return ChannelListDiff(channels = if (sameList) previous else merged, changedIds = changed, removedIds = removed, reused = reused)
    }
}
