package com.fanqie.media.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动接下一集的判定：什么时候该接、接到哪一集。
 */
class AutoPlayNextTest {

    private fun eps(vararg indexes: Int) = indexes.map { VodEpisodeUi(it, "第${it}集") }

    @Test
    fun `下一集取比当前大的最小一集`() {
        assertEquals(2, AutoPlayNext.nextIndex(eps(1, 2, 3), current = 1))
        assertEquals(7, AutoPlayNext.nextIndex(eps(1, 7, 9), current = 3))
    }

    @Test
    fun `最后一集不再往下接`() {
        assertNull(AutoPlayNext.nextIndex(eps(1, 2, 3), current = 3))
        assertNull(AutoPlayNext.nextIndex(eps(1), current = 1))
        assertNull(AutoPlayNext.nextIndex(emptyList(), current = 1))
    }

    @Test
    fun `到片尾且有下一集才触发`() {
        val duration = 60_000L
        assertTrue(
            AutoPlayNext.shouldTrigger(
                enabled = true,
                episodes = eps(1, 2),
                current = 1,
                positionMs = duration - 3_000L,
                durationMs = duration,
            ),
        )
    }

    @Test
    fun `没到片尾不触发`() {
        assertFalse(
            AutoPlayNext.shouldTrigger(
                enabled = true,
                episodes = eps(1, 2),
                current = 1,
                positionMs = 30_000L,
                durationMs = 60_000L,
            ),
        )
    }

    @Test
    fun `时长未知不猜`() {
        assertFalse(
            AutoPlayNext.shouldTrigger(
                enabled = true,
                episodes = eps(1, 2),
                current = 1,
                positionMs = 60_000L,
                durationMs = 0L,
            ),
        )
    }

    @Test
    fun `关掉开关就完全不触发`() {
        assertFalse(
            AutoPlayNext.shouldTrigger(
                enabled = false,
                episodes = eps(1, 2),
                current = 1,
                positionMs = 59_000L,
                durationMs = 60_000L,
            ),
        )
    }

    @Test
    fun `电影只有一集不触发`() {
        assertFalse(
            AutoPlayNext.shouldTrigger(
                enabled = true,
                episodes = eps(1),
                current = 1,
                positionMs = 59_000L,
                durationMs = 60_000L,
            ),
        )
    }
}
