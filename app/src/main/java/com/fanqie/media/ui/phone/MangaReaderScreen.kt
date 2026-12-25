package com.fanqie.media.ui.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.imageLoader
import coil.request.ImageRequest
import com.fanqie.media.manga.MangaPage
import com.fanqie.media.manga.MangaReaderUi
import com.fanqie.media.manga.MangaReadingMode
import com.fanqie.media.ui.theme.FanqieColors
import com.fanqie.media.ui.theme.Space
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.Locale

private const val PRELOAD_AHEAD = 5
private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 3f
private const val DOUBLE_TAP_ZOOM = 2.2f

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MangaReaderScreen(
    state: MangaReaderUi,
    onBack: () -> Unit,
    onPageSeen: (Int) -> Unit,
    onSelectChapter: (Int) -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSetMode: (MangaReadingMode) -> Unit,
    onToggleChrome: () -> Unit,
    onTogglePageNumber: () -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    onToggleDarkPage: () -> Unit,
    onToggleShelf: () -> Unit,
    onRetry: () -> Unit,
) {
    val pageBackground = if (state.darkPage) FanqieColors.Player else FanqieColors.ReaderPageDim
    val view = LocalView.current
    var zoomScale by remember(state.chapterIndex, state.mode) { mutableFloatStateOf(MIN_ZOOM) }
    var zoomOffset by remember(state.chapterIndex, state.mode) { mutableStateOf(Offset.Zero) }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (zoomScale * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
        zoomScale = nextScale
        if (nextScale <= 1.02f) {
            zoomScale = MIN_ZOOM
            zoomOffset = Offset.Zero
        } else {
            val maxPan = 420f * (nextScale - 1f)
            zoomOffset = Offset(
                x = (zoomOffset.x + panChange.x).coerceIn(-maxPan, maxPan),
                y = (zoomOffset.y + panChange.y).coerceIn(-maxPan, maxPan),
            )
        }
    }

    fun toggleDoubleTapZoom() {
        if (zoomScale > 1.05f) {
            zoomScale = MIN_ZOOM
            zoomOffset = Offset.Zero
        } else {
            zoomScale = DOUBLE_TAP_ZOOM
            zoomOffset = Offset.Zero
        }
    }

    DisposableEffect(state.keepScreenOn) {
        view.keepScreenOn = state.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    Box(Modifier.fillMaxSize().background(pageBackground)) {
        val readerModifier = Modifier.fillMaxSize()
            .graphicsLayer {
                scaleX = zoomScale
                scaleY = zoomScale
                translationX = zoomOffset.x
                translationY = zoomOffset.y
            }
            .transformable(state = transformState, lockRotationOnZoomPan = true)

        when {
            state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("正在取本页…", color = FanqieColors.OnSurfaceVariant)
            }
            state.failed -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("这一章的页列表没取到", color = FanqieColors.OnSurface, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(Space.s))
                GhostButton("重试", onRetry)
                Spacer(Modifier.height(Space.xs))
                GhostButton("返回", onBack)
            }
            state.mode == MangaReadingMode.WEBTOON -> Box(readerModifier) {
                LongStripReader(
                    state = state,
                    zoomed = zoomScale > 1.05f,
                    onPageSeen = onPageSeen,
                    onToggleChrome = onToggleChrome,
                    onDoubleTapZoom = ::toggleDoubleTapZoom,
                )
            }
            else -> Box(readerModifier) {
                PagedReader(
                    state = state,
                    zoomed = zoomScale > 1.05f,
                    onPageSeen = onPageSeen,
                    onToggleChrome = onToggleChrome,
                    onDoubleTapZoom = ::toggleDoubleTapZoom,
                )
            }
        }

        if (zoomScale > 1.05f && !state.chromeVisible) {
            Surface(
                onClick = { zoomScale = MIN_ZOOM; zoomOffset = Offset.Zero },
                shape = RoundedCornerShape(50),
                color = FanqieColors.PlayerGlassStrong,
                border = BorderStroke(1.dp, FanqieColors.Primary),
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(Space.l),
            ) {
                Text(
                    text = String.format(Locale.US, "%.1fx · 复位", zoomScale),
                    style = MaterialTheme.typography.labelMedium,
                    color = FanqieColors.Primary,
                    modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs),
                )
            }
        }

        if (state.showPageNumber && state.pages.isNotEmpty() && !state.chromeVisible) {
            Text(
                text = "${state.pageIndex + 1} / ${state.pages.size}",
                style = MaterialTheme.typography.labelMedium,
                color = FanqieColors.ReaderOverlayMuted,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = Space.s),
            )
        }

        if (state.chromeVisible) {
            ReaderChrome(
                state = state,
                onBack = onBack,
                onToggleChrome = onToggleChrome,
                onSelectChapter = onSelectChapter,
                onPreviousChapter = onPreviousChapter,
                onNextChapter = onNextChapter,
                onSetMode = onSetMode,
                onTogglePageNumber = onTogglePageNumber,
                onToggleKeepScreenOn = onToggleKeepScreenOn,
                onToggleDarkPage = onToggleDarkPage,
                onToggleShelf = onToggleShelf,
            )
        }
    }
}

@Composable
private fun LongStripReader(
    state: MangaReaderUi,
    zoomed: Boolean,
    onPageSeen: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    onDoubleTapZoom: () -> Unit,
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = state.pageIndex)
    val scope = rememberCoroutineScope()
    LaunchedEffect(listState, state.pages) {
        snapshotFlow { listState.firstVisibleItemIndex }.distinctUntilChanged().collect { onPageSeen(it) }
    }
    PreloadPages(state)
    LazyColumn(
        state = listState,
        userScrollEnabled = !zoomed,
        modifier = Modifier.fillMaxSize().tapZones(
            onPrevious = { scope.launch { listState.scrollBy(-listState.viewportScrollFactor()) } },
            onNext = { scope.launch { listState.scrollBy(listState.viewportScrollFactor()) } },
            onCenter = onToggleChrome,
            onDoubleTap = onDoubleTapZoom,
        ),
    ) {
        items(
            state.pages.size,
            key = { "${state.chapters.getOrNull(state.chapterIndex)?.path}:$it" },
            contentType = { "manga_page" },
        ) { index ->
            PageImage(state.pages[index], fillWidth = true)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PagedReader(
    state: MangaReaderUi,
    zoomed: Boolean,
    onPageSeen: (Int) -> Unit,
    onToggleChrome: () -> Unit,
    onDoubleTapZoom: () -> Unit,
) {
    val pagerState = rememberPagerState(
        initialPage = state.pageIndex,
        pageCount = { state.pages.size },
    )
    val scope = rememberCoroutineScope()
    LaunchedEffect(pagerState, state.pages) {
        snapshotFlow { pagerState.currentPage }.distinctUntilChanged().collect { onPageSeen(it) }
    }
    PreloadPages(state)
    HorizontalPager(
        state = pagerState,
        reverseLayout = state.mode.reversed,
        userScrollEnabled = !zoomed,
        modifier = Modifier.fillMaxSize().tapZones(
            onPrevious = {
                scope.launch { pagerState.animateScrollToPage((pagerState.currentPage - 1).coerceAtLeast(0)) }
            },
            onNext = {
                scope.launch { pagerState.animateScrollToPage((pagerState.currentPage + 1).coerceAtMost((state.pages.size - 1).coerceAtLeast(0))) }
            },
            onCenter = onToggleChrome,
            onDoubleTap = onDoubleTapZoom,
        ),
        verticalAlignment = Alignment.Top,
    ) { page ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            state.pages.getOrNull(page)?.let { PageImage(it, fillWidth = false) }
        }
    }
}

@Composable
private fun PageImage(page: MangaPage, fillWidth: Boolean) {
    val scale = if (fillWidth) ContentScale.FillWidth else ContentScale.Inside
    PosterImage(
        url = page.url,
        modifier = if (fillWidth) Modifier.fillMaxWidth().heightIn(min = 240.dp) else Modifier.fillMaxSize(),
        contentDescription = "第 ${page.index + 1} 页",
        contentScale = scale,
        loading = { Text("载入中…", color = FanqieColors.OnSurfaceVariant) },
        error = { Text("本页没取到", color = FanqieColors.Danger) },
    )
}

@Composable
private fun PreloadPages(state: MangaReaderUi) {
    val context = LocalContext.current
    LaunchedEffect(state.pages, state.pageIndex) {
        val from = state.pageIndex
        val to = minOf(state.pages.lastIndex, from + PRELOAD_AHEAD)
        for (i in (from..to)) {
            val url = state.pages.getOrNull(i)?.url ?: continue
            context.imageLoader.enqueue(ImageRequest.Builder(context).data(url).allowHardware(true).build())
        }
    }
}

private fun Modifier.tapZones(
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onCenter: () -> Unit,
    onDoubleTap: () -> Unit,
): Modifier = pointerInput(Unit) {
    detectTapGestures(
        onDoubleTap = { onDoubleTap() },
        onTap = { offset ->
            when {
                offset.x < size.width * 0.25f -> onPrevious()
                offset.x > size.width * 0.75f -> onNext()
                else -> onCenter()
            }
        },
    )
}

private fun LazyListState.viewportScrollFactor(): Float {
    val viewport = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
    return (viewport * 0.85f).coerceAtLeast(1f)
}

@Composable
private fun ReaderChrome(
    state: MangaReaderUi,
    onBack: () -> Unit,
    onToggleChrome: () -> Unit,
    onSelectChapter: (Int) -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSetMode: (MangaReadingMode) -> Unit,
    onTogglePageNumber: () -> Unit,
    onToggleKeepScreenOn: () -> Unit,
    onToggleDarkPage: () -> Unit,
    onToggleShelf: () -> Unit,
) {
    var catalogOpen by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().background(FanqieColors.MediaScrim)
            .pointerInput(Unit) { detectTapGestures { onToggleChrome() } },
    ) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(start = Space.xs, end = Space.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "返回", tint = FanqieColors.OnMedia)
            }
            Column(Modifier.weight(1f)) {
                Text(state.title, style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnMedia, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(state.chapterTitle, style = MaterialTheme.typography.bodySmall, color = FanqieColors.ReaderOverlaySecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("${state.pageIndex + 1}/${state.pages.size}", style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnMedia)
        }
        Spacer(Modifier.weight(1f))
        Column(
            Modifier.fillMaxWidth().background(FanqieColors.PlayerGlassStrong).navigationBarsPadding().padding(top = Space.m, bottom = Space.l),
        ) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MangaReadingMode.entries.forEach { mode ->
                    val on = mode == state.mode
                    Text(
                        mode.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (on) FanqieColors.OnPrimary else FanqieColors.OnMedia,
                        maxLines = 1,
                        modifier = Modifier.clip(MaterialTheme.shapes.small)
                            .background(if (on) FanqieColors.Primary else FanqieColors.SurfaceHigh)
                            .clickable(onClickLabel = mode.label) { onSetMode(mode) }
                            .padding(horizontal = Space.m, vertical = Space.s),
                    )
                }
                ChromeToggle("页码", state.showPageNumber, onTogglePageNumber)
                ChromeToggle("常亮", state.keepScreenOn, onToggleKeepScreenOn)
                ChromeToggle("黑底", state.darkPage, onToggleDarkPage)
                ChromeToggle(if (state.inShelf) "已收藏" else "收藏", state.inShelf, onToggleShelf)
            }
            Spacer(Modifier.height(Space.m))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Space.l),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostButton("上一章", onPreviousChapter)
                GhostButton("下一章", onNextChapter)
                if (state.chapters.isNotEmpty()) {
                    GhostButton(if (catalogOpen) "收起目录" else "目录 (${state.chapters.size})", { catalogOpen = !catalogOpen })
                }
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(Space.s))
            Text(
                text = "轻点中间呼出工具栏 · 两侧翻页 · 双指/双击缩放",
                style = MaterialTheme.typography.bodySmall,
                color = FanqieColors.ReaderOverlayHint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = Space.l),
            )
            if (catalogOpen && state.chapters.isNotEmpty()) {
                Spacer(Modifier.height(Space.m))
                val initialIdx = (state.chapterIndex - 2).coerceIn(0, state.chapters.lastIndex)
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIdx)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().height(260.dp),
                    contentPadding = PaddingValues(horizontal = Space.l),
                ) {
                    itemsIndexed(state.chapters, key = { _, chapter -> chapter.path }) { index, chapter ->
                        val current = index == state.chapterIndex
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(if (current) FanqieColors.PrimaryContainer else Color.Transparent)
                                .clickable(onClickLabel = chapter.title) {
                                    catalogOpen = false
                                    onSelectChapter(index)
                                }
                                .padding(horizontal = Space.m, vertical = Space.s),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                chapter.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (current) FanqieColors.Primary else FanqieColors.OnMedia,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (current) {
                                Text("当前", style = MaterialTheme.typography.labelSmall, color = FanqieColors.Primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChromeToggle(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = if (on) FanqieColors.Primary else FanqieColors.ReaderOverlaySecondary,
        maxLines = 1,
        modifier = Modifier.clickable(onClickLabel = label, onClick = onClick).padding(horizontal = Space.s, vertical = Space.xs),
    )
}
