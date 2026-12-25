package com.fanqie.media.manga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阅读进度与阅读模式规则（纯函数）。
 * 出处：docs/调研_漫画阅读开源实现_20261224.md §4.4 / §4.6。
 */
class MangaProgressPolicyTest {

    @Test
    fun `last page writes immediately and marks finished`() {
        assertTrue(MangaProgressPolicy.isLastPage(9, 10))
        assertTrue(MangaProgressPolicy.isFinished(9, 10))
        assertFalse(MangaProgressPolicy.isLastPage(8, 10))
        // 刚写过（间隔 0）也要写：末页不等防抖窗口。
        assertTrue(MangaProgressPolicy.shouldWrite(9, 10, nowMs = 5_000, lastWriteMs = 5_000))
    }

    @Test
    fun `middle pages are debounced`() {
        assertFalse(
            MangaProgressPolicy.shouldWrite(3, 10, nowMs = 1_000, lastWriteMs = 0),
        )
        assertTrue(
            MangaProgressPolicy.shouldWrite(3, 10, nowMs = MangaProgressPolicy.MIN_INTERVAL_MS, lastWriteMs = 0),
        )
    }

    @Test
    fun `empty page list never counts as finished and clamps to zero`() {
        assertFalse(MangaProgressPolicy.isLastPage(0, 0))
        assertEquals(0, MangaProgressPolicy.clampPage(7, 0))
        assertEquals(4, MangaProgressPolicy.clampPage(99, 5))
        assertEquals(0, MangaProgressPolicy.clampPage(-3, 5))
    }

    @Test
    fun `resume points at the unfinished chapter and steps over finished ones`() {
        // 没读过 → 第一章
        assertEquals(0, MangaProgressPolicy.resumeChapterIndex(10, null, emptySet()))
        // 读到第 3 章没读完 → 第 3 章
        assertEquals(3, MangaProgressPolicy.resumeChapterIndex(10, 3, setOf(0, 1, 2)))
        // 第 3 章读完了 → 下一章
        assertEquals(4, MangaProgressPolicy.resumeChapterIndex(10, 3, setOf(3)))
        // 最后一章读完 → 停在最后一章（重看，不越界）
        assertEquals(9, MangaProgressPolicy.resumeChapterIndex(10, 9, setOf(9)))
        // 越界的点位要钳回来（章节被源删过的情况）
        assertEquals(9, MangaProgressPolicy.resumeChapterIndex(10, 42, emptySet()))
    }

    @Test
    fun `reading mode guess follows the 1_8 height ratio`() {
        // 高 > 宽×1.8 → 长条
        assertEquals(MangaReadingMode.WEBTOON, MangaReadingMode.guessFromSize(800, 2000))
        // 普通日漫单页 → 右翻
        assertEquals(MangaReadingMode.PAGED_RTL, MangaReadingMode.guessFromSize(800, 1200))
        // 边界：正好 1.8 不算长条（严格大于才判长条）
        assertEquals(MangaReadingMode.PAGED_RTL, MangaReadingMode.guessFromSize(1000, 1800))
        // 尺寸取不到不猜（调用方回落默认值）
        assertNull(MangaReadingMode.guessFromSize(0, 100))
        assertNull(MangaReadingMode.guessFromSize(100, -1))
    }

    @Test
    fun `mode wire round trips and only paged modes reverse`() {
        MangaReadingMode.entries.forEach {
            assertEquals(it, MangaReadingMode.fromWire(it.wire))
        }
        assertEquals(MangaReadingMode.WEBTOON, MangaReadingMode.fromWire("没听过的值"))
        assertTrue(MangaReadingMode.PAGED_RTL.reversed)
        assertFalse(MangaReadingMode.PAGED_LTR.reversed)
        assertFalse(MangaReadingMode.WEBTOON.isPaged)
        assertTrue(MangaReadingMode.PAGED_LTR.isPaged)
    }

    @Test
    fun `stable key normalizes title whitespace and case`() {
        val a = MangaSummary(sourceId = "s", path = "p", title = " 鬼滅之刃 ", cover = null)
        val b = MangaSummary(sourceId = "s", path = "p", title = "鬼滅之刃", cover = null)
        assertEquals(a.stableKey, b.stableKey)
        val c = MangaSummary(sourceId = "s", path = "p", title = "鬼滅之刃", cover = null, chapterCount = 3)
        assertEquals(3, c.chapterCount)
    }
}
