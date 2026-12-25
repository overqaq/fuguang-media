package com.fanqie.media.ui.tv
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
private const val MAX_SEARCH_FOCUS_FRAMES = 30
private const val TV_KB_COLS = 6
private val TV_KB_KEYS: List<String> = listOf(
    "A", "B", "C", "D", "E", "F",
    "G", "H", "I", "J", "K", "L",
    "M", "N", "O", "P", "Q", "R",
    "S", "T", "U", "V", "W", "X",
    "Y", "Z", "0", "1", "2", "3",
    "4", "5", "6", "7", "8", "9",
    "退格", "清空", "搜索",
)
@Composable fun TvVodSearchScreen(
    state: VodSearchUi, onSearch: (String) -> Unit, onRetry: () -> Unit, onBack: () -> Unit, onOpen: (MediaSummary) -> Unit,
    modifier: Modifier = Modifier, store: TvVodSearchStore? = null, columns: Int = TvDimens.PosterColumns, initialQuery: String? = null, memory: TvBrowseMemory = remember { TvBrowseMemory() }) {
    val context = LocalContext.current
    val historyStore = remember(context, store) { store ?: TvVodSearchStore(context) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val restoredQuery = remember(initialQuery) {
        TvVodSearchLogic.normalizeQuery(initialQuery.orEmpty()).takeIf { it.isNotEmpty() }
    }
    var query by remember { mutableStateOf(restoredQuery.orEmpty()) }
    var submitted by remember { mutableStateOf(restoredQuery) }
    var resultsPhase by remember { mutableStateOf(restoredQuery != null) }
    var history by remember { mutableStateOf(historyStore.load()) }
    var hotQueries by remember { mutableStateOf(TvVodSearchLogic.DEFAULT_HOT) }
    var inputCursor by remember { mutableStateOf(TvVodSearchCursor()) }
    var kbActive by remember { mutableStateOf(false) }
    var kbIndex by remember { mutableIntStateOf(0) }
    var typing by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    var rootFocused by remember { mutableStateOf(false) }
    var resultRow by remember { mutableStateOf(memory.searchRow) }
    var resultCol by remember { mutableStateOf(memory.searchCol) }
    SideEffect { memory.searchRow = resultRow; memory.searchCol = resultCol }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var imeWasOpen by remember { mutableStateOf(false) }
    val rootRequester = remember { FocusRequester() }
    val fieldRequester = remember { FocusRequester() }
    val resultGridState = rememberLazyGridState()
    val recentListState = rememberLazyListState()
    val hotListState = rememberLazyListState()
    LaunchedEffect(context) {
        val probes = runCatching { VodSubscriptionCache.get(context)?.hitProbes }.getOrNull().orEmpty().mapNotNull { it.trim().takeIf { word -> word.isNotEmpty() } }
            .take(6)
        if (probes.isNotEmpty()) hotQueries = probes
    }
    val activeQuery = submitted
    val activeSearch = state.takeIf { activeQuery != null && it.query == activeQuery }
    val searching = activeQuery == null || activeSearch == null || activeSearch.searching
    val searched = activeSearch?.searched == true && !activeSearch.searching && activeQuery != null
    val results = remember(activeSearch?.results) {
        activeSearch?.results.orEmpty().distinctBy { it.stableKey }
    }
    val partial = activeSearch?.partial == true && activeSearch.errors > 0
    val errorCount = activeSearch?.errors ?: 0
    val clampedInputCursor = TvVodSearchLogic.clampCursor(inputCursor, hasClear = query.isNotEmpty(), recentCount = history.size, hotCount = hotQueries.size)
    val exitTyping: () -> Unit = {
        typing = false
        inputCursor = TvVodSearchLogic.clampCursor(inputCursor.copy(zone = TvVodSearchZone.BOX), query.isNotEmpty(), history.size, hotQueries.size)
        keyboard?.hide()
    }
    LaunchedEffect(imeVisible, typing) {
        if (typing && imeWasOpen && !imeVisible) exitTyping()
        imeWasOpen = typing && imeVisible
    }
    val submit: (String) -> Unit = { raw -> val normalized = TvVodSearchLogic.normalizeQuery(raw)
        if (normalized.isNotEmpty()) {
            query = normalized
            history = historyStore.add(normalized)
            submitted = normalized
            resultRow = 0
            resultCol = 0
            inputCursor = TvVodSearchLogic.clampCursor(inputCursor.copy(zone = TvVodSearchZone.BOX), normalized.isNotEmpty(), history.size, hotQueries.size)
            typing = false
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            resultsPhase = true
            onSearch(normalized)
        }
    }
    val backToInput: () -> Unit = {
        resultsPhase = false
        typing = false
        inputCursor = TvVodSearchLogic.clampCursor(inputCursor.copy(zone = TvVodSearchZone.BOX), query.isNotEmpty(), history.size, hotQueries.size)
        keyboard?.hide()
    }
    val handleBack: () -> Unit = {
        when {
            resultsPhase -> backToInput()
            typing && imeVisible -> exitTyping()
            else -> { keyboard?.hide(); onBack() }
        }
    }
    LaunchedEffect(resultsPhase, typing) {
        when {
            resultsPhase -> {
                if (fieldFocused) { focusManager.clearFocus(force = true); fieldFocused = false }
                repeat(MAX_SEARCH_FOCUS_FRAMES) {
                    if (rootFocused) return@LaunchedEffect
                    runCatching { rootRequester.requestFocus() }
                    withFrameNanos { }
                }
            }
            typing -> {
                repeat(MAX_SEARCH_FOCUS_FRAMES) {
                    if (fieldFocused) return@LaunchedEffect
                    runCatching { fieldRequester.requestFocus() }
                    withFrameNanos { }
                }
                runCatching { keyboard?.show() }
            }
            else -> {
                if (fieldFocused) { focusManager.clearFocus(force = true); fieldFocused = false }
                repeat(MAX_SEARCH_FOCUS_FRAMES) {
                    if (rootFocused) return@LaunchedEffect
                    runCatching { rootRequester.requestFocus() }
                    withFrameNanos { }
                }
            }
        }
    }
    LaunchedEffect(resultsPhase, typing) {
        if (!typing) runCatching { keyboard?.hide() }
    }
    LaunchedEffect(resultsPhase, resultRow, results.size, columns) {
        if (resultsPhase && results.isNotEmpty()) {
            val row = resultRow.coerceIn(0, maxOf(0, TvVodGridLogic.rowCount(results.size, columns) - 1))
            val target = (row * columns.coerceAtLeast(1)).coerceIn(0, results.lastIndex)
            runCatching { resultGridState.animateScrollToItem(target) }
        }
    }
    LaunchedEffect(resultsPhase, results.size, resultRow, resultCol, columns) {
        if (resultsPhase) {
            if (results.isEmpty()) {
                if (resultRow != 0 || resultCol != 0) { resultRow = 0; resultCol = 0 }
            } else {
                val rows = TvVodGridLogic.rowCount(results.size, columns)
                val row = resultRow.coerceIn(0, rows - 1)
                val rowLen = minOf(columns.coerceAtLeast(1), results.size - row * columns.coerceAtLeast(1))
                val col = resultCol.coerceIn(0, (rowLen - 1).coerceAtLeast(0))
                if (row != resultRow || col != resultCol) { resultRow = row; resultCol = col }
            }
        }
    }
    LaunchedEffect(clampedInputCursor.zone, clampedInputCursor.recentIndex, history.size) {
        if (!resultsPhase && !typing && clampedInputCursor.zone == TvVodSearchZone.RECENT && history.isNotEmpty()) {
            val target = clampedInputCursor.recentIndex.coerceIn(0, history.lastIndex)
            runCatching { recentListState.animateScrollToItem(target) }
        }
    }
    LaunchedEffect(clampedInputCursor.zone, clampedInputCursor.hotIndex, hotQueries.size) {
        if (!resultsPhase && !typing && clampedInputCursor.zone == TvVodSearchZone.HOT && hotQueries.isNotEmpty()) {
            val target = clampedInputCursor.hotIndex.coerceIn(0, hotQueries.lastIndex)
            runCatching { hotListState.animateScrollToItem(target) }
        }
    }
    val handleRootKey: (KeyEvent) -> Boolean = { event ->
        if (event.type != KeyEventType.KeyDown) {
            false
        } else {
            val action = tvKeyActionOf(event.key)
            when {
                resultsPhase -> when (action) {
                    TvKeyAction.DpadLeft, TvKeyAction.DpadRight,
                    TvKeyAction.DpadUp, TvKeyAction.DpadDown,
                    -> {
                        if (results.isNotEmpty()) {
                            val next = TvVodGridLogic.move(resultRow, resultCol, action, results.size, columns)
                            resultRow = next.first
                            resultCol = next.second
                        }
                        true
                    }
                    TvKeyAction.Confirm -> {
                        if (results.isNotEmpty()) {
                            val index = TvVodGridLogic.index(resultRow, resultCol, columns)
                            results.getOrNull(index)?.let(onOpen)
                        } else if (searched && !searching) { if (partial) onRetry() else backToInput() }
                        true
                    }
                    TvKeyAction.Back -> { backToInput(); true }
                    TvKeyAction.Menu -> {
                        if (searched && !searching) {
                            onRetry()
                            true
                        } else { false }
                    }
                    TvKeyAction.PlayPause, TvKeyAction.Guide, TvKeyAction.Search,
                    TvKeyAction.Unmapped -> false
                }
                typing -> when (action) {
                    TvKeyAction.Back -> { handleBack(); true }
                    TvKeyAction.Confirm -> {
                        if (TvVodSearchLogic.normalizeQuery(query).isEmpty()) {
                            runCatching { keyboard?.show() }
                        } else { submit(query) }
                        true
                    }
                    TvKeyAction.DpadDown, TvKeyAction.DpadUp -> { exitTyping(); true } else -> false
                }
                else -> {
                    val cursor = clampedInputCursor
                    if (kbActive) {
                        when (action) {
                            TvKeyAction.Back -> { kbActive = false; true }
                            TvKeyAction.DpadLeft -> {
                                if (kbIndex % TV_KB_COLS > 0) kbIndex -= 1
                                true
                            }
                            TvKeyAction.DpadRight -> {
                                if (kbIndex < TV_KB_KEYS.lastIndex && (kbIndex % TV_KB_COLS) < TV_KB_COLS - 1) kbIndex += 1
                                true
                            }
                            TvKeyAction.DpadUp -> {
                                if (kbIndex < TV_KB_COLS) kbActive = false
                                else kbIndex = (kbIndex - TV_KB_COLS).coerceAtLeast(0)
                                true
                            }
                            TvKeyAction.DpadDown -> {
                                val next = kbIndex + TV_KB_COLS
                                if (next <= TV_KB_KEYS.lastIndex) kbIndex = next
                                else if (kbIndex < TV_KB_KEYS.lastIndex && kbIndex / TV_KB_COLS < TV_KB_KEYS.lastIndex / TV_KB_COLS) kbIndex = TV_KB_KEYS.lastIndex
                                true
                            }
                            TvKeyAction.Confirm -> {
                                when (val key = TV_KB_KEYS.getOrNull(kbIndex).orEmpty()) {
                                    "退格" -> if (query.isNotEmpty()) query = query.dropLast(1)
                                    "清空" -> query = ""
                                    "搜索" -> { kbActive = false; submit(query) }
                                    else -> if (query.length < TvVodSearchLogic.QUERY_MAX_CHARS) query += key
                                }
                                true
                            }
                            else -> false
                        }
                    } else when (action) {
                        TvKeyAction.DpadUp, TvKeyAction.DpadDown,
                        TvKeyAction.DpadLeft, TvKeyAction.DpadRight,
                        -> {
                            val nextCursor = TvVodSearchLogic.moveCursor(cursor, action, query.isNotEmpty(), history.size, hotQueries.size)
                            if (action == TvKeyAction.DpadDown && nextCursor == cursor) {
                                kbActive = true
                                kbIndex = 0
                            } else {
                                inputCursor = nextCursor
                            }
                            true
                        }
                        TvKeyAction.Menu -> { kbActive = true; kbIndex = 0; true }
                        TvKeyAction.Confirm -> {
                            when (cursor.zone) {
                                TvVodSearchZone.BOX -> { inputCursor = cursor.copy(zone = TvVodSearchZone.BOX); typing = true }
                                TvVodSearchZone.SEARCH -> submit(query)
                                TvVodSearchZone.CLEAR -> {
                                    query = ""
                                    inputCursor = TvVodSearchLogic.clampCursor(cursor.copy(zone = TvVodSearchZone.BOX), false, history.size, hotQueries.size)
                                }
                                TvVodSearchZone.RECENT -> {
                                    history.getOrNull(cursor.recentIndex)?.let { q -> query = q
                                        submit(q)
                                    }
                                }
                                TvVodSearchZone.HOT -> {
                                    hotQueries.getOrNull(cursor.hotIndex)?.let { q -> query = q
                                        submit(q)
                                    }
                                }
                            }
                            true
                        }
                        TvKeyAction.Back -> { handleBack(); true }
                        TvKeyAction.PlayPause,
                        TvKeyAction.Guide, TvKeyAction.Search, TvKeyAction.Unmapped,
                        -> false
                    }
                }
            }
        }
    }
    BackHandler { handleBack() }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(rootRequester).onFocusChanged { rootFocused = it.isFocused }
            .onPreviewKeyEvent { event -> handleRootKey(event) }.focusable(),) {
        val dimens = TvDimens.LocalTvScaled.current
        if (resultsPhase) {
            TvVodSearchResults(
                query = submitted.orEmpty(), searching = searching, searched = searched, results = results, partial = partial,
                errorCount = errorCount, columns = columns, resultRow = resultRow, resultCol = resultCol, gridState = resultGridState,
                onRetry = onRetry, onBackToInput = backToInput, dimens = dimens)
        } else {
            TvVodSearchInput(
                query = query,
                onQueryChange = { updated -> query = updated.take(TvVodSearchLogic.QUERY_MAX_CHARS)
                    if (inputCursor.zone != TvVodSearchZone.BOX) { inputCursor = inputCursor.copy(zone = TvVodSearchZone.BOX) }
                },
                typing = typing,
                cursor = clampedInputCursor,
                kbActive = kbActive,
                kbIndex = kbIndex,
                history = history,
                hotQueries = hotQueries,
                recentListState = recentListState,
                hotListState = hotListState,
                fieldRequester = fieldRequester,
                onFieldFocusChanged = { focused ->
                    if (focused) {
                        fieldFocused = true
                    } else if (fieldFocused) { fieldFocused = false; if (typing) typing = false }
                },
                onSubmit = { submit(query) },
                dimens = dimens,)
        }
    }
}
@Composable private fun TvVodSearchInput(
    query: String, onQueryChange: (String) -> Unit, typing: Boolean, cursor: TvVodSearchCursor, kbActive: Boolean, kbIndex: Int, history: List<String>, hotQueries: List<String>,
    recentListState: androidx.compose.foundation.lazy.LazyListState, hotListState: androidx.compose.foundation.lazy.LazyListState,
    fieldRequester: FocusRequester, onFieldFocusChanged: (Boolean) -> Unit, onSubmit: () -> Unit, dimens: TvDimens.Scaled) {
    val inset = dimens.focusRingOffset + dimens.focusStrokeB1
    val boxHeight = TvDimens.rememberTextHeldHeight(dimens.controlHeight, TvType.Body)
    val boxFocused = !kbActive && (typing || cursor.zone == TvVodSearchZone.BOX)
    val searchFocused = !kbActive && !typing && cursor.zone == TvVodSearchZone.SEARCH
    val clearFocused = !kbActive && !typing && cursor.zone == TvVodSearchZone.CLEAR
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = dimens.safeHorizontal, vertical = dimens.safeVertical,)) {
        Text(text = TvVodCopy.SEARCH_TITLE, style = TvType.PageTitle, color = TvPalette.OnSurface)
        Spacer(modifier = Modifier.height(TvDimens.SpaceL * dimens.scale))
        Row(
            modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceM * dimens.scale)) {
            Box(
                modifier = Modifier.weight(1f).height(boxHeight).tvFocusRing(focused = boxFocused, width = dimens.focusRingWidth, shape = TvShapes.Control).clip(TvShapes.Control).background(TvPalette.Surface2).padding(horizontal = TvDimens.SpaceXl * dimens.scale),
                contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty() && !typing) {
                    Text(text = TvVodCopy.SEARCH_PLACEHOLDER, style = TvType.Body, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    readOnly = !typing,
                    textStyle = TvType.Body.copy(color = TvPalette.OnSurface),
                    cursorBrush = SolidColor(TvPalette.Primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(fieldRequester).onFocusChanged { state -> onFieldFocusChanged(state.isFocused) },)
            }
            TvVodPill(label = TvVodCopy.SEARCH, fill = TvPalette.Primary, textColor = TvPalette.OnPrimary, focused = searchFocused)
            if (query.isNotEmpty()) { TvVodPill(label = TvVodCopy.CLEAR, fill = TvPalette.Surface3, textColor = TvPalette.OnSurface, focused = clearFocused) }
        }
        Spacer(modifier = Modifier.height(TvDimens.SpaceM * dimens.scale))
        Text(
            text = when {
                kbActive -> "方向键选字母/数字 · OK 输入 · 顶部按上返回热词 · 返回退出键盘"
                typing -> TvVodCopy.SEARCH_HINT_TYPING
                else -> "OK 系统输入 · 向下或菜单键用内置遥控键盘 · 方向键选热词"
            },
            style = TvType.Aux, color = TvPalette.OnSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (history.isNotEmpty()) {
            Spacer(modifier = Modifier.height(TvDimens.SpaceM * dimens.scale))
            Text(text = TvVodCopy.RECENT_TITLE, style = TvType.Label, color = TvPalette.OnSurfaceVariant)
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs * dimens.scale))
            LazyRow(
                state = recentListState, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = inset, vertical = inset),
                horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap)) {
                items(
                    count = history.size,
                    key = { index -> "recent-$index-${history[index]}" },
                ) { index -> val word = history[index]
                    val focused = !kbActive && !typing && cursor.zone == TvVodSearchZone.RECENT && cursor.recentIndex == index
                    TvVodPill(
                        label = word, fill = if (focused) TvPalette.Primary else TvPalette.Surface2,
                        textColor = if (focused) TvPalette.OnPrimary else TvPalette.OnSurface, focused = focused, minWidth = false)
                }
            }
        }
        if (hotQueries.isNotEmpty()) {
            Spacer(modifier = Modifier.height(TvDimens.SpaceM * dimens.scale))
            Text(text = TvVodCopy.HOT_TITLE, style = TvType.Label, color = TvPalette.OnSurfaceVariant)
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs * dimens.scale))
            LazyRow(
                state = hotListState, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = inset, vertical = inset),
                horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap)) {
                items(
                    count = hotQueries.size,
                    key = { index -> "hot-$index-${hotQueries[index]}" },
                ) { index -> val word = hotQueries[index]
                    val focused = !kbActive && !typing && cursor.zone == TvVodSearchZone.HOT && cursor.hotIndex == index
                    TvVodPill(
                        label = word, fill = if (focused) TvPalette.Primary else TvPalette.Surface2,
                        textColor = if (focused) TvPalette.OnPrimary else TvPalette.OnSurface, focused = focused, minWidth = false)
                }
            }
        }
        Spacer(modifier = Modifier.height(TvDimens.SpaceM * dimens.scale))
        Column(
            modifier = Modifier.width(dimens.tvKeyboardWidth),
            verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs * dimens.scale),
        ) {
            Text(text = "遥控键盘（支持首字母 / 英文 / 数字）", style = TvType.Aux, color = if (kbActive) TvPalette.Primary else TvPalette.OnSurfaceVariant)
            TV_KB_KEYS.chunked(TV_KB_COLS).forEachIndexed { r, rowKeys ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs * dimens.scale)) {
                    rowKeys.forEachIndexed { c, label ->
                        val flat = r * TV_KB_COLS + c
                        val focused = kbActive && kbIndex == flat
                        val isAction = label == "搜索" || label == "退格" || label == "清空"
                        Box(
                            modifier = Modifier.weight(if (isAction) 2f else 1f).height(dimens.tvKeyboardKeyHeight)
                                .tvFocusRing(focused).clip(TvShapes.Control)
                                .background(
                                    when {
                                        focused -> TvPalette.Primary
                                        label == "搜索" -> TvPalette.PrimaryContainer
                                        else -> TvPalette.Surface2
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = TvType.Label,
                                color = when {
                                    focused -> TvPalette.OnPrimary
                                    label == "搜索" -> TvPalette.Primary
                                    else -> TvPalette.OnSurface
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
@Composable private fun TvVodSearchResults(
    query: String, searching: Boolean, searched: Boolean, results: List<MediaSummary>, partial: Boolean, errorCount: Int, columns: Int,
    resultRow: Int, resultCol: Int, gridState: androidx.compose.foundation.lazy.grid.LazyGridState, onRetry: () -> Unit, onBackToInput: () -> Unit,
    dimens: TvDimens.Scaled) {
    val cols = columns.coerceAtLeast(1)
    val inset = dimens.focusRingOffset + dimens.focusStrokeB1
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = dimens.safeHorizontal, vertical = dimens.safeVertical,)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = dimens.controlHeight), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceL * dimens.scale)) {
            Text(text = "「$query」", style = TvType.PageTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(
                text = when {
                    searching -> TvVodCopy.SEARCHING
                    searched -> "${results.size}${TvVodCopy.COUNT_SUFFIX}"
                    else -> ""
                },
                style = TvType.Aux,
                color = TvPalette.OnSurfaceVariant,
                maxLines = 1,)
        }
        Spacer(modifier = Modifier.height(TvDimens.SpaceXs * dimens.scale))
        Text(
            text = when {
                partial && searched ->
                    "${TvVodCopy.SEARCH_PARTIAL_PREFIX}$errorCount${TvVodCopy.SEARCH_PARTIAL_SUFFIX}"
                searching -> TvVodCopy.SEARCH_HINT_RESULTS
                else -> TvVodCopy.SEARCH_HINT_RESULTS
            },
            style = TvType.Aux,
            color = if (partial && searched) TvPalette.Warning else TvPalette.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,)
        Spacer(modifier = Modifier.height(dimens.sectionGap))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
            val availableWidth = maxWidth - inset * 2
            val horizontalGaps = dimens.b1CardGap * (cols - 1)
            val cardWidth = ((availableWidth - horizontalGaps) / cols).coerceAtLeast(0.dp)
            val cardHeight = cardWidth / TvDimens.PosterAspectRatio
            when {
                searching -> TvVodSearchSkeleton(columns = cols, cardWidth = cardWidth, cardHeight = cardHeight, inset = inset, dimens = dimens)
                searched && results.isEmpty() -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    TvVodEmptyPanel(
                        title = TvVodCopy.SEARCH_EMPTY,
                        hint = TvVodCopy.SEARCH_EMPTY_HINT,
                        extraHint = if (partial) {
                            "${TvVodCopy.SEARCH_PARTIAL_PREFIX}$errorCount${TvVodCopy.SEARCH_PARTIAL_SUFFIX}"
                        } else { null },
                        actionLabel = if (partial) TvVodCopy.SEARCH_RETRY_ACTION else TvVodCopy.SEARCH_EMPTY_ACTION,
                        focused = true,)
                }
                results.isNotEmpty() -> LazyVerticalGrid(
                    columns = GridCells.Fixed(cols), state = gridState, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = inset, vertical = inset),
                    horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap), verticalArrangement = Arrangement.spacedBy(dimens.sectionGap)) {
                    items(
                        count = results.size,
                        key = { index -> results[index].stableKey },
                    ) { index -> val item = results[index]
                        val row = index / cols
                        val col = index % cols
                        TvVodPosterCard(item = item, width = cardWidth, height = cardHeight, focused = row == resultRow && col == resultCol)
                    }
                }
                else -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    TvVodEmptyPanel(title = TvVodCopy.SEARCH_EMPTY, hint = TvVodCopy.SEARCH_EMPTY_HINT, actionLabel = TvVodCopy.SEARCH_EMPTY_ACTION, focused = true)
                }
            }
        }
    }
}
@Composable
private fun TvVodSearchSkeleton(columns: Int, cardWidth: androidx.compose.ui.unit.Dp, cardHeight: androidx.compose.ui.unit.Dp, inset: androidx.compose.ui.unit.Dp, dimens: TvDimens.Scaled) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = inset, vertical = inset), horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap),
        verticalArrangement = Arrangement.spacedBy(dimens.sectionGap), userScrollEnabled = false) {
        items(count = columns.coerceAtLeast(1) * 2) {
            Column(modifier = Modifier.width(cardWidth)) {
                TvShimmerBlock(modifier = Modifier.fillMaxWidth().height(cardHeight))
                Spacer(modifier = Modifier.height(dimens.cardTitleGap))
                TvShimmerBlock(modifier = Modifier.fillMaxWidth().height(dimens.rowTitleHeight))
            }
        }
    }
}
