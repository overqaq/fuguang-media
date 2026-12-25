package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.manga.*
import com.fanqie.media.ui.theme.*
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun MangaShelfScreen(
    state: MangaShelfUi, onBack: () -> Unit, onOpen: (MangaRef) -> Unit, onResume: (MangaShelfItem) -> Unit, onRemove: (MangaRef) -> Unit,
    onClearHistory: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf("shelf") }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        MangaTopBar(
            title = "书架 · ${state.shelf.size}",
            onBack = onBack,
            actions = {
                Text(
                    if (tab == "shelf") "历史 · ${state.history.size}" else "书架 · ${state.shelf.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = FanqieColors.Primary,
                    modifier = Modifier.clickable { tab = if (tab == "shelf") "history" else "shelf" }.padding(horizontal = Space.s),)
            },)
        if (tab == "shelf") {
            if (state.shelf.isEmpty()) {
                MangaStateLine("书架还空着。详情页点「收藏」，书会出现在这里。")
            } else {
                LazyRow(contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    items(state.shelf, key = { "${it.ref.sourceId}:${it.ref.path}" }) { item -> ShelfCard(
                            item = item,
                            onOpen = { onResume(item) },
                            onRemove = { onRemove(item.ref) },)
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
                Text("最近读过", style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                if (state.history.isNotEmpty()) { GhostButton("清空", onClearHistory) }
            }
            Spacer(Modifier.height(Space.xs))
            if (state.history.isEmpty()) {
                MangaStateLine("还没有阅读记录。")
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxxl)) {
                    items(state.history, key = { "${it.ref.sourceId}:${it.ref.path}" }) { item ->
                        HistoryRow(item = item, onClick = { onResume(item) })
                    }
                }
            }
        }
    }
}
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun ShelfCard(item: MangaShelfItem, onOpen: () -> Unit, onRemove: () -> Unit) {
    Column(Modifier.width(112.dp).combinedClickable(onClick = onOpen, onLongClick = onRemove, onClickLabel = "继续阅读", onLongClickLabel = "移出书架",)) {
        MangaCoverThumb(item.cover, item.title, 112.dp)
        Spacer(Modifier.height(Space.xs))
        Text(item.title, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            item.lastChapterTitle?.let { "读到 $it" } ?: "还没开始",
            style = MaterialTheme.typography.bodySmall,
            color = FanqieColors.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,)
    }
}
@Composable private fun HistoryRow(item: MangaShelfItem, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "续读", onClick = onClick).padding(horizontal = Space.l, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,) {
        MangaCoverThumb(item.cover, item.title, 44.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyLarge, color = FanqieColors.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                item.lastChapterTitle ?: "", style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        Text("第 ${item.pageIndex + 1} 页", style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant)
    }
}
@Composable fun MangaShelfPreview(shelf: List<MangaShelfItem>, onResume: (MangaShelfItem) -> Unit, onMore: () -> Unit) {
    if (shelf.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
            Text("我的书架", style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
            Text("全部", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary, modifier = Modifier.clickable(onClickLabel = "全部书架", onClick = onMore))
        }
        Spacer(Modifier.height(Space.s))
        LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            items(shelf, key = { "${it.ref.sourceId}:${it.ref.path}" }) { item ->
                ShelfCard(item = item, onOpen = { onResume(item) }, onRemove = { })
            }
        }
    }
}
internal fun MangaShelfItem.toSummary(): MangaSummary = MangaSummary(sourceId = ref.sourceId, path = ref.path, title = title, cover = cover)
