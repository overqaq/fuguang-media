package com.fanqie.media.manga
object MangaProgressPolicy {
    const val MIN_INTERVAL_MS = 2_000L
    fun isLastPage(pageIndex: Int, pageCount: Int): Boolean = pageCount > 0 && pageIndex >= pageCount - 1
    fun isFinished(pageIndex: Int, pageCount: Int): Boolean = isLastPage(pageIndex, pageCount)
    fun shouldWrite(pageIndex: Int, pageCount: Int, nowMs: Long, lastWriteMs: Long): Boolean =
        isLastPage(pageIndex, pageCount) || nowMs - lastWriteMs >= MIN_INTERVAL_MS
    fun clampPage(pageIndex: Int, pageCount: Int): Int = if (pageCount <= 0) 0 else pageIndex.coerceIn(0, pageCount - 1)
    fun resumeChapterIndex(chapterCount: Int, lastReadIndex: Int?, finishedIndexes: Set<Int>): Int {
        if (chapterCount <= 0) return 0
        val candidate = lastReadIndex ?: return 0
        val clamped = candidate.coerceIn(0, chapterCount - 1)
        return if (clamped in finishedIndexes && clamped < chapterCount - 1) clamped + 1 else clamped
    }
}
