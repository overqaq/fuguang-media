package com.fanqie.media.music
enum class MusicPlayMode(val label: String) {
    ORDER("顺序播放"),
    LIST_LOOP("列表循环"),
    SINGLE_LOOP("单曲循环"),
    SHUFFLE("随机播放"),
    ;
    companion object {
        fun nextOf(mode: MusicPlayMode): MusicPlayMode = when (mode) {
            ORDER -> LIST_LOOP
            LIST_LOOP -> SINGLE_LOOP
            SINGLE_LOOP -> SHUFFLE
            SHUFFLE -> ORDER
        }
    }
}
class MusicQueueMachine(private val random: () -> Int = { kotlin.random.Random.nextInt() }) {
    private val items = mutableListOf<MusicTrack>()
    private var shuffleOrder: List<Int> = emptyList()
    private var shuffleCursor = 0
    var index: Int = -1
        private set
    var mode: MusicPlayMode = MusicPlayMode.ORDER
        private set
    val tracks: List<MusicTrack> get() = items.toList()
    val size: Int get() = items.size
    val isEmpty: Boolean get() = items.isEmpty()
    fun current(): MusicTrack? = items.getOrNull(index)
    fun setQueue(tracks: List<MusicTrack>, startIndex: Int = 0) {
        items.clear()
        items.addAll(tracks)
        index = if (tracks.isEmpty()) -1 else startIndex.coerceIn(0, tracks.lastIndex)
        rebuildShuffle()
    }
    fun enqueue(track: MusicTrack): Int {
        items += track
        rebuildShuffle()
        return items.lastIndex
    }
    fun removeAt(position: Int): MusicTrack? {
        if (position !in items.indices) return null
        val removed = items.removeAt(position)
        index = when {
            items.isEmpty() -> -1
            position < index -> index - 1
            position == index -> index.coerceAtMost(items.lastIndex)
            else -> index
        }
        rebuildShuffle()
        return removed
    }
    fun clear() {
        items.clear()
        index = -1
        shuffleOrder = emptyList()
    }
    fun setMode(next: MusicPlayMode) { mode = next; if (next == MusicPlayMode.SHUFFLE) rebuildShuffle() }
    fun cycleMode(): MusicPlayMode = MusicPlayMode.nextOf(mode).also { setMode(it) }
    fun next(auto: Boolean): MusicTrack? {
        if (items.isEmpty()) return null
        if (auto && mode == MusicPlayMode.SINGLE_LOOP) return current()
        index = when (mode) {
            MusicPlayMode.SHUFFLE -> nextShuffleIndex() ?: return null
            MusicPlayMode.LIST_LOOP, MusicPlayMode.SINGLE_LOOP -> (index + 1) % items.size
            MusicPlayMode.ORDER -> if (index + 1 <= items.lastIndex) index + 1 else return null
        }
        return current()
    }
    fun previous(): MusicTrack? {
        if (items.isEmpty()) return null
        index = when (mode) { MusicPlayMode.SHUFFLE -> previousShuffleIndex() ?: index; else -> if (index - 1 >= 0) index - 1 else items.lastIndex }
        return current()
    }
    fun jumpTo(position: Int): MusicTrack? {
        if (position !in items.indices) return null
        index = position
        if (mode == MusicPlayMode.SHUFFLE) syncShuffleCursor()
        return current()
    }
    fun contains(stableKey: String): Boolean = items.any { it.stableKey == stableKey }
    private fun rebuildShuffle() {
        if (mode != MusicPlayMode.SHUFFLE) {
            shuffleOrder = emptyList()
            shuffleCursor = 0
            return
        }
        shuffleOrder = (items.indices).shuffled(java.util.Random(random().toLong()))
        syncShuffleCursor()
    }
    private fun syncShuffleCursor() { shuffleCursor = shuffleOrder.indexOf(index).coerceAtLeast(0) }
    private fun nextShuffleIndex(): Int? {
        if (shuffleOrder.isEmpty()) rebuildShuffle()
        val next = shuffleCursor + 1
        if (next >= shuffleOrder.size) {
            rebuildShuffle()
            return shuffleOrder.firstOrNull()?.also { shuffleCursor = 0 }
        }
        shuffleCursor = next
        return shuffleOrder[next]
    }
    private fun previousShuffleIndex(): Int? {
        if (shuffleOrder.isEmpty()) rebuildShuffle()
        val previous = shuffleCursor - 1
        if (previous < 0) return shuffleOrder.firstOrNull()?.also { shuffleCursor = 0 }
        shuffleCursor = previous
        return shuffleOrder[previous]
    }
}
