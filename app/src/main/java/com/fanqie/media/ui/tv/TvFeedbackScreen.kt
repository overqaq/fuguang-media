package com.fanqie.media.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.fanqie.media.BuildConfig
import com.fanqie.media.feedback.*
import com.fanqie.media.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun TvFeedbackScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember(context) { FeedbackClient(context) }
    val categories = FeedbackCategory.entries
    val token = remember(client) { client.clientToken() }
    val formUrl = remember(token) { FeedbackContract.resolveFormUrl(BuildConfig.SOURCES_BASE_URL, "tv", BuildConfig.VERSION_NAME, token) }
    val qrMatrix = remember(formUrl) { if (formUrl.isNotBlank()) QrMatrix.encode(formUrl) else null }

    var showInbox by remember { mutableStateOf(false) }
    var cursor by remember { mutableIntStateOf(0) }
    var inboxCursor by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    var submitState by remember { mutableStateOf<FeedbackSubmitState>(FeedbackSubmitState.Idle) }
    var myRecords by remember { mutableStateOf<List<FeedbackRecord>>(emptyList()) }
    var unreadReplies by remember { mutableIntStateOf(0) }
    val requester = remember { FocusRequester() }
    val inboxListState = rememberLazyListState()

    fun loadMine(markSeen: Boolean) {
        scope.launch {
            client.fetchMine().onSuccess { list ->
                myRecords = list
                if (markSeen) {
                    client.markRepliesSeen(list)
                    unreadReplies = 0
                } else {
                    unreadReplies = FeedbackContract.countUnreadReplies(list, client.lastSeenReplyAt())
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { requester.requestFocus() }
        loadMine(markSeen = false)
    }
    LaunchedEffect(showInbox) {
        if (showInbox) {
            client.markRepliesSeen(myRecords)
            unreadReplies = 0
            loadMine(markSeen = true)
        }
    }
    LaunchedEffect(inboxCursor, showInbox) {
        if (showInbox && myRecords.isNotEmpty()) runCatching { inboxListState.scrollToItem(inboxCursor.coerceIn(0, myRecords.lastIndex)) }
    }
    BackHandler { if (showInbox) showInbox = false else onBack() }

    fun submitCurrent() {
        if (submitState is FeedbackSubmitState.Submitting) return
        val cat = categories.getOrNull(cursor) ?: return
        submitState = FeedbackSubmitState.Submitting
        scope.launch {
            val res = client.submit(
                draft = FeedbackDraft(category = cat, content = cat.tvQuickMessage),
                platform = "tv",
            )
            submitState = res
            if (res is FeedbackSubmitState.Success) loadMine(markSeen = false)
        }
    }

    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg)
            .focusRequester(requester)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (tvKeyActionOf(event.key)) {
                    TvKeyAction.DpadLeft -> { showInbox = false; true }
                    TvKeyAction.DpadRight -> { showInbox = true; true }
                    TvKeyAction.Menu -> { showInbox = !showInbox; true }
                    TvKeyAction.DpadUp -> {
                        if (showInbox) {
                            if (myRecords.isNotEmpty()) inboxCursor = if (inboxCursor > 0) inboxCursor - 1 else myRecords.lastIndex
                        } else {
                            cursor = if (cursor > 0) cursor - 1 else categories.lastIndex
                        }
                        true
                    }
                    TvKeyAction.DpadDown -> {
                        if (showInbox) {
                            if (myRecords.isNotEmpty()) inboxCursor = if (inboxCursor < myRecords.lastIndex) inboxCursor + 1 else 0
                        } else {
                            cursor = if (cursor < categories.lastIndex) cursor + 1 else 0
                        }
                        true
                    }
                    TvKeyAction.Confirm -> {
                        if (showInbox) loadMine(markSeen = true) else submitCurrent()
                        true
                    }
                    TvKeyAction.Back -> {
                        if (showInbox) showInbox = false else onBack()
                        true
                    }
                    else -> false
                }
            }.focusable(),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceL),
            verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceM),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(text = "建议与反馈", style = TvType.PageTitle, color = TvPalette.OnSurface, modifier = Modifier.weight(1f))
                Text(text = "左右键切换「一键反馈 / 我的私密回复」 · OK 发送或刷新", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            }

            Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceXl)) {
                // Left column: toggle between Quick Submit & Private Replies Inbox
                Column(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceM)) {
                        Box(
                            modifier = Modifier.clip(TvShapes.Control)
                                .background(if (!showInbox) TvPalette.PrimaryContainer else TvPalette.Surface2)
                                .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
                        ) {
                            Text(
                                text = "遥控器一键反馈",
                                style = TvType.Label,
                                color = if (!showInbox) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                            )
                        }
                        val inboxTitle = when {
                            unreadReplies > 0 -> "我的私密回复 · $unreadReplies 条新回复"
                            myRecords.isNotEmpty() -> "我的私密回复 (${myRecords.size})"
                            else -> "我的私密回复"
                        }
                        Box(
                            modifier = Modifier.clip(TvShapes.Control)
                                .background(if (showInbox) TvPalette.PrimaryContainer else TvPalette.Surface2)
                                .padding(horizontal = TvDimens.SpaceM, vertical = TvDimens.SpaceS),
                        ) {
                            Text(
                                text = inboxTitle,
                                style = TvType.Label,
                                color = if (showInbox || unreadReplies > 0) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                            )
                        }
                    }

                    if (!showInbox) {
                        categories.forEachIndexed { idx, cat ->
                            val isFocused = focused && cursor == idx
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .background(if (isFocused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card)
                                    .tvFocusRing(focused = isFocused)
                                    .padding(horizontal = TvDimens.SpaceL, vertical = TvDimens.SpaceM),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = cat.label, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1)
                                    Spacer(Modifier.height(TvDimens.SpaceXs))
                                    Text(text = cat.tvQuickMessage, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Spacer(Modifier.width(TvDimens.SpaceM))
                                Text(
                                    text = if (isFocused) "OK 发送" else "快捷反馈",
                                    style = TvType.Label,
                                    color = if (isFocused) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                                )
                            }
                        }

                        Spacer(Modifier.height(TvDimens.SpaceXs))
                        val bannerText = when (val s = submitState) {
                            FeedbackSubmitState.Idle -> "私密一对一通道：仅本台设备可见开发者回复（附带版本 v${BuildConfig.VERSION_NAME}）。"
                            FeedbackSubmitState.Submitting -> "正在将反馈发送至服务器…"
                            is FeedbackSubmitState.Success -> "已收到你的反馈！开发者回复后会私密显示在「我的私密回复」里。"
                            is FeedbackSubmitState.Error -> s.message
                        }
                        val bannerColor = when (submitState) {
                            is FeedbackSubmitState.Success -> TvPalette.Success
                            is FeedbackSubmitState.Error -> TvPalette.Warning
                            FeedbackSubmitState.Submitting -> TvPalette.Primary
                            FeedbackSubmitState.Idle -> TvPalette.OnSurfaceVariant
                        }
                        Text(text = bannerText, style = TvType.BodySecondary, color = bannerColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    } else {
                        if (myRecords.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize().clip(TvShapes.Card).background(TvPalette.Surface2).padding(TvDimens.SpaceXl),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "本设备暂无反馈记录。按左键一键反馈，或扫右侧二维码写详细建议，开发者回复后仅在此私密显示。",
                                    style = TvType.BodySecondary,
                                    color = TvPalette.OnSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = inboxListState,
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS),
                            ) {
                                itemsIndexed(myRecords, key = { _, rec -> rec.id }) { idx, rec ->
                                    val isFocused = focused && inboxCursor == idx
                                    Column(
                                        modifier = Modifier.fillMaxWidth()
                                            .background(if (isFocused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card)
                                            .tvFocusRing(focused = isFocused)
                                            .padding(TvDimens.SpaceM),
                                        verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs),
                                    ) {
                                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text(text = rec.categoryLabel, style = TvType.Label, color = TvPalette.Primary, modifier = Modifier.weight(1f))
                                            Text(text = rec.createdAt, style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
                                        }
                                        Text(text = rec.content, style = TvType.Body, color = TvPalette.OnSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                        if (rec.hasReply) {
                                            Column(
                                                modifier = Modifier.fillMaxWidth().clip(TvShapes.Control)
                                                    .background(TvPalette.PrimaryContainer)
                                                    .border(TvDimens.ToggleStrokeWidth, TvPalette.Primary, TvShapes.Control)
                                                    .padding(TvDimens.SpaceM),
                                                verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceXs),
                                            ) {
                                                Text(
                                                    text = if (rec.repliedAt.isNotBlank()) "开发者私密回复 · ${rec.repliedAt}" else "开发者私密回复",
                                                    style = TvType.Aux,
                                                    color = TvPalette.Primary,
                                                )
                                                Text(text = rec.replyText, style = TvType.Body, color = TvPalette.OnSurface)
                                            }
                                        } else {
                                            Text(
                                                text = if (rec.status == "done") "已查看处理" else "等待开发者查看回复…",
                                                style = TvType.Aux,
                                                color = TvPalette.OnSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Right column: QR code for phone detailed feedback form (bound to this TV's private token!)
                Column(
                    modifier = Modifier.width(TvDimens.TvQrPanelWidth).fillMaxHeight()
                        .clip(TvShapes.Panel)
                        .background(TvPalette.CinemaGlass)
                        .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Panel)
                        .padding(TvDimens.SpaceL),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(text = "手机扫码写详细建议", style = TvType.SectionTitle, color = TvPalette.OnSurface)
                    Spacer(Modifier.height(TvDimens.SpaceM))
                    if (qrMatrix != null) {
                        Box(
                            modifier = Modifier.size(TvDimens.TvQrSize)
                                .clip(TvShapes.Card)
                                .background(TvPalette.FocusStrokeWhite)
                                .padding(TvDimens.SpaceM),
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val n = qrMatrix.size
                                val cellW = size.width / n
                                val cellH = size.height / n
                                for (y in 0 until n) {
                                    for (x in 0 until n) {
                                        if (qrMatrix.get(x, y)) {
                                            drawRect(
                                                color = TvPalette.FocusInverseBg,
                                                topLeft = Offset(x * cellW, y * cellH),
                                                size = Size(cellW + 0.5f, cellH + 0.5f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(TvDimens.SpaceM))
                    Text(
                        text = "微信或手机浏览器扫码写详细建议，开发者回复后会同步显示在本台电视与手机页",
                        style = TvType.Aux,
                        color = TvPalette.OnSurfaceVariant,
                    )
                    if (formUrl.isNotBlank()) {
                        Spacer(Modifier.height(TvDimens.SpaceS))
                        Text(
                            text = formUrl.substringBefore('?'),
                            style = TvType.Aux,
                            color = TvPalette.Primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
