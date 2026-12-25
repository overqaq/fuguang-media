package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
private val Years = listOf<Int?>(null, 2026, 2025, 2024, 2023, 2022, 2021, 2020, 2019, 2018, 2017, 2016, 2015)
private val Areas = listOf<String?>(null, "大陆", "香港", "台湾", "美国", "韩国", "日本", "泰国", "印度", "英国", "法国", "其他")
private val Sorts = listOf(
    VodCatalogCoordinator.SORT_TIME to "最新", VodCatalogCoordinator.SORT_HITS to "最热", VodCatalogCoordinator.SORT_SCORE to "最高分",
    VodCatalogCoordinator.SORT_UPS to "顶")
private val Langs = listOf<String?>(null, "国语", "粤语", "英语", "日语", "韩语", "其他")
private val States = listOf<String?>(null, "正片", "预告", "HD")
@Composable fun VodBrowseScreen(
    state: VodBrowseUi,
    onBack: () -> Unit,
    onType: (Int?) -> Unit,
    onYear: (Int?) -> Unit,
    onArea: (String?) -> Unit,
    onSort: (String) -> Unit,
    onLang: (String?) -> Unit = {},
    onMediaState: (String?) -> Unit = {},
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onClearFilters: () -> Unit,
    onPlay: (MediaSummary) -> Unit,
    modifier: Modifier = Modifier,) {
    val hasActiveFilters = state.selectedTypeId != null || state.year != null || state.area != null ||
        state.lang != null || state.mediaState != null || state.sort != VodCatalogCoordinator.SORT_TIME
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        BrowseHeader(state = state, hasActiveFilters = hasActiveFilters, onClearFilters = onClearFilters, onBack = onBack)
        TypeChips(chips = state.chips, selected = state.selectedTypeId, onSelect = onType)
        FilterRow(state = state, onYear = onYear, onArea = onArea, onSort = onSort, onLang = onLang, onMediaState = onMediaState)
        when {
            state.loading && state.items.isEmpty() -> BrowseSkeleton()
            state.items.isEmpty() && state.error -> BrowseError(onRetry = onRetry)
            state.items.isEmpty() -> BrowseEmpty(onClearFilters = onClearFilters)
            else -> BrowseGrid(state = state, onLoadMore = onLoadMore, onPlay = onPlay)
        }
    }
}
@Composable private fun BrowseHeader(state: VodBrowseUi, hasActiveFilters: Boolean, onClearFilters: () -> Unit, onBack: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = Space.xs, end = Space.l), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back), tint = FanqieColors.OnSurface, modifier = Modifier.size(25.dp))
        }
        Text(
            text = stringResource(
                when (state.category) {
                    MediaType.TV -> R.string.vod_browse_title_tv
                    MediaType.ANIME -> R.string.vod_browse_title_anime
                    MediaType.SHORT -> R.string.vod_browse_title_short
                    else -> R.string.vod_browse_title_movie
                },),
            style = MaterialTheme.typography.titleLarge,
            color = FanqieColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),)
        if (hasActiveFilters) {
            TextButton(onClick = onClearFilters) {
                Text(text = "重置筛选", style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary, maxLines = 1)
            }
        }
        Text(text = stringResource(R.string.vod_browse_count, state.items.size), style = FanqieText.SectionCount, color = FanqieColors.OnSurfaceVariant, maxLines = 1)
    }
}
@Composable private fun TypeChips(chips: List<VodTypeChip>, selected: Int?, onSelect: (Int?) -> Unit) {
    LazyRow(
        modifier = Modifier.height(48.dp), contentPadding = PaddingValues(horizontal = Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
        items(chips, key = { it.typeId?.toString() ?: "all" }) { chip -> val active = chip.typeId == selected
            Box(
                modifier = Modifier.height(48.dp).selectable(
                        selected = active,
                        role = Role.Tab,
                        onClick = { onSelect(chip.typeId) },),
                contentAlignment = Alignment.Center,) {
                Box(
                    modifier = Modifier.height(34.dp).widthIn(min = 52.dp).clip(RoundedCornerShape(17.dp))
                        .background(if (active) FanqieColors.PrimaryContainer else FanqieColors.CinemaGlass)
                        .border(1.dp, if (active) FanqieColors.Primary else FanqieColors.CinemaGlassBorder, RoundedCornerShape(17.dp))
                        .padding(horizontal = Space.m),
                    contentAlignment = Alignment.Center) {
                    Text(
                        text = chip.name,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (active) FanqieColors.OnPrimaryContainer else FanqieColors.OnSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}
@Composable
private fun FilterRow(state: VodBrowseUi, onYear: (Int?) -> Unit, onArea: (String?) -> Unit, onSort: (String) -> Unit, onLang: (String?) -> Unit, onMediaState: (String?) -> Unit) {
    var moreExpanded by remember { mutableStateOf(false) }
    val extraActiveCount = listOf(state.lang, state.mediaState).count { it != null }
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = Space.s),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(Sorts, key = { "sort:${it.first}" }) { (wire, label) ->
                    BrowseFilterChip(label = label, selected = state.sort == wire, onClick = { onSort(wire) })
                }
            }
            Spacer(Modifier.width(Space.xs))
            val moreLabel = when {
                moreExpanded -> "收起"
                extraActiveCount > 0 -> "更多($extraActiveCount)"
                else -> "更多"
            }
            BrowseFilterChip(
                label = moreLabel,
                selected = moreExpanded || extraActiveCount > 0,
                onClick = { moreExpanded = !moreExpanded },
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = Space.l),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(Areas, key = { "area:${it ?: "all"}" }) { area ->
                BrowseFilterChip(
                    label = area ?: "全部地区",
                    selected = state.area == area,
                    onClick = { onArea(area) },
                )
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = Space.l),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(Years, key = { "year:${it?.toString() ?: "all"}" }) { year ->
                BrowseFilterChip(
                    label = year?.toString() ?: "全部年份",
                    selected = state.year == year,
                    onClick = { onYear(year) },
                )
            }
        }
        if (moreExpanded) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = Space.l),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(Langs, key = { "lang:${it ?: "all"}" }) { lang ->
                    BrowseFilterChip(
                        label = lang ?: "全部语言",
                        selected = state.lang == lang,
                        onClick = { onLang(lang) },
                    )
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = Space.l),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(States, key = { "state:${it ?: "all"}" }) { mediaState ->
                    BrowseFilterChip(
                        label = mediaState ?: "全部状态",
                        selected = state.mediaState == mediaState,
                        onClick = { onMediaState(mediaState) },
                    )
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l).height(1.dp).background(FanqieColors.OutlineVariant))
    }
}
@Composable private fun BrowseFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
        border = BorderStroke(1.dp, if (selected) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
        modifier = Modifier.heightIn(min = 32.dp),
    ) {
        Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                color = if (selected) FanqieColors.Primary else FanqieColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
@Composable private fun browseGridColumns(): Int {
    val config = LocalConfiguration.current
    val fontScale = LocalDensity.current.fontScale
    return when {
        config.screenWidthDp >= 960 -> 6
        config.screenWidthDp >= 720 -> 5
        config.screenWidthDp >= 560 -> 4
        fontScale >= 1.5f -> 2
        else -> TvSizeTokens.Phone.gridColumns
    }
}
@Composable private fun BrowseGrid(state: VodBrowseUi, onLoadMore: () -> Unit, onPlay: (MediaSummary) -> Unit) {
    val columns = browseGridColumns()
    val gridState = rememberLazyGridState()
    LaunchedEffect(gridState, state.items.size, state.end) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
                if (!state.end && last >= state.items.size - 6) onLoadMore()
            }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns), state = gridState, modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Space.l, end = Space.l, top = Space.s, bottom = Space.xxl),
        horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        items(state.items, key = { it.stableKey }) { item ->
            VodPosterCard(item = item, titleMaxLines = 2, onClick = { onPlay(item) })
        }
        if (state.loadingMore) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(modifier = Modifier.fillMaxWidth().padding(Space.m), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = FanqieColors.Primary, strokeWidth = 2.dp)
                }
            }
        } else if (state.end) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = stringResource(R.string.vod_browse_end), style = MaterialTheme.typography.labelSmall,
                    color = FanqieColors.OnSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(Space.m))
            }
        }
    }
}
@Composable private fun BrowseSkeleton() {
    val columns = browseGridColumns()
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(Space.l),
        horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(20.dp), userScrollEnabled = false) {
        items(columns * 3, key = { "browse-skel-$it" }) {
            Column {
                Box(modifier = Modifier.fillMaxWidth().aspectRatio(TvDimens.PosterAspectRatio).background(FanqieColors.SurfaceContainer, MaterialTheme.shapes.medium))
                Spacer(Modifier.height(Space.s))
                Box(modifier = Modifier.fillMaxWidth(0.8f).height(12.dp).background(FanqieColors.SurfaceContainer, MaterialTheme.shapes.extraSmall))
            }
        }
    }
}
@Composable private fun BrowseEmpty(onClearFilters: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text = stringResource(R.string.vod_browse_empty_title), style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        Spacer(Modifier.height(Space.s))
        Text(text = stringResource(R.string.vod_browse_empty_body), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
        Spacer(Modifier.height(Space.l))
        Button(onClick = onClearFilters) { Text(stringResource(R.string.vod_clear_filters)) }
    }
}
@Composable private fun BrowseError(onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text = stringResource(R.string.vod_browse_error_title), style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        Spacer(Modifier.height(Space.s))
        Text(text = stringResource(R.string.vod_browse_error_body), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
        Spacer(Modifier.height(Space.l))
        Button(onClick = onRetry) { Text(stringResource(R.string.vod_retry)) }
    }
}
