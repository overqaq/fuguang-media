package com.fanqie.media.iptv
data class SwitchCoverFields(val switching: Boolean, val switchingTo: String?)
object SwitchCoverPolicy {
    const val KEEP_LAST_FRAME = true
    fun begin(channelName: String): SwitchCoverFields = SwitchCoverFields(switching = true, switchingTo = channelName)
    fun end(): SwitchCoverFields = SwitchCoverFields(switching = false, switchingTo = null)
    fun overlayVisible(switching: Boolean, playerAvailable: Boolean): Boolean = switching && playerAvailable
}
