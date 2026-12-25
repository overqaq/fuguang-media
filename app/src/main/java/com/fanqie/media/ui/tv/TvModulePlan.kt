package com.fanqie.media.ui.tv
import com.fanqie.media.R
internal fun tvRailIconOf(dest: TvRailDestination): Int = when (dest) {
    TvRailDestination.Home -> R.drawable.ic_nav_home
    TvRailDestination.Live -> R.drawable.ic_tab_live
    TvRailDestination.Vod -> R.drawable.ic_nav_vod
    TvRailDestination.Music -> R.drawable.ic_tab_music
    TvRailDestination.Settings -> R.drawable.ic_nav_settings
    TvRailDestination.Mine -> R.drawable.ic_tab_profile
    TvRailDestination.Following -> R.drawable.ic_tab_series
}
object TvModulePlan {
    val CONTENTS: List<TvRailDestination> = listOf(TvRailDestination.Home, TvRailDestination.Live, TvRailDestination.Vod, TvRailDestination.Music)
    val SETTINGS: TvRailDestination = TvRailDestination.Settings
    const val HINT_DWELL_MS = 3_000L
    fun visible(enabled: Set<TvRailDestination>, order: List<TvRailDestination> = CONTENTS): List<TvRailDestination> {
        val open = CONTENTS.filter { it in enabled }
        val ordered = order.filter { it in open } + open.filter { it !in order }
        return ordered + SETTINGS
    }
    fun withPersonalPages(visible: List<TvRailDestination>): List<TvRailDestination> {
        if (TvRailDestination.Vod !in visible) return visible
        return visible.filterNot { it == SETTINGS } + listOf(TvRailDestination.Following, TvRailDestination.Mine, SETTINGS)
    }
    fun contentCount(enabled: Set<TvRailDestination>): Int = CONTENTS.count { it in enabled }
    fun showRail(enabled: Set<TvRailDestination>): Boolean = contentCount(enabled) > 1
    fun landing(enabled: Set<TvRailDestination>, preferred: TvRailDestination?): TvRailDestination {
        val open = CONTENTS.filter { it in enabled }
        return if (preferred != null && preferred in open) {
            preferred
        } else { open.firstOrNull() ?: TvRailDestination.Home }
    }
}
enum class TvSettingKey { Up, Down, Left, Right, Ok, Menu, Back }
sealed interface TvSettingEffect {
    data object None : TvSettingEffect
    data object ToggleRow : TvSettingEffect
    data object CycleEntry : TvSettingEffect
    data object MoveUp : TvSettingEffect
    data object MoveDown : TvSettingEffect
    data object HideRow : TvSettingEffect
    data object CloseMenu : TvSettingEffect
    data object OpenMore : TvSettingEffect
    data object Exit : TvSettingEffect
}
class TvSettingsMachine(private val extraRows: Int = 0) {
    var focus: Int = 0
        private set
    var menu: Int = -1
        private set
    val menuItems: List<String> = listOf("上移", "下移", "移出导航")
    fun inMenu(): Boolean = menu >= 0
    fun contentRows(rowCount: Int): Int = (rowCount - 1 - extraRows).coerceAtLeast(0)
    fun onEntryRow(rowCount: Int): Boolean = focus >= rowCount - 1
    fun onActionRow(rowCount: Int): Boolean = !onEntryRow(rowCount) && focus >= contentRows(rowCount)
    fun onKey(key: TvSettingKey, rowCount: Int): TvSettingEffect {
        if (rowCount <= 0) return TvSettingEffect.None
        if (focus >= rowCount) focus = rowCount - 1
        if (inMenu()) {
            return when (key) {
                TvSettingKey.Left -> { menu = (menu - 1 + menuItems.size) % menuItems.size; TvSettingEffect.None }
                TvSettingKey.Right -> { menu = (menu + 1) % menuItems.size; TvSettingEffect.None }
                TvSettingKey.Up, TvSettingKey.Down -> TvSettingEffect.None
                TvSettingKey.Menu -> TvSettingEffect.None
                TvSettingKey.Ok -> when (menu) {
                    0 -> {
                        if (focus > 0) focus--
                        TvSettingEffect.MoveUp
                    }
                    1 -> {
                        if (focus < contentRows(rowCount) - 1) focus++
                        TvSettingEffect.MoveDown
                    }
                    else -> TvSettingEffect.HideRow
                }.also { menu = -1 }
                TvSettingKey.Back -> { menu = -1; TvSettingEffect.CloseMenu }
            }
        }
        return when (key) {
            TvSettingKey.Up -> { focus = if (focus > 0) focus - 1 else rowCount - 1; TvSettingEffect.None }
            TvSettingKey.Down -> { focus = (focus + 1) % rowCount; TvSettingEffect.None }
            TvSettingKey.Menu -> if (onEntryRow(rowCount) || onActionRow(rowCount)) {
                TvSettingEffect.None
            } else { menu = 0; TvSettingEffect.None }
            TvSettingKey.Ok -> when {
                onEntryRow(rowCount) -> TvSettingEffect.CycleEntry
                onActionRow(rowCount) -> TvSettingEffect.OpenMore
                else -> TvSettingEffect.ToggleRow
            }
            TvSettingKey.Left, TvSettingKey.Right ->
                if (onEntryRow(rowCount)) TvSettingEffect.CycleEntry else TvSettingEffect.None
            TvSettingKey.Back -> TvSettingEffect.Exit
        }
    }
}
