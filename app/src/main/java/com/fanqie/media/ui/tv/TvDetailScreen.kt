package com.fanqie.media.ui.tv
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.*
import coil.compose.AsyncImage
import com.fanqie.media.data.FavoriteEntity
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
import kotlinx.coroutines.*
private const val TAG = "FanqieTv"
private const val MAX_FOCUS_REQUEST_FRAMES = 30
@Composable fun TvDetailScreen(
    source: TvDetailCatalogSource,
    request: TvDetailRequest,
    backDispatcher: TvBackDispatcher,
    onExit: () -> Unit,
    onPlayEpisode: (TvDetailContent, Episode) -> Unit = { _, _ -> },
    onOpenRelated: (MediaSummary) -> Unit = {},
    focusEpoch: Int = 0,
    modifier: Modifier = Modifier,) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val shelf = remember { com.fanqie.media.ui.FollowShelf(context) }
    val scope = rememberCoroutineScope()
    val favoriteDao = remember(context) {
        runCatching {
            val appContext = context.applicationContext
            val db = (appContext as? com.fanqie.media.FanqieApp)?.database ?: com.fanqie.media.data.FanqieDatabase.build(appContext)
            db.favoriteDao()
        }.getOrNull()
    }
    val adPrefs = remember(context) { runCatching { VodAdPrefs(context) }.getOrNull() }
    val summary = remember(request) { request.toSummary() }
    var following by remember(request) { mutableStateOf(shelf.contains(summary)) }
    var favoriteOverride by remember(request) { mutableStateOf<Boolean?>(null) }
    var reloadKey by remember(request) { mutableStateOf(0) }
    var load by remember(request) { mutableStateOf<TvDetailLoadResult>(TvDetailLoadResult.Loading) }
    var pickedContent by remember(request) { mutableStateOf<TvDetailContent?>(null) }
    var introExpanded by remember(request) { mutableStateOf(false) }
    var selectedEpisodeIndex by remember(request) { mutableStateOf<Int?>(null) }
    var episodeOverlayOpen by remember(request) { mutableStateOf(false) }
    var lineOverlayOpen by remember(request) { mutableStateOf(false) }
    var overlayCursor by remember(request) { mutableStateOf(0) }
    val overlayListState = rememberLazyListState()
    LaunchedEffect(episodeOverlayOpen, lineOverlayOpen, overlayCursor) {
        if ((episodeOverlayOpen || lineOverlayOpen) && overlayCursor >= 0) { overlayListState.scrollToItem(overlayCursor) }
    }
    LaunchedEffect(request, reloadKey) {
        pickedContent = null
        load = TvDetailLoadResult.Loading
        load = try {
            TvDetailLoadResult.Ready(source.load(request))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "TVDETAIL_LOAD_FAIL title=${request.title} err=${error.message}")
            TvDetailLoadResult.Failed(error.message ?: TvDetailCopy.LOAD_FAILED)
        }
    }
    LaunchedEffect(load) {
        val content = (load as? TvDetailLoadResult.Ready)?.content ?: return@LaunchedEffect
        if (selectedEpisodeIndex == null) { selectedEpisodeIndex = content.episodes.firstOrNull()?.index }
    }
    Box(modifier = modifier.fillMaxSize().background(TvPalette.Bg)) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val dimens = TvDimens.LocalTvScaled.current
            val geometry = remember(dimens, maxHeight) { TvDetailGeometry(dimens, maxHeight) }
            val columns = geometry.episodeColumns
            val overlayWidth = maxWidth * TvSelectorOverlayLogic.WIDTH_FRACTION
            val loadedContent = (load as? TvDetailLoadResult.Ready)?.content
            val content = pickedContent ?: loadedContent
            val effectiveLoad = if (content != null && load is TvDetailLoadResult.Ready) {
                TvDetailLoadResult.Ready(content)
            } else { load }
            val empty = TvDetailLogic.emptyFor(effectiveLoad)
            val rowSizes = remember(effectiveLoad, columns) { TvDetailFocusPath.rows(effectiveLoad, columns) }
            val focus = rememberTvFocusState(rowSizes)
            val episodeCount = content?.episodes?.size ?: 0
            val canFollow = episodeCount > 0 && summary.mediaType != com.fanqie.media.vod.MediaType.MOVIE
            val favorite = favoriteOverride ?: content?.favorite ?: false
            LaunchedEffect(summary, episodeCount) { if (canFollow && following) shelf.acknowledge(summary, episodeCount) }
            val pageListState = remember(request) { LazyListState() }
            val requesters = remember(effectiveLoad, columns) {
                List(rowSizes.sum()) { FocusRequester() }
            }
            val retryRequester = remember { FocusRequester() }
            var actualFocus by remember(request, effectiveLoad, focusEpoch) { mutableStateOf(-1 to -1) }
            val rootRequester = remember(request) { FocusRequester() }
            var rootFocused by remember(request) { mutableStateOf(false) }
            LaunchedEffect(effectiveLoad, rootRequester) {
                if (effectiveLoad !is TvDetailLoadResult.Loading) return@LaunchedEffect
                repeat(MAX_FOCUS_REQUEST_FRAMES) {
                    if (rootFocused) return@LaunchedEffect
                    runCatching { rootRequester.requestFocus() }
                    withFrameNanos { }
                }
            }
            LaunchedEffect(focus.focusedRow, focus.focusedIndex, effectiveLoad, columns, focusEpoch) {
                if (rowSizes.isEmpty()) return@LaunchedEffect
                val item = TvDetailFocusPath.pageItemForRow(effectiveLoad, focus.focusedRow, columns)
                val info = pageListState.layoutInfo
                val visible = info.visibleItemsInfo.firstOrNull { it.index == item }
                val fullyVisible = visible != null && visible.offset >= info.viewportStartOffset && visible.offset + visible.size <= info.viewportEndOffset
                if (!fullyVisible) pageListState.scrollToItem(item)
                val flat = TvDetailFocusPath.flatIndex(rowSizes, focus.focusedRow, focus.focusedIndex)
                val requester = if (TvDetailFocusPath.isRetryRow(effectiveLoad, focus.focusedRow)) {
                    retryRequester
                } else { requesters.getOrNull(flat) ?: retryRequester }
                repeat(MAX_FOCUS_REQUEST_FRAMES) { attempt ->
                    if (actualFocus == focus.focusedRow to focus.focusedIndex) { return@LaunchedEffect }
                    runCatching { requester.requestFocus() }.onFailure {
                            Log.w(TAG, "TVDETAIL_FOCUS retry=$attempt row=${focus.focusedRow}" + " index=${focus.focusedIndex} ${it.message}")
                        }
                    withFrameNanos { }
                }
                Log.e(TAG, "TVDETAIL_FOCUS failed row=${focus.focusedRow}" + " index=${focus.focusedIndex} actual=$actualFocus")
            }
            fun play(episode: Episode) {
                val open = content ?: return
                selectedEpisodeIndex = episode.index
                Log.i(TAG, "TVDETAIL_PLAY title=${content.title} ep=${episode.index}" + " url_len=${episode.playUrl.length}")
                onPlayEpisode(open, episode)
            }
            val episodeAllRow = TvDetailFocusPath.episodeAllRow(effectiveLoad, columns)
            fun moveOverlay(delta: Int) {
                val open = content ?: return
                val size = if (episodeOverlayOpen) {
                    open.episodes.size
                } else { TvDetailSwitchLogic.targets(open).size }
                if (size <= 0) return
                overlayCursor = (overlayCursor + delta).coerceIn(0, size - 1)
            }
            fun openEpisodeOverlay() {
                val open = content ?: return
                if (open.episodes.isEmpty()) return
                overlayCursor = open.episodes.indexOfFirst { it.index == selectedEpisodeIndex }.coerceAtLeast(0)
                episodeOverlayOpen = true
                lineOverlayOpen = false
                Log.i(TAG, "TVDETAIL_OVERLAY episodes cursor=$overlayCursor")
            }
            fun openLineOverlay() {
                val open = content ?: return
                val targets = TvDetailSwitchLogic.targets(open)
                if (targets.isEmpty()) return
                overlayCursor = TvDetailSwitchLogic.initialIndex(open, targets)
                lineOverlayOpen = true
                episodeOverlayOpen = false
                Log.i(TAG, "TVDETAIL_OVERLAY lines=${open.lines.size} sources=${open.sources.size}" + " targets=${targets.size} cursor=$overlayCursor")
            }
            fun toggleFavorite() {
                val next = !favorite
                favoriteOverride = next
                val mediaType = content?.mediaType ?: request.mediaType
                val title = content?.title ?: request.title
                val cover = content?.cover ?: request.cover
                Log.i(TAG, "TVDETAIL_FAVORITE title=$title favorite=$next")
                scope.launch {
                    val dao = favoriteDao ?: return@launch
                    runCatching {
                        if (next) {
                            dao.upsert(
                                FavoriteEntity(
                                    categoryId = mediaType.wire, stableKey = summary.stableKey, title = title, cover = cover,
                                    sortOrder = dao.maxSortOrder() + 1, updatedAt = System.currentTimeMillis()),)
                        } else { dao.delete(mediaType.wire, summary.stableKey) }
                    }.onFailure { Log.w(TAG, "TVDETAIL_FAVORITE_FAIL err=${it.message}") }
                }
            }
            fun toggleAdMarkInOverlay() {
                val open = content ?: return
                val targets = TvDetailSwitchLogic.targets(open)
                val target = targets.getOrNull(overlayCursor.coerceIn(0, targets.size - 1))
                    as? TvDetailSwitchTarget.Source ?: return
                val source = open.sources.firstOrNull { it.sourceId == target.sourceId } ?: return
                val name = source.sourceName.ifBlank { source.label.substringBefore(" · ") }
                val next = !source.hasAd
                adPrefs?.setHasAd(name, next)
                val updated = open.copy(
                    sources = open.sources.map { row ->
                        if (row.sourceId == source.sourceId) row.copy(hasAd = next) else row
                    },)
                pickedContent = updated
                val nextTargets = TvDetailSwitchLogic.targets(updated)
                overlayCursor = TvDetailSwitchLogic.initialIndex(updated, nextTargets).coerceIn(0, (nextTargets.size - 1).coerceAtLeast(0))
                Log.i(TAG, "TVDETAIL_AD_MARK source=${source.sourceId} name=$name hasAd=$next")
            }
            fun activate() {
                val open = content
                if (episodeOverlayOpen) {
                    open?.episodes?.getOrNull(overlayCursor)?.let { play(it) }
                    episodeOverlayOpen = false
                    return
                }
                if (lineOverlayOpen) {
                    val open = content
                    val targets = open?.let(TvDetailSwitchLogic::targets).orEmpty()
                    val target = targets.getOrNull(overlayCursor)
                    val switched = if (open != null && target != null) {
                        TvDetailSwitchLogic.apply(open, target)
                    } else { null }
                    if (switched != null) {
                        pickedContent = switched
                        selectedEpisodeIndex = switched.episodes.firstOrNull()?.index
                        actualFocus = -1 to -1
                        Log.i(
                            TAG,
                            "TVDETAIL_LINE_SELECT index=$overlayCursor" + " target=$target source=${switched.selectedSourceId ?: "-"}" + " line=${switched.selectedLineIndex}" + " episodes=${switched.episodes.size}"
                        )
                    } else {
                        Log.w(TAG, "TVDETAIL_LINE_SELECT_SKIP index=$overlayCursor" + " targets=${targets.size} hasContent=${open != null}")
                    }
                    lineOverlayOpen = false
                    return
                }
                if (effectiveLoad is TvDetailLoadResult.Failed || (open != null && !open.hasEpisodes)) { reloadKey += 1; return }
                if (open == null) return
                val row = focus.focusedRow
                if (row == TvDetailFocusPath.ACTION_ROW) {
                    val switchable = TvDetailSwitchLogic.canSwitch(open)
                    if (focus.focusedIndex == 1 && open.introExpandable) {
                        introExpanded = !introExpanded
                        Log.i(TAG, "TVDETAIL_INTRO expanded=$introExpanded")
                        return
                    }
                    val lineIndex = TvDetailFocusPath.lineActionIndex(open.introExpandable)
                    if (switchable && focus.focusedIndex == lineIndex) { openLineOverlay(); return }
                    val favoriteIndex = TvDetailFocusPath.favoriteActionIndex(introExpandable = open.introExpandable, multiLine = switchable)
                    if (focus.focusedIndex == favoriteIndex) { toggleFavorite(); return }
                    if (focus.focusedIndex != 0) return
                    val episode = open.playableEpisode(selectedEpisodeIndex)
                    if (episode != null) play(episode) else reloadKey += 1
                    return
                }
                if (episodeAllRow != null && row == episodeAllRow) { openEpisodeOverlay(); return }
                val episodeIndex = TvDetailFocusPath.episodeIndexAt(effectiveLoad, row, focus.focusedIndex, columns)
                if (episodeIndex != null) { play(open.episodes[episodeIndex]); return }
                val related = TvDetailFocusPath.relatedIndexAt(effectiveLoad, row, focus.focusedIndex, columns)
                if (related != null) {
                    val summary = open.related[related]
                    Log.i(TAG, "TVDETAIL_RELATED title=${summary.title}")
                    onOpenRelated(summary)
                }
            }
            BackHandler {
                if (episodeOverlayOpen || lineOverlayOpen) {
                    episodeOverlayOpen = false
                    lineOverlayOpen = false
                    Log.i(TAG, "TVDETAIL_BACK layer=detail-selector")
                } else {
                    val layer = backDispatcher.dispatch()
                    Log.i(TAG, "TVDETAIL_BACK fallback layer=$layer depth=${backDispatcher.depth}")
                    if (layer == TvBackDispatcher.PAGE_EXIT) onExit()
                }
            }
            Box(
                modifier = Modifier.fillMaxSize().focusRequester(rootRequester).onFocusChanged { rootFocused = it.isFocused }.focusable()
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        if (episodeOverlayOpen || lineOverlayOpen) {
                            when (tvKeyActionOf(event.key)) {
                                TvKeyAction.DpadUp -> { moveOverlay(-1); true }
                                TvKeyAction.DpadDown -> { moveOverlay(1); true }
                                TvKeyAction.Confirm -> { activate(); true }
                                TvKeyAction.Back -> {
                                    episodeOverlayOpen = false
                                    lineOverlayOpen = false
                                    Log.i(TAG, "TVDETAIL_BACK layer=detail-selector")
                                    true
                                }
                                TvKeyAction.Menu -> {
                                    if (lineOverlayOpen) {
                                        toggleAdMarkInOverlay()
                                        true
                                    } else { false }
                                }
                                else -> false
                            }
                        } else when (tvKeyActionOf(event.key)) {
                            TvKeyAction.DpadLeft -> {
                                val moved = focus.moveHorizontal(-1)
                                Log.i(TAG, "TVDETAIL_KEY left moved=$moved row=${focus.focusedRow}")
                                true
                            }
                            TvKeyAction.DpadRight -> {
                                val moved = focus.moveHorizontal(1)
                                Log.i(TAG, "TVDETAIL_KEY right moved=$moved row=${focus.focusedRow}")
                                true
                            }
                            TvKeyAction.DpadUp -> {
                                val moved = focus.moveVertical(-1)
                                Log.i(TAG, "TVDETAIL_KEY up moved=$moved row=${focus.focusedRow}")
                                true
                            }
                            TvKeyAction.DpadDown -> {
                                val moved = focus.moveVertical(1)
                                Log.i(TAG, "TVDETAIL_KEY down moved=$moved row=${focus.focusedRow}")
                                true
                            }
                            TvKeyAction.Confirm -> { activate(); true }
                            TvKeyAction.Back -> {
                                val layer = backDispatcher.dispatch()
                                Log.i(TAG, "TVDETAIL_BACK layer=$layer depth=${backDispatcher.depth}")
                                if (layer == TvBackDispatcher.PAGE_EXIT) onExit()
                                true
                            }
                            TvKeyAction.Menu -> {
                                if (canFollow && event.nativeKeyEvent.repeatCount == 0) {
                                    val nowFollowing = shelf.toggle(summary, episodeCount)
                                    following = nowFollowing
                                    if (nowFollowing && !favorite) toggleFavorite()
                                }
                                canFollow
                            }
                            TvKeyAction.PlayPause,
                            TvKeyAction.Guide,
                            TvKeyAction.Search,
                            TvKeyAction.Unmapped,
                            -> false
                        }
                    },) {
                LazyColumn(state = pageListState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = geometry.gapXxl)) {
                    item(key = "detail-hero") {
                        TvDetailHero(
                            followHint = if (!canFollow) "" else if (following) "已追更（菜单键取消）  ·  " else "菜单键追更（同步收藏）  ·  ",
                            request = request,
                            content = content,
                            geometry = geometry,
                            rowSizes = rowSizes,
                            focus = focus,
                            requesters = requesters,
                            introExpanded = introExpanded,
                            favorite = favorite,
                            onFocus = { row, column -> actualFocus = row to column },)
                    }
                    if (content != null && TvDetailFocusPath.showEpisodes(content)) {
                        item(key = "episodes-header") {
                            TvDetailContentInset(geometry) {
                                TvDetailSectionHeader(title = TvDetailCopy.EPISODES, trailing = TvDetailLogic.episodeCountLine(content.episodes.size), geometry = geometry)
                            }
                        }
                        itemsIndexed(content.episodes.chunked(columns)) { rowIndex, rowEpisodes ->
                            TvDetailContentInset(geometry) {
                                TvEpisodeRow(
                                    episodes = rowEpisodes,
                                    focusRow = rowIndex + 1,
                                    rowSizes = rowSizes,
                                    selectedEpisodeIndex = selectedEpisodeIndex,
                                    focus = focus,
                                    requesters = requesters,
                                    geometry = geometry,
                                    onFocus = { row, column -> actualFocus = row to column },)
                            }
                        }
                        item(key = "episodes-all") {
                            val allRow = episodeAllRow ?: 1
                            val flat = TvDetailFocusPath.flatIndex(rowSizes, allRow, 0)
                            TvDetailContentInset(geometry) {
                                TvDetailAction(
                                    label = TvDetailCopy.EPISODE_ALL,
                                    primary = false,
                                    focused = focus.focusedRow == allRow && focus.focusedIndex == 0,
                                    requester = requesters.getOrNull(flat),
                                    geometry = geometry,
                                    onFocus = { focus.focusItem(allRow, 0); actualFocus = allRow to 0 },)
                            }
                        }
                    }
                    if (empty != null) {
                        item(key = "detail-empty") {
                            TvDetailContentInset(geometry) {
                                TvDetailEmptyState(
                                    empty = empty,
                                    focused = focus.focusedRow == TvDetailFocusPath.RETRY_ROW,
                                    requester = retryRequester,
                                    geometry = geometry,
                                    onFocus = { focus.focusItem(TvDetailFocusPath.RETRY_ROW, 0); actualFocus = TvDetailFocusPath.RETRY_ROW to 0 },)
                            }
                        }
                    }
                    if (content != null && content.hasEpisodes && content.related.isNotEmpty()) {
                        item(key = "related-row") {
                            TvDetailContentInset(geometry) {
                                TvRelatedRow(
                                    related = content.related.take(TvDetailLogic.RELATED_LIMIT),
                                    geometry = geometry,
                                    focusRow = TvDetailFocusPath.relatedRow(effectiveLoad, columns) ?: 0,
                                    rowSizes = rowSizes,
                                    focus = focus,
                                    requesters = requesters,
                                    onFocus = { row, column -> actualFocus = row to column },)
                            }
                        }
                    }
                    if (effectiveLoad is TvDetailLoadResult.Loading) {
                        item(key = "detail-loading") {
                            TvDetailContentInset(geometry) {
                                Column(modifier = Modifier.padding(vertical = geometry.gapXl)) {
                                    Text(text = TvDetailCopy.LOADING, style = TvType.Body, color = TvPalette.OnSurfaceVariant)
                                    Spacer(modifier = Modifier.height(geometry.gapM))
                                    TvShimmerBlock(modifier = Modifier.fillMaxWidth().height(geometry.controlHeight))
                                }
                            }
                        }
                    }
                }
                if (episodeOverlayOpen && content != null) {
                    TvSelectorOverlay(
                        rows = TvSelectorOverlayLogic.episodeRows(
                            episodes = content.episodes,
                            highlightIndex = overlayCursor,
                            playingIndex = selectedEpisodeIndex?.let { sel ->
                                content.episodes.indexOfFirst { it.index == sel }.takeIf { it >= 0 }
                            },),
                        listState = overlayListState,
                        overlayWidth = overlayWidth,
                        header = {
                            Text(text = TvDetailLogic.episodeCountLine(content.episodes.size), style = TvType.Label, color = TvPalette.OnSurface, maxLines = 1)
                        },)
                }
                if (lineOverlayOpen && content != null) {
                    val targets = TvDetailSwitchLogic.targets(content)
                    TvSelectorOverlay(
                        rows = TvSelectorOverlayLogic.switchRows(content = content, targets = targets, highlightIndex = overlayCursor),
                        listState = overlayListState,
                        overlayWidth = overlayWidth,
                        header = {
                            Column {
                                Text(text = TvDetailCopy.SELECT_LINE, style = TvType.Label, color = TvPalette.OnSurface, maxLines = 1)
                                Text(text = TvDetailCopy.AD_MARK_HINT, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1)
                            }
                        },)
                }
            }
        }
    }
}
@Composable private fun TvDetailContentInset(geometry: TvDetailGeometry, content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxWidth().padding(start = geometry.contentStartInset, end = geometry.contentEndInset,)) { content() }
}
@Composable private fun TvDetailHero(
    followHint: String, request: TvDetailRequest, content: TvDetailContent?, geometry: TvDetailGeometry, rowSizes: List<Int>, focus: TvFocusState,
    requesters: List<FocusRequester>, introExpanded: Boolean, favorite: Boolean = false, onFocus: (Int, Int) -> Unit) {
    val title = content?.title ?: request.title
    val meta = content?.let {
        TvDetailLogic.metaLine(it.year, it.region, it.mediaType, it.genres)
    } ?: TvDetailLogic.metaLine(request.year, request.region, request.mediaType, request.genres)
    val intro = content?.let { TvDetailLogic.introText(it.intro) }
    val cover = content?.cover ?: request.cover
    val switchable = TvDetailSwitchLogic.canSwitch(content)
    val actionCount = content?.introExpandable?.let { TvDetailFocusPath.actionCount(it, switchable) } ?: 0
    val actionRowFocused = focus.focusedRow == TvDetailFocusPath.ACTION_ROW
    val playRequesterIndex = TvDetailFocusPath.flatIndex(rowSizes, TvDetailFocusPath.ACTION_ROW, 0)
    val introRequesterIndex = TvDetailFocusPath.flatIndex(rowSizes, TvDetailFocusPath.ACTION_ROW, 1)
    val lineActionIndex = TvDetailFocusPath.lineActionIndex(content?.introExpandable == true)
    val lineRequesterIndex = TvDetailFocusPath.flatIndex(rowSizes, TvDetailFocusPath.ACTION_ROW, lineActionIndex)
    val favoriteIndex = TvDetailFocusPath.favoriteActionIndex(introExpandable = content?.introExpandable == true, multiLine = switchable)
    val favoriteRequesterIndex = TvDetailFocusPath.flatIndex(rowSizes, TvDetailFocusPath.ACTION_ROW, favoriteIndex)
    Box(modifier = Modifier.fillMaxWidth().heightIn(min = geometry.heroHeight)) {
        Box(modifier = Modifier.matchParentSize().background(TvPalette.Surface2))
        if (cover != null) { AsyncImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
        Box(
            modifier = Modifier.matchParentSize().background(
                    // craft-lint: ignore D005 — functional scrim, not a decorative gradient.
                    Brush.horizontalGradient(0f to TvPalette.DetailScrimStart, 0.46f to TvPalette.DetailScrimMid1, 0.68f to TvPalette.DetailScrimMid2, 0.98f to TvPalette.DetailScrimEnd),
                ),)
        Box(
            modifier = Modifier.matchParentSize().background(
                    // craft-lint: ignore D005 — functional scrim, not a decorative gradient.
                    Brush.verticalGradient(0.55f to Color.Transparent, 1f to TvPalette.Bg),),)
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = geometry.heroHeight).padding(start = geometry.contentStartInset, end = geometry.contentEndInset),
            verticalAlignment = Alignment.CenterVertically,) {
            Box(modifier = Modifier.width(geometry.posterWidth).height(geometry.posterHeight).clip(TvShapes.Card).background(TvPalette.Surface2)) {
                if (cover != null) { AsyncImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Spacer(modifier = Modifier.width(geometry.posterInfoGap))
            Column(modifier = Modifier.width(geometry.infoWidth)) {
                Text(text = title, style = TvDetailHierarchy.titleStyle, color = TvDetailHierarchy.titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!meta.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(geometry.gapXs))
                    Text(text = meta, style = TvDetailHierarchy.metaStyle, color = TvDetailHierarchy.metaColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (intro != null) {
                    Spacer(modifier = Modifier.height(geometry.gapS))
                    Text(
                        text = intro, style = TvDetailHierarchy.introStyle, color = TvDetailHierarchy.introColor,
                        maxLines = TvDetailLogic.introMaxLines(introExpanded), overflow = TextOverflow.Ellipsis)
                }
                if (content != null && actionCount > 0) {
                    Spacer(modifier = Modifier.height(geometry.gapL))
                    Row(horizontalArrangement = Arrangement.spacedBy(geometry.controlGap)) {
                        TvDetailAction(
                            label = TvDetailCopy.PLAY,
                            primary = true,
                            focused = actionRowFocused && focus.focusedIndex == 0,
                            requester = requesters.getOrNull(playRequesterIndex),
                            geometry = geometry,
                            onFocus = { focus.focusItem(TvDetailFocusPath.ACTION_ROW, 0); onFocus(TvDetailFocusPath.ACTION_ROW, 0) },)
                        if (content.introExpandable) {
                            TvDetailAction(
                                label = TvDetailLogic.introToggleLabel(introExpanded),
                                primary = false,
                                focused = actionRowFocused && focus.focusedIndex == 1,
                                requester = requesters.getOrNull(introRequesterIndex),
                                geometry = geometry,
                                onFocus = { focus.focusItem(TvDetailFocusPath.ACTION_ROW, 1); onFocus(TvDetailFocusPath.ACTION_ROW, 1) },)
                        }
                        if (switchable) {
                            TvDetailAction(
                                label = TvDetailCopy.SELECT_LINE,
                                primary = false,
                                focused = actionRowFocused && focus.focusedIndex == lineActionIndex,
                                requester = requesters.getOrNull(lineRequesterIndex),
                                geometry = geometry,
                                onFocus = { focus.focusItem(TvDetailFocusPath.ACTION_ROW, lineActionIndex); onFocus(TvDetailFocusPath.ACTION_ROW, lineActionIndex) },
                            )
                        }
                        TvDetailAction(
                            label = if (favorite) TvDetailCopy.FAVORITED else TvDetailCopy.FAVORITE,
                            primary = false,
                            focused = actionRowFocused && focus.focusedIndex == favoriteIndex,
                            requester = requesters.getOrNull(favoriteRequesterIndex),
                            geometry = geometry,
                            onFocus = { focus.focusItem(TvDetailFocusPath.ACTION_ROW, favoriteIndex); onFocus(TvDetailFocusPath.ACTION_ROW, favoriteIndex) },)
                    }
                    Spacer(modifier = Modifier.height(geometry.gapS))
                    Text(
                        text = followHint + TvDetailLogic.sourceLine(content), style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    content.notice?.let { notice ->
                        Text(text = notice, style = TvType.Aux, color = TvPalette.Warning, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
@Composable
private fun TvDetailAction(label: String, primary: Boolean, focused: Boolean, requester: FocusRequester?, geometry: TvDetailGeometry, onFocus: () -> Unit) {
    val buttonHeight = TvDimens.rememberTextHeldHeight(geometry.controlHeight, TvType.Label)
    val fill = if (primary) TvDetailHierarchy.primaryFill else TvDetailHierarchy.secondaryFill
    val textColor = if (primary) TvDetailHierarchy.primaryText else TvDetailHierarchy.secondaryText
    Box(
        modifier = Modifier.widthIn(min = geometry.controlMinWidth).height(buttonHeight).tvFocusRing(focused).clip(TvShapes.Control).background(fill).then(
                if (primary) {
                    Modifier
                } else {
                    Modifier.border(width = TvDetailHierarchy.secondaryOutlineWidth, color = TvDetailHierarchy.secondaryOutlineColor, shape = TvShapes.Control)
                },
            ).then(if (requester != null) Modifier.focusRequester(requester) else Modifier).onFocusChanged { state -> if (state.isFocused) onFocus() }.focusable()
            .padding(horizontal = geometry.controlPadding),
        contentAlignment = Alignment.Center,
    ) { Text(text = label, style = TvType.Label, color = textColor, maxLines = 1) }
}
@Composable private fun TvDetailSectionHeader(title: String, trailing: String?, geometry: TvDetailGeometry) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = geometry.sectionGap, bottom = geometry.gapS), verticalAlignment = Alignment.CenterVertically) {
        Text(text = title, style = TvType.SectionTitle, color = TvPalette.OnSurface)
        Spacer(modifier = Modifier.width(geometry.gapM))
        if (trailing != null) { Text(text = trailing, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1) }
    }
}
@Composable private fun TvEpisodeRow(
    episodes: List<Episode>, focusRow: Int, rowSizes: List<Int>, selectedEpisodeIndex: Int?, focus: TvFocusState, requesters: List<FocusRequester>,
    geometry: TvDetailGeometry, onFocus: (Int, Int) -> Unit) {
    val dimens = TvDimens.LocalTvScaled.current
    Row(modifier = Modifier.fillMaxWidth().padding(bottom = geometry.gapS), horizontalArrangement = Arrangement.spacedBy(geometry.episodeGap)) {
        episodes.forEachIndexed { column, episode -> val flat = TvDetailFocusPath.flatIndex(rowSizes, focusRow, column)
            val selected = episode.index == selectedEpisodeIndex
            val focused = focus.focusedRow == focusRow && focus.focusedIndex == column
            val cardHeight = TvDimens.rememberTextHeldHeight(geometry.episodeHeight, TvType.Label)
            val posterShape = remember(dimens.scale) { TvShapes.poster(dimens.scale) }
            Box(
                modifier = Modifier.width(geometry.episodeWidth).height(cardHeight)
                    .tvFocusBase(focused = focused, restBase = if (selected) TvPalette.PrimaryContainer else TvPalette.Surface3, shape = posterShape)
                    .tvFocusStroke(focused = focused, width = dimens.focusStrokeB1, shape = posterShape).clip(posterShape).then(
                        requesters.getOrNull(flat)?.let { Modifier.focusRequester(it) } ?: Modifier,
                    ).onFocusChanged { state ->
                        if (state.isFocused) { focus.focusItem(focusRow, column); onFocus(focusRow, column) }
                    }.focusable().padding(horizontal = geometry.gapS),
                contentAlignment = Alignment.Center,) {
                Text(
                    text = TvDetailLogic.episodeLabel(episode), style = TvType.Label,
                    color = TvFocusTriple.focusTextColor(focused = focused, restText = if (selected) TvPalette.Primary else TvPalette.OnSurface),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
@Composable private fun TvRelatedRow(
    related: List<MediaSummary>, geometry: TvDetailGeometry, focusRow: Int, rowSizes: List<Int>, focus: TvFocusState,
    requesters: List<FocusRequester>, onFocus: (Int, Int) -> Unit) {
    Column {
        TvDetailSectionHeader(title = TvDetailCopy.RELATED, trailing = null, geometry = geometry)
        Row(horizontalArrangement = Arrangement.spacedBy(geometry.gutter)) {
            related.forEachIndexed { column, summary -> val flat = TvDetailFocusPath.flatIndex(rowSizes, focusRow, column)
                Box(
                    modifier = Modifier.width(geometry.relatedWidth).height(geometry.relatedHeight)
                        .tvFocusRing(focus.focusedRow == focusRow && focus.focusedIndex == column).clip(TvShapes.Card).background(TvPalette.Surface2).then(
                            requesters.getOrNull(flat)?.let { Modifier.focusRequester(it) } ?: Modifier,
                        ).onFocusChanged { state ->
                            if (state.isFocused) { focus.focusItem(focusRow, column); onFocus(focusRow, column) }
                        }.focusable(),) {
                    if (summary.cover != null) {
                        AsyncImage(model = summary.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Column(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(TvPalette.ScrimCard).padding(geometry.gapS)) {
                        Text(text = summary.title, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
@Composable private fun TvDetailEmptyState(empty: TvDetailEmpty, focused: Boolean, requester: FocusRequester, geometry: TvDetailGeometry, onFocus: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = geometry.gapXxl), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = empty.title, style = TvType.SectionTitle, color = TvPalette.OnSurface, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(geometry.gapS))
        Text(text = empty.hint, style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(modifier = Modifier.height(geometry.gapXl))
        val retryHeight = TvDimens.rememberTextHeldHeight(geometry.controlHeight, TvType.Label)
        Box(
            modifier = Modifier.widthIn(min = geometry.controlMinWidth).height(retryHeight).tvFocusRing(focused).clip(TvShapes.Control).background(TvPalette.Primary)
                .focusRequester(requester).onFocusChanged { state -> if (state.isFocused) onFocus() }.focusable().padding(horizontal = geometry.controlPadding),
            contentAlignment = Alignment.Center,
        ) { Text(text = empty.actionLabel, style = TvType.Label, color = TvPalette.OnPrimary, maxLines = 1) }
    }
}
