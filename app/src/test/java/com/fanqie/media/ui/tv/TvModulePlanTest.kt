package com.fanqie.media.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * simple_ TV 端简洁模式：左轨集合 + 设置页按键状态机（纯逻辑，无 Android）。
 *
 * 钉死：
 * 1. 「设置」永远在左轨最后 —— 关不掉的门；
 * 2. 只剩一格内容 → 左轨整条收起；
 * 3. 遥控器没有拖拽，排序只能靠菜单键的上移/下移，且光标要跟着条目走；
 * 4. 返回键分层：菜单开着先关菜单，再返回才退页。
 */
class TvModulePlanTest {

    @Test
    fun personalPagesRespectModulesAndRemainReachable() {
        val pages = TvModulePlan.withPersonalPages(TvModulePlan.visible(all))
        assertEquals(listOf("首页", "直播", "点播", "音乐", "追更", "我的", "设置"), pages.map { it.label })
        val rail = TvRailFocusState(pages)
        pages.forEach {
            assertTrue(rail.moveVertical(1))
            assertEquals(it, rail.activate())
        }
        val liveOnly = TvModulePlan.visible(setOf(TvRailDestination.Live))
        assertEquals(liveOnly, TvModulePlan.withPersonalPages(liveOnly))
    }

    private val all = TvModulePlan.CONTENTS.toSet() + TvModulePlan.SETTINGS

    // music_：左轨默认多一格「音乐」（三端同一模块开关，默认开）。
    @Test
    fun `默认左轨是首页直播点播音乐加设置`() {
        assertEquals(
            listOf(
                TvRailDestination.Home,
                TvRailDestination.Live,
                TvRailDestination.Vod,
                TvRailDestination.Music,
                TvRailDestination.Settings,
            ),
            TvModulePlan.visible(all),
        )
    }

    @Test
    fun `关掉点播后左轨只剩两格内容加设置`() {
        val enabled = setOf(
            TvRailDestination.Home,
            TvRailDestination.Live,
            TvRailDestination.Settings,
        )
        assertEquals(
            listOf(
                TvRailDestination.Home,
                TvRailDestination.Live,
                TvRailDestination.Settings,
            ),
            TvModulePlan.visible(enabled),
        )
    }

    @Test
    fun `用户排过序就按用户的顺序画`() {
        val order = listOf(
            TvRailDestination.Vod,
            TvRailDestination.Home,
            TvRailDestination.Live,
        )
        assertEquals(
            listOf(
                TvRailDestination.Vod,
                TvRailDestination.Home,
                TvRailDestination.Live,
                // 用户没排过的格（音乐）按默认序补在后面。
                TvRailDestination.Music,
                TvRailDestination.Settings,
            ),
            TvModulePlan.visible(all, order),
        )
    }

    @Test
    fun `只剩一格内容时左轨整条收起`() {
        val only = setOf(TvRailDestination.Live, TvRailDestination.Settings)
        assertEquals(1, TvModulePlan.contentCount(only))
        assertFalse(TvModulePlan.showRail(only))
        assertTrue(TvModulePlan.showRail(all))
    }

    @Test
    fun `首选被关掉就退到还开着的第一个`() {
        val enabled = setOf(TvRailDestination.Vod, TvRailDestination.Settings)
        assertEquals(
            TvRailDestination.Vod,
            TvModulePlan.landing(enabled, TvRailDestination.Home),
        )
    }

    @Test
    fun `一格都没开时兜底回首页`() {
        assertEquals(TvRailDestination.Home, TvModulePlan.landing(emptySet(), null))
    }
}

/** 设置页按键状态机（行数 = 三格内容 + 最后一行「打开 App 先进」= 4）。 */
class TvSettingsMachineTest {

    private val rows = 4

    @Test
    fun `上下键循环移焦点`() {
        val m = TvSettingsMachine()
        m.onKey(TvSettingKey.Down, rows)
        m.onKey(TvSettingKey.Down, rows)
        assertEquals(2, m.focus)
        m.onKey(TvSettingKey.Up, rows)
        assertEquals(1, m.focus)
        // 再上三下：1→0，到顶绕回最后一行 3，再回到 2。
        m.onKey(TvSettingKey.Up, rows)
        assertEquals(0, m.focus)
        m.onKey(TvSettingKey.Up, rows)
        assertEquals(3, m.focus)
        m.onKey(TvSettingKey.Up, rows)
        assertEquals(2, m.focus)
    }

    @Test
    fun `OK 在内容行是开关，在最后一行是换先进哪格`() {
        val m = TvSettingsMachine()
        assertEquals(TvSettingEffect.ToggleRow, m.onKey(TvSettingKey.Ok, rows))
        m.onKey(TvSettingKey.Down, rows)
        m.onKey(TvSettingKey.Down, rows)
        m.onKey(TvSettingKey.Down, rows)
        assertEquals(TvSettingEffect.CycleEntry, m.onKey(TvSettingKey.Ok, rows))
    }

    @Test
    fun `菜单键只在内容行叫出动作菜单`() {
        val m = TvSettingsMachine()
        m.onKey(TvSettingKey.Menu, rows)
        assertTrue(m.inMenu())
        val m2 = TvSettingsMachine()
        m2.onKey(TvSettingKey.Down, rows)
        m2.onKey(TvSettingKey.Down, rows)
        m2.onKey(TvSettingKey.Down, rows)
        m2.onKey(TvSettingKey.Menu, rows)
        assertFalse(m2.inMenu())
    }

    @Test
    fun `菜单里 OK 执行上移且光标跟着走`() {
        val m = TvSettingsMachine()
        m.onKey(TvSettingKey.Down, rows)
        m.onKey(TvSettingKey.Menu, rows)
        assertEquals(TvSettingEffect.MoveUp, m.onKey(TvSettingKey.Ok, rows))
        assertEquals(0, m.focus)
        assertFalse(m.inMenu())
    }

    @Test
    fun `菜单里左右键循环选项`() {
        val m = TvSettingsMachine()
        m.onKey(TvSettingKey.Menu, rows)
        assertEquals(0, m.menu)
        m.onKey(TvSettingKey.Left, rows)
        assertEquals(2, m.menu)
        m.onKey(TvSettingKey.Right, rows)
        assertEquals(0, m.menu)
        m.onKey(TvSettingKey.Right, rows)
        assertEquals(1, m.menu)
    }

    @Test
    fun `返回键分层：先关菜单再退页`() {
        val m = TvSettingsMachine()
        m.onKey(TvSettingKey.Menu, rows)
        assertEquals(TvSettingEffect.CloseMenu, m.onKey(TvSettingKey.Back, rows))
        assertFalse(m.inMenu())
        assertEquals(TvSettingEffect.Exit, m.onKey(TvSettingKey.Back, rows))
    }

    @Test
    fun `菜单第三项是隐藏这一格`() {
        val m = TvSettingsMachine()
        m.onKey(TvSettingKey.Menu, rows)
        m.onKey(TvSettingKey.Right, rows)
        m.onKey(TvSettingKey.Right, rows)
        assertEquals(TvSettingEffect.HideRow, m.onKey(TvSettingKey.Ok, rows))
    }
}
