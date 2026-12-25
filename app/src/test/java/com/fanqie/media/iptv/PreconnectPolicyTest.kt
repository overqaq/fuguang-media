package com.fanqie.media.iptv

import com.fanqie.media.core.CoreConstants
import com.fanqie.media.source.SourceEntry
import com.fanqie.media.source.SourcePolicy
import com.fanqie.media.source.SourceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreconnectPolicyTest {
    @Test
    fun parsesHttpHttpsAndExplicitPort() {
        assertEquals(
            WarmTarget("play.example.com", 80),
            PreconnectPolicy.target(StreamUrl("http://play.example.com/live.m3u8")),
        )
        assertEquals(
            WarmTarget("cdn.example.com", 443),
            PreconnectPolicy.target(StreamUrl("https://cdn.example.com/live/index.m3u8")),
        )
        assertEquals(
            WarmTarget("10.0.0.7", 8080),
            PreconnectPolicy.target(StreamUrl("http://10.0.0.7:8080/play/live.ts")),
        )
    }

    @Test
    fun rejectsEmptyOrUnparseableUrls() {
        assertNull(PreconnectPolicy.target(null))
        assertNull(PreconnectPolicy.target(StreamUrl("")))
        assertNull(PreconnectPolicy.target(StreamUrl("not a url")))
        assertNull(PreconnectPolicy.target(StreamUrl("http:///missing-host.m3u8")))
    }

    @Test
    fun selectsTopTwoDistinctHosts() {
        val rank1 = StreamUrl("http://rank1.example.com/a.m3u8", rank = 1)
        val rank1SameHost = StreamUrl("http://rank1.example.com/other.m3u8", rank = 2)
        val rank2 = StreamUrl("http://rank2.example.com/b.m3u8", rank = 3)
        val rank3 = StreamUrl("http://rank3.example.com/c.m3u8", rank = 4)
        val channel = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(rank1, rank1SameHost, rank2, rank3),
        )
        assertEquals(
            listOf(rank1, rank2),
            PreconnectPolicy.candidates(channel),
        )
        assertEquals(
            WarmTarget("rank1.example.com", 80),
            PreconnectPolicy.target(rank1),
        )
    }

    @Test
    fun candidatesHonourTheFilterAndLimit() {
        val dead = StreamUrl("http://dead.example.com/a.m3u8", rank = 1)
        val alive1 = StreamUrl("http://alive1.example.com/b.m3u8", rank = 2)
        val alive2 = StreamUrl("http://alive2.example.com/c.m3u8", rank = 3)
        val channel = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(dead, alive1, alive2),
        )
        assertEquals(
            listOf(alive1, alive2),
            PreconnectPolicy.candidates(channel, isWarmable = { it.url != dead.url }),
        )
        assertEquals(
            listOf(alive1),
            PreconnectPolicy.candidates(channel, isWarmable = { it.url != dead.url }, limit = 1),
        )
    }

    @Test
    fun deadFillsAtMostOneSlotAfterTheAliveRows() {
        val alive = StreamUrl("http://alive.example.com/a.m3u8", rank = 1)
        val dead1 = StreamUrl("http://dead1.example.com/b.m3u8", rank = 2)
        val dead2 = StreamUrl("http://dead2.example.com/c.m3u8", rank = 3)
        val channel = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(alive, dead1, dead2),
        )
        val deadUrls = setOf(dead1.url, dead2.url)
        assertEquals(
            listOf(alive, dead1),
            PreconnectPolicy.candidates(channel, isDead = { it.url in deadUrls }),
        )
    }

    @Test
    fun allDeadChannelWarmsExactlyOneCandidate() {
        val dead1 = StreamUrl("http://dead1.example.com/a.m3u8", rank = 1)
        val dead2 = StreamUrl("http://dead2.example.com/b.m3u8", rank = 2)
        val channel = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(dead1, dead2),
        )
        val deadUrls = setOf(dead1.url, dead2.url)
        assertEquals(
            listOf(dead1),
            PreconnectPolicy.candidates(channel, isDead = { it.url in deadUrls }),
        )
    }

    @Test
    fun frozenIsStillASkipWhileDeadCanFillTheRemainingSlot() {
        val frozen = StreamUrl("http://frozen.example.com/a.m3u8", rank = 1)
        val dead = StreamUrl("http://dead.example.com/b.m3u8", rank = 2)
        val channel = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(frozen, dead),
        )
        assertEquals(
            listOf(dead),
            PreconnectPolicy.candidates(
                channel = channel,
                isWarmable = { it.url != frozen.url },
                isDead = { it.url == dead.url },
            ),
        )
    }

    @Test
    fun policyTailOrderFeedsPreconnectWithAliveThenOneDead() {
        val dead1 = StreamUrl("http://dead1.example.com/a.m3u8", rank = 1)
        val alive = StreamUrl("http://alive.example.com/b.m3u8", rank = 2)
        val dead2 = StreamUrl("http://dead2.example.com/c.m3u8", rank = 3)
        val policy = SourcePolicy(
            version = "test",
            fetchedElapsedMs = 1_000L,
            entries = listOf(
                SourceEntry("dead1#1", dead1.url, state = SourceState.DEAD),
                SourceEntry("alive#2", alive.url, state = SourceState.ALIVE),
                SourceEntry("dead2#1", dead2.url, state = SourceState.DEAD),
            ),
        )
        val channel = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(dead1, alive, dead2),
        )
        val ordered = channel.copy(urls = policy.autoCandidates(channel.urls, 2_000L))
        assertEquals(
            listOf(alive, dead1),
            PreconnectPolicy.candidates(
                channel = ordered,
                isDead = { policy.stateOf(it.url, 2_000L) == SourceState.DEAD },
            ),
        )
    }

    @Test
    fun policyTailOrderFeedsPreconnectWithAliveThenOneDegraded() {
        val degraded = StreamUrl("http://degraded.example/a.m3u8", rank = 1)
        val alive = StreamUrl("http://alive.example/b.m3u8", rank = 2)
        val dead = StreamUrl("http://dead.example/c.m3u8", rank = 3)
        val policy = SourcePolicy(
            version = "test",
            fetchedElapsedMs = 1_000L,
            entries = listOf(
                SourceEntry("degraded#1", degraded.url, state = SourceState.DEGRADED),
                SourceEntry("alive#2", alive.url, state = SourceState.ALIVE),
                SourceEntry("dead#3", dead.url, state = SourceState.DEAD),
            ),
        )
        val channel = IptvChannel(
            id = "cctv1",
            name = "CCTV-1",
            group = "央视",
            urls = listOf(degraded, alive, dead),
        )
        val ordered = channel.copy(urls = policy.autoCandidates(channel.urls, 2_000L))
        assertEquals(
            listOf(alive, degraded),
            PreconnectPolicy.candidates(
                channel = ordered,
                isDead = { policy.advisedState(it.url, 2_000L) != null },
            ),
        )
    }

    @Test
    fun dwellAndTtlMatchTaskbook() {
        assertEquals(300L, PreconnectPolicy.DWELL_MS)
        assertEquals(1_500, PreconnectPolicy.TCP_TIMEOUT_MS)
        assertEquals(30_000L, PreconnectPolicy.TTL_MS)
        assertTrue(CoreConstants.PRECONNECT_ENABLED)
    }
}
