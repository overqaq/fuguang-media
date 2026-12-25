package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.manga.*
import com.fanqie.media.ui.theme.*
@Composable fun MangaHomeScreen(
    home: MangaHomeUi, onSearch: () -> Unit, onBrowse: () -> Unit, onShelf: () -> Unit, onOpen: (MangaSummary) -> Unit,
    onResume: (MangaResumeUi) -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null) {
    val screenWidth = LocalConfiguration.current.screenWidthDp
    val columns = MangaGrid.columns(screenWidth)
    val cardWidth = mangaCardWidth(columns)
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        MangaTopBar(
            title = stringResource(R.string.tab_manga), onBack = onBack,
            actions = {
                IconButton(onClick = onBrowse) { Text("分类", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary) }
                IconButton(onClick = onShelf) { Text("书架", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary) }
                IconButton(onClick = onSearch) {
                    Icon(
                        imageVector = Icons.Rounded.Search, contentDescription = stringResource(R.string.manga_search_title),
                        tint = FanqieColors.OnSurface, modifier = Modifier.size(23.dp))
                }
            },)
        when {
            home.rows.isEmpty() && home.loading -> MangaHomeSkeleton()
            home.rows.isEmpty() -> Column(Modifier.fillMaxSize()) {
                MangaStateLine(if (home.failed) "漫画源暂时拉不到内容" else "还没有内容")
                GhostButton("重试", onRetry, modifier = Modifier.padding(horizontal = Space.l))
            }
            else -> LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxxl), verticalArrangement = Arrangement.spacedBy(Space.l)) {
                home.resume?.let { item(key = "resume") { ResumeCard(it) { onResume(it) } } }
                items(home.rows, key = { it.id }) { row -> MangaRowSection(row = row, cardWidth = cardWidth, onOpen = onOpen, onRetry = onRetry)
                }
            }
        }
    }
}
@Composable private fun ResumeCard(item: MangaResumeUi, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l).clip(MaterialTheme.shapes.medium).background(FanqieColors.SurfaceContainer).clickable(onClickLabel = "继续阅读", onClick = onClick).padding(Space.m),
        verticalAlignment = Alignment.CenterVertically) {
        MangaCoverThumb(item.cover, item.title, size = 56.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("继续阅读 · ${item.title}", style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                item.chapterTitle + if (item.pageIndex > 0) " · 第 ${item.pageIndex + 1} 页" else "", style = MaterialTheme.typography.bodySmall,
                color = FanqieColors.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text("继续", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
    }
}
@Composable private fun MangaRowSection(row: MangaRowUi, cardWidth: androidx.compose.ui.unit.Dp, onOpen: (MangaSummary) -> Unit, onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SectionTitle(row.title)
        Spacer(Modifier.height(Space.m))
        if (row.failed) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Space.l).clip(MaterialTheme.shapes.medium).background(FanqieColors.SurfaceContainer).padding(Space.m),
                verticalAlignment = Alignment.CenterVertically,) {
                Text("这一栏暂时拉取失败", style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant, modifier = Modifier.weight(1f))
                GhostButton("重试", onRetry)
            }
        } else {
            val state = rememberSaveable(row.id, saver = androidx.compose.foundation.lazy.LazyListState.Saver) { androidx.compose.foundation.lazy.LazyListState() }
            LazyRow(state = state, contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                itemsIndexed(row.items, key = { idx, item -> "${row.id}:${item.stableKey}:$idx" }) { _, item -> MangaPosterCard(
                        item = item,
                        modifier = Modifier.width(cardWidth),
                        onClick = { onOpen(item) },)
                }
            }
        }
    }
}
@Composable private fun MangaHomeSkeleton() {
    Column(Modifier.fillMaxSize().padding(top = Space.m), verticalArrangement = Arrangement.spacedBy(Space.xl)) {
        repeat(3) {
            Column(Modifier.fillMaxWidth()) {
                SectionTitle("加载中…")
                Spacer(Modifier.height(Space.m))
                Row(
                    Modifier.fillMaxWidth().height(150.dp).padding(horizontal = Space.l).clip(RoundedCornerShape(12.dp)).background(FanqieColors.SurfaceContainer),
                    horizontalArrangement = Arrangement.spacedBy(Space.m),
                ) {}
            }
        }
    }
}
