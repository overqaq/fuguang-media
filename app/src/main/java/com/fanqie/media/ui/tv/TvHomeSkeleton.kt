package com.fanqie.media.ui.tv
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import com.fanqie.media.ui.theme.*
private const val TAG = "FanqieTv"
private const val MAX_FOCUS_REQUEST_FRAMES = 30
private const val LAYER_RAIL = "rail-focus"
private const val RAIL_FOCUS_ROW = -1
private data class TvSelection(val rowTitle: String, val label: String)
internal fun tvHomeDpadMoves(focus: TvFocusState, rail: TvRailFocusState, action: TvKeyAction): Boolean = when (action) {
    TvKeyAction.DpadLeft -> {
        val moved = if (rail.onRail) rail.moveVertical(-1) else focus.moveHorizontal(-1)
        if (!rail.onRail && !moved) rail.moveVertical(1)
        true
    }
    TvKeyAction.DpadRight -> {
        if (rail.onRail) rail.leave()
        focus.moveHorizontal(1)
        true
    }
    TvKeyAction.DpadUp -> { val moved = if (rail.onRail) rail.moveVertical(-1) else focus.moveVertical(-1); moved || rail.onRail }
    TvKeyAction.DpadDown -> { val moved = if (rail.onRail) rail.moveVertical(1) else focus.moveVertical(1); moved || rail.onRail } else -> false
}
// Hold the last rendered data while a child page is open. Refresh in place on return.
class TvHomeMemory {
    internal var load: TvHomeLoadResult = TvHomeLoadResult.Loading
    internal var live = TvLiveNowSource.Data()
    internal var personal = TvPersonalSource.PersonalData()
    internal var follows = emptyList<com.fanqie.media.ui.FollowEntry>()
    internal var rowId: String? = null
    internal var itemId: String? = null
    internal var column = 0
    internal val page = LazyListState()
    internal val rows = mutableMapOf<String, LazyListState>()
}

@Composable fun TvHomeSkeleton(
    spec: TvSizeSpec, backDispatcher: TvBackDispatcher, onExit: () -> Unit, modifier: Modifier = Modifier,
    source: TvHomeCatalogSource = EmptyTvHomeSource, onRailSelect: ((TvRailDestination) -> Unit)? = null, onEnterItem: ((TvHomeItem) -> Unit)? = null,
    railDestinations: List<TvRailDestination> = TvRailDestination.visibleEntries, onMenuKey: (() -> Unit)? = null, heroVisible: Boolean = true,
    selectedPage: TvRailDestination = TvRailDestination.Home, personalSource: TvPersonalSource = EmptyTvPersonalSource,
    onSwitchLiveChannel: ((TvHomeItem) -> Unit)? = null, liveNowSource: TvLiveNowSource = EmptyTvLiveNowSource,
    onOpenLiveNow: ((TvLiveChannel) -> Unit)? = null, onSearchKey: (() -> Unit)? = null, memory: TvHomeMemory = remember { TvHomeMemory() }) {
    val configuration = LocalConfiguration.current
    val dimens: TvDimens.Scaled = remember(configuration.screenWidthDp, configuration.screenHeightDp) {
        TvDimens.scaled(canvasWidthDp = configuration.screenWidthDp.toFloat(), canvasHeightDp = configuration.screenHeightDp.toFloat())
    }
    val overscanH: Dp = dimens.safeHorizontal
    val overscanV: Dp = dimens.safeVertical
    val detailGeometry = remember(dimens, configuration) { TvDetailGeometry(dimens = dimens, canvasHeight = configuration.screenHeightDp.dp) }
    var reloadKey by remember { mutableStateOf(0) }
    var load by remember { mutableStateOf(memory.load) }
    var personal by remember { mutableStateOf(memory.personal) }
    LaunchedEffect(reloadKey, source) {
        if (load !is TvHomeLoadResult.Ready) load = TvHomeLoadResult.Loading
        load = try {
            TvHomeLoadResult.Ready(source.load())
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "TVHOME_LOAD_FAIL err=${error.message}")
            (load as? TvHomeLoadResult.Ready) ?: TvHomeLoadResult.Failed(error.message ?: "未知错误")
        }
    }
    LaunchedEffect(reloadKey, personalSource) {
        personal = try {
            personalSource.load()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "TVHOME_PERSONAL_LOAD_FAIL err=${error.message}")
            TvPersonalSource.PersonalData()
        }
    }
    var liveNowData by remember { mutableStateOf(memory.live) }
    LaunchedEffect(reloadKey, liveNowSource) {
        val nowMs = System.currentTimeMillis()
        liveNowData = try {
            liveNowSource.load(nowMs)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "TVHOME_LIVENOW_LOAD_FAIL err=${error.message}")
            TvLiveNowSource.Data()
        }
    }
    val liveNowCards = remember(liveNowData) {
        TvLiveNowLogic.cards(channels = liveNowData.channels, programmesByChannelId = liveNowData.programmesByChannelId, nowMs = System.currentTimeMillis())
    }
    val liveNowVisible = TvLiveNowLogic.rowVisible(liveNowCards)
    val emptyRetryRequester = remember { FocusRequester() }
    var emptyRetryFocused by remember { mutableStateOf(false) }
    val rootRequester = remember { FocusRequester() }
    var rootFocused by remember { mutableStateOf(false) }
    val catalog = (load as? TvHomeLoadResult.Ready)?.catalog ?: TvHomeCatalog(rows = emptyList(), loading = load is TvHomeLoadResult.Loading)
    val context = androidx.compose.ui.platform.LocalContext.current
    val shelf = remember { com.fanqie.media.ui.FollowShelf(context) }
    val showFollows = (heroVisible || selectedPage == TvRailDestination.Following) && TvRailDestination.Vod in railDestinations
    var follows by remember(showFollows) { mutableStateOf(memory.follows) }
    var followChecking by remember { mutableStateOf(false) }
    LaunchedEffect(showFollows, reloadKey) {
        if (!showFollows) return@LaunchedEffect
        val initial = withContext(Dispatchers.IO) { runCatching { shelf.entries() }.getOrDefault(emptyList()) }
        follows = initial
        if (initial.isEmpty()) return@LaunchedEffect
        followChecking = true
        try {
            shelf.refresh(force = reloadKey > 0)
            val fresh = withContext(Dispatchers.IO) { runCatching { shelf.entries() }.getOrDefault(emptyList()) }.associateBy { it.item.stableKey }
            follows = initial.map { fresh[it.item.stableKey] ?: it }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "Follow check failed", error)
        } finally {
            followChecking = false
        }
    }
    val followRows = remember(follows, selectedPage) {
        if (follows.isEmpty()) emptyList()
        else if (selectedPage == TvRailDestination.Following) {
            val distinct = follows.distinctBy { it.item.stableKey }
            val updated = distinct.filter { it.changed }
            buildList {
                if (updated.isNotEmpty()) {
                    add(
                        TvHomeRow(
                            "personal-series-updated",
                            "有新集更新 · ${updated.size} 部",
                            updated.map { TvHomeLogic.itemFrom(it.item).copy(progressLabel = it.label) },
                        ),
                    )
                }
                add(
                    TvHomeRow(
                        "personal-series",
                        "正在追更 · ${distinct.size} 部",
                        distinct.sortedByDescending { it.changed }.map { TvHomeLogic.itemFrom(it.item).copy(progressLabel = it.label) },
                    ),
                )
            }
        } else {
            listOf(
                TvHomeRow("personal-series", "追更动态", follows.distinctBy { it.item.stableKey }.map { TvHomeLogic.itemFrom(it.item).copy(progressLabel = it.label) }),
            )
        }
    }
    val rows = remember(personal.resume, personal.liveFollow, followRows, catalog.rows) {
        val rows = TvPersonalRowLogic.personalRows(personal.resume, personal.liveFollow) + followRows + catalog.rows
        rows
    }
    val rowSizes = remember(rows, liveNowCards) {
        buildList {
            if (liveNowVisible) add(liveNowCards.size)
            addAll(rows.map { it.items.size })
        }
    }
    val rowIds = remember(rows, liveNowVisible) {
        (if (liveNowVisible) listOf(TvLiveNowLogic.ROW_ID) else emptyList()) + rows.map { it.id }
    }
    val itemIds = remember(rows, liveNowCards) {
        buildList {
            if (liveNowVisible) add(liveNowCards.map { it.channel.id })
            rows.forEach { row -> add(row.items.map { it.stableKey }) }
        }
    }
    val focus = remember(rowIds, itemIds) {
        TvFocusState(rowSizes).apply {
            val row = rowIds.indexOf(memory.rowId)
            if (row >= 0) {
                val index = itemIds[row].indexOf(memory.itemId)
                focusItem(row, if (index >= 0) index else memory.column)
            }
        }
    }
    SideEffect {
        memory.load = load
        memory.personal = personal
        memory.live = liveNowData
        memory.follows = follows
        val row = focus.focusedRow
        if (row in rowIds.indices) {
            memory.rowId = rowIds[row]
            memory.column = focus.focusedIndex
            memory.itemId = itemIds[row].getOrNull(memory.column)
        }
    }
    val requesters = remember(rowSizes) {
        buildList {
            if (liveNowVisible) add(List(liveNowCards.size) { FocusRequester() })
            addAll(rows.map { row -> row.items.indices.map { FocusRequester() } })
        }
    }
    val rowStates = remember(rowIds) { rowIds.map { memory.rows.getOrPut(it) { LazyListState() } } }
    val posterRowOffset = if (liveNowVisible) 1 else 0
    val rail = remember(railDestinations) { TvRailFocusState(railDestinations) }
    val railRequesters = remember(railDestinations) { List(railDestinations.size) { FocusRequester() } }
    val railEdgeRequester = remember { FocusRequester() }
    val pageListState = memory.page
    var selection by remember { mutableStateOf<TvSelection?>(null) }
    var menuVisible by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    val heroRequester = remember { FocusRequester() }
    var heroOnFocus by remember { mutableStateOf(false) }
    val heroFocusRow = if (heroVisible && rows.isNotEmpty()) TvHomeLogic.HERO_FOCUS_ROW else null
    val artFromFocus: TvHomeItem? = run {
        val posterRow = focus.focusedRow - posterRowOffset
        if (posterRow < 0 || posterRow >= rows.size) {
            null
        } else { rows.getOrNull(posterRow)?.items?.getOrNull(focus.focusedIndex) }
    }
    var lastArt by remember { mutableStateOf<TvHomeItem?>(null) }
    LaunchedEffect(artFromFocus) { if (artFromFocus != null) lastArt = artFromFocus }
    val heroArtItem = artFromFocus ?: lastArt ?: TvHomeLogic.heroItem(rows)
    val heroLive = personal.liveFollow.any { it === heroArtItem }
    var actualFocus by remember { mutableStateOf(-1 to -1) }
    LaunchedEffect(rail.railIndex) {
        if (!rail.onRail) return@LaunchedEffect
        val index = rail.railIndex
        repeat(MAX_FOCUS_REQUEST_FRAMES) { attempt ->
            if (actualFocus == RAIL_FOCUS_ROW to index) return@LaunchedEffect
            runCatching { railRequesters[index].requestFocus() }.onFailure {
                    Log.w(TAG, "TVFOCUS rail retry=$attempt index=$index ${it.message}")
                }
            withFrameNanos { }
        }
        if (actualFocus != RAIL_FOCUS_ROW to index) { Log.e(TAG, "TVFOCUS rail focus failed index=$index actual=$actualFocus") }
    }
    LaunchedEffect(rail.onRail, rail.railIndex) {
        if (!rail.onRail) return@LaunchedEffect
        val index = rail.railIndex
        repeat(MAX_FOCUS_REQUEST_FRAMES) {
            if (actualFocus == RAIL_FOCUS_ROW to index) return@LaunchedEffect
            runCatching { railEdgeRequester.requestFocus() }.onFailure { Log.w(TAG, "TVFOCUS rail_edge retry index=$index ${it.message}") }
            withFrameNanos { }
        }
    }
    val rowsReady = rows.firstOrNull()?.items?.isNotEmpty() == true || liveNowVisible
    LaunchedEffect(focus, focus.focusedRow, focus.focusedIndex, rail.railIndex, rowsReady, heroOnFocus) {
        if (rail.onRail || heroOnFocus) return@LaunchedEffect
        val row = focus.focusedRow
        val index = focus.focusedIndex
        val state = rowStates.getOrNull(row) ?: return@LaunchedEffect
        Log.i(TAG, "TVFOCUS ring start row=$row index=$index rowsReady=$rowsReady")
        val rootInfo = pageListState.layoutInfo
        val listIndex = row + if (heroVisible) 1 else 0
        val rowInfo = rootInfo.visibleItemsInfo.firstOrNull { it.index == listIndex }
        val rowFullyVisible = rowInfo != null && rowInfo.offset >= rootInfo.viewportStartOffset && rowInfo.offset + rowInfo.size <= rootInfo.viewportEndOffset
        if (row == 0) pageListState.scrollToItem(0)
        else if (!rowFullyVisible) pageListState.scrollToItem(listIndex)
        val visible = state.layoutInfo.visibleItemsInfo.any { it.index == index }
        if (!visible) state.scrollToItem(index)
        repeat(MAX_FOCUS_REQUEST_FRAMES) { attempt ->
            if (actualFocus == row to index) return@LaunchedEffect
            runCatching { requesters[row][index].requestFocus() }.onFailure {
                    Log.w(TAG, "TVFOCUS request retry=$attempt row=$row index=$index ${it.message}")
                }
            withFrameNanos { }
        }
        if (actualFocus != row to index) { Log.e(TAG, "TVFOCUS default focus failed row=$row index=$index actual=$actualFocus") }
    }
    LaunchedEffect(heroOnFocus, rail.onRail) {
        if (heroOnFocus || rail.onRail) return@LaunchedEffect
        if (!rowsReady) return@LaunchedEffect
        val row = focus.focusedRow
        val index = focus.focusedIndex
        val state = rowStates.getOrNull(row) ?: return@LaunchedEffect
        val requester = requesters.getOrNull(row)?.getOrNull(index) ?: return@LaunchedEffect
        repeat(MAX_FOCUS_REQUEST_FRAMES) { attempt ->
            if (actualFocus == row to index) return@LaunchedEffect
            val visible = state.layoutInfo.visibleItemsInfo.any { it.index == index }
            if (!visible) runCatching { state.scrollToItem(index) }
            runCatching { requester.requestFocus() }.onFailure {
                    Log.w(TAG, "TVFOCUS content retry=$attempt row=$row index=$index ${it.message}")
                }
            withFrameNanos { }
        }
    }
    LaunchedEffect(rowsReady, rail.onRail, heroOnFocus) {
        if (rowsReady || rail.onRail || heroOnFocus) return@LaunchedEffect
        repeat(MAX_FOCUS_REQUEST_FRAMES) { attempt ->
            if (rootFocused) return@LaunchedEffect
            runCatching { rootRequester.requestFocus() }.onFailure {
                    Log.w(TAG, "TVFOCUS root retry=$attempt ${it.message}")
                }
            withFrameNanos { }
        }
        if (!rootFocused) Log.w(TAG, "TVFOCUS root pending actual=$actualFocus")
    }
    val emptyVisible = rows.isEmpty() && !catalog.loading && !liveNowVisible
    LaunchedEffect(emptyVisible) { if (!emptyVisible && emptyRetryFocused) emptyRetryFocused = false }
    LaunchedEffect(emptyVisible, rail.onRail) {
        if (!emptyVisible || rail.onRail) return@LaunchedEffect
        repeat(MAX_FOCUS_REQUEST_FRAMES) {
            if (emptyRetryFocused) return@LaunchedEffect
            runCatching { emptyRetryRequester.requestFocus() }
            withFrameNanos { }
        }
    }
    LaunchedEffect(heroOnFocus, heroFocusRow) {
        if (!heroOnFocus) return@LaunchedEffect
        pageListState.scrollToItem(0)
        repeat(MAX_FOCUS_REQUEST_FRAMES) { attempt ->
            if (actualFocus == TvHomeLogic.HERO_FOCUS_ROW to 0) return@LaunchedEffect
            runCatching { heroRequester.requestFocus() }.onFailure { Log.w(TAG, "TVFOCUS hero retry=$attempt ${it.message}") }
            withFrameNanos { }
        }
        if (actualFocus != TvHomeLogic.HERO_FOCUS_ROW to 0) { Log.e(TAG, "TVFOCUS hero focus failed actual=$actualFocus") }
    }
    val enterItem: (TvHomeItem) -> Unit = { item ->
        Log.i(TAG, "TVKEY enter title=${item.title}")
        onEnterItem?.invoke(item)
    }
    val activate: () -> Unit = {
        if (liveNowVisible && focus.focusedRow == 0) {
            val card = liveNowCards.getOrNull(focus.focusedIndex)
            if (card != null) {
                Log.i(TAG, "TVKEY ok live-now channel=${card.channel.id} program=${card.programTitle}")
                onOpenLiveNow?.invoke(card.channel)
            }
        } else {
            val posterRow = focus.focusedRow - posterRowOffset
            val target = if (posterRowOffset == 0) {
                TvHomeLogic.enterTarget(rows, focus.focusedRow, focus.focusedIndex)
            } else { TvHomeLogic.enterTarget(rows, posterRow, focus.focusedIndex) }
            if (target != null) {
                Log.i(TAG, "TVKEY ok row=$posterRow index=${focus.focusedIndex} title=${target.title}")
                if (onEnterItem != null) {
                    val rowId = rows.getOrNull(posterRow)?.id
                    when (TvPersonalRowLogic.enterAction(rowId)) {
                        TvPersonalRowLogic.EnterAction.SwitchLiveChannel -> {
                            Log.i(TAG, "TVHOME_LIVE_SWITCH title=${target.title} key=${target.stableKey}")
                            (onSwitchLiveChannel ?: onEnterItem).invoke(target)
                        }
                        TvPersonalRowLogic.EnterAction.EnterDetail -> enterItem(target)
                    }
                } else {
                    val row = rows[posterRow]
                    selection = TvSelection(row.title, target.title)
                    backDispatcher.push(TvBackDispatcher.LAYER_DETAIL) { selection = null }
                }
            } else if (rows.isEmpty()) {
                if (!catalog.loading) {
                    Log.i(TAG, "TVKEY retry empty page")
                    reloadKey += 1
                } else { Log.i(TAG, "TVKEY ok no-target loading=true") }
            } else {
                Log.i(TAG, "TVKEY ok no-target row=${focus.focusedRow} index=${focus.focusedIndex}")
            }
        }
    }
    val toggleMenu: () -> Unit = {
        menuVisible = !menuVisible
        if (menuVisible) {
            backDispatcher.push(TvBackDispatcher.LAYER_MENU) { menuVisible = false }
        } else { backDispatcher.drop(TvBackDispatcher.LAYER_MENU) }
        Log.i(TAG, "TVKEY menu visible=$menuVisible depth=${backDispatcher.depth}")
    }
    BackHandler {
        val layer = backDispatcher.dispatch()
        Log.i(TAG, "TVKEY back-fallback layer=$layer depth=${backDispatcher.depth}")
        if (layer == TvBackDispatcher.PAGE_EXIT) onExit()
    }
    DisposableEffect(backDispatcher) {
        onDispose {
            backDispatcher.drop(LAYER_RAIL)
            backDispatcher.drop(TvBackDispatcher.LAYER_MENU)
            backDispatcher.drop(TvBackDispatcher.LAYER_DETAIL)
        }
    }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(rootRequester).onFocusChanged { rootFocused = it.isFocused }.focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (tvKeyActionOf(event.key)) {
                    TvKeyAction.DpadLeft -> {
                        if (heroOnFocus) {
                            heroOnFocus = false
                            Log.i(TAG, "TVKEY dpad=left moved=true hero=false focus=${focus.focusedRow}:${focus.focusedIndex}")
                            return@onPreviewKeyEvent true
                        }
                        val moved = if (rail.onRail) rail.moveVertical(-1) else focus.moveHorizontal(-1)
                        if (!rail.onRail && !moved) {
                            rail.moveVertical(1)
                            backDispatcher.push(LAYER_RAIL) { rail.leave() }
                            runCatching { railEdgeRequester.requestFocus() }.onFailure { Log.w(TAG, "TVFOCUS rail_edge request pending idx=${rail.railIndex}") }
                        }
                        Log.i(TAG, "TVKEY dpad=left moved=$moved rail=${rail.railIndex} focus=${focus.focusedRow}:${focus.focusedIndex}")
                        true
                    }
                    TvKeyAction.DpadRight -> {
                        if (rail.onRail) { rail.leave(); backDispatcher.drop(LAYER_RAIL) }
                        heroOnFocus = false
                        val moved = focus.moveHorizontal(1)
                        Log.i(TAG, "TVKEY dpad=right moved=$moved rail=${rail.railIndex} focus=${focus.focusedRow}:${focus.focusedIndex}")
                        true
                    }
                    TvKeyAction.DpadUp -> {
                        if (heroFocusRow != null && !rail.onRail && focus.focusedRow == 0) {
                            heroOnFocus = true
                            actualFocus = TvHomeLogic.HERO_FOCUS_ROW to 0
                            Log.i(TAG, "TVKEY dpad=up moved=true hero=true focus=${focus.focusedRow}:${focus.focusedIndex}")
                            return@onPreviewKeyEvent true
                        }
                        val moved = if (rail.onRail) rail.moveVertical(-1) else focus.moveVertical(-1)
                        if (!rail.onRail && !moved) return@onPreviewKeyEvent false
                        Log.i(TAG, "TVKEY dpad=up moved=$moved rail=${rail.railIndex} focus=${focus.focusedRow}:${focus.focusedIndex}")
                        true
                    }
                    TvKeyAction.DpadDown -> {
                        if (heroOnFocus) {
                            heroOnFocus = false
                            Log.i(TAG, "TVKEY dpad=down moved=true hero=false focus=${focus.focusedRow}:${focus.focusedIndex}")
                            return@onPreviewKeyEvent true
                        }
                        val moved = if (rail.onRail) rail.moveVertical(1) else focus.moveVertical(1)
                        if (!rail.onRail && !moved) return@onPreviewKeyEvent false
                        Log.i(TAG, "TVKEY dpad=down moved=$moved rail=${rail.railIndex} focus=${focus.focusedRow}:${focus.focusedIndex}")
                        true
                    }
                    TvKeyAction.Confirm -> {
                        val dest = rail.activate()
                        if (dest != null) {
                            Log.i(TAG, "TVKEY rail_ok dest=${dest.name}")
                            backDispatcher.drop(LAYER_RAIL)
                            onRailSelect?.invoke(dest)
                        } else if (heroOnFocus) {
                            when {
                                heroArtItem == null -> activate()
                                heroLive && onSwitchLiveChannel != null -> onSwitchLiveChannel(heroArtItem)
                                else -> enterItem(heroArtItem)
                            }
                        } else { activate() }
                        true
                    }
                    TvKeyAction.Back -> {
                        val layer = backDispatcher.dispatch()
                        Log.i(TAG, "TVKEY back layer=$layer depth=${backDispatcher.depth}")
                        if (layer == TvBackDispatcher.PAGE_EXIT) onExit()
                        true
                    }
                    TvKeyAction.PlayPause -> {
                        playing = !playing
                        Log.i(TAG, "TVKEY play_pause playing=$playing")
                        true
                    }
                    TvKeyAction.Menu -> {
                        if (selectedPage == TvRailDestination.Following && !rail.onRail) {
                            val posterRow = focus.focusedRow - posterRowOffset
                            val row = rows.getOrNull(posterRow)
                            val target = row?.items?.getOrNull(focus.focusedIndex)
                            if (row != null && row.id.startsWith("personal-series") && target != null) {
                                val entry = follows.firstOrNull { it.item.stableKey == target.stableKey }
                                if (entry != null) {
                                    shelf.toggle(entry.item, entry.latest)
                                    follows = follows.filterNot { it.item.stableKey == target.stableKey }
                                    return@onPreviewKeyEvent true
                                }
                            }
                        }
                        onMenuKey?.invoke() ?: toggleMenu()
                        true
                    }
                    TvKeyAction.Search -> {
                        if (onSearchKey != null) {
                            onSearchKey()
                            true
                        } else false
                    }
                    TvKeyAction.Guide,
                    TvKeyAction.Unmapped -> false
                }
            },) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val contentWidth = maxWidth - dimens.b1PageMargin * 2 - dimens.railWidth - dimens.railGap
            val geometry = TvRowGeometry.of(availableWidth = contentWidth, cardSpacing = dimens.b1CardGap, cards = spec.rowVisibleCards, posterAspectRatio = spec.posterAspectRatio)
            val heroArtHeight = dimens.heroArtHeight(maxHeight)
            Row(
                modifier = Modifier.fillMaxSize().padding(start = dimens.b1PageMargin, end = dimens.b1PageMargin, top = dimens.safeVertical, bottom = dimens.safeVertical),
                horizontalArrangement = Arrangement.spacedBy(dimens.railGap)) {
                TvLeftRail(
                    dimens = dimens,
                    destinations = railDestinations,
                    selectedIndex = railDestinations.indexOf(selectedPage),
                    focusedIndex = if (rail.onRail) rail.railIndex else -1,
                    requesters = railRequesters,
                    edgeRequester = railEdgeRequester,
                    onFocus = { index -> actualFocus = RAIL_FOCUS_ROW to index },)
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    LazyColumn(
                        state = pageListState, modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(bottom = dimens.sectionGap), verticalArrangement = Arrangement.spacedBy(dimens.sectionGap)) {
                        if (selectedPage == TvRailDestination.Following) {
                            item(key = "following-header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().clip(TvShapes.Card)
                                        .background(TvPalette.CinemaGlass)
                                        .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Card)
                                        .padding(horizontal = TvDimens.SpaceL, vertical = TvDimens.SpaceM),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        val updatedCount = follows.count { it.changed }
                                        Text(
                                            text = if (updatedCount > 0) "我的追更 · $updatedCount 部有更新" else "我的追更 · ${follows.size} 部",
                                            style = TvType.SectionTitle,
                                            color = TvPalette.OnSurface,
                                        )
                                        Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
                                        Text(
                                            text = when {
                                                followChecking -> "正在检查剧集最新更新…"
                                                follows.isEmpty() -> "在剧集或动漫详情页按菜单键即可加入追更，下方推荐也可直接打开追剧"
                                                else -> "OK 进入详情继续观看 · 菜单键取消当前追更"
                                            },
                                            style = TvType.Aux,
                                            color = if (followChecking) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                        if (heroVisible) {
                            item(key = "home-hero") {
                                Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceM * dimens.scale)) {
                                    TvHero(
                                        modifier = Modifier.weight(1.9f),
                                        live = heroLive,
                                        dimens = dimens,
                                        height = heroArtHeight,
                                        item = heroArtItem,
                                        gradientFraction = detailGeometry.heroGradientFraction,
                                        playFocused = heroOnFocus,
                                        playRequester = heroRequester,
                                        onPlayFocus = { heroOnFocus = true; actualFocus = TvHomeLogic.HERO_FOCUS_ROW to 0 },)
                                    if (follows.isNotEmpty()) {
                                        Column(
                                            Modifier.weight(1f).height(heroArtHeight).clip(TvShapes.Card).background(TvPalette.Surface2).padding(TvDimens.SpaceL * dimens.scale),
                                            verticalArrangement = Arrangement.SpaceEvenly) {
                                            val updates = follows.count { it.changed }
                                            Text(if (updates > 0) "追更动态 · $updates 部更新" else "我的追更", style = TvType.SectionTitle, color = TvPalette.OnSurface)
                                            follows.sortedByDescending { it.changed }.take(2).forEach { entry ->
                                                Column {
                                                    Text(entry.item.title, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text(entry.label, style = TvType.Aux, color = if (entry.changed) TvPalette.Primary else TvPalette.OnSurfaceVariant)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (liveNowVisible) {
                            item(key = TvLiveNowLogic.ROW_ID) {
                                TvLiveNowRow(
                                    cards = liveNowCards,
                                    dimens = dimens,
                                    focusedRow = focus.focusedRow == 0,
                                    focus = focus,
                                    rowIndex = 0,
                                    requesters = requesters.first(),
                                    listState = rowStates.first(),
                                    onActualFocus = { r, i -> actualFocus = r to i },
                                    onActivate = { card ->
                                        Log.i(TAG, "TVKEY ok live-now channel=${card.channel.id} " + "program=${card.programTitle}")
                                        onOpenLiveNow?.invoke(card.channel)
                                    },)
                            }
                        }
                        if (catalog.loading && rows.isEmpty()) {
                            item(key = "home-skeleton") { TvHomeSkeletonRow(geometry = geometry, dimens = dimens, cards = spec.rowVisibleCards) }
                        }
                        itemsIndexed(rows, key = { _, row -> row.id }) { rowIndex, row -> TvRowContent(
                                row = row,
                                rowIndex = rowIndex + posterRowOffset,
                                geometry = geometry,
                                dimens = dimens,
                                listState = rowStates[rowIndex + posterRowOffset],
                                focus = focus,
                                requesters = requesters[rowIndex + posterRowOffset],
                                onActualFocus = { r, i -> actualFocus = r to i },)
                        }
                        if (emptyVisible) {
                            item(key = "home-empty") {
                                val failed = load as? TvHomeLoadResult.Failed
                                TvEmptyStateRow(
                                    dimens = dimens,
                                    text = when {
                                        selectedPage == TvRailDestination.Following -> "在剧集详情页按菜单键追更"
                                        selectedPage == TvRailDestination.Mine -> "暂无未看完的影片"
                                        failed != null ->
                                            "${TvHomeCopy.LOAD_FAILED} · ${failed.message}"
                                        else -> TvHomeCopy.EMPTY_TITLE
                                    },
                                    onRetry = { reloadKey += 1 },
                                    focused = emptyRetryFocused,
                                    requester = emptyRetryRequester,
                                    onFocus = { emptyRetryFocused = true },)
                            }
                        }
                    }
                }
            }
        }
        val overlayMs = TvMotionTokens.FOCUS_OVERLAY_DURATION_MS ?: 0
        AnimatedVisibility(visible = menuVisible, enter = fadeIn(tween(overlayMs)), exit = fadeOut(tween(overlayMs))) {
            Box(modifier = Modifier.fillMaxSize()) {
                TvSafeAreaOverlay(insetH = overscanH, insetV = overscanV)
                TvMenuOverlay(
                    spec = spec, playing = playing, overscanH = overscanH, overscanV = overscanV, screenWidthDp = configuration.screenWidthDp,
                    screenHeightDp = configuration.screenHeightDp)
            }
        }
        selection?.let { TvSelectionOverlay(it) }
    }
}
@Composable private fun TvLeftRail(
    dimens: TvDimens.Scaled, destinations: List<TvRailDestination>, selectedIndex: Int, focusedIndex: Int, requesters: List<FocusRequester>,
    edgeRequester: FocusRequester, onFocus: (Int) -> Unit) {
    Column(
        modifier = Modifier.width(dimens.railWidth).fillMaxHeight()
            .background(TvPalette.CinemaGlass, TvShapes.Card)
            .border(TvDimens.MusicGlassBorder, TvPalette.CinemaGlassBorder, TvShapes.Card),
        verticalArrangement = Arrangement.spacedBy(dimens.cardTitleGap), horizontalAlignment = Alignment.CenterHorizontally) {
        destinations.forEachIndexed { index, dest -> val selected = index == selectedIndex
            val itemShape = TvShapes.Control
            val contentColor = if (selected) TvPalette.Primary else TvPalette.OnSurfaceVariant
            Column(
                modifier = Modifier.fillMaxWidth().height(dimens.railItemHeight)
                    .background(if (selected) TvPalette.PrimaryContainer else Color.Transparent, itemShape).focusRequester(requesters[index])
                    .then(if (index == focusedIndex) Modifier.focusRequester(edgeRequester) else Modifier).onFocusChanged { state ->
                        if (state.isFocused) { onFocus(index); Log.i(TAG, "TVFOCUS rail index=$index") }
                    }.focusable().tvFocusRing(focused = index == focusedIndex, width = dimens.focusRingWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,) {
                Icon(painter = painterResource(tvRailIconOf(dest)), contentDescription = null, tint = contentColor, modifier = Modifier.size(dimens.railIconSize))
                Spacer(modifier = Modifier.height(TvDimens.SpaceXs * dimens.scale))
                Text(text = dest.label, style = TvType.Label, color = contentColor)
            }
        }
    }
}
@Composable private fun TvHero(
    live: Boolean, modifier: Modifier = Modifier, dimens: TvDimens.Scaled, height: Dp, item: TvHomeItem?, gradientFraction: Float,
    playFocused: Boolean, playRequester: FocusRequester, onPlayFocus: () -> Unit) {
    Box(modifier = modifier.height(height).clip(TvShapes.Card).border(TvDimens.MusicGlassBorder, TvPalette.CinemaGlassBorder, TvShapes.Card)) {
        Box(modifier = Modifier.fillMaxSize().background(TvPalette.Surface2)) {
            val cover = item?.cover
            if (cover != null) {
                AsyncImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.matchParentSize())
            } else {
                Box(
                    modifier = Modifier.matchParentSize()
                        .background(Brush.linearGradient(listOf(TvPalette.Surface3, TvPalette.Surface2), start = Offset.Zero, end = Offset.Infinite,)),)
            }
            // craft-lint: ignore D005 — functional scrim, not a decorative gradient.
            Box(
                modifier = Modifier.matchParentSize()
                    .background(Brush.horizontalGradient(0f to TvPalette.HeroScrimStart, 0.32f to TvPalette.HeroScrimMid, 0.70f to TvPalette.HeroScrimEnd,)),)
            Box(modifier = Modifier.matchParentSize().background(Brush.verticalGradient(0.70f to Color.Transparent, 1f to TvPalette.HeroBottomScrim,),))
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(start = dimens.heroTextInset, end = dimens.b1PageMargin, bottom = dimens.heroTextBottomInset),
            verticalArrangement = Arrangement.Bottom,) {
            Text(text = item?.title ?: TvHomeCopy.LOADING, style = TvType.PageTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(dimens.heroTitleMetaGap))
            Text(
                text = listOfNotNull(item?.progressLabel, item?.let(TvHomeLogic::heroSubtitle)?.takeIf { it.isNotBlank() }).joinToString(" · "),
                style = TvType.Body,
                color = TvPalette.OnMediaMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,)
            Spacer(modifier = Modifier.height(dimens.heroActionsTopGap))
            Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceM * dimens.scale)) {
                TvHeroButton(
                    dimens = dimens, label = if (live) "进入直播" else "查看详情", primary = true, focusable = true, focused = playFocused,
                    requester = playRequester, onFocus = onPlayFocus, leadingIcon = Icons.Rounded.PlayArrow)
            }
        }
    }
}
@Composable private fun TvHeroButton(
    dimens: TvDimens.Scaled,
    label: String,
    primary: Boolean,
    focusable: Boolean = false,
    focused: Boolean = false,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},
    leadingIcon: ImageVector? = null,) {
    Box(
        modifier = Modifier.height(dimens.controlHeight).width(dimens.controlHeight * 2.5f).tvFocusRing(focused = focused, width = dimens.focusRingWidth)
            .clip(TvShapes.Control).background(if (primary) TvPalette.Primary else TvPalette.Surface3)
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier).onFocusChanged { state ->
                if (state.isFocused) { onFocus(); Log.i(TAG, "TVFOCUS hero button label=$label") }
            }.then(if (focusable) Modifier.focusable() else Modifier),
        contentAlignment = Alignment.Center,) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS * dimens.scale)) {
            if (leadingIcon != null) {
                Icon(imageVector = leadingIcon, contentDescription = null, tint = TvPalette.OnPrimary, modifier = Modifier.size(dimens.buttonIconSize))
            }
            Text(text = label, style = TvType.Label, color = if (primary) TvPalette.OnPrimary else TvPalette.Primary, maxLines = 1)
        }
    }
}
@Composable private fun TvHomeSkeletonRow(geometry: TvRowGeometry, dimens: TvDimens.Scaled, cards: Int) {
    Column(modifier = Modifier.fillMaxWidth()) {
        TvShimmerBlock(modifier = Modifier.fillMaxWidth().height(TvDimens.rememberTextHeldHeight(dimens.rowTitleHeight, TvType.SectionTitle)))
        Spacer(modifier = Modifier.height(dimens.cardTitleGap))
        Row(horizontalArrangement = Arrangement.spacedBy(geometry.cardSpacing)) {
            repeat(cards.coerceAtLeast(1)) { TvShimmerBlock(modifier = Modifier.width(geometry.cardWidth).height(geometry.cardHeight)) }
        }
    }
}
@Composable private fun TvRowContent(
    row: TvHomeRow, rowIndex: Int, geometry: TvRowGeometry, dimens: TvDimens.Scaled, listState: LazyListState, focus: TvFocusState,
    requesters: List<FocusRequester>, onActualFocus: (Int, Int) -> Unit) {
    val rowTitleHeight = TvDimens.rememberTextHeldHeight(dimens.rowTitleHeight, TvType.SectionTitle)
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = row.title, style = TvType.SectionTitle, color = TvPalette.OnSurface,
            modifier = Modifier.heightIn(min = rowTitleHeight).padding(bottom = dimens.cardTitleGap))
        if (row.id == TvPersonalRowIds.LIVE_FOLLOW) {
            LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(row.items, key = { _, item -> TvPersonalRowLogic.cardKey(row.id, item.stableKey) }) { itemIndex, item -> TvLiveFollowCard(
                        item = item,
                        dimens = dimens,
                        width = dimens.liveNowCardWidth,
                        focused = focus.focusedRow == rowIndex && focus.focusedIndex == itemIndex,
                        requester = requesters[itemIndex],
                        rowIndex = rowIndex,
                        itemIndex = itemIndex,
                        onFocus = { focus.focusItem(rowIndex, itemIndex); onActualFocus(rowIndex, itemIndex) },)
                }
            }
        } else {
            LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(geometry.cardSpacing), modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(
                    row.items,
                    key = { _, item -> TvPersonalRowLogic.cardKey(row.id, item.stableKey) },
                    contentType = { _, _ -> "tv_poster" },
                ) { itemIndex, item -> TvPosterCard(
                        item = item,
                        dimens = dimens,
                        width = geometry.cardWidth,
                        height = geometry.cardHeight,
                        focused = focus.focusedRow == rowIndex && focus.focusedIndex == itemIndex,
                        requester = requesters[itemIndex],
                        rowIndex = rowIndex,
                        itemIndex = itemIndex,
                        onFocus = { focus.focusItem(rowIndex, itemIndex); onActualFocus(rowIndex, itemIndex) },)
                }
            }
        }
    }
}
@Composable
private fun TvLiveFollowCard(item: TvHomeItem, dimens: TvDimens.Scaled, width: Dp, focused: Boolean, requester: FocusRequester, rowIndex: Int, itemIndex: Int, onFocus: () -> Unit) {
    val cardShape = remember(dimens.scale) { TvShapes.poster(dimens.scale) }
    Column(
        modifier = Modifier.width(width).tvFocusBase(focused = focused, restBase = TvPalette.Surface2, shape = cardShape)
            .tvFocusStroke(focused = focused, width = dimens.focusStrokeB1, shape = cardShape).clip(cardShape).focusRequester(requester).onFocusChanged { state ->
                if (state.isFocused) { onFocus(); Log.i(TAG, "TVFOCUS row=$rowIndex index=$itemIndex") }
            }.focusable(),) {
        Box(modifier = Modifier.fillMaxWidth().height(dimens.liveNowLogoHeight).background(TvPalette.Surface2)) {
            TvChannelLogo(name = item.title, logo = item.cover, modifier = Modifier.matchParentSize())
        }
        Box(modifier = Modifier.fillMaxWidth().padding(horizontal = TvDimens.SpaceM * dimens.scale, vertical = TvDimens.SpaceS * dimens.scale,)) {
            Text(
                text = item.title, style = TvType.BodySecondary, color = TvFocusTriple.focusTextColor(focused, TvPalette.OnSurface), maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun TvPosterCard(
    item: TvHomeItem, dimens: TvDimens.Scaled, width: Dp, height: Dp, focused: Boolean, requester: FocusRequester, rowIndex: Int, itemIndex: Int,
    onFocus: () -> Unit) {
    val posterShape = remember(dimens.scale) { TvShapes.poster(dimens.scale) }
    Column(modifier = Modifier.width(width)) {
        Box(
            modifier = Modifier.width(width).height(height).tvFocusBase(focused = focused, restBase = TvPalette.Surface2, shape = posterShape)
                .tvFocusStroke(focused = focused, width = dimens.focusStrokeB1, shape = posterShape).clip(posterShape).focusRequester(requester)
                .onFocusChanged { state ->
                    if (state.isFocused) { onFocus(); Log.i(TAG, "TVFOCUS row=$rowIndex index=$itemIndex") }
                }.focusable(),
            contentAlignment = Alignment.Center,) {
            val cover = item.cover
            if (cover != null) {
                val context = androidx.compose.ui.platform.LocalContext.current
                val density = LocalDensity.current
                val widthPx = remember(width, density) { with(density) { width.roundToPx().coerceAtLeast(1) } }
                val heightPx = remember(height, density) { with(density) { height.roundToPx().coerceAtLeast(1) } }
                val request = remember(context, cover, widthPx, heightPx) {
                    ImageRequest.Builder(context).data(cover).size(widthPx, heightPx).precision(Precision.INEXACT).build()
                }
                AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(
                    modifier = Modifier.fillMaxSize().background(TvPalette.Surface2).then(
                            if (focused) {
                                Modifier.background(TvPalette.SelectionEmber)
                            } else { Modifier },),
                    contentAlignment = Alignment.Center,) {
                    val monogram = remember(item.title) {
                        item.title.trim().take(1).uppercase().ifEmpty { "·" }
                    }
                    Text(
                        text = monogram,
                        style = TvType.SectionTitle,
                        color = TvPalette.OnSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.clearAndSetSemantics { },)
                }
            }
        }
        Spacer(modifier = Modifier.height(dimens.cardTitleGap))
        Text(text = item.title, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        item.progressLabel?.takeIf { it.isNotBlank() }?.let { label -> Spacer(modifier = Modifier.height(TvDimens.SpaceXs * dimens.scale))
            Text(text = label, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun TvMenuOverlay(spec: TvSizeSpec, playing: Boolean, overscanH: Dp, overscanV: Dp, screenWidthDp: Int, screenHeightDp: Int) {
    Box(modifier = Modifier.fillMaxSize().background(TvPalette.ScrimHero), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.background(TvPalette.Surface2).padding(TvDimens.SpaceXl)) {
            Text(text = "遥控器映射自查", style = TvType.SectionTitle, color = TvPalette.OnSurface)
            Spacer(modifier = Modifier.height(TvDimens.SpaceS))
            Text(
                text = "方向键 · 移动焦点\n" + "OK · 打开当前焦点\n" + "BACK · 先退浮层、再退页\n" + "播放/暂停 · ${if (playing) "当前：播放中" else "当前：已暂停"}\n" + "MENU · 开关本浮层",
                style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant)
            Spacer(modifier = Modifier.height(TvDimens.SpaceS))
            Text(
                text = "TV 档：${spec.gridColumns} 列 · 每行 ${spec.rowVisibleCards} 卡 · " + "海报 ${spec.posterAspectRatio} · 字号下限 ${spec.minFontSp}sp",
                style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
            Text(
                text = "安全区：overscan ${spec.overscanFraction} → " + "${overscanH.value.roundToInt()}dp x ${overscanV.value.roundToInt()}dp " + "（屏幕 ${screenWidthDp} x ${screenHeightDp}dp）",
                style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
        }
    }
}
@Composable private fun TvSelectionOverlay(selection: TvSelection) {
    Box(modifier = Modifier.fillMaxSize().background(TvPalette.ScrimHero), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.background(TvPalette.Surface3).padding(TvDimens.SpaceXl)) {
            Text(text = "已选中 · ${selection.rowTitle}", style = TvType.Label, color = TvPalette.OnSurfaceVariant)
            Spacer(modifier = Modifier.height(TvDimens.SpaceS))
            Text(text = selection.label, style = TvType.SectionTitle, color = TvPalette.OnSurface)
            Spacer(modifier = Modifier.height(TvDimens.SpaceS))
            Text(text = "BACK 返回上一级（浮层先退，页面后退）", style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant)
        }
    }
}
@Composable private fun TvSafeAreaOverlay(insetH: Dp, insetV: Dp) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val left = insetH.toPx()
        val top = insetV.toPx()
        val width = (size.width - left * 2).coerceAtLeast(0f)
        val height = (size.height - top * 2).coerceAtLeast(0f)
        drawRect(
            color = TvFocusColors.Ring.copy(alpha = 0.65f), topLeft = Offset(left, top), size = Size(width, height),
            style = Stroke(width = TvDimens.FocusRingWidth.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))
    }
}
