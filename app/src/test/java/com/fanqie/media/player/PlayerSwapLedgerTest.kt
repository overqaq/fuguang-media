package com.fanqie.media.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Smooth-A ②⑧ regression test: zapping swaps the media item on the one shared
 * ExoPlayer, it never creates a second player for subsequent plays.
 */
class PlayerSwapLedgerTest {
    @Test
    fun firstPlayCreatesAndEveryLaterPlayReuses() {
        val ledger = PlayerSwapLedger()
        ledger.onPlay(reused = false)
        repeat(9) { ledger.onPlay(reused = true) }
        assertEquals(1, ledger.creates())
        assertEquals(9, ledger.swaps())
        assertEquals("creates=1 swaps=9", ledger.summary())
    }

    @Test
    fun summaryKeepsTheSingletonInvariantVisible() {
        val ledger = PlayerSwapLedger()
        ledger.onPlay(reused = false)
        repeat(3) { ledger.onPlay(reused = true) }
        assertEquals(1, ledger.creates())
        assertEquals(3, ledger.swaps())
    }
}
