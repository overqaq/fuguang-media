package com.fanqie.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelListDiffTest {
    private fun channel(id: String, latency: Long = 100L) = IptvChannel(
        id = id,
        name = id,
        group = "央视",
        urls = listOf(StreamUrl(url = "http://example.com/$id.m3u8", rank = 1, latencyMs = latency)),
    )

    @Test
    fun unchangedRowsReuseInstancesAndList() {
        val previous = listOf(channel("a"), channel("b"))
        val next = listOf(channel("a"), channel("b"))
        val diff = ChannelListDiffer.diff(previous, next)
        assertSame(previous, diff.channels)
        assertEquals(2, diff.reused)
        assertTrue(diff.isNoOp)
        assertSame(previous[0], diff.channels[0])
        assertSame(previous[1], diff.channels[1])
    }

    @Test
    fun onlyChangedRowIsReplaced() {
        val previous = listOf(channel("a"), channel("b"), channel("c"))
        val next = listOf(channel("a"), channel("b", latency = 42L), channel("c"))
        val diff = ChannelListDiffer.diff(previous, next)
        assertEquals(setOf("b"), diff.changedIds)
        assertEquals(2, diff.reused)
        assertSame(previous[0], diff.channels[0])
        assertSame(previous[2], diff.channels[2])
        assertFalse(previous[1] === diff.channels[1])
        assertEquals(42L, diff.channels[1].urls.first().latencyMs)
    }

    @Test
    fun addedAndRemovedRowsAreReported() {
        val previous = listOf(channel("a"), channel("b"))
        val next = listOf(channel("a"), channel("c"))
        val diff = ChannelListDiffer.diff(previous, next)
        assertEquals(setOf("c"), diff.changedIds)
        assertEquals(setOf("b"), diff.removedIds)
        assertEquals(2, diff.changedCount)
        assertEquals(1, diff.reused)
        assertEquals(listOf("a", "c"), diff.channels.map { it.id })
    }

    @Test
    fun firstLoadMarksEveryRowChanged() {
        val next = listOf(channel("a"), channel("b"))
        val diff = ChannelListDiffer.diff(emptyList(), next)
        assertEquals(setOf("a", "b"), diff.changedIds)
        assertEquals(0, diff.reused)
        assertNotNull(diff.channels)
    }

    @Test
    fun emptyMergeStaysNoOp() {
        val diff = ChannelListDiffer.diff(emptyList(), emptyList())
        assertTrue(diff.isNoOp)
        assertSame(emptyList<IptvChannel>(), diff.channels)
    }
}
