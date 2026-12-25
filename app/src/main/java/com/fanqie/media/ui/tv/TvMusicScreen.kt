package com.fanqie.media.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import coil.compose.AsyncImage
import com.fanqie.media.music.*
import com.fanqie.media.ui.phone.*
import com.fanqie.media.ui.theme.*
import kotlin.math.abs

private enum class TvMusicTab { CHART, FAVORITES, QUEUE, SEARCH }

private val TV_MUSIC_HINTS = listOf("周杰伦", "晴天", "林俊杰", "陈奕迅", "邓紫棋", "稻香", "七里香", "光年之外")
private val TV_MUSIC_KEYS = listOf("A","B","C","D","E","F","G","H","I","J","K","L","M","N","O","P","Q","R","S","T","U","V","W","X","Y","Z","0","1","2","3","4","5","6","7","8","9")

@Composable
fun TvMusicScreen(
    state: MusicUiState,
    actions: MusicActions,
    spec: TvSizeSpec = TvSizeTokens.Television,
    onExit: () -> Unit = {},
    onMenuKey: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { actions.onStart() }
    var activeTab by remember { mutableStateOf(TvMusicTab.CHART) }
    var searchDraft by remember { mutableStateOf("") }
    var fullscreen by remember { mutableStateOf(false) }
    var pureLyricMode by remember { mutableStateOf(false) }
    val tracks = when (activeTab) {
        TvMusicTab.CHART -> state.chartTracks
        TvMusicTab.FAVORITES -> state.favorites
        TvMusicTab.QUEUE -> state.queue
        TvMusicTab.SEARCH -> state.searchTracks
    }
    val playing = state.current
    val listRequester = remember { FocusRequester() }
    val panelRequester = remember { FocusRequester() }

    BackHandler {
        when {
            fullscreen -> fullscreen = false
            activeTab != TvMusicTab.CHART -> activeTab = TvMusicTab.CHART
            else -> onExit()
        }
    }

    LaunchedEffect(tracks.size, fullscreen, activeTab) {
        if (!fullscreen && tracks.isNotEmpty() && activeTab != TvMusicTab.SEARCH) runCatching { listRequester.requestFocus() }
    }

    if (fullscreen && state.current != null) {
        TvMusicFullscreenPlayer(
            state = state,
            actions = actions,
            pureLyricMode = pureLyricMode,
            onTogglePureLyric = { pureLyricMode = !pureLyricMode },
            onExitFullscreen = { fullscreen = false },
            onMenuKey = onMenuKey,
            modifier = modifier,
        )
        return
    }

    Row(
        modifier.fillMaxSize()
            .background(TvPalette.Player)
            .padding(horizontal = TvDimens.SpaceXl, vertical = TvDimens.SpaceL),
    ) {
        // Left: Luminous Cinema Tracklist / Queue
        Column(
            Modifier.weight(0.95f)
                .fillMaxHeight()
                .onPreviewKeyEvent { event ->
                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight &&
                        runCatching { panelRequester.requestFocus() }.isSuccess
                },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("音乐", style = TvTypography.headlineSmall, color = TvPalette.OnSurface, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(TvDimens.SpaceL))
                Text(
                    when (activeTab) {
                        TvMusicTab.QUEUE -> "播放队列 ${state.queue.size} 首"
                        TvMusicTab.FAVORITES -> "我的收藏 ${state.favorites.size} 首"
                        TvMusicTab.SEARCH -> if (state.query.isNotBlank()) "搜索「${state.query}」" else "快捷搜歌"
                        TvMusicTab.CHART -> state.charts.firstOrNull { it.id == state.chartId }?.name ?: "榜单"
                    },
                    style = TvTypography.titleMedium,
                    color = TvPalette.OnSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.current != null) {
                    TvMusicButton("全屏", selected = false) { fullscreen = true }
                    Spacer(Modifier.width(TvDimens.SpaceXs))
                }
                TvMusicButton("榜单", selected = activeTab == TvMusicTab.CHART) { activeTab = TvMusicTab.CHART }
                Spacer(Modifier.width(TvDimens.SpaceXs))
                TvMusicButton("收藏 ${state.favorites.size}", selected = activeTab == TvMusicTab.FAVORITES) {
                    actions.onRefreshProfile()
                    activeTab = TvMusicTab.FAVORITES
                }
                Spacer(Modifier.width(TvDimens.SpaceXs))
                TvMusicButton("队列", selected = activeTab == TvMusicTab.QUEUE) { activeTab = TvMusicTab.QUEUE }
                Spacer(Modifier.width(TvDimens.SpaceXs))
                TvMusicButton("搜歌", selected = activeTab == TvMusicTab.SEARCH) { activeTab = TvMusicTab.SEARCH }
            }
            Spacer(Modifier.height(TvDimens.SpaceS))
            if (activeTab == TvMusicTab.CHART && state.charts.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
                    items(state.charts, key = { it.id }) { chart ->
                        TvMusicButton(chart.name, chart.id == state.chartId) { actions.onSelectChart(chart.id) }
                    }
                }
                Spacer(Modifier.height(TvDimens.SpaceS))
            }
            if (activeTab == TvMusicTab.SEARCH) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs),
                ) {
                    Box(
                        modifier = Modifier.weight(1f).clip(TvShapes.Control).background(TvPalette.Surface2)
                            .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Control)
                            .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
                    ) {
                        Text(
                            text = searchDraft.ifBlank { "点下方字母/热词搜索歌曲或歌手" },
                            style = TvTypography.bodyMedium,
                            color = if (searchDraft.isBlank()) TvPalette.OnSurfaceVariant else TvPalette.OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TvMusicButton("退格") { if (searchDraft.isNotEmpty()) searchDraft = searchDraft.dropLast(1) }
                    TvMusicButton("清空") { searchDraft = "" }
                    TvMusicButton("搜索", selected = searchDraft.isNotBlank()) { if (searchDraft.isNotBlank()) actions.onSearch(searchDraft) }
                }
                Spacer(Modifier.height(TvDimens.SpaceXs))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs)) {
                    items(TV_MUSIC_KEYS, key = { "tv-music-key-$it" }) { ch ->
                        TvMusicButton(ch) { searchDraft += ch }
                    }
                }
                Spacer(Modifier.height(TvDimens.SpaceXs))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
                    items(TV_MUSIC_HINTS, key = { "tv-music-hint-$it" }) { hint ->
                        TvMusicButton(hint, selected = state.query == hint) { searchDraft = hint; actions.onSearch(hint) }
                    }
                }
                Spacer(Modifier.height(TvDimens.SpaceS))
            }
            state.error?.let {
                Text(it, color = TvPalette.Warning, style = TvTypography.bodyMedium)
                Spacer(Modifier.height(TvDimens.SpaceS))
            }
            if (tracks.isEmpty()) {
                val emptyText = when {
                    activeTab == TvMusicTab.CHART && state.chartLoading -> "正在加载…"
                    activeTab == TvMusicTab.SEARCH && state.searchLoading -> "正在全源搜歌…"
                    activeTab == TvMusicTab.SEARCH && state.query.isBlank() -> "点上方热门歌手或歌名，马上开听"
                    activeTab == TvMusicTab.SEARCH -> "没搜到相关歌曲，换个词试试"
                    activeTab == TvMusicTab.FAVORITES -> "还没有收藏歌曲，听歌时点收藏即可加入这里"
                    activeTab == TvMusicTab.QUEUE -> "当前播放队列为空"
                    else -> "这里还没有内容，换个榜单或按 OK 重试"
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        emptyText,
                        color = TvPalette.OnSurfaceVariant,
                        style = TvTypography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = TvDimens.SpaceXl)) {
                    itemsIndexed(tracks, key = { idx, t -> "${t.stableKey}:${t.sourceId}:$idx" }, contentType = { _, _ -> "tv_music_track" }) { position, track ->
                        val isCurrent = playing?.stableKey == track.stableKey
                        TvMusicTrackRow(
                            track = track,
                            rank = position + 1,
                            active = isCurrent,
                            playing = isCurrent && state.playing,
                            requester = if (position == 0) listRequester else null,
                            onPlay = {
                                if (isCurrent) {
                                    fullscreen = true
                                } else {
                                    actions.onPlay(tracks, position)
                                }
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(TvDimens.SpaceXl))
        // Right: QQ Music Ambient Cinema Stage (Vinyl Disc + Auto-Scrolling Highlighted Lyrics + Controls)
        Column(
            Modifier.weight(1.05f)
                .fillMaxHeight()
                .onPreviewKeyEvent { event ->
                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft &&
                        runCatching { listRequester.requestFocus() }.isSuccess
                }
                .clip(TvShapes.Panel)
                .background(
                    // craft-lint: ignore D005 - cinema ambient music stage backdrop.
                    Brush.verticalGradient(listOf(TvPalette.CinemaGlass, TvPalette.Bg)),
                )
                .border(TvDimens.MusicGlassBorder, TvPalette.CinemaGlassBorder, TvShapes.Panel)
                .padding(TvDimens.SpaceL),
        ) {
            TvMusicNowPlaying(state)
            Spacer(Modifier.height(TvDimens.SpaceM))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                TvQqStyleLyric(state = state, large = false)
            }
            Spacer(Modifier.height(TvDimens.SpaceM))
            TvMusicProgress(state)
            Spacer(Modifier.height(TvDimens.SpaceM))
            TvMusicControls(
                state = state,
                actions = actions,
                panelRequester = panelRequester,
                onOpenFullscreen = { if (state.current != null) fullscreen = true },
            )
        }
    }
}

/**
 * 电视端全屏 QQ 音乐客厅舞台：
 * - 支持「双栏黑胶 + 滚动歌词」与「纯享大字歌词」一键切换；
 * - 遥控器焦点默认落在主播放键，支持上/下/左/右切换操控，BACK 一键退回歌单页。
 */
@Composable
private fun TvMusicFullscreenPlayer(
    state: MusicUiState,
    actions: MusicActions,
    pureLyricMode: Boolean,
    onTogglePureLyric: () -> Unit,
    onExitFullscreen: () -> Unit,
    onMenuKey: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val track = state.current ?: return
    val playRequester = remember { FocusRequester() }
    val discScale by animateFloatAsState(
        targetValue = if (state.playing) 1f else 0.94f,
        animationSpec = tween(DesignTokens.Motion.MEDIUM_MS),
        label = "tvMusicFullscreenDiscScale",
    )
    LaunchedEffect(Unit) { runCatching { playRequester.requestFocus() } }

    Box(
        modifier.fillMaxSize()
            .background(TvPalette.Player)
            .background(
                // craft-lint: ignore D005 - fullscreen cinema ambient radial halo behind vinyl & lyrics.
                Brush.radialGradient(
                    colors = listOf(TvPalette.CinemaAmbientGlow, TvPalette.Player),
                    center = Offset(480f, 260f),
                    radius = 900f,
                ),
            )
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (tvKeyActionOf(event.key)) {
                    TvKeyAction.Back -> {
                        onExitFullscreen()
                        true
                    }
                    TvKeyAction.Menu -> {
                        onMenuKey()
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = TvDimens.SafeHorizontal, vertical = TvDimens.SafeVertical),
    ) {
        Column(Modifier.fillMaxSize()) {
            // Top bar: Song Meta + Quality Badge + Pure Lyric Toggle + Exit Fullscreen
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
                        Text(
                            track.title,
                            style = TvTypography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = TvPalette.OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Box(
                            Modifier.clip(TvShapes.Control)
                                .background(TvPalette.PrimaryContainer)
                                .padding(horizontal = TvDimens.SpaceS, vertical = TvDimens.SpaceXs),
                        ) {
                            Text(qualityBadgeOf(state.quality), style = TvTypography.labelSmall, color = TvPalette.Primary, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (track.artist.isNotBlank() || track.album.isNotBlank()) {
                        Spacer(Modifier.height(TvDimens.SpaceXs))
                        Text(
                            listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · "),
                            style = TvTypography.bodyMedium,
                            color = TvPalette.OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                TvMusicButton(if (pureLyricMode) "双栏黑胶" else "纯享歌词", selected = pureLyricMode) { onTogglePureLyric() }
                Spacer(Modifier.width(TvDimens.SpaceS))
                TvMusicButton("退出全屏") { onExitFullscreen() }
            }

            // Center Fullscreen Stage
            if (pureLyricMode) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = TvDimens.SpaceL)) {
                    TvQqStyleLyric(state = state, large = true)
                }
            } else {
                Row(
                    Modifier.weight(1f).fillMaxWidth().padding(vertical = TvDimens.SpaceL),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXxl),
                ) {
                    Column(Modifier.weight(0.42f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Box(
                            Modifier.size(TvDimens.MusicFullscreenDiscSize)
                                .graphicsLayer { scaleX = discScale; scaleY = discScale }
                                .clip(CircleShape)
                                .background(TvPalette.VinylDisc)
                                .border(TvDimens.MusicFullscreenDiscStroke, TvPalette.VinylGroove, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(TvDimens.MusicFullscreenArtSize)
                                    .clip(CircleShape)
                                    .background(TvPalette.Surface3)
                                    .border(TvDimens.MusicGlassBorder, TvPalette.CinemaGlassBorder, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (track.cover != null) {
                                    AsyncImage(model = track.cover, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                                } else {
                                    Text("♪", color = TvPalette.Primary, style = TvTypography.headlineMedium)
                                }
                            }
                        }
                        Spacer(Modifier.height(TvDimens.SpaceL))
                        Text(
                            track.title,
                            style = TvTypography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = TvPalette.OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        if (track.artist.isNotBlank()) {
                            Spacer(Modifier.height(TvDimens.SpaceXs))
                            Text(track.artist, style = TvTypography.bodyMedium, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Box(Modifier.weight(0.58f).fillMaxHeight()) {
                        TvQqStyleLyric(state = state, large = true)
                    }
                }
            }

            // Bottom Progress + Full D-pad Transport Strip
            TvMusicProgress(state)
            Spacer(Modifier.height(TvDimens.SpaceM))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvMusicButton(state.mode.label) { actions.onCycleMode() }
                Spacer(Modifier.width(TvDimens.SpaceS))
                TvMusicButton("上一首") { actions.onPrevious() }
                Spacer(Modifier.width(TvDimens.SpaceS))
                TvMusicButton("快退15s") { actions.onSeek((state.positionMs - 15_000L).coerceAtLeast(0L)) }
                Spacer(Modifier.width(TvDimens.SpaceM))
                TvMusicButton(if (state.playing) "暂停" else "播放", selected = true, requester = playRequester) { actions.onToggle() }
                Spacer(Modifier.width(TvDimens.SpaceM))
                TvMusicButton("快进15s") { actions.onSeek(state.positionMs + 15_000L) }
                Spacer(Modifier.width(TvDimens.SpaceS))
                TvMusicButton("下一首") { actions.onNext() }
                Spacer(Modifier.width(TvDimens.SpaceS))
                TvMusicButton(qualityBadgeOf(state.quality), selected = true) {
                    val entries = MusicQuality.entries
                    val next = entries[(entries.indexOf(state.quality) + 1) % entries.size]
                    actions.onQuality(next)
                }
                Spacer(Modifier.width(TvDimens.SpaceS))
                TvMusicButton(if (track.stableKey in state.favoriteKeys) "已收藏" else "收藏", track.stableKey in state.favoriteKeys) {
                    actions.onToggleFavorite(track)
                }
            }
        }
    }
}

private fun qualityBadgeOf(quality: MusicQuality): String = when (quality) {
    MusicQuality.LOSSLESS -> "SQ 无损"
    MusicQuality.HIGH -> "HQ 高品"
    MusicQuality.LOW -> "标准"
}

@Composable
private fun TvMusicTrackRow(
    track: MusicTrack,
    rank: Int,
    active: Boolean,
    playing: Boolean,
    requester: FocusRequester? = null,
    onPlay: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .padding(vertical = TvDimens.SpaceXs)
            .clip(TvShapes.Card)
            .background(
                when {
                    focused -> TvPalette.PrimaryContainer
                    active -> TvPalette.Surface3
                    else -> TvPalette.Surface2
                },
            )
            .border(
                width = if (focused) TvDimens.FocusStrokeB1 else TvDimens.MusicGlassBorder,
                color = if (focused) TvPalette.Primary else TvPalette.CinemaGlassBorder,
                shape = TvShapes.Card,
            )
            .onFocusChanged { focused = it.isFocused }
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .focusable()
            .tvConfirm(onPlay)
            .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "%02d".format(rank),
            style = TvTypography.labelLarge,
            fontWeight = if (active || rank <= 3) FontWeight.Bold else FontWeight.Medium,
            color = if (active || rank <= 3) TvPalette.Primary else TvPalette.OnSurfaceVariant,
            modifier = Modifier.width(TvDimens.SpaceXl),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.width(TvDimens.SpaceS))
        Box(Modifier.size(TvDimens.MusicRowArtSize).clip(TvShapes.Control).background(TvPalette.Surface3), contentAlignment = Alignment.Center) {
            if (track.cover != null) {
                AsyncImage(model = track.cover, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            } else {
                Text(if (playing) "▶" else "♪", color = TvPalette.Primary, style = TvTypography.labelLarge)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = TvDimens.SpaceM)) {
            Text(
                track.title,
                style = TvTypography.titleMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) TvPalette.Primary else TvPalette.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (active) "再按 OK 全屏播放 · ${track.artist.ifBlank { track.album }}" else track.artist.ifBlank { track.album },
                style = TvTypography.bodySmall,
                color = if (active) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (track.durationMs > 0) {
            Text(formatMusicTime(track.durationMs), color = TvPalette.OnSurfaceVariant, style = TvTypography.labelMedium)
        }
    }
}

@Composable
private fun TvMusicNowPlaying(state: MusicUiState) {
    val track = state.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(TvDimens.MusicDiscSize)
                .clip(CircleShape)
                .background(TvPalette.VinylDisc)
                .border(TvDimens.MusicDiscStroke, TvPalette.VinylGroove, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(TvDimens.MusicArtSize).clip(CircleShape).background(TvPalette.Surface3), contentAlignment = Alignment.Center) {
                if (track?.cover != null) {
                    AsyncImage(model = track.cover, contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                } else {
                    Text("♪", color = TvPalette.Primary, style = TvTypography.headlineSmall)
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = TvDimens.SpaceL)) {
            Text(
                track?.title ?: "没有正在播的歌",
                style = TvTypography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = TvPalette.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(TvDimens.SpaceXs))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
                Text(
                    track?.artist.orEmpty(),
                    style = TvTypography.bodyMedium,
                    color = TvPalette.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track != null) {
                    Box(
                        Modifier.clip(TvShapes.Control)
                            .background(TvPalette.PrimaryContainer)
                            .padding(horizontal = TvDimens.SpaceS, vertical = TvDimens.SpaceXs),
                    ) {
                        Text(qualityBadgeOf(state.quality), style = TvTypography.labelSmall, color = TvPalette.Primary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun TvQqStyleLyric(state: MusicUiState, large: Boolean) {
    if (!state.lyricOn || state.current == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (state.current == null) "选择左侧歌曲开始听歌" else "歌词已关闭", color = TvPalette.OnSurfaceVariant, style = TvTypography.bodyMedium)
        }
        return
    }
    if (state.lyric.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("纯音乐或暂无歌词", color = TvPalette.OnSurfaceVariant, style = if (large) TvTypography.headlineSmall else TvTypography.titleMedium)
        }
        return
    }
    val activeIdx = state.currentLyricIndex()
    val listState = rememberLazyListState()
    LaunchedEffect(activeIdx, state.lyric.size) {
        if (activeIdx in state.lyric.indices) {
            listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0))
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = if (large) TvDimens.SpaceXxxl else TvDimens.SpaceXl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(state.lyric, key = { pos, line -> "$pos:${line.timeMs}" }, contentType = { _, _ -> "tv_lyric" }) { pos, line ->
            val dist = if (activeIdx < 0) 2 else abs(pos - activeIdx)
            val active = pos == activeIdx
            val targetColor = when {
                active -> TvPalette.LyricActive
                dist == 1 -> TvPalette.LyricNear
                else -> TvPalette.LyricFar
            }
            val color by animateColorAsState(targetColor, tween(DesignTokens.Motion.MEDIUM_MS), label = "tvLyricColor")
            val activeStyle = if (large) TvTypography.headlineSmall else TvTypography.titleLarge
            val inactiveStyle = if (large) TvTypography.titleMedium else TvTypography.bodyLarge
            Box(
                Modifier.fillMaxWidth()
                    .clip(TvShapes.Control)
                    .background(if (active) TvPalette.SelectionEmber else Color.Transparent)
                    .padding(horizontal = TvDimens.SpaceM, vertical = if (active) TvDimens.SpaceM else TvDimens.SpaceS),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    line.text,
                    color = color,
                    style = if (active) activeStyle else inactiveStyle,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun TvMusicProgress(state: MusicUiState) {
    Column {
        LinearProgressIndicator(
            progress = { (state.positionMs.toFloat() / state.durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(TvDimens.MusicProgressHeight).clip(CircleShape),
            color = TvPalette.Primary,
            trackColor = TvPalette.Surface3,
        )
        Spacer(Modifier.height(TvDimens.SpaceXs))
        Row(Modifier.fillMaxWidth()) {
            Text(formatMusicTime(state.positionMs), color = TvPalette.OnSurfaceVariant, style = TvTypography.labelSmall)
            Spacer(Modifier.weight(1f))
            Text(formatMusicTime(state.durationMs), color = TvPalette.OnSurfaceVariant, style = TvTypography.labelSmall)
        }
    }
}

@Composable
private fun TvMusicControls(
    state: MusicUiState,
    actions: MusicActions,
    panelRequester: FocusRequester,
    onOpenFullscreen: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
        TvMusicButton("全屏播放", selected = true, requester = panelRequester) { onOpenFullscreen() }
        TvMusicButton(if (state.playing) "暂停" else "播放", selected = state.playing) { actions.onToggle() }
        TvMusicButton("上一首") { actions.onPrevious() }
        TvMusicButton("下一首") { actions.onNext() }
    }
    Spacer(Modifier.height(TvDimens.SpaceS))
    Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
        MusicQuality.entries.forEach { quality ->
            TvMusicButton(qualityBadgeOf(quality), quality == state.quality) { actions.onQuality(quality) }
        }
        TvMusicButton(state.mode.label) { actions.onCycleMode() }
        TvMusicButton(if (state.lyricOn) "歌词开" else "歌词关", state.lyricOn) { actions.onToggleLyric() }
        val track = state.current
        if (track != null) {
            TvMusicButton(if (track.stableKey in state.favoriteKeys) "已收藏" else "收藏", track.stableKey in state.favoriteKeys) {
                actions.onToggleFavorite(track)
            }
        }
    }
}

@Composable
fun TvMusicButton(label: String, selected: Boolean = false, requester: FocusRequester? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.clip(RoundedCornerShape(TvDimens.MusicPillRadius))
            .background(
                when {
                    focused -> TvPalette.Primary
                    selected -> TvPalette.PrimaryContainer
                    else -> TvPalette.Surface3
                },
            )
            .border(
                width = if (focused) TvDimens.FocusStrokeB1 else TvDimens.MusicGlassBorder,
                color = if (focused) TvPalette.FocusStrokeWhite else TvPalette.CinemaGlassBorder,
                shape = RoundedCornerShape(TvDimens.MusicPillRadius),
            )
            .onFocusChanged { focused = it.isFocused }
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .focusable()
            .tvConfirm(onClick)
            .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
    ) {
        Text(
            label,
            style = TvTypography.bodySmall,
            fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Normal,
            color = when {
                focused -> TvPalette.OnPrimary
                selected -> TvPalette.Primary
                else -> TvPalette.OnSurfaceVariant
            },
        )
    }
}

private fun Modifier.tvConfirm(onClick: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.type == KeyEventType.KeyDown && tvKeyActionOf(event.key) == TvKeyAction.Confirm) {
        onClick()
        true
    } else {
        false
    }
}
