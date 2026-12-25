package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.fanqie.media.manga.*
import com.fanqie.media.ui.theme.*
@Composable fun MangaDetailScreen(
    state: MangaDetailUi, onBack: () -> Unit, onToggleShelf: () -> Unit, onToggleIntro: () -> Unit, onRead: (chapterIndex: Int?) -> Unit,
    onToggleOrder: () -> Unit, orderedReversed: Boolean, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        MangaTopBar("漫画详情", onBack = onBack, actions = {})
        when {
            state.loading -> MangaStateLine("正在拉取详情…")
            state.manga == null -> Column(Modifier.fillMaxSize()) {
                MangaStateLine("暂时无法加载漫画详情，请重试")
                GhostButton("重试", onRetry, modifier = Modifier.padding(horizontal = Space.l))
            }
            else -> {
                val manga = state.manga
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.l)) {
                    Box(
                        Modifier.width(if (LocalConfiguration.current.screenWidthDp >= 600) 160.dp else 112.dp).aspectRatio(3f / 4.2f).clip(MaterialTheme.shapes.medium).background(FanqieColors.SurfaceContainer),
                        contentAlignment = Alignment.Center) {
                        val cover = manga.cover
                        if (cover.isNullOrBlank()) {
                            Text(manga.title.take(1), color = FanqieColors.OnSurfaceVariant)
                        } else {
                            SubcomposeAsyncImage(
                                model = cover,
                                contentDescription = manga.title,
                                contentScale = ContentScale.Crop,
                                error = { Text(manga.title.take(1), color = FanqieColors.OnSurfaceVariant) },
                                modifier = Modifier.fillMaxSize(),)
                        }
                    }
                    Spacer(Modifier.width(Space.l))
                    Column(Modifier.weight(1f)) {
                        Text(manga.title, style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val meta = listOfNotNull(
                            manga.author?.takeIf { it.isNotBlank() },
                            manga.status?.takeIf { it.isNotBlank() },
                            manga.chapterCount.takeIf { it > 0 }?.let { "共 $it 话" },
                            manga.popular?.takeIf { it >= 100_000 }?.let { "热度 ${it / 10_000}万" },
                        ).joinToString(" · ")
                        if (meta.isNotBlank()) { Text(meta, style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant) }
                        if (manga.genres.isNotEmpty()) {
                            Spacer(Modifier.height(Space.xs))
                            Text(
                                manga.genres.joinToString(" / "), style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(Space.m))
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            SmallButton(
                                text = if (state.resumeChapterIndex != null) "继续阅读" else "从头读",
                                onClick = { onRead(null) },)
                            GhostButton(text = if (state.inShelf) "已收藏 · 取消" else "收藏", onClick = onToggleShelf)
                        }
                    }
                }
                if (!manga.intro.isNullOrBlank()) {
                    Spacer(Modifier.height(Space.m))
                    Text(
                        text = manga.intro, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant,
                        maxLines = if (state.introExpanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "展开简介", onClick = onToggleIntro).padding(horizontal = Space.l))
                }
                Spacer(Modifier.height(Space.m))
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
                    Text("目录 · ${state.chapters.size} 话", style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                    GhostButton(if (orderedReversed) "当前倒序 · 切正序" else "当前正序 · 切倒序", onToggleOrder)
                }
                Spacer(Modifier.height(Space.xs))
                val chapters = remember(state.chapters, orderedReversed) { if (orderedReversed) state.chapters.reversed() else state.chapters }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxxl)) {
                    items(chapters, key = { it.path }) { chapter -> ChapterRow(
                            chapter = chapter,
                            current = state.resumeChapterIndex != null && state.chapters.getOrNull(state.resumeChapterIndex)?.path == chapter.path,
                            onClick = { onRead(state.chapters.indexOfFirst { it.path == chapter.path }) },)
                    }
                }
            }
        }
    }
}
@Composable private fun ChapterRow(chapter: MangaChapter, current: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "读 ${chapter.title}", onClick = onClick).padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,) {
        Text(
            chapter.title, style = MaterialTheme.typography.bodyLarge, color = if (current) FanqieColors.Primary else FanqieColors.OnSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (current) {
            Text("在读", style = MaterialTheme.typography.labelMedium, color = FanqieColors.Primary)
        } else if (!chapter.dateText.isNullOrBlank()) {
            Text(chapter.dateText.orEmpty(), style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant)
        }
    }
}
