package com.fanqie.media.ui.tv
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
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
import com.fanqie.media.ui.theme.*
private const val MAX_LIVE_SEARCH_FOCUS_FRAMES = 30
private val LIVE_KB_KEYS: List<String> = listOf(
    "A", "B", "C", "D", "E", "F",
    "G", "H", "I", "J", "K", "L",
    "M", "N", "O", "P", "Q", "R",
    "S", "T", "U", "V", "W", "X",
    "Y", "Z", "0", "1", "2", "3",
    "4", "5", "6", "7", "8", "9",
    "CCTV", "卫视", "4K", "退格", "清空", "输入法",
)
private const val LIVE_KB_COLS = 6

object TvLiveSearchLogic {
    const val RESULT_LIMIT = 80
    const val QUERY_MAX_CHARS = 40
    fun normalizeQuery(raw: String): String = raw.trim().take(QUERY_MAX_CHARS)
    fun filter(channels: List<TvLiveChannel>, query: String): List<TvLiveChannel> {
        val q = normalizeQuery(query)
        if (q.isEmpty()) return emptyList()
        return channels.asSequence().filter { channel -> channel.name.contains(q, ignoreCase = true) || channel.group.contains(q, ignoreCase = true)
            }.take(RESULT_LIMIT).toList()
    }
}

@Composable
fun TvLiveSearchScreen(channels: List<TvLiveChannel>, onSelect: (TvLiveChannel) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, initialQuery: String = "") {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf(TvLiveSearchLogic.normalizeQuery(initialQuery)) }
    var typing by remember { mutableStateOf(false) }
    var kbActive by remember { mutableStateOf(true) }
    var kbIndex by remember { mutableIntStateOf(0) }
    var cursor by remember { mutableIntStateOf(0) }
    var rootFocused by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    val rootRequester = remember { FocusRequester() }
    val fieldRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val results = remember(channels, query) { TvLiveSearchLogic.filter(channels, query) }
    val lastIndex = (results.size - 1).coerceAtLeast(0)
    LaunchedEffect(results.size) { cursor = cursor.coerceIn(0, lastIndex) }
    LaunchedEffect(cursor, results.size, kbActive) {
        if (!kbActive && !typing && results.isNotEmpty()) runCatching { listState.scrollToItem(cursor) }
    }
    fun exitTyping() {
        typing = false
        runCatching { keyboard?.hide() }
        runCatching { rootRequester.requestFocus() }
    }
    fun enterTyping() {
        typing = true
        kbActive = false
        cursor = 0
        runCatching { fieldRequester.requestFocus() }
        runCatching { keyboard?.show() }
    }
    fun pressKbKey(key: String) {
        when (key) {
            "退格" -> if (query.isNotEmpty()) query = query.dropLast(1)
            "清空" -> query = ""
            "输入法" -> enterTyping()
            else -> query = (query + key).take(TvLiveSearchLogic.QUERY_MAX_CHARS)
        }
        cursor = 0
    }
    LaunchedEffect(typing) {
        if (typing) {
            repeat(MAX_LIVE_SEARCH_FOCUS_FRAMES) {
                if (fieldFocused) return@LaunchedEffect
                runCatching { fieldRequester.requestFocus() }
                withFrameNanos { }
            }
            runCatching { keyboard?.show() }
        } else {
            runCatching { keyboard?.hide() }
            if (fieldFocused) { focusManager.clearFocus(force = true); fieldFocused = false }
            repeat(MAX_LIVE_SEARCH_FOCUS_FRAMES) {
                if (rootFocused) return@LaunchedEffect
                runCatching { rootRequester.requestFocus() }
                withFrameNanos { }
            }
        }
    }
    BackHandler {
        when {
            typing -> exitTyping()
            !kbActive -> kbActive = true
            else -> onBack()
        }
    }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(rootRequester).onFocusChanged { rootFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val action = tvKeyActionOf(event.key)
                if (typing) {
                    return@onPreviewKeyEvent when (action) {
                        TvKeyAction.Back -> { exitTyping(); true }
                        TvKeyAction.DpadDown -> {
                            exitTyping()
                            kbActive = results.isEmpty()
                            true
                        }
                        TvKeyAction.Confirm -> {
                            val target = results.firstOrNull()
                            if (target != null) { onSelect(target); true } else false
                        }
                        else -> false
                    }
                }
                if (kbActive) {
                    val col = kbIndex % LIVE_KB_COLS
                    val row = kbIndex / LIVE_KB_COLS
                    val totalRows = (LIVE_KB_KEYS.size + LIVE_KB_COLS - 1) / LIVE_KB_COLS
                    return@onPreviewKeyEvent when (action) {
                        TvKeyAction.DpadLeft -> {
                            if (col > 0) kbIndex -= 1
                            true
                        }
                        TvKeyAction.DpadRight -> {
                            if (col < LIVE_KB_COLS - 1 && kbIndex + 1 < LIVE_KB_KEYS.size) {
                                kbIndex += 1
                            } else if (results.isNotEmpty()) {
                                kbActive = false
                            }
                            true
                        }
                        TvKeyAction.DpadUp -> {
                            if (row > 0) kbIndex -= LIVE_KB_COLS
                            true
                        }
                        TvKeyAction.DpadDown -> {
                            val next = kbIndex + LIVE_KB_COLS
                            if (next < LIVE_KB_KEYS.size) kbIndex = next
                            else if (row == totalRows - 1 && results.isNotEmpty()) kbActive = false
                            true
                        }
                        TvKeyAction.Confirm -> {
                            pressKbKey(LIVE_KB_KEYS[kbIndex])
                            true
                        }
                        TvKeyAction.Menu -> { enterTyping(); true }
                        TvKeyAction.Back -> { onBack(); true }
                        else -> false
                    }
                }
                when (action) {
                    TvKeyAction.Back -> { kbActive = true; true }
                    TvKeyAction.DpadLeft -> { kbActive = true; true }
                    TvKeyAction.DpadDown -> {
                        if (results.isNotEmpty()) cursor = (cursor + 1).coerceAtMost(lastIndex)
                        true
                    }
                    TvKeyAction.DpadUp -> {
                        if (cursor > 0) cursor -= 1 else kbActive = true
                        true
                    }
                    TvKeyAction.Confirm -> {
                        val target = results.getOrNull(cursor)
                        if (target != null) onSelect(target)
                        true
                    }
                    TvKeyAction.Menu -> { enterTyping(); true }
                    else -> false
                }
            }.focusable(),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceL)) {
            Text(text = "搜索直播频道", style = TvType.PageTitle, color = TvPalette.OnSurface)
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
            Text(text = "遥控器方向键拼台名 · 右键切入右侧频道列表 · 菜单键调用系统输入法", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            Spacer(modifier = Modifier.height(TvDimens.SpaceM))
            Row(
                modifier = Modifier.fillMaxWidth().background(TvPalette.Surface2, TvShapes.Card)
                    .tvFocusRing(focused = typing)
                    .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceM),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) { Text(text = "用下方遥控器键盘拼写台名（如 CCTV5、卫视、4K）", style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant) }
                    BasicTextField(
                        value = query,
                        onValueChange = { raw -> query = raw.take(TvLiveSearchLogic.QUERY_MAX_CHARS); cursor = 0 },
                        textStyle = TvType.CardTitle.copy(color = TvPalette.OnSurface),
                        cursorBrush = SolidColor(TvPalette.Primary),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { results.firstOrNull()?.let(onSelect) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(fieldRequester).onFocusChanged { fieldFocused = it.isFocused },
                    )
                }
            }
            Spacer(modifier = Modifier.height(TvDimens.SpaceM))
            Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXl)) {
                // Left column: built-in TV remote virtual keyboard
                Column(
                    modifier = Modifier.width(TvDimens.TvKeyboardWidth).clip(TvShapes.Card)
                        .background(TvPalette.CinemaGlass)
                        .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Card)
                        .padding(TvDimens.SpaceM),
                    verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs),
                ) {
                    Text(
                        text = if (kbActive && !typing) "遥控器键盘（右键去选台）" else "遥控器键盘（左键返回输入）",
                        style = TvType.Aux,
                        color = if (kbActive && !typing) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
                    LIVE_KB_KEYS.chunked(LIVE_KB_COLS).forEachIndexed { rowIdx, rowKeys ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs)) {
                            rowKeys.forEachIndexed { colIdx, label ->
                                val idx = rowIdx * LIVE_KB_COLS + colIdx
                                val isFocused = kbActive && !typing && kbIndex == idx
                                val isShortcut = label.length > 1
                                Box(
                                    modifier = Modifier.weight(1f).height(TvDimens.TvKeyboardKeyHeight)
                                        .clip(TvShapes.Control)
                                        .background(
                                            when {
                                                isFocused -> TvPalette.Primary
                                                isShortcut -> TvPalette.Surface3
                                                else -> TvPalette.Surface2
                                            },
                                        )
                                        .tvFocusRing(focused = isFocused),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = label,
                                        style = if (isShortcut) TvType.Aux else TvType.Label,
                                        color = if (isFocused) TvPalette.OnPrimary else if (isShortcut) TvPalette.Primary else TvPalette.OnSurface,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
                // Right column: matching channels
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when {
                        query.isBlank() -> Text(text = "点选左侧键盘字母、数字或「CCTV / 卫视 / 4K」快捷词开始搜台", style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant)
                        results.isEmpty() -> Text(text = "没有找到「${query.trim()}」相关频道", style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant)
                        else -> {
                            Text(text = "找到 ${results.size} 个频道", style = TvType.Label, color = TvPalette.Primary)
                            Spacer(modifier = Modifier.height(TvDimens.SpaceS))
                            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
                                itemsIndexed(results, key = { _, channel -> channel.id }) { index, channel ->
                                    val focused = !typing && !kbActive && cursor == index
                                    Row(
                                        modifier = Modifier.fillMaxWidth()
                                            .background(if (focused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card)
                                            .tvFocusRing(focused = focused)
                                            .padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceM),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = if (channel.number > 0) channel.number.toString() else "·",
                                            style = TvType.Label,
                                            color = TvPalette.Primary,
                                            modifier = Modifier.padding(end = TvDimens.SpaceM),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(text = channel.name, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
                                            Text(
                                                text = listOfNotNull(
                                                    channel.group.takeIf { it.isNotBlank() },
                                                    channel.status.label,
                                                    if (channel.latencyMs > 0L) "${channel.latencyMs} ms" else null,
                                                ).joinToString(" · "),
                                                style = TvType.Aux,
                                                color = TvPalette.OnSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
