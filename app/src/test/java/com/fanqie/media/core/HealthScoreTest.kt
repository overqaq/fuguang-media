package com.fanqie.media.core

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

class HealthScoreTest {
    @Test
    fun formulaAndWeightsAreTheDecidedValues() {
        println("formula: ${CoreConstants.HEALTH_FORMULA}")
        assertEquals("0.5*hit_rate + 0.3*latency_score + 0.2*success_rate_24h", CoreConstants.HEALTH_FORMULA)
        assertEquals(1.0, CoreConstants.HEALTH_HIT_RATE_WEIGHT +
            CoreConstants.HEALTH_LATENCY_WEIGHT + CoreConstants.HEALTH_SUCCESS_RATE_WEIGHT, 0.000001)
        assertEquals(0.5, CoreConstants.HEALTH_HIT_RATE_WEIGHT, 0.0)
        assertEquals(0.3, CoreConstants.HEALTH_LATENCY_WEIGHT, 0.0)
        assertEquals(0.2, CoreConstants.HEALTH_SUCCESS_RATE_WEIGHT, 0.0)
    }

    @Test
    fun latencyScoreClampsAtZeroAndOne() {
        assertEquals(1.0, HealthScore.latencyScore(500), 0.000001)
        assertEquals(1.0, HealthScore.latencyScore(100), 0.000001)
        assertEquals(0.5, HealthScore.latencyScore(2750), 0.000001)
        assertEquals(0.0, HealthScore.latencyScore(5000), 0.000001)
        assertEquals(0.0, HealthScore.latencyScore(99_999), 0.000001)
    }

    @Test
    fun healthScoreUsesAllThreeTerms() {
        assertEquals(1.0, HealthScore.compute(1.0, 500, 1.0), 0.000001)
        assertEquals(0.0, HealthScore.compute(0.0, 5000, 0.0), 0.000001)
        assertEquals(0.5, HealthScore.compute(0.5, 2750, 0.5), 0.000001)
        val mixed = HealthScore.compute(0.6, 1400, 0.8)
        val expected = 0.5 * 0.6 + 0.3 * (1.0 - (1400.0 - 500.0) / 4500.0) + 0.2 * 0.8
        assertEquals(expected, mixed, 0.000001)
        assertEquals(0.8, HealthScore.rankScore(0.8, 1.0), 0.000001)
        assertEquals(0.4, HealthScore.rankScore(0.8, 0.5), 0.000001)
        assertEquals(true, abs(mixed - expected) < 0.000001)
    }
}
