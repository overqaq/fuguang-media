package com.fanqie.media.ui.phone
object ModulePlan {
    val UNSHIPPED: Set<FanqieTab> = setOf(FanqieTab.JAV)
    val MODULES: List<FanqieTab> = listOf(FanqieTab.LIVE, FanqieTab.MOVIE, FanqieTab.SERIES, FanqieTab.ANIME, FanqieTab.SHORTDRAMA, FanqieTab.MANGA, FanqieTab.MUSIC, FanqieTab.JAV).filterNot { it in UNSHIPPED }
    val ALWAYS: List<FanqieTab> = listOf(FanqieTab.PROFILE)
    fun visible(enabled: Set<FanqieTab>): List<FanqieTab> = MODULES.filter { it in enabled } + ALWAYS
    fun moduleCount(enabled: Set<FanqieTab>): Int = MODULES.count { it in enabled }
    fun showBottomBar(enabled: Set<FanqieTab>): Boolean = visible(enabled).isNotEmpty()
    fun canRest(enabled: Set<FanqieTab>, tab: FanqieTab): Boolean = tab in visible(enabled)
    fun landing(enabled: Set<FanqieTab>, preferred: FanqieTab?): FanqieTab {
        val open = MODULES.filter { it in enabled }
        return if (preferred != null && preferred != FanqieTab.PROFILE && preferred in open) {
            preferred
        } else { FanqieTab.PROFILE }
    }
}
