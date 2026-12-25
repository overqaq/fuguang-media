package com.fanqie.media.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Relaxed `dead` policy tests (owner ruling 2026-12-09): DEAD is advice, so it
 * keeps a tail candidate, is capped per switch, cools down after a local
 * failure, and is revived by local proof.
 */
class DeadSourcePolicyTest {

    private val url = "http://dead.example/1.m3u8"
    private val url2 = "http://dead2.example/1.m3u8"

    @Test
    fun firstDeadAttemptIsAllowedAndTheNextIsSkippedByTheCap() {
        val gate = DeadSourcePolicy()
        gate.beginSwitch()

        assertEquals(DeadDecision.ALLOW, gate.decide(url, nowElapsedMs = 1_000L))
        gate.onDeadTry(url)
        assertEquals(DeadDecision.SKIP_LIMIT, gate.decide(url2, nowElapsedMs = 1_000L))
    }

    @Test
    fun configurableCapAllowsTwoDeadAttempts() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(maxTriesPerSwitch = 2))
        gate.beginSwitch()

        assertEquals(DeadDecision.ALLOW, gate.decide(url, 1_000L))
        gate.onDeadTry(url)
        assertEquals(DeadDecision.ALLOW, gate.decide(url2, 1_000L))
        gate.onDeadTry(url2)
        assertEquals(DeadDecision.SKIP_LIMIT, gate.decide("http://third.example/1.m3u8", 1_000L))
    }

    @Test
    fun beginSwitchResetsTheAttemptBudget() {
        val gate = DeadSourcePolicy()
        gate.beginSwitch()
        gate.onDeadTry(url)
        assertEquals(DeadDecision.SKIP_LIMIT, gate.decide(url2, 1_000L))

        gate.beginSwitch()
        assertEquals(DeadDecision.ALLOW, gate.decide(url2, 1_000L))
    }

    @Test
    fun localFailureCoolsTheDeadUrlDownUntilTheWindowEnds() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(cooldownMs = 10_000L))
        gate.beginSwitch()
        gate.onDeadTry(url)
        gate.onDeadFailure(url, nowElapsedMs = 5_000L)

        assertTrue(gate.isCoolingDown(url, 5_000L))
        assertTrue(gate.isCoolingDown(url, 14_999L))

        gate.beginSwitch()
        assertEquals(
            DeadDecision.SKIP_COOLDOWN,
            gate.decide(url, nowElapsedMs = 14_999L),
        )
        // Checking the clock boundary expires the row, mirroring production
        // where the next decision happens after the window has elapsed.
        assertFalse(gate.isCoolingDown(url, 15_000L))
        assertEquals(DeadDecision.ALLOW, gate.decide(url, nowElapsedMs = 15_000L))
    }

    @Test
    fun allDeadLastResortBypassesCooldownButStillHonoursTheCap() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(cooldownMs = 10_000L))
        gate.beginSwitch()
        gate.onDeadTry(url)
        gate.onDeadFailure(url, nowElapsedMs = 5_000L)

        gate.beginSwitch()
        // A channel with no non-DEAD candidate must still get one attempt,
        // even if its only URL is cooling down.
        assertEquals(DeadDecision.ALLOW, gate.decide(url, nowElapsedMs = 6_000L, lastResort = true))
        gate.onDeadTry(url)
        assertEquals(
            DeadDecision.SKIP_LIMIT,
            gate.decide(url2, nowElapsedMs = 6_000L, lastResort = true),
        )
    }

    @Test
    fun freshDeadIsPreferredOverACoolingOneWhenBothExist() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(cooldownMs = 10_000L))
        gate.beginSwitch()
        gate.onDeadTry(url)
        gate.onDeadFailure(url, nowElapsedMs = 5_000L)

        gate.beginSwitch()
        // The coordinator passes lastResort=false while a fresh DEAD row is
        // still later in the order, so the cooling row is skipped first.
        assertEquals(
            DeadDecision.SKIP_COOLDOWN,
            gate.decide(url, nowElapsedMs = 6_000L, lastResort = false),
        )
        assertEquals(
            DeadDecision.ALLOW,
            gate.decide(url2, nowElapsedMs = 6_000L, lastResort = false),
        )
    }

    @Test
    fun soleDeadRowBehindAnUnavailableBreakerStillGetsOneAttempt() {
        val gate = DeadSourcePolicy()
        gate.beginSwitch()
        val breakerOpen = true

        assertEquals(
            DeadDecision.ALLOW,
            gate.decide(url, nowElapsedMs = 1_000L, lastResort = true),
        )
        assertTrue(
            "all-dead last resort must ignore the open breaker once",
            breakerOpen && gate.shouldIgnoreBreaker(allDead = true),
        )
        gate.onDeadTry(url)
        assertFalse("the breaker bypass is single-use", gate.shouldIgnoreBreaker(allDead = true))
        assertFalse(gate.shouldIgnoreBreaker(allDead = false))
        assertEquals(
            DeadDecision.SKIP_LIMIT,
            gate.decide(url, nowElapsedMs = 1_000L, lastResort = true),
        )
    }

    @Test
    fun firstFrameSuccessRevivesTheUrlAndClearsItsCooldown() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(cooldownMs = 10_000L))
        gate.beginSwitch()
        gate.onDeadTry(url)
        gate.onDeadFailure(url, nowElapsedMs = 5_000L)
        assertTrue(gate.isCoolingDown(url, 6_000L))

        gate.onDeadOk(url)

        assertTrue(gate.isLocallyAlive(url))
        assertTrue(url in gate.localAliveUrls)
        assertFalse(gate.isCoolingDown(url, 6_000L))
        assertEquals(1, gate.stats().deadOk)
    }

    @Test
    fun probeProofRevivesWithoutCountingAsAPlaybackAttempt() {
        val gate = DeadSourcePolicy()
        gate.markLocallyAlive(url)

        assertTrue(gate.isLocallyAlive(url))
        assertEquals(0, gate.stats().deadTry)
        assertEquals(0, gate.stats().deadOk)
    }

    @Test
    fun countersCoverTryOkCooldownLimitAndFrozenSkips() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(maxTriesPerSwitch = 1))
        gate.beginSwitch()
        gate.onDeadTry(url)
        gate.onDeadOk(url)
        gate.beginSwitch()
        gate.onDeadTry(url2)
        gate.onDeadFailure(url2, nowElapsedMs = 100L)
        gate.beginSwitch()
        assertEquals(DeadDecision.SKIP_COOLDOWN, gate.decide(url2, nowElapsedMs = 200L))
        gate.onDeadSkipCooldown()
        gate.onDeadSkipLimit()
        gate.onFrozenSkips(2)

        val stats = gate.stats()
        assertEquals(2, stats.deadTry)
        assertEquals(1, stats.deadOk)
        assertEquals(1, stats.deadSkipCooldown)
        assertEquals(1, stats.deadSkipLimit)
        assertEquals(2, stats.frozenSkip)
        assertEquals(0.5, stats.successRate, 0.0001)
        val line = stats.line("unit_test")
        assertTrue(line.contains("dead_try=2"))
        assertTrue(line.contains("dead_ok=1"))
        assertTrue(line.contains("dead_skip_cooldown=1"))
        assertTrue(line.contains("frozen_skip=2"))
        assertTrue(line.contains("success_rate=0.500"))
    }

    @Test
    fun degradedSharesTheAdvisedAttemptCapAndCountsSeparately() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(maxTriesPerSwitch = 1))
        gate.beginSwitch()

        assertEquals(DeadDecision.ALLOW, gate.decide(url, 1_000L))
        gate.onAdvisedTry(url, SourceState.DEGRADED)
        assertEquals(
            "one advised budget is shared by DEGRADED and DEAD",
            DeadDecision.SKIP_LIMIT,
            gate.decide(url2, 1_000L),
        )
        assertEquals(1, gate.stats().degradedTry)
        assertEquals(0, gate.stats().deadTry)
    }

    @Test
    fun degradedFailureCoolsDownAndLocalProofRevivesIt() {
        val gate = DeadSourcePolicy(DeadPolicyConfig(cooldownMs = 10_000L))
        gate.beginSwitch()
        gate.onAdvisedTry(url, SourceState.DEGRADED)
        gate.onAdvisedFailure(url, 5_000L, SourceState.DEGRADED)

        assertTrue(gate.isCoolingDown(url, 5_000L))
        gate.beginSwitch()
        assertEquals(DeadDecision.SKIP_COOLDOWN, gate.decide(url, 6_000L))
        gate.onAdvisedSkipCooldown(SourceState.DEGRADED)

        gate.onAdvisedOk(url, SourceState.DEGRADED)
        assertTrue(gate.isLocallyAlive(url))
        assertFalse(gate.isCoolingDown(url, 6_000L))
        assertEquals(1, gate.stats().degradedOk)
        assertEquals(1, gate.stats().degradedSkipCooldown)
    }

    @Test
    fun degradedStatsAppearOnTheReportLine() {
        val gate = DeadSourcePolicy()
        gate.beginSwitch()
        gate.onAdvisedTry(url, SourceState.DEGRADED)
        gate.onAdvisedSkipLimit(SourceState.DEGRADED)

        val stats = gate.stats()
        val line = stats.line("unit_test")
        assertEquals(0.0, stats.degradedSuccessRate, 0.0001)
        assertTrue(line.contains("degraded_try=1"))
        assertTrue(line.contains("degraded_skip_limit=1"))
        assertTrue(line.contains("degraded_success_rate=0.000"))
    }

    @Test
    fun advisedDispatchRejectsStructuralStates() {
        val gate = DeadSourcePolicy()
        try {
            gate.onAdvisedTry(url, SourceState.ALIVE)
            throw AssertionError("ALIVE must not enter the advised gate")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("not an advised"))
        }
    }

    @Test
    fun frozenSkipCounterIgnoresZeroOrNegativeCounts() {
        val gate = DeadSourcePolicy()
        gate.onFrozenSkips(0)
        gate.onFrozenSkips(-3)
        assertEquals(0, gate.stats().frozenSkip)
        gate.onFrozenSkips(3)
        assertEquals(3, gate.stats().frozenSkip)
    }
}
