package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
@Composable fun VodProfileScreen(
    state: VodProfileUi, onOpenHistory: (VodHistoryUi) -> Unit, onOpenFavorite: (VodFavoriteUi) -> Unit, onMoveFavorite: (VodFavoriteUi, Int) -> Unit,
    onRemoveFavorite: (VodFavoriteUi) -> Unit, onOpenSources: () -> Unit, onOpenSettings: () -> Unit, modifier: Modifier = Modifier,
    onRemoveHistory: (VodHistoryUi) -> Unit = {}, onClearHistory: () -> Unit = {},
    onShelf: (() -> Unit)? = null, onSongs: (() -> Unit)? = null, onDiscover: (() -> Unit)? = null) {
    var section by rememberSaveable { mutableStateOf(PROFILE_HISTORY) }
    Column(
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(modifier = Modifier.widthIn(max = 840.dp).fillMaxSize()) {
        Row(modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.vod_profile_title), style = MaterialTheme.typography.headlineSmall, color = FanqieColors.OnSurface,
                modifier = Modifier.weight(1f))
            Row(
                modifier = Modifier.heightIn(min = Space.xxxl).clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpenSettings).padding(horizontal = Space.xs),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = Icons.Rounded.Settings, contentDescription = null, tint = FanqieColors.OnSurfaceVariant, modifier = Modifier.size(20.dp))
                Text(text = stringResource(R.string.settings_entry), style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnSurfaceVariant)
            }
        }
        Column(modifier = Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.xs)) {
            Row(modifier = Modifier.fillMaxWidth().height(56.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                ProfileTab(
                    label = stringResource(R.string.vod_profile_history),
                    selected = section == PROFILE_HISTORY,
                    onClick = { section = PROFILE_HISTORY },)
                ProfileTab(
                    label = stringResource(R.string.vod_profile_favorites),
                    selected = section == PROFILE_FAVORITES,
                    onClick = { section = PROFILE_FAVORITES },)
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(FanqieColors.OutlineVariant))
        }
        if (onShelf != null || onSongs != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                if (onShelf != null) {
                    Surface(
                        onClick = onShelf,
                        shape = RoundedCornerShape(14.dp),
                        color = FanqieColors.CinemaGlass,
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                    ) {
                        Row(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                            Text("漫画书架", style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                            Icon(Icons.Rounded.KeyboardArrowRight, null, tint = FanqieColors.Primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                if (onSongs != null) {
                    Surface(
                        onClick = onSongs,
                        shape = RoundedCornerShape(14.dp),
                        color = FanqieColors.CinemaGlass,
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                    ) {
                        Row(Modifier.padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                            Text("音乐收藏", style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                            Icon(Icons.Rounded.KeyboardArrowRight, null, tint = FanqieColors.Primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (section) {
                PROFILE_FAVORITES -> FavoriteList(favorites = state.favorites, onOpen = onOpenFavorite, onMove = onMoveFavorite, onRemove = onRemoveFavorite, onDiscover = onDiscover)
                else -> HistoryList(history = state.history, onOpen = onOpenHistory, onRemove = onRemoveHistory, onClearAll = onClearHistory, onDiscover = onDiscover)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp).clickable(onClick = onOpenSources).padding(horizontal = Space.l),
            verticalAlignment = Alignment.CenterVertically,) {
            Text(
                text = stringResource(R.string.vod_sources_entry), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant,
                modifier = Modifier.weight(1f))
            Icon(imageVector = Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = FanqieColors.OnSurfaceVariant, modifier = Modifier.size(18.dp))
        }
        }
    }
}
@Composable private fun ProfileTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxHeight().selectable(selected = selected, role = Role.Tab, onClick = onClick,), contentAlignment = Alignment.Center) {
        Text(
            text = label,
            style = if (selected) {
                FanqieText.SectionTitle
            } else { MaterialTheme.typography.bodyLarge },
            color = if (selected) FanqieColors.Primary else FanqieColors.OnSurfaceVariant,)
        if (selected) { Box(modifier = Modifier.align(Alignment.BottomCenter).width(24.dp).height(3.dp).background(FanqieColors.Primary, RoundedCornerShape(2.dp))) }
    }
}
@Composable private fun HistoryList(
    history: List<VodHistoryUi>,
    onOpen: (VodHistoryUi) -> Unit,
    onRemove: (VodHistoryUi) -> Unit,
    onClearAll: () -> Unit,
    onDiscover: (() -> Unit)? = null,
) {
    if (history.isEmpty()) {
        ProfileEmpty(title = stringResource(R.string.vod_profile_history_empty), body = stringResource(R.string.vod_profile_history_empty_body), onDiscover = onDiscover)
        return
    }
    var confirmClear by remember { mutableStateOf(false) }
    Column(modifier = Modifier.padding(horizontal = Space.l)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = Space.m, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.vod_profile_history_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = FanqieColors.OnSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { confirmClear = true }) {
                Text(text = "清空历史", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
            }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = Space.xl)) {
            items(history, key = { "${it.categoryId}:${it.stableKey}" }) { row ->
                HistoryRow(row = row, onClick = { onOpen(row) }, onRemove = { onRemove(row) })
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = FanqieColors.SurfaceContainer,
            title = { Text("清空观看历史？", color = FanqieColors.OnSurface) },
            text = { Text("将清除全部影视观看记录（不影响收藏与直播频道记忆）。", color = FanqieColors.OnSurfaceVariant) },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; onClearAll() }) {
                    Text("确认清空", color = FanqieColors.Primary)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("取消", color = FanqieColors.OnSurfaceVariant)
                }
            },
        )
    }
}
@Composable private fun HistoryRow(row: VodHistoryUi, onClick: () -> Unit, onRemove: () -> Unit) {
    val label = stringResource(R.string.vod_profile_history)
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp).clickable(onClickLabel = label, onClick = onClick)
                .semantics { contentDescription = "${row.title}，${row.progressLabel}" },
            verticalAlignment = Alignment.CenterVertically,) {
            ProfileThumb(cover = row.cover, title = row.title)
            Spacer(Modifier.width(Space.l))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = FanqieColors.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(text = row.progressLabel, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant, maxLines = 2)
            }
            Spacer(Modifier.width(Space.xs))
            IconButton(onClick = onRemove) {
                Icon(imageVector = Icons.Rounded.Close, contentDescription = "删除记录", tint = FanqieColors.OnSurfaceVariant, modifier = Modifier.size(18.dp))
            }
            Box(modifier = Modifier.size(36.dp).clip(CircleShape).background(FanqieColors.SurfaceContainer), contentAlignment = Alignment.Center) {
                Icon(imageVector = Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.vod_play_action), tint = FanqieColors.Primary, modifier = Modifier.size(22.dp))
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(FanqieColors.OnSurface.copy(alpha = 0.06f)))
    }
}
@Composable
private fun FavoriteList(favorites: List<VodFavoriteUi>, onOpen: (VodFavoriteUi) -> Unit, onMove: (VodFavoriteUi, Int) -> Unit, onRemove: (VodFavoriteUi) -> Unit, onDiscover: (() -> Unit)? = null) {
    if (favorites.isEmpty()) {
        ProfileEmpty(title = stringResource(R.string.vod_profile_favorites_empty), body = stringResource(R.string.vod_profile_favorites_empty_body), onDiscover = onDiscover)
        return
    }
    LazyColumn(modifier = Modifier.padding(horizontal = Space.l), contentPadding = PaddingValues(bottom = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        items(favorites, key = { "${it.categoryId}:${it.stableKey}" }) { row ->
            val index = favorites.indexOfFirst { it.stableKey == row.stableKey }
            FavoriteRow(
                row = row,
                position = index + 1,
                canMoveUp = index > 0,
                canMoveDown = index in 0 until favorites.lastIndex,
                onOpen = { onOpen(row) },
                onMoveUp = { onMove(row, -1) },
                onMoveDown = { onMove(row, 1) },
                onRemove = { onRemove(row) },)
        }
    }
}
@Composable private fun FavoriteRow(
    row: VodFavoriteUi, position: Int, canMoveUp: Boolean, canMoveDown: Boolean, onOpen: () -> Unit, onMoveUp: () -> Unit, onMoveDown: () -> Unit,
    onRemove: () -> Unit) {
    val openLabel = stringResource(R.string.vod_play_action)
    Surface(
        color = FanqieColors.SurfaceContainer, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(onClickLabel = openLabel, onClick = onOpen)) {
        Row(modifier = Modifier.padding(Space.s), verticalAlignment = Alignment.CenterVertically) {
            ProfileThumb(cover = row.cover, title = row.title)
            Spacer(Modifier.width(Space.m))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = row.title, style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(text = stringResource(R.string.vod_profile_favorite_order, position), style = MaterialTheme.typography.labelSmall, color = FanqieColors.OnSurfaceVariant)
            }
            IconButton(onClick = onMoveUp, enabled = canMoveUp) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.vod_profile_move_up),
                    tint = if (canMoveUp) FanqieColors.OnSurface else FanqieColors.Outline)
            }
            IconButton(onClick = onMoveDown, enabled = canMoveDown) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.vod_profile_move_down),
                    tint = if (canMoveDown) FanqieColors.OnSurface else FanqieColors.Outline)
            }
            TextButton(onClick = onRemove) {
                Text(text = stringResource(R.string.vod_profile_remove), style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant)
            }
        }
    }
}
@Composable private fun ProfileThumb(cover: String?, title: String) {
    Box(
        modifier = Modifier.size(width = 56.dp, height = 74.dp).clip(RoundedCornerShape(12.dp)).background(FanqieColors.SurfaceHigh),
        contentAlignment = Alignment.Center,) {
        PosterImage(cover, widthPx = 168, heightPx = 222) { Text(monogram(title), style = MaterialTheme.typography.titleMedium, color = FanqieColors.Primary) }
    }
}
@Composable private fun ProfileEmpty(title: String, body: String, onDiscover: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text = title, style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        Spacer(Modifier.height(Space.s))
        Text(text = body, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
        if (onDiscover != null) {
            Spacer(Modifier.height(Space.l))
            Button(onClick = onDiscover, shape = RoundedCornerShape(50)) {
                Text("去分区逛逛")
            }
        }
    }
}
private const val PROFILE_HISTORY = "history"
private const val PROFILE_FAVORITES = "favorites"
