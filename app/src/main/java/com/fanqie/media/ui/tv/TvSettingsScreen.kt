package com.fanqie.media.ui.tv
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import kotlinx.coroutines.delay
@Composable fun TvSettingsScreen(
    spec: TvSizeSpec,
    rows: List<TvRailDestination>,
    enabled: Set<TvRailDestination>,
    railPreview: List<TvRailDestination>,
    entryLabel: String,
    onToggle: (TvRailDestination) -> Unit,
    onMove: (Int, Int) -> Unit,
    onHide: (TvRailDestination) -> Unit,
    onCycleEntry: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenMore: () -> Unit = {},) {
    val machine = remember { TvSettingsMachine(extraRows = 1) }
    var focus by remember { mutableStateOf(0) }
    var menu by remember { mutableStateOf(-1) }
    var hintVisible by remember { mutableStateOf(true) }
    val rowCount = rows.size + 2
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val safeH = with(density) { spec.overscanHorizontalDp(config.screenWidthDp).dp }
    val safeV = with(density) { spec.overscanVerticalDp(config.screenHeightDp).dp }
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { requester.requestFocus() }
    LaunchedEffect(Unit) { delay(TvModulePlan.HINT_DWELL_MS); hintVisible = false }
    fun send(key: TvSettingKey) {
        when (machine.onKey(key, rowCount)) {
            TvSettingEffect.ToggleRow -> onToggle(rows[machine.focus])
            TvSettingEffect.CycleEntry -> onCycleEntry()
            TvSettingEffect.MoveUp -> if (machine.focus > 0) onMove(machine.focus, machine.focus - 1)
            TvSettingEffect.MoveDown ->
                if (machine.focus < rows.size - 1) onMove(machine.focus, machine.focus + 1)
            TvSettingEffect.HideRow ->
                if (machine.focus in rows.indices) onHide(rows[machine.focus])
            TvSettingEffect.CloseMenu -> Unit
            TvSettingEffect.OpenMore -> onOpenMore()
            TvSettingEffect.Exit -> onExit()
            TvSettingEffect.None -> Unit
        }
        focus = machine.focus
        menu = machine.menu
    }
    androidx.activity.compose.BackHandler { send(TvSettingKey.Back) }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val key = when (tvKeyActionOf(event.key)) {
                    TvKeyAction.DpadUp -> TvSettingKey.Up
                    TvKeyAction.DpadDown -> TvSettingKey.Down
                    TvKeyAction.DpadLeft -> TvSettingKey.Left
                    TvKeyAction.DpadRight -> TvSettingKey.Right
                    TvKeyAction.Confirm -> TvSettingKey.Ok
                    TvKeyAction.Menu -> TvSettingKey.Menu
                    TvKeyAction.Back -> TvSettingKey.Back
                    else -> return@onPreviewKeyEvent false
                }
                send(key)
                true
            }.focusRequester(requester).focusable(),) {
        Row(modifier = Modifier.fillMaxSize().padding(horizontal = safeH, vertical = safeV), horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXxl)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "你想看什么", style = TvType.PageTitle, color = TvPalette.OnSurface)
                Spacer(modifier = Modifier.height(TvDimens.SpaceXl))
                Column(verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceL)) {
                    (rows + TvModulePlan.SETTINGS).chunked(2).forEachIndexed { rowIndex, group ->
                        Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceL)) {
                            group.forEachIndexed { colIndex, dest -> val index = rowIndex * 2 + colIndex
                                val canFocus = dest != TvModulePlan.SETTINGS && index < rows.size
                                EntryCard(
                                    dest = dest, on = dest in enabled, focused = canFocus && focus == index && menu < 0,
                                    permanent = dest == TvModulePlan.SETTINGS, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(TvDimens.B1PageMargin))
                MoreEntryRow(focused = focus == rows.size && menu < 0)
                Spacer(modifier = Modifier.height(TvDimens.SpaceM))
                EntryWhenRow(value = entryLabel, focused = focus == rows.size + 1 && menu < 0)
            }
            Column(modifier = Modifier.width(TvDimens.SettingPreviewWidth).padding(top = TvDimens.SpaceM)) {
                Text(text = "你的导航会长这样", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
                Spacer(modifier = Modifier.height(TvDimens.SpaceXl))
                Column(
                    modifier = Modifier.fillMaxWidth().background(TvPalette.Surface2, TvShapes.Card).padding(TvDimens.SpaceM),
                    verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs),) {
                    railPreview.forEachIndexed { index, dest -> RailPreviewRow(dest = dest, selected = index == 0)
                    }
                }
                Spacer(modifier = Modifier.height(TvDimens.SpaceXl))
                Box(modifier = Modifier.alpha(if (hintVisible) 1f else 0f)) {
                    Text(text = "菜单键 · 排序或移出\n返回键 · 完成设置", style = TvType.Hint, color = TvPalette.OnSurfaceVariant)
                }
            }
        }
        if (menu >= 0) {
            Box(modifier = Modifier.fillMaxSize().background(TvPalette.ScrimHero), contentAlignment = Alignment.Center) {
                Column(
                    modifier = Modifier.width(TvDimens.SettingMenuWidth).background(TvPalette.Surface2, TvShapes.Panel).padding(TvDimens.SpaceXl),
                    verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS),) {
                    Text(text = rows.getOrNull(focus)?.label.orEmpty(), style = TvType.SectionTitle, color = TvPalette.OnSurface)
                    machine.menuItems.forEachIndexed { index, label -> Box(
                            modifier = Modifier.fillMaxWidth().background(if (menu == index) TvPalette.Surface3 else Color.Transparent, TvShapes.Control)
                                .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),) {
                            Text(
                                text = label,
                                style = TvType.CardTitle,
                                color = if (menu == index) {
                                    TvPalette.OnSurface
                                } else { TvPalette.OnSurfaceVariant },)
                        }
                    }
                }
            }
        }
    }
}
@Composable private fun EntryCard(dest: TvRailDestination, on: Boolean, focused: Boolean, permanent: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.height(TvDimens.SettingCardHeight).background(if (focused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card).tvFocusRing(focused = focused).padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceL),
        verticalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(tvRailIconOf(dest)), contentDescription = null,
                tint = if (focused) TvPalette.Primary else TvPalette.OnSurfaceVariant, modifier = Modifier.size(TvDimens.SettingIconSize))
            Spacer(modifier = Modifier.width(TvDimens.SpaceM))
            Text(text = dest.label, style = TvType.SectionTitle, color = TvPalette.OnSurface)
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (permanent) {
                Text(text = "一直显示", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            } else {
                Text(text = if (on) "已开启" else "已关闭", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
                Spacer(modifier = Modifier.weight(1f))
                Toggle(on = on)
            }
        }
    }
}
@Composable private fun Toggle(on: Boolean) {
    val stateMs = TvMotionTokens.STATE_CHANGE_DURATION_MS ?: 0
    val track by animateColorAsState(targetValue = if (on) TvPalette.Primary else TvPalette.Surface3, animationSpec = tween(stateMs), label = "settingTrack")
    val ring by animateColorAsState(targetValue = if (on) Color.Transparent else TvPalette.ToggleOffRing, animationSpec = tween(stateMs), label = "settingRing")
    val knobColor by animateColorAsState(targetValue = if (on) TvPalette.OnPrimary else TvPalette.OnSurfaceVariant, animationSpec = tween(stateMs), label = "settingKnob")
    val travel by animateDpAsState(
        targetValue = if (on) {
            TvDimens.SettingPillWidth - TvDimens.SettingPillHeight
        } else { 0.dp },
        animationSpec = tween(stateMs),
        label = "settingKnobTravel",)
    val pillShape = RoundedCornerShape(TvDimens.SettingPillHeight)
    Box(
        modifier = Modifier.width(TvDimens.SettingPillWidth).height(TvDimens.SettingPillHeight).background(track, pillShape)
            .border(TvDimens.ToggleStrokeWidth, ring, pillShape).padding(TvDimens.SpaceXs),) {
        Box(
            modifier = Modifier.offset(x = travel).size(TvDimens.SettingPillHeight - TvDimens.SpaceXs * 2)
                .background(knobColor, RoundedCornerShape(TvDimens.SettingPillHeight)),)
    }
}
@Composable private fun MoreEntryRow(focused: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().height(TvDimens.SettingRowHeight).background(if (focused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card).tvFocusRing(focused = focused).padding(horizontal = TvDimens.B1PageMargin),
        verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = "更多设置", style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1)
            Text(text = "众包上报 · 协议与隐私 · 片源管理", style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1)
        }
        Text(text = "OK 进入", style = TvType.Label, color = TvPalette.Primary)
    }
}
@Composable private fun EntryWhenRow(value: String, focused: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().height(TvDimens.SettingRowHeight).background(if (focused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card).tvFocusRing(focused = focused).padding(horizontal = TvDimens.B1PageMargin),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text = "打开就进", style = TvType.CardTitle, color = TvPalette.OnSurface, modifier = Modifier.weight(1f))
        Text(text = value, style = TvType.CardTitle, color = TvPalette.Primary)
    }
}
@Composable private fun RailPreviewRow(dest: TvRailDestination, selected: Boolean) {
    val contentColor = if (selected) TvPalette.Primary else TvPalette.OnSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth().height(TvDimens.SettingPreviewRowHeight).background(if (selected) TvPalette.PrimaryContainer else Color.Transparent, TvShapes.Control).padding(horizontal = TvDimens.SpaceL),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(painter = painterResource(tvRailIconOf(dest)), contentDescription = null, tint = contentColor, modifier = Modifier.size(TvDimens.SettingPreviewIconSize))
        Spacer(modifier = Modifier.width(TvDimens.PreviewIconGap))
        Text(text = dest.label, style = TvType.BodySecondary, color = contentColor)
    }
}
