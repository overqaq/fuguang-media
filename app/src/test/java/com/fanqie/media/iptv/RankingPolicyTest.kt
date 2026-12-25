package com.fanqie.media.iptv

import com.fanqie.media.core.CoreConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RankingPolicyTest {
    private val hour = 60L * 60L * 1_000L

    @Test
    fun missingTimestampAlwaysRefreshes() {
        assertTrue(RankingPolicy.needsRefresh(0L, 1_000L))
        assertTrue(RankingPolicy.needsRefresh(-5L, 1_000L))
    }

    @Test
    fun lessThanTwentyFourHoursKeepsRanking() {
        val now = 10 * 24 * hour
        assertFalse(RankingPolicy.needsRefresh(now - (24 * hour - 1), now))
        assertFalse(RankingPolicy.needsRefresh(now - hour, now))
        println("RANK_POLICY case=fresh age_ms=${hour} refresh=false")
    }

    @Test
    fun exactlyTwentyFourHoursRefreshes() {
        val now = 10 * 24 * hour
        assertTrue(RankingPolicy.needsRefresh(now - 24 * hour, now))
        assertEquals(24 * hour, RankingPolicy.ageMs(now - 24 * hour, now))
        println(
            "RANK_POLICY case=exactly_24h age_ms=${24 * hour} " +
                "interval_ms=${CoreConstants.RANK_REFRESH_INTERVAL_MS} refresh=true",
        )
    }

    @Test
    fun olderAndFutureTimestampsRefresh() {
        val now = 10 * 24 * hour
        assertTrue(RankingPolicy.needsRefresh(now - 48 * hour, now))
        assertTrue(RankingPolicy.needsRefresh(now + hour, now))
    }

    @Test
    fun intervalMatchesDecidedTwentyFourHours() {
        assertEquals(24L * 60L * 60L * 1_000L, CoreConstants.RANK_REFRESH_INTERVAL_MS)
        println(RankingPolicy.policyLine(0L, 1_000L))
    }
}
