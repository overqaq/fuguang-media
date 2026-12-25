package com.fanqie.media.player
class PlayerSwapLedger {
    private var creates = 0
    private var swaps = 0
    @Synchronized
    fun onPlay(reused: Boolean) { if (reused) swaps += 1 else creates += 1 }
    @Synchronized
    fun creates(): Int = creates
    @Synchronized
    fun swaps(): Int = swaps
    @Synchronized
    fun summary(): String = "creates=$creates swaps=$swaps"
}
