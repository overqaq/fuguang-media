package com.fanqie.media.iptv

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Item 62 gate: one live-play intent at a time.
 *
 * The coordinator gives every in-flight failover/probe the generation it was
 * born with; after a switch these tests require the old generation to be
 * rejected before it can PLAY, paint or overwrite state.
 */
class PlayIntentTrackerTest {
    @Test
    fun rapidZappingAt100msAnd300msOnlyTheLastPlayRuns() = runTest {
        val tracker = PlayIntentTracker()
        val played = mutableListOf<String>()
        var failedOver = 0
        repeat(20) { index ->
            val start = tracker.begin(
                channelId = "ch$index",
                url = "http://example.test/$index.m3u8",
                userSwitch = true,
                visibleChannelId = null,
            )
            val generation = start.intent.generation
            // Simulate the old session's source failover: it is still waiting
            // on a first frame when the next channel is tapped.
            launch {
                delay(2_000L)
                if (!tracker.isCurrent(generation)) {
                    tracker.dropStale()
                    failedOver += 1
                    return@launch
                }
                if (tracker.markPainted(generation)) played += start.intent.channelId
            }
            delay(if (index % 2 == 0) 100L else 300L)
        }
        advanceUntilIdle()
        assertEquals(listOf("ch19"), played)
        assertEquals(19L, tracker.supersededCount)
        assertEquals(19, failedOver)
        assertEquals("ch19", tracker.current?.channelId)
    }

    @Test
    fun switchDuringFailoverCancelsTheOldChainAndKeepsTheNewState() {
        val tracker = PlayIntentTracker()
        val old = tracker.begin("A", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)
        val staleFailoverGeneration = old.intent.generation

        val new = tracker.begin("B", "http://b/1.m3u8", userSwitch = true, visibleChannelId = null)

        // These are the three side effects the old failover used to perform.
        val stateWrites = mutableListOf<String>()
        if (tracker.isCurrent(staleFailoverGeneration)) stateWrites += "A->source2"
        if (tracker.markPainted(staleFailoverGeneration)) stateWrites += "A-playing"
        if (tracker.isCurrent(new.intent)) stateWrites += "B-playing"

        assertEquals(listOf("B-playing"), stateWrites)
        assertFalse(tracker.isCurrent(staleFailoverGeneration))
        assertTrue(tracker.isCurrent(new.intent))
        assertEquals(new.intent.generation, tracker.generation)
        assertEquals(1L, tracker.supersededCount)
        assertEquals(-1L, tracker.paintedGeneration)
    }

    @Test
    fun switchingToTheSameChannelWhilePlayingIsNotCancelled() {
        val tracker = PlayIntentTracker()
        val first = tracker.begin("CCTV-1", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)
        assertTrue(tracker.markPainted(first.intent.generation))

        val repeatTap = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/1.m3u8",
            userSwitch = true,
            visibleChannelId = "CCTV-1",
        )

        assertTrue(repeatTap.reused)
        assertEquals(first.intent.generation, tracker.generation)
        assertEquals(0L, tracker.supersededCount)
        assertTrue(tracker.isCurrent(first.intent.generation))
    }

    @Test
    fun reTapAfterFailoverHasPaintedKeepsTheCurrentSource() {
        val tracker = PlayIntentTracker()
        val first = tracker.begin("CCTV-1", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)
        assertTrue(tracker.markPainted(first.intent.generation))

        // Acceptance item 3: internal dead-source failover moved playback to
        // rank2 and rank2 has painted; the UI still passes channel.firstUrl
        // (rank1) on a re-tap. That must not restart/undo the healthy failover.
        val failover = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/2.m3u8",
            userSwitch = false,
            visibleChannelId = "CCTV-1",
        )
        assertTrue(tracker.markPainted(failover.intent.generation))

        val repeatTap = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/1.m3u8", // firstUrl, not the visible rank2
            userSwitch = true,
            visibleChannelId = "CCTV-1",
        )

        assertTrue(repeatTap.reused)
        assertTrue(tracker.isCurrent(failover.intent))
        assertEquals(failover.intent.generation, tracker.generation)
        assertEquals(1L, tracker.supersededCount)
        // The effective rank2 source is remembered for the session; the no-op
        // re-tap must not rewind the intent to firstUrl.
        assertEquals("http://a/2.m3u8", tracker.current?.url)
    }

    @Test
    fun explicitSourceSwitchBypassesTheSameChannelNoOp() {
        val tracker = PlayIntentTracker()
        val first = tracker.begin("CCTV-1", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)
        assertTrue(tracker.markPainted(first.intent.generation))

        val explicit = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/2.m3u8",
            userSwitch = true,
            visibleChannelId = "CCTV-1",
            explicitSourceSwitch = true,
        )

        assertFalse(explicit.reused)
        assertFalse(tracker.isCurrent(first.intent.generation))
        assertEquals("http://a/2.m3u8", tracker.current?.url)
        assertEquals(1L, tracker.supersededCount)
    }

    @Test
    fun explicitSelectionIsRememberedUntilTheUserSwitchesAgain() {
        val tracker = PlayIntentTracker()
        val first = tracker.begin("CCTV-1", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)
        assertTrue(tracker.markPainted(first.intent.generation))
        val explicit = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/3.m3u8",
            userSwitch = true,
            visibleChannelId = "CCTV-1",
            explicitSourceSwitch = true,
        )
        assertTrue(tracker.markPainted(explicit.intent.generation))

        // A later normal re-tap keeps the explicitly selected source.
        val repeatTap = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/1.m3u8",
            userSwitch = true,
            visibleChannelId = "CCTV-1",
        )

        assertTrue(repeatTap.reused)
        assertEquals("http://a/3.m3u8", tracker.current?.url)
        assertEquals(explicit.intent.generation, tracker.generation)
    }

    @Test
    fun sameChannelRetryBeforePaintStartsAFreshIntent() {
        val tracker = PlayIntentTracker()
        val first = tracker.begin("CCTV-1", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)

        val retry = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/1.m3u8",
            userSwitch = true,
            visibleChannelId = "CCTV-1",
            playingNow = false,
        )

        assertFalse(retry.reused)
        assertFalse(tracker.isCurrent(first.intent.generation))
        assertEquals(1L, tracker.supersededCount)
    }

    @Test
    fun internalSourceFailoverToAnotherSourceIsARealSwitch() {
        val tracker = PlayIntentTracker()
        val first = tracker.begin("CCTV-1", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)
        assertTrue(tracker.markPainted(first.intent.generation))

        val internal = tracker.begin(
            channelId = "CCTV-1",
            url = "http://a/2.m3u8",
            userSwitch = false,
            visibleChannelId = "CCTV-1",
        )

        assertFalse(internal.reused)
        assertEquals(first.intent.generation + 1L, internal.intent.generation)
        assertEquals(1L, tracker.supersededCount)
        assertFalse(tracker.isCurrent(first.intent.generation))
    }

    @Test
    fun vodOrStallStopSupersedeInvalidatesEveryPendingCallback() {
        val tracker = PlayIntentTracker()
        val live = tracker.begin("CCTV-1", "http://a/1.m3u8", userSwitch = true, visibleChannelId = null)

        val vod = tracker.supersede("vod", "http://vod/1.m3u8")

        assertFalse(tracker.isCurrent(live.intent.generation))
        assertFalse(tracker.isCurrent(live.intent))
        assertTrue(tracker.isCurrent(vod.intent.generation))
        assertEquals(null, tracker.current)
        assertEquals(1L, tracker.supersededCount)
        // A first frame landing after the VOD take-over must not repaint IPTV.
        assertFalse(tracker.markPainted(live.intent.generation))
        assertEquals(-1L, tracker.paintedGeneration)
    }

    @Test
    fun staleDropCounterGrowsOnlyForRejectedWork() {
        val tracker = PlayIntentTracker()
        val a = tracker.begin("A", null, userSwitch = true, visibleChannelId = null)
        tracker.begin("B", null, userSwitch = true, visibleChannelId = null)
        assertEquals(0L, tracker.staleDropCount)
        tracker.dropStale()
        tracker.dropStale()
        assertEquals(2L, tracker.staleDropCount)
        assertFalse(tracker.isCurrent(a.intent.generation))
        assertEquals(1L, tracker.supersededCount)
    }

    @Test
    fun fastProbeMainDispatchCannotStartOverANewerSwitch() = runTest {
        val tracker = PlayIntentTracker()
        val bootGeneration = tracker.generation
        val dispatched = mutableListOf<String>()
        // Both fastProbe sites schedule `scope.launch(Main) { playChannel }`;
        // this models the inner `isCurrent(bootGeneration)` check added there.
        launch {
            delay(50L)
            if (!tracker.isCurrent(bootGeneration)) {
                tracker.dropStale()
                return@launch
            }
            dispatched += "boot-channel"
        }

        val user = tracker.begin("CCTV-2", "http://b/2.m3u8", userSwitch = true, visibleChannelId = null)
        advanceUntilIdle()

        assertEquals(emptyList<String>(), dispatched)
        assertTrue(tracker.isCurrent(user.intent))
        assertEquals(1L, tracker.staleDropCount)
    }
}
