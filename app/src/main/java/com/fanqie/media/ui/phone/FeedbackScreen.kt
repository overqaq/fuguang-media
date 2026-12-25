package com.fanqie.media.ui.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fanqie.media.BuildConfig
import com.fanqie.media.R
import com.fanqie.media.feedback.*
import com.fanqie.media.ui.theme.FanqieColors
import com.fanqie.media.ui.theme.FanqieText
import com.fanqie.media.ui.theme.Space
import kotlinx.coroutines.launch

private const val TAB_COMPOSE = "compose"
private const val TAB_INBOX = "inbox"

@Composable
fun FeedbackScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember(context) { FeedbackClient(context) }
    val platform = if (LocalConfiguration.current.smallestScreenWidthDp >= 600) "tablet" else "phone"

    var tab by rememberSaveable { mutableStateOf(TAB_COMPOSE) }
    var selectedCategory by rememberSaveable { mutableStateOf(FeedbackCategory.SUGGESTION.name) }
    var content by rememberSaveable { mutableStateOf("") }
    var contact by rememberSaveable { mutableStateOf("") }
    var submitState by remember { mutableStateOf<FeedbackSubmitState>(FeedbackSubmitState.Idle) }
    var myRecords by remember { mutableStateOf<List<FeedbackRecord>>(emptyList()) }
    var loadingMine by remember { mutableStateOf(false) }
    var mineError by remember { mutableStateOf<String?>(null) }
    var unreadCount by remember { mutableIntStateOf(0) }
    val category = FeedbackCategory.valueOf(selectedCategory)

    fun refreshMine(markSeen: Boolean) {
        scope.launch {
            loadingMine = true
            mineError = null
            client.fetchMine()
                .onSuccess { list ->
                    myRecords = list
                    if (markSeen) {
                        client.markRepliesSeen(list)
                        unreadCount = 0
                    } else {
                        unreadCount = FeedbackContract.countUnreadReplies(list, client.lastSeenReplyAt())
                    }
                }
                .onFailure { err ->
                    mineError = err.message ?: "暂时无法获取反馈记录"
                }
            loadingMine = false
        }
    }

    LaunchedEffect(Unit) { refreshMine(markSeen = false) }
    LaunchedEffect(tab) {
        if (tab == TAB_INBOX) {
            client.markRepliesSeen(myRecords)
            unreadCount = 0
            refreshMine(markSeen = true)
        }
    }

    Column(
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = Space.xs, end = Space.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.back),
                    tint = FanqieColors.OnSurface,
                    modifier = Modifier.size(25.dp),
                )
            }
            Text(text = "建议与反馈", style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
            if (tab == TAB_INBOX) {
                IconButton(onClick = { refreshMine(markSeen = true) }) {
                    Icon(imageVector = Icons.Rounded.Refresh, contentDescription = "刷新回复", tint = FanqieColors.OnSurfaceVariant)
                }
            }
        }

        // Private 2-tab switch: Compose vs My Private Replies
        Row(
            modifier = Modifier.align(Alignment.CenterHorizontally)
                .widthIn(max = 720.dp).fillMaxWidth()
                .padding(horizontal = Space.l, vertical = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            FeedbackTabChip(
                label = "提交建议",
                selected = tab == TAB_COMPOSE,
                onClick = { tab = TAB_COMPOSE },
                modifier = Modifier.weight(1f),
            )
            val inboxLabel = when {
                unreadCount > 0 -> "我的记录 · $unreadCount 条新回复"
                myRecords.isNotEmpty() -> "我的记录 (${myRecords.size})"
                else -> "我的记录与回复"
            }
            FeedbackTabChip(
                label = inboxLabel,
                selected = tab == TAB_INBOX,
                highlightBadge = unreadCount > 0,
                onClick = { tab = TAB_INBOX },
                modifier = Modifier.weight(1f),
            )
        }

        if (tab == TAB_INBOX) {
            PrivateInboxTab(
                records = myRecords,
                loading = loadingMine,
                error = mineError,
                onRetry = { refreshMine(markSeen = true) },
                onGoCompose = { tab = TAB_COMPOSE },
                modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 720.dp).weight(1f).fillMaxWidth(),
            )
            return
        }

        Column(
            modifier = Modifier.align(Alignment.CenterHorizontally)
                .widthIn(max = 720.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Space.l, vertical = Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            when (val current = submitState) {
                is FeedbackSubmitState.Success -> {
                    Surface(
                        color = FanqieColors.CinemaGlass,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(Space.xl),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Space.m),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = FanqieColors.Primary,
                                modifier = Modifier.size(48.dp),
                            )
                            Text(text = "已收到你的建议，非常感谢！", style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
                            Text(
                                text = "开发者查看并回复后，私密回复会直接显示在上方「我的记录与回复」中，仅你本人设备可见。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = FanqieColors.OnSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                OutlinedButton(
                                    onClick = {
                                        content = ""
                                        submitState = FeedbackSubmitState.Idle
                                        tab = TAB_INBOX
                                    },
                                    shape = RoundedCornerShape(50),
                                ) { Text("查看我的记录") }
                                Button(
                                    onClick = {
                                        content = ""
                                        submitState = FeedbackSubmitState.Idle
                                    },
                                    shape = RoundedCornerShape(50),
                                ) { Text("再提一条") }
                            }
                        }
                    }
                }

                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        Text(text = "反馈类型", style = FanqieText.SectionTitle, color = FanqieColors.OnSurface)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            items(FeedbackCategory.entries, key = { it.wire }) { item ->
                                val selected = item == category
                                Surface(
                                    onClick = { selectedCategory = item.name },
                                    shape = RoundedCornerShape(50),
                                    color = if (selected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
                                    border = BorderStroke(1.dp, if (selected) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
                                ) {
                                    Text(
                                        text = item.label,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                                        color = if (selected) FanqieColors.Primary else FanqieColors.OnSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s),
                                    )
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "详细描述", style = FanqieText.SectionTitle, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                            Text(
                                text = "${content.length} / ${FeedbackContract.MAX_CONTENT_CHARS}",
                                style = MaterialTheme.typography.labelSmall,
                                color = FanqieColors.OnSurfaceVariant,
                            )
                        }
                        OutlinedTextField(
                            value = content,
                            onValueChange = { if (it.length <= FeedbackContract.MAX_CONTENT_CHARS) content = it },
                            placeholder = {
                                Text(
                                    text = "欢迎告诉我想要的新功能、遇到的卡顿问题，或者想看却搜不到的片源…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = FanqieColors.OnSurfaceVariant,
                                )
                            },
                            minLines = 5,
                            maxLines = 10,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = FanqieColors.SurfaceContainer,
                                unfocusedContainerColor = FanqieColors.SurfaceContainer,
                                focusedBorderColor = FanqieColors.Primary,
                                unfocusedBorderColor = FanqieColors.CinemaGlassBorder,
                                focusedTextColor = FanqieColors.OnSurface,
                                unfocusedTextColor = FanqieColors.OnSurface,
                                cursorColor = FanqieColors.Primary,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        Text(text = "联系方式（选填）", style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface)
                        OutlinedTextField(
                            value = contact,
                            onValueChange = { if (it.length <= FeedbackContract.MAX_CONTACT_CHARS) contact = it },
                            singleLine = true,
                            placeholder = {
                                Text(
                                    text = "微信号 / 邮箱 / 称呼（也可直接在本页接收开发者私密回复）",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = FanqieColors.OnSurfaceVariant,
                                )
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = FanqieColors.SurfaceContainer,
                                unfocusedContainerColor = FanqieColors.SurfaceContainer,
                                focusedBorderColor = FanqieColors.Primary,
                                unfocusedBorderColor = FanqieColors.CinemaGlassBorder,
                                focusedTextColor = FanqieColors.OnSurface,
                                unfocusedTextColor = FanqieColors.OnSurface,
                                cursorColor = FanqieColors.Primary,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (current is FeedbackSubmitState.Error) {
                        Surface(
                            color = FanqieColors.Warning.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = current.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = FanqieColors.Warning,
                                modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s),
                            )
                        }
                    }

                    val submitting = current is FeedbackSubmitState.Submitting
                    Button(
                        onClick = {
                            if (submitting) return@Button
                            submitState = FeedbackSubmitState.Submitting
                            scope.launch {
                                val res = client.submit(
                                    draft = FeedbackDraft(category = category, content = content, contact = contact),
                                    platform = platform,
                                )
                                submitState = res
                                if (res is FeedbackSubmitState.Success) refreshMine(markSeen = false)
                            }
                        },
                        enabled = !submitting && content.trim().length >= FeedbackContract.MIN_CONTENT_CHARS,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                    ) {
                        if (submitting) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = FanqieColors.OnPrimary, strokeWidth = 2.dp)
                            Spacer(Modifier.width(Space.s))
                            Text("正在发送…")
                        } else {
                            Text("提交建议")
                        }
                    }

                    Text(
                        text = "私密一对一通道：你的建议与开发者回复仅你本机可见（附带版本 v${BuildConfig.VERSION_NAME} 与设备型号用于排查问题）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = FanqieColors.OnSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun FeedbackTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlightBadge: Boolean = false,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
        border = BorderStroke(1.dp, if (selected || highlightBadge) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
        modifier = modifier.heightIn(min = 42.dp),
    ) {
        Box(modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s), contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected || highlightBadge) FanqieColors.Primary else FanqieColors.OnSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PrivateInboxTab(
    records: List<FeedbackRecord>,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onGoCompose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        loading && records.isEmpty() -> {
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = FanqieColors.Primary)
            }
        }
        error != null && records.isEmpty() -> {
            Column(
                modifier = modifier.padding(Space.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(text = error, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.Warning)
                Spacer(Modifier.height(Space.m))
                Button(onClick = onRetry, shape = RoundedCornerShape(50)) { Text("重试加载") }
            }
        }
        records.isEmpty() -> {
            Column(
                modifier = modifier.padding(Space.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(text = "还没有提交过建议", style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface)
                Spacer(Modifier.height(Space.s))
                Text(
                    text = "提交后，开发者给你的私密回复都会出现在这里（仅你本机可见）。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FanqieColors.OnSurfaceVariant,
                )
                Spacer(Modifier.height(Space.l))
                Button(onClick = onGoCompose, shape = RoundedCornerShape(50)) { Text("去提一条建议") }
            }
        }
        else -> {
            LazyColumn(
                modifier = modifier,
                contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.m),
                verticalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                item(key = "privacy-note") {
                    Text(
                        text = "仅显示本机提交的反馈及开发者一对一私密回复，其他人不可见。",
                        style = MaterialTheme.typography.bodySmall,
                        color = FanqieColors.OnSurfaceVariant,
                    )
                }
                items(records, key = { it.id }) { rec ->
                    Surface(
                        color = FanqieColors.CinemaGlass,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = rec.categoryLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = FanqieColors.Primary,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = rec.createdAt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FanqieColors.OnSurfaceVariant,
                                )
                            }
                            Text(text = rec.content, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurface)
                            if (rec.hasReply) {
                                Surface(
                                    color = FanqieColors.PrimaryContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, FanqieColors.Primary),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(modifier = Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                                        Text(
                                            text = if (rec.repliedAt.isNotBlank()) "开发者回复 · ${rec.repliedAt}" else "开发者回复",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = FanqieColors.Primary,
                                        )
                                        Text(text = rec.replyText, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurface)
                                    }
                                }
                            } else {
                                Text(
                                    text = if (rec.status == "done") "已查看处理" else "等待开发者查看回复…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FanqieColors.OnSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
