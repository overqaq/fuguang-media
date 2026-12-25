package com.fanqie.media.source

import com.fanqie.media.iptv.StreamUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Forward-only failover: when the current URL is in the policy order, never go
 * back to an earlier candidate; when it dropped out, restart from the head.
 */
class SourceFailoverTest {

    private fun stream(url: String) = StreamUrl(url = url, source = "test")

    private val a = "http://a.example/1.m3u8"
    private val b = "http://b.example/1.m3u8"
    private val c = "http://c.example/1.m3u8"

    @Test
    fun movesForwardFromTheCurrentSource() {
        val ordered = listOf(stream(a), stream(b), stream(c))
        assertEquals(b, SourceFailover.next(ordered, a)?.url)
        assertEquals(c, SourceFailover.next(ordered, b)?.url)
    }

    @Test
    fun lastSourceReturnsNullInsteadOfGoingBackwards() {
        val ordered = listOf(stream(a), stream(b), stream(c))
        assertNull(SourceFailover.next(ordered, c))
        assertNull(SourceFailover.next(ordered, c) { true })
    }

    @Test
    fun missingCurrentSourceRestartsFromTheHead() {
        val ordered = listOf(stream(a), stream(b))
        assertEquals(a, SourceFailover.next(ordered, "http://gone.example/1.m3u8")?.url)
        assertEquals(a, SourceFailover.next(ordered, null)?.url)
    }

    @Test
    fun eligibilityFiltersCandidates() {
        val ordered = listOf(stream(a), stream(b), stream(c))
        // b is ineligible (e.g. breaker open): pick c, still forward-only.
        assertEquals(c, SourceFailover.next(ordered, a) { it.url != b }?.url)
        // Nothing after the current candidate: null, not a backward jump.
        assertNull(SourceFailover.next(ordered, b) { it.url != c })
    }
}
