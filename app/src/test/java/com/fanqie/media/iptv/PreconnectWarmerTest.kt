package com.fanqie.media.iptv

import com.fanqie.media.source.SourceEntry
import com.fanqie.media.source.SourcePolicy
import com.fanqie.media.source.SourceState
import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Smooth-A ③ regression tests, including the reviewer's cancel-race fix:
 *  - feature switch off => zero DNS/TCP work;
 *  - top two distinct host:port candidates, DNS then TCP, no third URL;
 *  - resolver failure is silent;
 *  - an old cancelled attempt cannot publish or poison the next warm-up;
 *  - cancel is idempotent and the whole attempt is time-bounded.
 */
class PreconnectWarmerTest {
    private fun channel(id: String, vararg urls: String) = IptvChannel(
        id = id,
        name = id,
        group = "央视",
        urls = urls.mapIndexed { index, url ->
            StreamUrl(url = url, source = "test${index + 1}", rank = index + 1)
        },
    )

    private fun loopback() = InetAddress.getLoopbackAddress()

    private fun sourcePolicy(vararg rows: Pair<String, SourceState>): SourcePolicy =
        SourcePolicy(
            version = "test",
            fetchedElapsedMs = 1_000L,
            entries = rows.mapIndexed { index, (url, state) ->
                SourceEntry(
                    sourceId = "src$index",
                    url = url,
                    channelId = "cctv",
                    rank = index + 1,
                    state = state,
                    retryAfterMs = if (state == SourceState.FROZEN) 10_000L else 0L,
                )
            },
            bootMarker = "boot-a",
            currentBootMarker = "boot-a",
        )

    /** Frozen-only hard skip matching the delta-review preconnect gate. */
    private fun policyWarmable(
        policy: SourcePolicy,
        nowElapsedMs: Long = 2_000L,
        failedUrls: Set<String> = emptySet(),
        openBreakers: Set<String> = emptySet(),
    ): (StreamUrl) -> Boolean = { stream ->
        stream.url !in policy.frozenUrls(listOf(stream), nowElapsedMs) &&
            stream.url !in failedUrls &&
            stream.url !in openBreakers
    }

    private fun policyDead(
        policy: SourcePolicy,
        nowElapsedMs: Long = 2_000L,
    ): (StreamUrl) -> Boolean = { stream ->
        policy.stateOf(stream.url, nowElapsedMs) == SourceState.DEAD
    }

    @Test
    fun disabledFeatureDoesNoDnsOrTcpWork() = runTest {
        var calls = 0
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            enabled = false,
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { calls += 1; emptyList() },
            connector = { _, _ -> calls += 1 },
        )
        warmer.onFocus(channel("cctv1", "http://rank1.example.com/a.m3u8"))
        advanceUntilIdle()
        assertEquals(0, calls)
        assertNull(warmer.consume(StreamUrl("http://rank1.example.com/a.m3u8")))
    }

    @Test
    fun warmsTopTwoDistinctHostsWithDnsThenTcp() = runTest {
        val resolved = mutableListOf<String>()
        val connected = mutableListOf<Pair<String, Int>>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            totalTimeoutMs = 5_000L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { host ->
                resolved += host
                listOf(loopback())
            },
            connector = { address, port ->
                connected.add((address.hostAddress ?: "?") to port)
            },
        )
        val channel = channel(
            "cctv2",
            "http://rank1.example.com/a.m3u8",
            // Same TCP endpoint as rank1: must not consume a second slot.
            "http://rank1.example.com/other.m3u8",
            "http://rank2.example.com/b.m3u8",
            "http://rank3.example.com/c.m3u8",
        )
        warmer.onFocus(channel)
        advanceUntilIdle()

        assertEquals(2, connected.size)
        assertEquals(setOf("rank1.example.com", "rank2.example.com"), resolved.toSet())
        assertNotNull(warmer.consume(channel.urls[0]))
        assertNotNull(warmer.consume(channel.urls[2]))
        assertNull(warmer.consume(channel.urls[3]))
    }

    @Test
    fun customPredicateSkipsCandidatesBeforeDnsWork() = runTest {
        val resolved = mutableListOf<String>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            totalTimeoutMs = 5_000L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { host ->
                resolved += host
                listOf(loopback())
            },
            connector = { _, _ -> },
        )
        val channel = channel(
            "cctv9",
            "http://dead.example.com/a.m3u8",
            "http://frozen.example.com/b.m3u8",
            "http://alive1.example.com/c.m3u8",
            "http://alive2.example.com/d.m3u8",
        )
        warmer.onFocus(channel, isWarmable = { stream ->
            stream.host != "dead.example.com" && stream.host != "frozen.example.com"
        })
        advanceUntilIdle()

        assertEquals(setOf("alive1.example.com", "alive2.example.com"), resolved.toSet())
        assertNull(warmer.consume(channel.urls[0]))
        assertNull(warmer.consume(channel.urls[1]))
        assertNotNull(warmer.consume(channel.urls[2]))
        assertNotNull(warmer.consume(channel.urls[3]))
    }

    @Test
    fun sourcePolicyFrozenSourceIsNotWarmed() = runTest {
        val resolved = mutableListOf<String>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { host -> resolved += host; listOf(loopback()) },
            connector = { _, _ -> },
        )
        val channel = channel(
            "cctv1",
            "http://frozen.example.com/a.m3u8",
            "http://alive1.example.com/b.m3u8",
            "http://alive2.example.com/c.m3u8",
        )
        val policy = sourcePolicy(
            channel.urls[0].url to SourceState.FROZEN,
            channel.urls[1].url to SourceState.ALIVE,
            channel.urls[2].url to SourceState.ALIVE,
        )
        warmer.onFocus(channel, policyWarmable(policy))
        advanceUntilIdle()

        assertEquals(setOf("alive1.example.com", "alive2.example.com"), resolved.toSet())
        assertNull(warmer.consume(channel.urls[0]))
        assertNotNull(warmer.consume(channel.urls[1]))
        assertNotNull(warmer.consume(channel.urls[2]))
    }

    @Test
    fun sourcePolicyDeadFillsTheSecondSlotAfterOneAlive() = runTest {
        val resolved = mutableListOf<String>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { host -> resolved += host; listOf(loopback()) },
            connector = { _, _ -> },
        )
        val channel = channel(
            "cctv2",
            "http://alive1.example.com/a.m3u8",
            "http://dead1.example.com/b.m3u8",
            "http://dead2.example.com/c.m3u8",
        )
        val policy = sourcePolicy(
            channel.urls[0].url to SourceState.ALIVE,
            channel.urls[1].url to SourceState.DEAD,
            channel.urls[2].url to SourceState.DEAD,
        )
        warmer.onFocus(channel, policyWarmable(policy), policyDead(policy))
        advanceUntilIdle()

        // One alive + exactly one dead; the second dead must not consume a slot.
        assertEquals(setOf("alive1.example.com", "dead1.example.com"), resolved.toSet())
        assertNotNull(warmer.consume(channel.urls[0]))
        assertNotNull(warmer.consume(channel.urls[1]))
        assertNull(warmer.consume(channel.urls[2]))
    }

    @Test
    fun allDeadChannelWarmsOneCandidate() = runTest {
        val resolved = mutableListOf<String>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { host -> resolved += host; listOf(loopback()) },
            connector = { _, _ -> },
        )
        val channel = channel(
            "cctv2",
            "http://dead1.example.com/a.m3u8",
            "http://dead2.example.com/b.m3u8",
        )
        val policy = sourcePolicy(
            channel.urls[0].url to SourceState.DEAD,
            channel.urls[1].url to SourceState.DEAD,
        )
        warmer.onFocus(channel, policyWarmable(policy), policyDead(policy))
        advanceUntilIdle()

        assertEquals(listOf("dead1.example.com"), resolved)
        assertNotNull(warmer.consume(channel.urls[0]))
        assertNull(warmer.consume(channel.urls[1]))
    }

    @Test
    fun allFrozenChannelDoesNotWarm() = runTest {
        var resolverCalls = 0
        var connectorCalls = 0
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { resolverCalls += 1; listOf(loopback()) },
            connector = { _, _ -> connectorCalls += 1 },
        )
        val channel = channel(
            "cctv3",
            "http://frozen.example.com/a.m3u8",
            "http://frozen2.example.com/b.m3u8",
        )
        val policy = sourcePolicy(
            channel.urls[0].url to SourceState.FROZEN,
            channel.urls[1].url to SourceState.FROZEN,
        )
        warmer.onFocus(channel, policyWarmable(policy), policyDead(policy))
        advanceUntilIdle()

        assertEquals(0, resolverCalls)
        assertEquals(0, connectorCalls)
        channel.urls.forEach { assertNull(warmer.consume(it)) }
    }

    @Test
    fun policyAliveSourcesWarmOnlyTopTwoDistinctHosts() = runTest {
        val resolved = mutableListOf<String>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { host -> resolved += host; listOf(loopback()) },
            connector = { _, _ -> },
        )
        val channel = channel(
            "cctv4",
            "http://frozen.example.com/a.m3u8",
            "http://alive1.example.com/b.m3u8",
            "http://alive1.example.com/c.m3u8",
            "http://alive2.example.com/d.m3u8",
            "http://alive3.example.com/e.m3u8",
        )
        val policy = sourcePolicy(
            channel.urls[0].url to SourceState.FROZEN,
            channel.urls[1].url to SourceState.ALIVE,
            channel.urls[2].url to SourceState.ALIVE,
            channel.urls[3].url to SourceState.ALIVE,
            channel.urls[4].url to SourceState.ALIVE,
        )
        warmer.onFocus(channel, policyWarmable(policy))
        advanceUntilIdle()

        assertEquals(setOf("alive1.example.com", "alive2.example.com"), resolved.toSet())
        assertNull(warmer.consume(channel.urls[0]))
        assertNotNull(warmer.consume(channel.urls[1]))
        assertNull(warmer.consume(channel.urls[4]))
    }

    @Test
    fun resolverFailureIsSilent() = runTest {
        var connectorCalls = 0
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { throw UnknownHostException("no such host") },
            connector = { _, _ -> connectorCalls += 1 },
        )
        val channel = channel("cctv3", "http://dead.example.com/a.m3u8")
        warmer.onFocus(channel)
        advanceUntilIdle()

        assertEquals(0, connectorCalls)
        assertNull(warmer.consume(channel.urls[0]))
    }

    @Test
    fun cancelledOldAttemptCannotPoisonTheNextWarmUp() = runTest {
        val oldGate = CompletableDeferred<Unit>()
        val resolved = mutableListOf<String>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            totalTimeoutMs = 10_000L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { host ->
                resolved += host
                if (host == "old.example.com") oldGate.await()
                listOf(loopback())
            },
            connector = { _, _ -> },
        )
        val oldChannel = channel("old", "http://old.example.com/a.m3u8")
        val newChannel = channel("new", "http://new.example.com/b.m3u8")

        warmer.onFocus(oldChannel)
        repeat(5) { runCurrent() }
        assertTrue(resolved.contains("old.example.com"))

        // Focus moved: cancel the blocked old attempt and warm the new one.
        warmer.onFocus(newChannel)
        advanceUntilIdle()
        assertNotNull(warmer.consume(newChannel.urls[0]))

        // The old resolver returns later; it must not publish a stale warm-up.
        oldGate.complete(Unit)
        advanceUntilIdle()
        assertNull(warmer.consume(oldChannel.urls[0]))
    }

    @Test
    fun cancelIsIdempotentAndANewFocusStillWorks() = runTest {
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { listOf(loopback()) },
            connector = { _, _ -> },
        )
        val first = channel("first", "http://first.example.com/a.m3u8")
        val second = channel("second", "http://second.example.com/b.m3u8")
        warmer.onFocus(first)
        warmer.cancel()
        warmer.cancel()
        advanceUntilIdle()
        assertNull(warmer.consume(first.urls[0]))

        warmer.onFocus(second)
        advanceUntilIdle()
        assertNotNull(warmer.consume(second.urls[0]))
    }

    @Test
    fun aBlockedAttemptIsBoundedByTheTotalTimeout() = runTest {
        val gate = CompletableDeferred<Unit>()
        val warmer = PreconnectWarmer(
            scope = this,
            clock = { 0L },
            dwellMs = 0L,
            totalTimeoutMs = 100L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            resolver = { gate.await(); listOf(loopback()) },
            connector = { _, _ -> },
        )
        val channel = channel("slow", "http://slow.example.com/a.m3u8")
        warmer.onFocus(channel)
        advanceUntilIdle()
        assertNull(warmer.consume(channel.urls[0]))
        gate.complete(Unit)
    }
}
