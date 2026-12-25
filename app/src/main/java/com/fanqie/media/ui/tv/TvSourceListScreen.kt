package com.fanqie.media.ui.tv
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.fanqie.media.BuildConfig
import com.fanqie.media.R
import com.fanqie.media.core.BreakerState
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.VodPoolState
@Composable
fun TvSourceListScreen(state: VodPoolState, onToggleSource: (String, Boolean) -> Unit, onTripBreaker: (String) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var cursor by remember { mutableStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val requester = remember { FocusRequester() }
    val rows = state.sources
    val lastIndex = (rows.size - 1).coerceAtLeast(0)
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    LaunchedEffect(rows.size) { cursor = cursor.coerceIn(0, lastIndex) }
    LaunchedEffect(cursor) {
        if (rows.isNotEmpty()) runCatching { listState.scrollToItem(cursor) }
    }
    BackHandler { onBack() }
    fun send(action: TvKeyAction): Boolean = when (action) {
        TvKeyAction.DpadUp -> {
            if (rows.isNotEmpty()) cursor = if (cursor > 0) cursor - 1 else lastIndex
            true
        }
        TvKeyAction.DpadDown -> {
            if (rows.isNotEmpty()) cursor = if (cursor < lastIndex) cursor + 1 else 0
            true
        }
        TvKeyAction.Confirm -> {
            rows.getOrNull(cursor)?.let { row -> onToggleSource(row.id, !row.enabled) }
            rows.isNotEmpty()
        }
        TvKeyAction.Menu -> if (!BuildConfig.DEBUG) {
            false
        } else {
            rows.getOrNull(cursor)?.let { row -> onTripBreaker(row.id) }
            rows.isNotEmpty()
        }
        TvKeyAction.Back -> { onBack(); true } else -> false
    }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(requester).onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                send(tvKeyActionOf(event.key))
            }.focusable(),) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceL)) {
            Text(text = stringResource(R.string.vod_sources_title), style = TvType.PageTitle, color = TvPalette.OnSurface)
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
            Text(text = stringResource(R.string.vod_sources_subtitle), style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            Spacer(modifier = Modifier.height(TvDimens.SpaceS))
            val summary = when (state.phase) {
                "ready" -> "已载入 ${state.sources.size} 个源 · 可用 " + state.sources.count { it.startsOk > 0 && it.breakerState != BreakerState.OPEN }
                "error" -> "片源订阅暂不可用"
                else -> "正在探测片源…"
            }
            Text(text = summary, style = TvType.Label, color = TvPalette.Primary)
            Spacer(modifier = Modifier.height(TvDimens.SpaceM))
            if (rows.isEmpty()) {
                Text(text = if (state.phase == "error") "片源订阅暂不可用，请检查网络后重试" else "正在载入片源…", style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant)
            } else {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
                    itemsIndexed(rows, key = { _, row -> row.id }) { index, row -> val isFocused = focused && cursor == index
                        val open = row.breakerState == BreakerState.OPEN
                        val latency = if (row.mediaLatencyMs > 0L) row.mediaLatencyMs else row.latencyMs
                        Column(
                            modifier = Modifier.fillMaxWidth().background(if (isFocused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card)
                                .tvFocusRing(focused = isFocused).padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceM),) {
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(text = row.name, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(
                                    text = when {
                                        open -> "已熔断"
                                        row.enabled -> "已启用"
                                        else -> "已关闭"
                                    },
                                    style = TvType.Label,
                                    color = if (open) {
                                        TvPalette.Warning
                                    } else if (row.enabled) {
                                        TvPalette.Primary
                                    } else { TvPalette.OnSurfaceVariant },)
                            }
                            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
                            Text(
                                text = row.host + " · " + if (latency > 0L) "${latency} ms" else "延迟待测", style = TvType.Aux,
                                color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (isFocused) {
                                Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
                                val hint = if (BuildConfig.DEBUG) "OK 开关 · 菜单键调试熔断" else "按 OK 启用或停用该线路"
                                Text(text = hint, style = TvType.Aux, color = TvPalette.Primary, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
