package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.*
import kotlinx.coroutines.delay
import androidx.compose.ui.res.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.core.ColdStartTrace
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
@Composable fun VodHomeScreen(
    home: VodHomeUi,
    onSearch: () -> Unit,
    onBrowse: () -> Unit,
    onMore: (String) -> Unit = {},
    onRetry: () -> Unit,
    onPlay: (MediaSummary) -> Unit,
    modifier: Modifier = Modifier, onBack: (() -> Unit)? = null,) {
    val skeletonVisible = home.rows.isEmpty() && home.loading
    LaunchedEffect(skeletonVisible) {
        if (skeletonVisible) {
            ColdStartTrace.mark("vod_skeleton", "category=${home.category.wire}")
        }
    }
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        VodHomeHeader(onBack = onBack, category = home.category, onSearch = onSearch, onBrowse = onBrowse)
        when {
            home.rows.isEmpty() && home.loading -> HomeSkeleton()
            home.rows.isEmpty() -> HomeEmpty(onRetry = onRetry)
            else -> HomeRows(home = home, onRetry = onRetry, onPlay = onPlay, onMore = onMore)
        }
    }
}
@Composable private fun VodHomeHeader(onBack: (() -> Unit)?, category: MediaType, onSearch: () -> Unit, onBrowse: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "返回") }
        Text(
            text = stringResource(
                when (category) {
                    MediaType.TV -> R.string.vod_tv_title
                    MediaType.ANIME -> R.string.vod_anime_title
                    MediaType.SHORT -> R.string.vod_short_title
                    else -> R.string.vod_movie_title
                },),
            style = MaterialTheme.typography.headlineSmall,
            color = FanqieColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),)
        Row(
            modifier = Modifier.height(36.dp).clip(RoundedCornerShape(50)).background(FanqieColors.CinemaGlass)
                .border(1.dp, FanqieColors.CinemaGlassBorder, RoundedCornerShape(50))
                .clickable(onClickLabel = stringResource(R.string.vod_browse_entry), onClick = onBrowse).padding(horizontal = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
            Icon(painter = painterResource(R.drawable.ic_filter), contentDescription = null, tint = FanqieColors.Primary, modifier = Modifier.size(18.dp))
            Text(text = stringResource(R.string.vod_browse_entry), style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
        }
        IconButton(onClick = onSearch) {
            Icon(
                imageVector = Icons.Rounded.Search, contentDescription = stringResource(R.string.vod_search_title), tint = FanqieColors.OnSurface,
                modifier = Modifier.size(23.dp))
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun HomeRows(
    home: VodHomeUi,
    onRetry: () -> Unit,
    onPlay: (MediaSummary) -> Unit,
    onMore: (String) -> Unit = {},) {
    val heroItems = remember(home.rows) { pickHeroItems(home.rows) }
    val pullState = rememberPullToRefreshState()
    val latestLoading by rememberUpdatedState(home.loading)
    LaunchedEffect(pullState.isRefreshing) {
        if (pullState.isRefreshing) {
            onRetry()
            delay(500L)
            var waited = 0L
            while (latestLoading && waited < 4_000L) {
                delay(150L)
                waited += 150L
            }
            pullState.endRefresh()
        }
    }
    Box(modifier = Modifier.fillMaxSize().clipToBounds().nestedScroll(pullState.nestedScrollConnection)) {
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxl), verticalArrangement = Arrangement.spacedBy(Space.l)) {
            if (heroItems.isNotEmpty()) {
                item(key = "hero") { VodHeroCarousel(items = heroItems, onPlay = onPlay) }
            }
            items(home.rows, key = { it.id }) { row -> VodHomeSection(row = row, onRetry = onRetry, onPlay = onPlay, onMore = onMore)
            }
        }
        if (pullState.isRefreshing || pullState.verticalOffset > 1f) {
            PullToRefreshContainer(
                state = pullState,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = FanqieColors.SurfaceContainer,
                contentColor = FanqieColors.Primary,
            )
        }
    }
}
private fun pickHeroItems(rows: List<VodHomeRowUi>, limit: Int = 5): List<MediaSummary> {
    val seen = mutableSetOf<String>()
    val picks = mutableListOf<MediaSummary>()
    val depth = rows.maxOfOrNull { it.items.size } ?: 0
    for (index in 0 until depth) {
        for (row in rows) {
            val item = row.items.getOrNull(index) ?: continue
            if (seen.add(item.stableKey)) picks += item
            if (picks.size >= limit) return picks
        }
    }
    return picks
}
@Composable private fun VodHomeSection(
    row: VodHomeRowUi,
    onRetry: () -> Unit,
    onPlay: (MediaSummary) -> Unit,
    onMore: (String) -> Unit = {},) {
    val fontScale = LocalDensity.current.fontScale
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val formFactor = LocalConfiguration.current.tvFormFactor()
    val cardWidth = when (formFactor) {
        TvFormFactor.Tablet -> tabletPosterCardWidth(spec = TvSizeTokens.Tablet, windowWidthDp = screenWidthDp, fontScale = fontScale)
        else -> PhonePosterMetrics.posterCardWidth(screenWidthDp = screenWidthDp, fontScale = fontScale)
    }
    val titleLines = if (fontScale >= PhonePosterMetrics.LARGE_FONT_SCALE) 4 else 2
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = row.title, style = FanqieText.SectionTitle, color = FanqieColors.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { onMore(row.sort) }) { Text(text = "更多", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary) }
        }
        Spacer(Modifier.height(Space.m))
        if (row.failed) {
            FailedRow(onRetry = onRetry)
        } else {
            val rowState = rememberSaveable(row.id, saver = LazyListState.Saver) { LazyListState() }
            LazyRow(state = rowState, contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                itemsIndexed(row.items, key = { idx, item -> "${row.id}:${item.stableKey}:$idx" }) { _, item -> VodPosterCard(
                        item = item,
                        modifier = Modifier.width(cardWidth),
                        titleMaxLines = titleLines,
                        onClick = { onPlay(item) },)
                }
            }
        }
    }
}
@Composable private fun FailedRow(onRetry: () -> Unit) {
    Surface(
        color = FanqieColors.CinemaGlass,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l),
    ) {
        Row(modifier = Modifier.padding(horizontal = Space.m, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.vod_section_unavailable), style = MaterialTheme.typography.bodyMedium,
                color = FanqieColors.OnSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) {
                Text(text = stringResource(R.string.vod_retry), style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
            }
        }
    }
}
@Composable private fun HomeSkeleton() {
    Column(modifier = Modifier.fillMaxSize().padding(top = Space.m), verticalArrangement = Arrangement.spacedBy(Space.xl)) {
        repeat(3) { VodHomeSkeletonRow() }
    }
}
@Composable private fun HomeEmpty(onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text = stringResource(R.string.vod_home_empty_title), style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        Spacer(Modifier.height(Space.s))
        Text(text = stringResource(R.string.vod_home_empty_body), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
        Spacer(Modifier.height(Space.l))
        Button(onClick = onRetry) { Text(stringResource(R.string.vod_retry)) }
    }
}
@Composable fun VodSectionPlaceholder(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth().height(88.dp).padding(horizontal = Space.l).background(FanqieColors.SurfaceContainer, MaterialTheme.shapes.medium),
        contentAlignment = Alignment.Center,
    ) { Text(text = text, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant) }
}
