package com.fanqie.media.ui.tv
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.fanqie.media.BuildConfig
import com.fanqie.media.R
import com.fanqie.media.core.AppCacheStore
import com.fanqie.media.player.PlayerCinemaPrefs
import com.fanqie.media.player.SkipSegmentOptions
import com.fanqie.media.ui.theme.*
import com.fanqie.media.update.AppUpdateUiState
import kotlinx.coroutines.launch
@Composable fun TvMoreSettingsScreen(
    crowdReportEnabled: Boolean, onCrowdReportChange: (Boolean) -> Unit, onOpenAgreement: () -> Unit, onOpenSources: () -> Unit, onBack: () -> Unit,
    modifier: Modifier = Modifier,
    updateState: AppUpdateUiState = AppUpdateUiState.Idle,
    onCheckUpdate: () -> Unit = {},
    onOpenFeedback: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var aspect by remember { mutableStateOf(PlayerCinemaPrefs.loadAspect(context)) }
    var skipIntro by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipIntroSeconds(context)) }
    var skipOutro by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipOutroSeconds(context)) }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var clearingCache by remember { mutableStateOf(false) }
    var cacheNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { cacheBytes = AppCacheStore.cacheSizeBytes(context) }

    var cursor by remember { mutableIntStateOf(0) }
    var focused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val updateSubtitle = when (updateState) {
        AppUpdateUiState.Checking -> "正在连接更新服务器检查新版本…"
        is AppUpdateUiState.UpToDate -> "当前已是最新版本（v${BuildConfig.VERSION_NAME}）"
        is AppUpdateUiState.Available -> "发现新版本 v${updateState.info.versionName}，按 OK 查看更新"
        is AppUpdateUiState.Downloading -> "正在下载新版本 v${updateState.info.versionName}…"
        is AppUpdateUiState.ReadyToInstall -> "新版本 v${updateState.info.versionName} 已就绪，按 OK 安装"
        is AppUpdateUiState.Error -> updateState.message
        AppUpdateUiState.Idle -> "检查服务器与备用通道的新版本安装包"
    }
    val updateTrailing = when (updateState) {
        AppUpdateUiState.Checking -> "检查中…"
        is AppUpdateUiState.UpToDate -> "已是最新"
        is AppUpdateUiState.Available -> "v${updateState.info.versionName}"
        is AppUpdateUiState.Downloading -> "下载中"
        is AppUpdateUiState.ReadyToInstall -> "去安装"
        is AppUpdateUiState.Error -> "OK 重试"
        AppUpdateUiState.Idle -> "v${BuildConfig.VERSION_NAME}"
    }
    val rows = listOf(
        Triple("默认画面比例", "应用于电视点播与直播全屏播放", aspect.label),
        Triple("自动跳过片头", "多集剧集/动漫开播时自动跳过片头", SkipSegmentOptions.format(skipIntro)),
        Triple("自动跳过片尾", "接近片尾时自动连播下一集", SkipSegmentOptions.format(skipOutro)),
        Triple("清理图片与页面缓存", cacheNote ?: "不影响收藏、观看历史与追更数据", if (clearingCache) "清理中…" else AppCacheStore.formatBytes(cacheBytes)),
        Triple("检查应用更新", updateSubtitle, updateTrailing),
        Triple("建议与反馈", "遥控器一键反馈问题，或手机扫码写详细建议", "OK 进入"),
        Triple("众包上报", "匿名上报播放体验，帮助改进片源质量", if (crowdReportEnabled) "已开启" else "已关闭"),
        Triple("隐私政策与用户协议", "查看用户协议与隐私政策全文", "OK 查看"),
        Triple("片源管理", "查看片源状态、管理与开关片源", "OK 进入"),
    )
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    LaunchedEffect(cursor) { runCatching { listState.scrollToItem(cursor) } }
    BackHandler { onBack() }
    fun send(action: TvKeyAction): Boolean = when (action) {
        TvKeyAction.DpadUp -> { cursor = if (cursor > 0) cursor - 1 else rows.lastIndex; true }
        TvKeyAction.DpadDown -> { cursor = if (cursor < rows.lastIndex) cursor + 1 else 0; true }
        TvKeyAction.Confirm -> {
            when (cursor) {
                0 -> {
                    val next = aspect.next()
                    aspect = next
                    PlayerCinemaPrefs.saveAspect(context, next)
                }
                1 -> {
                    val next = SkipSegmentOptions.nextIntro(skipIntro)
                    skipIntro = next
                    PlayerCinemaPrefs.saveSkipIntroSeconds(context, next)
                }
                2 -> {
                    val next = SkipSegmentOptions.nextOutro(skipOutro)
                    skipOutro = next
                    PlayerCinemaPrefs.saveSkipOutroSeconds(context, next)
                }
                3 -> if (!clearingCache) {
                    clearingCache = true
                    scope.launch {
                        val freed = AppCacheStore.clearCache(context)
                        cacheBytes = AppCacheStore.cacheSizeBytes(context)
                        cacheNote = if (freed > 0L) "已释放 ${AppCacheStore.formatBytes(freed)}" else "缓存已清空"
                        clearingCache = false
                    }
                }
                4 -> onCheckUpdate()
                5 -> onOpenFeedback()
                6 -> onCrowdReportChange(!crowdReportEnabled)
                7 -> onOpenAgreement()
                else -> onOpenSources()
            }
            true
        }
        TvKeyAction.Back -> { onBack(); true } else -> false
    }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(requester).onFocusChanged { focused = it.isFocused }.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                send(tvKeyActionOf(event.key))
            }.focusable(),) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceL),
            verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceM),) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(text = "更多设置", style = TvType.PageTitle, color = TvPalette.OnSurface, modifier = Modifier.weight(1f))
                Text(text = "浮光 TV v${BuildConfig.VERSION_NAME}", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS),
            ) {
                itemsIndexed(rows, key = { idx, row -> "more-$idx-${row.first}" }) { index, (title, subtitle, trailing) ->
                    val isFocused = focused && cursor == index
                    val highlightTrailing = index in 0..5 || (index == 6 && crowdReportEnabled)
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(if (isFocused) TvPalette.Surface3 else TvPalette.Surface2, TvShapes.Card)
                            .tvFocusRing(focused = isFocused)
                            .padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceM),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = title, style = TvType.CardTitle, color = TvPalette.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
                            Text(text = subtitle, style = TvType.Aux, color = TvPalette.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(modifier = Modifier.width(TvDimens.SpaceL))
                        Text(
                            text = trailing,
                            style = TvType.Label,
                            color = if (highlightTrailing) TvPalette.Primary else TvPalette.OnSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
            Text(text = "上下键选择 · OK 确认/切换 · 返回键返回上一页", style = TvType.Aux, color = TvPalette.OnSurfaceVariant)
        }
    }
}
private enum class TvAgreementStyle { Section, Paragraph, Item }
private data class TvAgreementBlock(@StringRes val text: Int, val style: TvAgreementStyle)
private val TvAgreementBlocks = listOf(
    TvAgreementBlock(R.string.agreement_section_disclaimer, TvAgreementStyle.Section),
    TvAgreementBlock(R.string.agreement_terms_1_1, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_1_2, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_1_3, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_1_4, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_1_5, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_section_privacy, TvAgreementStyle.Section),
    TvAgreementBlock(R.string.agreement_terms_2_1, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_2_2, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_2_2_1, TvAgreementStyle.Item), TvAgreementBlock(R.string.agreement_terms_2_2_2, TvAgreementStyle.Item),
    TvAgreementBlock(R.string.agreement_terms_2_2_3, TvAgreementStyle.Item), TvAgreementBlock(R.string.agreement_terms_2_2_4, TvAgreementStyle.Item),
    TvAgreementBlock(R.string.agreement_terms_2_2_5, TvAgreementStyle.Item),
    TvAgreementBlock(R.string.agreement_terms_2_3, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_2_3_一, TvAgreementStyle.Item), TvAgreementBlock(R.string.agreement_terms_2_3_二, TvAgreementStyle.Item),
    TvAgreementBlock(R.string.agreement_terms_2_3_三, TvAgreementStyle.Item), TvAgreementBlock(R.string.agreement_terms_2_3_四, TvAgreementStyle.Item),
    TvAgreementBlock(R.string.agreement_terms_2_3_五, TvAgreementStyle.Item), TvAgreementBlock(R.string.agreement_terms_2_3_六, TvAgreementStyle.Item),
    TvAgreementBlock(R.string.agreement_terms_2_4, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_section_source, TvAgreementStyle.Section),
    TvAgreementBlock(R.string.agreement_terms_3_1, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_3_2, TvAgreementStyle.Paragraph),
    TvAgreementBlock(R.string.agreement_terms_3_3, TvAgreementStyle.Paragraph))
@Composable fun TvAgreementScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val requester = remember { FocusRequester() }
    val step = with(density) { TvDimens.SpaceXxxl.toPx() }
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    BackHandler { onBack() }
    Box(
        modifier = modifier.fillMaxSize().background(TvPalette.Bg).focusRequester(requester).onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (tvKeyActionOf(event.key)) {
                    TvKeyAction.DpadDown -> {
                        scope.launch { scrollState.scrollBy(step) }
                        true
                    }
                    TvKeyAction.DpadUp -> {
                        scope.launch { scrollState.scrollBy(-step) }
                        true
                    }
                    TvKeyAction.Back -> { onBack(); true } else -> false
                }
            }.focusable(),) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = TvDimens.B1PageMargin, vertical = TvDimens.SpaceL)) {
            Text(text = stringResource(R.string.agreement_title), style = TvType.PageTitle, color = TvPalette.OnSurface)
            Spacer(modifier = Modifier.height(TvDimens.SpaceM))
            Column(modifier = Modifier.fillMaxSize().verticalScroll(scrollState), verticalArrangement = Arrangement.spacedBy(TvDimens.SpaceS)) {
                TvAgreementBlocks.forEach { block ->
                    when (block.style) {
                        TvAgreementStyle.Section -> Text(text = stringResource(block.text), style = TvType.SectionTitle, color = TvPalette.Primary)
                        TvAgreementStyle.Paragraph -> Text(text = stringResource(block.text), style = TvType.Body, color = TvPalette.OnSurface)
                        TvAgreementStyle.Item -> Text(text = stringResource(block.text), style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant, modifier = Modifier.padding(start = TvDimens.SpaceL))
                    }
                }
            }
        }
    }
}
