package com.fanqie.media.ui.tv
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
enum class TvProfileSection { History, Favorites }
@Composable fun TvProfileScreen(
    state: VodProfileUi, onOpenHistory: (VodHistoryUi) -> Unit, onOpenFavorite: (VodFavoriteUi) -> Unit, onMoveFavorite: (VodFavoriteUi, Int) -> Unit,
    onRemoveFavorite: (VodFavoriteUi) -> Unit, onOpenSources: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
    onRemoveHistory: (VodHistoryUi) -> Unit = {}, onClearHistory: () -> Unit = {}) {
    var section by remember { mutableStateOf(TvProfileSection.History) }
    var cursor by remember { mutableStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    var clearArmed by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val requester = remember { FocusRequester() }
    val history = state.history
    val favorites = state.favorites
    val itemCount = if (section == TvProfileSection.History) history.size else favorites.size
    val lastRow = itemCount + 1
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    LaunchedEffect(section, itemCount) { cursor = cursor.coerceIn(0, lastRow); clearArmed = false }
    LaunchedEffect(cursor) { if (cursor != 0) clearArmed = false }
    LaunchedEffect(clearArmed) {
        if (clearArmed) {
            kotlinx.coroutines.delay(TvTimers.LONG_PRESS_COOLDOWN_MS)
            clearArmed = false
        }
    }
    LaunchedEffect(cursor, section, itemCount) {
        runCatching { listState.scrollToItem(cursor.coerceAtLeast(0)) }
    }
    BackHandler { onBack() }
    fun send(action: TvKeyAction): Boolean = when (action) {
        TvKeyAction.DpadUp -> { cursor = if (cursor > 0) cursor - 1 else lastRow; true }
        TvKeyAction.DpadDown -> { cursor = if (cursor < lastRow) cursor + 1 else 0; true }
        TvKeyAction.DpadLeft -> when {
            cursor == 0 -> {
                section = TvProfileSection.History
                cursor = 0
                true
            }
            section == TvProfileSection.Favorites && cursor in 1..itemCount -> { onMoveFavorite(favorites[cursor - 1], -1); true } else -> false
        }
        TvKeyAction.DpadRight -> when {
            cursor == 0 -> {
                section = TvProfileSection.Favorites
                cursor = 0
                true
            }
            section == TvProfileSection.Favorites && cursor in 1..itemCount -> { onMoveFavorite(favorites[cursor - 1], 1); true } else -> false
        }
        TvKeyAction.Confirm -> {
            when {
                cursor == 0 -> section = if (section == TvProfileSection.History) {
                    TvProfileSection.Favorites
                } else { TvProfileSection.History }
                section == TvProfileSection.History && cursor in 1..itemCount -> onOpenHistory(history[cursor - 1])
                section == TvProfileSection.Favorites && cursor in 1..itemCount -> onOpenFavorite(favorites[cursor - 1])
                else -> onOpenSources()
            }
            true
        }
        TvKeyAction.Menu -> {
            when {
                section == TvProfileSection.Favorites && cursor in 1..itemCount -> {
                    onRemoveFavorite(favorites[cursor - 1])
                    true
                }
                section == TvProfileSection.History && cursor in 1..itemCount -> {
                    onRemoveHistory(history[cursor - 1])
                    true
                }
                section == TvProfileSection.History && cursor == 0 && history.isNotEmpty() -> {
                    if (clearArmed) {
                        clearArmed = false
                        onClearHistory()
                    } else {
                        clearArmed = true
                    }
                    true
                }
                else -> false
            }
        }
        TvKeyAction.Back -> { onBack(); true } else -> false
    }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(requester).onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                send(tvKeyActionOf(event.key))
            }.focusable(),) {
        LazyColumn(
            state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceL),
            verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
            item(key = "profile-header") {
                Column {
                    Text(text = stringResource(R.string.vod_profile_title), style = TvType.PageTitle, color = TvPalette.OnSurface)
                    Spacer(modifier = Modifier.height(TvDimens.SpaceM))
                    Row(
                        modifier = Modifier.fillMaxWidth().background(if (cursor == 0 && focused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card).tvFocusRing(focused = cursor == 0 && focused).padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceM),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceL), verticalAlignment = Alignment.CenterVertically) {
                        ProfileTabChip(label = stringResource(R.string.vod_profile_history), selected = section == TvProfileSection.History, count = history.size)
                        ProfileTabChip(label = stringResource(R.string.vod_profile_favorites), selected = section == TvProfileSection.Favorites, count = favorites.size)
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = when {
                                clearArmed -> "再按一次菜单键确认清空全部历史"
                                section == TvProfileSection.History && history.isNotEmpty() -> "左右切换 · 菜单键清空历史"
                                else -> "左右键切换"
                            },
                            style = TvType.Aux,
                            color = if (clearArmed) TvPalette.Warning else TvPalette.OnSurfaceVariant,
                        )
                    }
                }
            }
            if (itemCount == 0) {
                item(key = "profile-empty") {
                    Text(
                        text = if (state.loading) {
                            "正在读取…"
                        } else if (section == TvProfileSection.History) {
                            "暂无观看记录"
                        } else { "暂无收藏" },
                        style = TvType.BodySecondary,
                        color = TvPalette.OnSurfaceVariant,
                        modifier = Modifier.padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceL),)
                }
            }
            items(itemCount, key = { "$section-$it" }) { index -> val row = index + 1
                val isFocused = focused && cursor == row
                if (section == TvProfileSection.History) {
                    val item = history.getOrNull(index) ?: return@items
                    ProfileRow(title = item.title, subtitle = item.progressLabel, hint = if (isFocused) "OK 继续观看 · 菜单键删除" else null, focused = isFocused)
                } else {
                    val item = favorites.getOrNull(index) ?: return@items
                    ProfileRow(title = item.title, subtitle = "第 ${index + 1} 位", hint = if (isFocused) "OK 打开 · 左右调序 · 菜单移除" else null, focused = isFocused)
                }
            }
            item(key = "profile-sources") {
                val row = lastRow
                val isFocused = focused && cursor == row
                ProfileRow(
                    title = stringResource(R.string.vod_sources_title), subtitle = stringResource(R.string.vod_sources_subtitle),
                    hint = if (isFocused) "OK 进入片源管理" else null, focused = isFocused)
            }
        }
    }
}
@Composable private fun ProfileTabChip(label: String, selected: Boolean, count: Int) {
    Row(
        modifier = Modifier.background(if (selected) TvPalette.PrimaryContainer else TvPalette.Bg, TvShapes.Control).padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text = label, style = TvType.CardTitle, color = if (selected) TvPalette.Primary else TvPalette.OnSurfaceVariant, maxLines = 1)
        Spacer(modifier = Modifier.width(TvDimens.SpaceS))
        Text(text = count.toString(), style = TvType.Aux, color = if (selected) TvPalette.Primary else TvPalette.OnSurfaceVariant)
    }
}
@Composable private fun ProfileRow(title: String, subtitle: String, hint: String?, focused: Boolean) {
    Column(
        modifier = Modifier.fillMaxWidth().background(if (focused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card).tvFocusRing(focused = focused)
            .padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceM),) {
        Text(text = title, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
        Text(text = subtitle, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (hint != null) {
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
            Text(text = hint, style = TvType.Aux, color = TvPalette.Primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
