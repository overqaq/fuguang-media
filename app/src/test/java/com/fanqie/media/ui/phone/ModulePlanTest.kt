package com.fanqie.media.ui.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * simple_（简洁模式）：模块开关的纯逻辑单测。
 *
 * 钉死四件事（2026-12-23 老板口径：首页要一直存在）：
 * 1. 默认全开 —— 老用户升级后导航还是原来 5 格；
 * 2. 「我的」/综合首页永远在导航里 —— 它是回设置的门，关不掉；
 * 3. 只开一个模块（只看直播/只看电影）时底栏也不收起，首页常驻可达；
 * 4. 默认落点是综合首页；只有显式选了「打开就进」且该模块开着时才直达模块。
 */
class ModulePlanTest {

    private val all = ModulePlan.MODULES.toSet() + FanqieTab.PROFILE

    @Test
    fun `默认全开时导航八格（含动漫短剧漫画与音乐）且显示`() {
        assertEquals(
            listOf(
                FanqieTab.LIVE,
                FanqieTab.MOVIE,
                FanqieTab.SERIES,
                FanqieTab.ANIME,
                // duanju_：短剧板块上导航（2026-12-24 开工，手机默认竖屏）。
                FanqieTab.SHORTDRAMA,
                // manga_：漫画板块上导航（手机 + 平板；TV 面不接）。
                FanqieTab.MANGA,
                // music_：音乐板块上导航（三端同一模块开关，默认开）。
                FanqieTab.MUSIC,
                FanqieTab.PROFILE,
            ),
            ModulePlan.visible(all),
        )
        assertTrue(ModulePlan.showBottomBar(all))
    }

    @Test
    fun `JAV 暂时不上线——开关里开了也不出现在导航`() {
        // 主人 2026-12-20：不打算上 JAV。老用户存过「开着 JAV」也不能再长出来。
        val withJav = ModulePlan.MODULES.toSet() + FanqieTab.JAV + FanqieTab.PROFILE
        assertFalse(ModulePlan.visible(withJav).contains(FanqieTab.JAV))
        assertFalse(ModulePlan.MODULES.contains(FanqieTab.JAV))
        // 以前把「打开就进」设在 JAV 的人，退到综合首页，不能停在空白页。
        assertEquals(FanqieTab.PROFILE, ModulePlan.landing(withJav, FanqieTab.JAV))
        assertFalse(ModulePlan.canRest(withJav, FanqieTab.JAV))
    }

    @Test
    fun `关掉的模块不再出现在导航里`() {
        val enabled = setOf(FanqieTab.LIVE, FanqieTab.SERIES, FanqieTab.PROFILE)
        assertEquals(listOf(FanqieTab.LIVE, FanqieTab.SERIES, FanqieTab.PROFILE), ModulePlan.visible(enabled))
    }

    @Test
    fun `我的永远在导航里哪怕模块全关`() {
        assertEquals(listOf(FanqieTab.PROFILE), ModulePlan.visible(emptySet()))
        assertTrue(ModulePlan.showBottomBar(emptySet()))
    }

    @Test
    fun `只开一个模块时底栏也不收起`() {
        val only = setOf(FanqieTab.LIVE, FanqieTab.PROFILE)
        assertEquals(1, ModulePlan.moduleCount(only))
        assertTrue(ModulePlan.showBottomBar(only))
        assertTrue(ModulePlan.showBottomBar(setOf(FanqieTab.LIVE, FanqieTab.MOVIE, FanqieTab.PROFILE)))
        // 只选直播时首页仍在可见导航里，且可以停留。
        assertTrue(FanqieTab.PROFILE in ModulePlan.visible(only))
        assertTrue(ModulePlan.canRest(only, FanqieTab.PROFILE))
        assertTrue(ModulePlan.canRest(only, FanqieTab.LIVE))
        assertFalse(ModulePlan.canRest(only, FanqieTab.MOVIE))
    }

    @Test
    fun `默认落点是综合首页`() {
        assertEquals(FanqieTab.PROFILE, ModulePlan.landing(all, null))
        assertEquals(FanqieTab.PROFILE, ModulePlan.landing(setOf(FanqieTab.LIVE, FanqieTab.PROFILE), null))
        assertEquals(FanqieTab.PROFILE, ModulePlan.landing(emptySet(), null))
    }

    @Test
    fun `显式首选模块开着就直达该模块`() {
        assertEquals(FanqieTab.SERIES, ModulePlan.landing(all, FanqieTab.SERIES))
        assertEquals(FanqieTab.LIVE, ModulePlan.landing(setOf(FanqieTab.LIVE, FanqieTab.PROFILE), FanqieTab.LIVE))
    }

    @Test
    fun `首选被关掉就退到综合首页`() {
        val enabled = setOf(FanqieTab.SERIES, FanqieTab.PROFILE)
        assertEquals(FanqieTab.PROFILE, ModulePlan.landing(enabled, FanqieTab.LIVE))
    }

    @Test
    fun `首选是首页时仍落首页`() {
        assertEquals(FanqieTab.PROFILE, ModulePlan.landing(all, FanqieTab.PROFILE))
    }

    @Test
    fun `导航常驻后首页总是可停留`() {
        val only = setOf(FanqieTab.LIVE, FanqieTab.PROFILE)
        assertTrue(ModulePlan.canRest(only, FanqieTab.PROFILE))
        assertTrue(ModulePlan.canRest(all, FanqieTab.PROFILE))
        assertTrue(ModulePlan.canRest(all, FanqieTab.MOVIE))
    }
}
