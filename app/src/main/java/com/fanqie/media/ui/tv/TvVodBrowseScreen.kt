package com.fanqie.media.ui.tv
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
private const val MAX_BROWSE_FOCUS_FRAMES = 30
class TvBrowseMemory {
    internal var cursor: TvVodCursor? = null
    internal val grid = LazyGridState()
    internal val bar = LazyListState()
    internal var searchRow = 0
    internal var searchCol = 0
    internal fun clearSearch() { searchRow = 0; searchCol = 0 }
}

@Composable fun TvVodBrowseScreen(
    state: VodBrowseUi, searchState: VodSearchUi, railDestinations: List<TvRailDestination>, selectedPage: TvRailDestination, searchOpen: Boolean,
    searchInitialQuery: String?, onSearchOpenChange: (Boolean) -> Unit, onRailSelect: (TvRailDestination) -> Unit,
    onOpenCategory: (MediaType) -> Unit, onSelectType: (Int?) -> Unit, onSelectSort: (String) -> Unit, onSelectYear: (Int?) -> Unit,
    onSelectArea: (String?) -> Unit, onSelectLang: (String?) -> Unit, onSelectMediaState: (String?) -> Unit, onLoadMore: () -> Unit,
    onRetry: () -> Unit, onClearFilters: () -> Unit, onSearch: (String) -> Unit, onRetrySearch: () -> Unit, onEnterItem: (MediaSummary) -> Unit,
    onExit: () -> Unit, modifier: Modifier = Modifier, onMenuKey: (() -> Unit)? = null, memory: TvBrowseMemory = remember { TvBrowseMemory() }) {
    if (searchOpen) {
        TvVodSearchScreen(
            state = searchState,
            initialQuery = searchInitialQuery,
            memory = memory,
            onSearch = onSearch,
            onRetry = onRetrySearch,
            onBack = { onSearchOpenChange(false) },
            onOpen = onEnterItem,
            modifier = modifier,)
        return
    }
    val dimens = TvDimens.LocalTvScaled.current
    val columns = TvDimens.PosterColumns
    val focusInset = dimens.focusRingOffset + dimens.focusStrokeB1
    val selectedPageIndex = TvVodBrowseLogic.railIndexFor(railDestinations, selectedPage)
    val barEntries = remember(state.chips, state.selectedTypeId, state.year, state.area, state.sort, state.lang, state.mediaState) {
        TvVodBrowseLogic.barEntries(state)
    }
    val gridItems = remember(state.items) { state.items.distinctBy { it.stableKey } }
    var cursor by remember {
        mutableStateOf(memory.cursor ?: TvVodCursor(railIndex = selectedPageIndex, topIndex = TvVodBrowseLogic.categoryIndex(state.category), zone = TvVodZone.GRID,))
    }
    var filterKind by remember { mutableStateOf<TvVodFilterKind?>(null) }
    var filterRow by remember { mutableStateOf(0) }
    var filterCol by remember { mutableStateOf(0) }
    val rootRequester = remember { FocusRequester() }
    var rootFocused by remember { mutableStateOf(false) }
    val gridState = memory.grid
    val barState = memory.bar
    val shownCursor = TvVodBrowseLogic.clamp(
        cursor = cursor, railCount = railDestinations.size, topCount = TvVodBrowseLogic.TOP_COUNT, barCount = barEntries.size,
        itemCount = gridItems.size, columns = columns)
    SideEffect { memory.cursor = shownCursor.copy(onRail = false) }
    val filterSpec = filterKind?.let { TvVodBrowseLogic.filterSpec(it, state) }
    LaunchedEffect(state.category) {
        val index = TvVodBrowseLogic.categoryIndex(state.category)
        if (cursor.zone != TvVodZone.TOP && cursor.topIndex != index) { cursor = cursor.copy(topIndex = index, barIndex = 0, gridRow = 0, gridCol = 0) }
    }
    LaunchedEffect(railDestinations.size, barEntries.size, gridItems.size, columns) {
        cursor = TvVodBrowseLogic.clamp(
            cursor = cursor, railCount = railDestinations.size, topCount = TvVodBrowseLogic.TOP_COUNT, barCount = barEntries.size,
            itemCount = gridItems.size, columns = columns)
    }
    LaunchedEffect(Unit) {
        repeat(MAX_BROWSE_FOCUS_FRAMES) {
            if (rootFocused) return@LaunchedEffect
            runCatching { rootRequester.requestFocus() }
            withFrameNanos { }
        }
    }
    LaunchedEffect(shownCursor.zone, shownCursor.barIndex, barEntries.size) {
        if (shownCursor.zone == TvVodZone.CHIPS && barEntries.isNotEmpty()) {
            val target = shownCursor.barIndex.coerceIn(0, barEntries.lastIndex)
            runCatching { barState.animateScrollToItem(target) }
        }
    }
    LaunchedEffect(
        shownCursor.zone, shownCursor.gridRow, gridItems.size, state.loading, state.category, state.selectedTypeId, state.year, state.area,
        state.sort, state.lang, state.mediaState) {
        if (shownCursor.zone == TvVodZone.GRID && gridItems.isNotEmpty() && !state.loading) {
            val target = (shownCursor.gridRow * columns).coerceIn(0, gridItems.lastIndex)
            if (gridState.layoutInfo.visibleItemsInfo.none { it.index == target }) gridState.scrollToItem(target)
        }
    }
    LaunchedEffect(shownCursor.zone, shownCursor.gridRow, gridItems.size, state.loading, state.loadingMore, state.end) {
        if (shownCursor.zone == TvVodZone.GRID && TvVodBrowseLogic.shouldLoadMore(state, shownCursor.gridRow, gridItems.size, columns)) { onLoadMore() }
    }
    val handleBrowseBack: () -> Unit = {
        when {
            filterKind != null -> filterKind = null
            shownCursor.onRail -> cursor = shownCursor.copy(onRail = false)
            else -> onExit()
        }
    }
    val applyFilter: (TvVodFilterKind, TvVodFilterOption) -> Unit = { kind, option ->
        when (kind) {
            TvVodFilterKind.SORT -> onSelectSort(option.value ?: TvVodBrowseLogic.SORT_OPTIONS.first().second)
            TvVodFilterKind.YEAR -> onSelectYear(option.value?.toIntOrNull())
            TvVodFilterKind.AREA -> onSelectArea(option.value)
            TvVodFilterKind.LANG -> onSelectLang(option.value)
            TvVodFilterKind.STATE -> onSelectMediaState(option.value)
        }
        cursor = shownCursor.copy(zone = TvVodZone.CHIPS, gridRow = 0, gridCol = 0)
        filterKind = null
    }
    val confirmAtCursor: () -> Unit = {
        val c = shownCursor
        if (c.onRail) {
            railDestinations.getOrNull(c.railIndex)?.let(onRailSelect)
        } else {
            when (c.zone) {
                TvVodZone.TOP -> {
                    if (c.topIndex == TvVodBrowseLogic.SEARCH_INDEX) {
                        onSearchOpenChange(true)
                    } else {
                        val type = TvVodBrowseLogic.categoryAt(c.topIndex)
                        if (type != null && type != state.category) {
                            cursor = c.copy(zone = TvVodZone.TOP, topIndex = c.topIndex.coerceAtLeast(0), barIndex = 0, gridRow = 0, gridCol = 0)
                            onOpenCategory(type)
                        }
                    }
                }
                TvVodZone.CHIPS -> {
                    when (val entry = barEntries.getOrNull(c.barIndex)) {
                        is TvVodBarEntry.Chip -> { cursor = c.copy(zone = TvVodZone.CHIPS, gridRow = 0, gridCol = 0); onSelectType(entry.typeId) }
                        is TvVodBarEntry.Filter -> {
                            val spec = TvVodBrowseLogic.filterSpec(entry.kind, state)
                            val position = TvVodFilterSheetLogic.selectedPosition(spec)
                            filterRow = position.first
                            filterCol = position.second
                            filterKind = entry.kind
                        }
                        null -> Unit
                    }
                }
                TvVodZone.GRID -> {
                    if (gridItems.isEmpty()) {
                        when {
                            state.loading -> Unit
                            state.error -> onRetry()
                            TvVodBrowseLogic.hasActiveFilters(state) -> onClearFilters()
                            else -> onRetry()
                        }
                    } else { val index = TvVodBrowseLogic.itemIndex(c, columns); gridItems.getOrNull(index)?.let(onEnterItem) }
                }
            }
        }
    }
    val handleRootKey: (KeyEvent) -> Boolean = { event ->
        if (event.type != KeyEventType.KeyDown) {
            false
        } else {
            val action = tvKeyActionOf(event.key)
            val activeKind = filterKind
            if (activeKind != null) {
                val spec = TvVodBrowseLogic.filterSpec(activeKind, state)
                when (action) {
                    TvKeyAction.DpadLeft, TvKeyAction.DpadRight,
                    TvKeyAction.DpadUp, TvKeyAction.DpadDown,
                    -> {
                        val next = TvVodFilterSheetLogic.move(row = filterRow, col = filterCol, action = action, optionCount = spec.options.size)
                        filterRow = next.first
                        filterCol = next.second
                        true
                    }
                    TvKeyAction.Confirm -> {
                        val index = TvVodFilterSheetLogic.optionIndex(filterRow, filterCol)
                        spec.options.getOrNull(index)?.let { option -> applyFilter(activeKind, option) }
                        true
                    }
                    TvKeyAction.Back -> { filterKind = null; true }
                    TvKeyAction.Menu, TvKeyAction.PlayPause,
                    TvKeyAction.Guide, TvKeyAction.Search, TvKeyAction.Unmapped,
                    -> false
                }
            } else {
                when (action) {
                    TvKeyAction.DpadLeft, TvKeyAction.DpadRight,
                    TvKeyAction.DpadUp, TvKeyAction.DpadDown,
                    -> {
                        cursor = TvVodBrowseLogic.move(
                            cursor = shownCursor, action = action, railCount = railDestinations.size, topCount = TvVodBrowseLogic.TOP_COUNT,
                            barCount = barEntries.size, itemCount = gridItems.size, columns = columns, selectedPageIndex = selectedPageIndex)
                        true
                    }
                    TvKeyAction.Confirm -> { confirmAtCursor(); true }
                    TvKeyAction.Back -> { handleBrowseBack(); true }
                    TvKeyAction.Menu -> {
                        if (onMenuKey != null) {
                            onMenuKey()
                            true
                        } else { false }
                    }
                    TvKeyAction.PlayPause, TvKeyAction.Guide, TvKeyAction.Search,
                    TvKeyAction.Unmapped,
                    -> false
                }
            }
        }
    }
    BackHandler { handleBrowseBack() }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(rootRequester).onFocusChanged { rootFocused = it.isFocused }.focusable()
            .onPreviewKeyEvent { event -> handleRootKey(event) },) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val contentWidth = maxWidth - dimens.b1PageMargin * 2 - dimens.railWidth - dimens.railGap
            val gridInnerWidth = contentWidth - focusInset * 2
            val cardWidth = ((gridInnerWidth - dimens.b1CardGap * (columns - 1)) / columns).coerceAtLeast(0.dp)
            val cardHeight = cardWidth / TvDimens.PosterAspectRatio
            val showLoading = state.loading || (gridItems.isEmpty() && !state.error && state.page == 0)
            Row(
                modifier = Modifier.fillMaxSize().padding(start = dimens.b1PageMargin, end = dimens.b1PageMargin, top = dimens.safeVertical, bottom = dimens.safeVertical),
                horizontalArrangement = Arrangement.spacedBy(dimens.railGap)) {
                TvVodRail(
                    destinations = railDestinations, selectedIndex = railDestinations.indexOf(selectedPage),
                    railIndex = if (shownCursor.onRail) shownCursor.railIndex else -1, dimens = dimens)
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    Row(modifier = Modifier.fillMaxWidth().heightIn(min = dimens.controlHeight), verticalAlignment = Alignment.CenterVertically) {
                        Text(text = TvVodCopy.TITLE, style = TvType.PageTitle, color = TvPalette.OnSurface, maxLines = 1)
                        Spacer(modifier = Modifier.width(TvDimens.SpaceXl * dimens.scale))
                        MediaType.entries.forEachIndexed { index, type -> val selected = state.category == type
                            val focused = !shownCursor.onRail && shownCursor.zone == TvVodZone.TOP && shownCursor.topIndex == index
                            TvVodPill(
                                label = type.vodLabel(),
                                fill = if (selected) TvPalette.Primary else TvPalette.Surface2,
                                textColor = if (selected) {
                                    TvPalette.OnPrimary
                                } else { TvPalette.OnSurfaceVariant },
                                focused = focused,
                                minWidth = false,)
                            if (index < MediaType.entries.lastIndex) { Spacer(modifier = Modifier.width(TvDimens.SpaceM * dimens.scale)) }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        val searchFocused = !shownCursor.onRail && shownCursor.zone == TvVodZone.TOP && shownCursor.topIndex == TvVodBrowseLogic.SEARCH_INDEX
                        TvVodPill(
                            label = TvVodCopy.SEARCH_PILL, fill = if (searchFocused) TvPalette.Primary else TvPalette.Surface3,
                            textColor = if (searchFocused) TvPalette.OnPrimary else TvPalette.Primary, focused = searchFocused,
                            modifier = Modifier.width(TvDimens.SettingPreviewWidth * dimens.scale), minWidth = false)
                    }
                    Spacer(modifier = Modifier.height(TvDimens.SpaceL * dimens.scale))
                    LazyRow(
                        state = barState, modifier = Modifier.fillMaxWidth().height(dimens.controlHeight + focusInset * 2),
                        contentPadding = PaddingValues(horizontal = focusInset, vertical = focusInset),
                        horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap)) {
                        items(
                            count = barEntries.size,
                            key = { index ->
                                when (val entry = barEntries[index]) {
                                    is TvVodBarEntry.Chip -> "chip-${entry.typeId ?: "all"}"
                                    is TvVodBarEntry.Filter -> "filter-${entry.kind.name}"
                                }
                            },
                        ) { index -> val entry = barEntries[index]
                            val focused = !shownCursor.onRail && shownCursor.zone == TvVodZone.CHIPS && shownCursor.barIndex == index
                            when (entry) {
                                is TvVodBarEntry.Chip -> TvVodPill(
                                    label = entry.label,
                                    fill = if (entry.selected) TvPalette.Primary else TvPalette.Surface2,
                                    textColor = if (entry.selected) {
                                        TvPalette.OnPrimary
                                    } else { TvPalette.OnSurfaceVariant },
                                    focused = focused,
                                    minWidth = false,)
                                is TvVodBarEntry.Filter -> TvVodPill(
                                    label = entry.label,
                                    fill = if (entry.active) TvPalette.Surface3 else TvPalette.Surface2,
                                    textColor = if (entry.active) {
                                        TvPalette.Primary
                                    } else { TvPalette.OnSurfaceVariant },
                                    focused = focused,
                                    minWidth = false,)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(TvDimens.SpaceS * dimens.scale))
                    Box(modifier = Modifier.fillMaxSize()) {
                        when {
                            showLoading && gridItems.isEmpty() -> TvVodBrowseSkeleton(columns = columns, cardWidth = cardWidth, cardHeight = cardHeight, inset = focusInset, dimens = dimens)
                            gridItems.isEmpty() -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                val failed = state.error
                                val filtersActive = TvVodBrowseLogic.hasActiveFilters(state)
                                val actionLabel = when {
                                    failed -> TvVodCopy.RETRY
                                    filtersActive -> TvVodCopy.CLEAR_FILTERS
                                    else -> TvVodCopy.REFRESH
                                }
                                TvVodEmptyPanel(
                                    title = if (failed) TvVodCopy.LOAD_FAILED else TvVodCopy.EMPTY,
                                    hint = when {
                                        failed -> TvVodCopy.LOAD_FAILED_HINT
                                        filtersActive -> TvVodCopy.EMPTY_CLEAR_HINT
                                        else -> TvVodCopy.EMPTY_HINT
                                    },
                                    actionLabel = actionLabel,
                                    focused = !shownCursor.onRail && shownCursor.zone == TvVodZone.GRID,)
                            }
                            else -> LazyVerticalGrid(
                                columns = GridCells.Fixed(columns), state = gridState, modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = focusInset, vertical = focusInset),
                                horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap),
                                verticalArrangement = Arrangement.spacedBy(dimens.sectionGap)) {
                                items(
                                    count = gridItems.size,
                                    key = { index -> gridItems[index].stableKey },
                                ) { index -> val item = gridItems[index]
                                    val row = index / columns
                                    val col = index % columns
                                    val focused = !shownCursor.onRail && shownCursor.zone == TvVodZone.GRID && shownCursor.gridRow == row &&
                                        shownCursor.gridCol == col
                                    TvVodPosterCard(item = item, width = cardWidth, height = cardHeight, focused = focused)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (filterSpec != null) { TvVodFilterSheet(spec = filterSpec, cursorRow = filterRow, cursorCol = filterCol, dimens = dimens) }
    }
}
@Composable private fun TvVodRail(destinations: List<TvRailDestination>, selectedIndex: Int, railIndex: Int, dimens: TvDimens.Scaled) {
    Column(
        modifier = Modifier.width(dimens.railWidth).fillMaxHeight().background(TvPalette.Surface1, TvShapes.Card),
        verticalArrangement = Arrangement.spacedBy(dimens.cardTitleGap), horizontalAlignment = Alignment.CenterHorizontally) {
        destinations.forEachIndexed { index, dest -> val selected = index == selectedIndex
            val focused = index == railIndex
            val contentColor = if (selected) TvPalette.Primary else TvPalette.OnSurfaceVariant
            Column(
                modifier = Modifier.fillMaxWidth().height(dimens.railItemHeight).tvFocusRing(focused = focused, width = dimens.focusRingWidth, shape = TvShapes.Control).background(if (selected) TvPalette.PrimaryContainer else Color.Transparent, TvShapes.Control),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(painter = painterResource(tvRailIconOf(dest)), contentDescription = null, tint = contentColor, modifier = Modifier.size(dimens.railIconSize))
                Spacer(modifier = Modifier.height(TvDimens.SpaceXs * dimens.scale))
                Text(text = dest.label, style = TvType.Label, color = contentColor, maxLines = 1)
            }
        }
    }
}
@Composable private fun TvVodFilterSheet(spec: TvVodFilterSpec, cursorRow: Int, cursorCol: Int, dimens: TvDimens.Scaled) {
    val columns = TvVodFilterSheetLogic.COLUMNS
    val optionCount = spec.options.size
    val rows = (optionCount + columns - 1) / columns
    Box(modifier = Modifier.fillMaxSize().background(TvPalette.ScrimHero), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.width(TvDimens.SettingMenuWidth * dimens.scale).background(TvPalette.Surface2, TvShapes.Card).padding(dimens.sectionGap)) {
            Text(text = TvVodCopy.FILTER_TITLE_PREFIX + spec.title, style = TvType.SectionTitle, color = TvPalette.OnSurface, maxLines = 1)
            Spacer(modifier = Modifier.height(TvDimens.SpaceL * dimens.scale))
            for (row in 0 until rows) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap)) {
                    for (col in 0 until columns) {
                        val index = row * columns + col
                        val option = spec.options.getOrNull(index)
                        if (option != null) {
                            val selected = index == spec.selectedIndex
                            val focused = row == cursorRow && col == cursorCol
                            TvVodPill(
                                label = option.label,
                                fill = if (selected) TvPalette.Primary else TvPalette.Surface3,
                                textColor = if (selected) {
                                    TvPalette.OnPrimary
                                } else { TvPalette.OnSurface },
                                focused = focused,
                                modifier = Modifier.weight(1f),
                                minWidth = false,)
                        } else { Spacer(modifier = Modifier.weight(1f)) }
                    }
                }
                if (row < rows - 1) { Spacer(modifier = Modifier.height(dimens.b1CardGap)) }
            }
            Spacer(modifier = Modifier.height(TvDimens.SpaceL * dimens.scale))
            Text(text = TvVodCopy.FILTER_HINT, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun TvVodBrowseSkeleton(columns: Int, cardWidth: Dp, cardHeight: Dp, inset: Dp, dimens: TvDimens.Scaled) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = inset, vertical = inset), horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap),
        verticalArrangement = Arrangement.spacedBy(dimens.sectionGap), userScrollEnabled = false) {
        items(count = columns.coerceAtLeast(1) * 3) {
            Column(modifier = Modifier.width(cardWidth)) {
                TvShimmerBlock(modifier = Modifier.width(cardWidth).height(cardHeight))
                Spacer(modifier = Modifier.height(dimens.cardTitleGap))
                TvShimmerBlock(modifier = Modifier.fillMaxWidth().height(dimens.rowTitleHeight))
            }
        }
    }
}
