package com.fanqie.media.ui.phone
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fanqie.media.BuildConfig
import com.fanqie.media.R
import com.fanqie.media.core.AppCacheStore
import com.fanqie.media.feedback.FeedbackClient
import com.fanqie.media.feedback.FeedbackContract
import com.fanqie.media.player.PlaybackSpeedPrefs
import com.fanqie.media.player.PlaybackSpeeds
import com.fanqie.media.player.PlayerCinemaPrefs
import com.fanqie.media.player.SkipSegmentOptions
import com.fanqie.media.ui.theme.*
import com.fanqie.media.update.AppUpdateUiState
import kotlinx.coroutines.launch
@Composable fun SettingsScreen(
    crowdReportEnabled: Boolean,
    onCrowdReportChange: (Boolean) -> Unit,
    onOpenAgreement: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    enabledTabs: Set<FanqieTab> = FanqieTab.entries.toSet(),
    onModuleChange: (FanqieTab, Boolean) -> Unit = { _, _ -> },
    entryTab: FanqieTab? = null,
    onEntryChange: (FanqieTab?) -> Unit = {},
    updateState: AppUpdateUiState = AppUpdateUiState.Idle,
    onCheckUpdate: () -> Unit = {},
    onOpenFeedback: () -> Unit = {},) {
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        Row(modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = Space.xs, end = Space.l), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back), tint = FanqieColors.OnSurface, modifier = Modifier.size(25.dp))
            }
            Text(text = stringResource(R.string.settings_entry), style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        }
        Column(
            modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Space.l).padding(top = Space.m, bottom = Space.xl),) {
            ModuleSection(enabledTabs = enabledTabs, onModuleChange = onModuleChange, entryTab = entryTab, onEntryChange = onEntryChange)
            PlaybackPrefsSection()
            StorageAndAboutSection(updateState = updateState, onCheckUpdate = onCheckUpdate, onOpenFeedback = onOpenFeedback)
            Text(
                text = stringResource(R.string.settings_privacy_title), style = FanqieText.SectionTitle, color = FanqieColors.OnSurface,
                modifier = Modifier.padding(top = 28.dp, bottom = Space.m))
            Surface(
            color = FanqieColors.CinemaGlass,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
                Column {
                    AgreementRow(onClick = onOpenAgreement)
                    RowDivider()
                    CrowdReportRow(enabled = crowdReportEnabled, onEnabledChange = onCrowdReportChange)
                }
            }
        }
    }
}
@Composable private fun PlaybackPrefsSection() {
    val context = LocalContext.current
    var aspect by remember { mutableStateOf(PlayerCinemaPrefs.loadAspect(context)) }
    var speed by remember { mutableFloatStateOf(PlaybackSpeedPrefs.load(context)) }
    var skipIntro by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipIntroSeconds(context)) }
    var skipOutro by remember { mutableIntStateOf(PlayerCinemaPrefs.loadSkipOutroSeconds(context)) }
    Column {
        Text(
            text = "播放默认偏好",
            style = FanqieText.SectionTitle,
            color = FanqieColors.OnSurface,
            modifier = Modifier.padding(top = 28.dp, bottom = Space.m),
        )
        Surface(
            color = FanqieColors.CinemaGlass,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                SettingsValueRow(
                    title = "默认画面比例",
                    subtitle = "对点播与直播全屏播放均生效",
                    value = aspect.label,
                    onClick = {
                        val next = aspect.next()
                        aspect = next
                        PlayerCinemaPrefs.saveAspect(context, next)
                    },
                )
                RowDivider()
                SettingsValueRow(
                    title = "默认播放倍速",
                    subtitle = "进入影片播放时自动应用",
                    value = PlaybackSpeeds.label(speed),
                    onClick = {
                        val nextIdx = (PlaybackSpeeds.indexOf(speed) + 1) % PlaybackSpeeds.STEPS.size
                        val next = PlaybackSpeeds.STEPS[nextIdx]
                        speed = next
                        PlaybackSpeedPrefs.save(context, next)
                    },
                )
                RowDivider()
                SettingsValueRow(
                    title = "自动跳过片头",
                    subtitle = "多集剧集/动漫开播时自动跳过",
                    value = SkipSegmentOptions.format(skipIntro),
                    onClick = {
                        val next = SkipSegmentOptions.nextIntro(skipIntro)
                        skipIntro = next
                        PlayerCinemaPrefs.saveSkipIntroSeconds(context, next)
                    },
                )
                RowDivider()
                SettingsValueRow(
                    title = "自动跳过片尾",
                    subtitle = "接近片尾时自动切换下一集",
                    value = SkipSegmentOptions.format(skipOutro),
                    onClick = {
                        val next = SkipSegmentOptions.nextOutro(skipOutro)
                        skipOutro = next
                        PlayerCinemaPrefs.saveSkipOutroSeconds(context, next)
                    },
                )
            }
        }
    }
}
@Composable private fun StorageAndAboutSection(
    updateState: AppUpdateUiState,
    onCheckUpdate: () -> Unit,
    onOpenFeedback: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var clearing by remember { mutableStateOf(false) }
    var clearedNote by remember { mutableStateOf<String?>(null) }
    var unreadFeedbackReplies by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        cacheBytes = AppCacheStore.cacheSizeBytes(context)
        val fb = FeedbackClient(context)
        fb.fetchMine().onSuccess { list ->
            unreadFeedbackReplies = FeedbackContract.countUnreadReplies(list, fb.lastSeenReplyAt())
        }
    }
    val updateSubtitle = when (updateState) {
        AppUpdateUiState.Checking -> "正在检查更新服务器…"
        is AppUpdateUiState.UpToDate -> "已是最新版本（v${BuildConfig.VERSION_NAME}）"
        is AppUpdateUiState.Available -> "发现新版本 v${updateState.info.versionName}，点击查看"
        is AppUpdateUiState.Downloading -> "正在后台下载新版本 v${updateState.info.versionName}…"
        is AppUpdateUiState.ReadyToInstall -> "新版本 v${updateState.info.versionName} 已就绪，点击安装"
        is AppUpdateUiState.Error -> updateState.message
        AppUpdateUiState.Idle -> "当前版本 v${BuildConfig.VERSION_NAME}，点击检查新版本"
    }
    val updateValue = when (updateState) {
        AppUpdateUiState.Checking -> "检查中…"
        is AppUpdateUiState.UpToDate -> "最新"
        is AppUpdateUiState.Available -> "v${updateState.info.versionName}"
        is AppUpdateUiState.Downloading -> "下载中"
        is AppUpdateUiState.ReadyToInstall -> "去安装"
        is AppUpdateUiState.Error -> "重试"
        AppUpdateUiState.Idle -> "v${BuildConfig.VERSION_NAME}"
    }
    Column {
        Text(
            text = "存储与关于",
            style = FanqieText.SectionTitle,
            color = FanqieColors.OnSurface,
            modifier = Modifier.padding(top = 28.dp, bottom = Space.m),
        )
        Surface(
            color = FanqieColors.CinemaGlass,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                SettingsValueRow(
                    title = "清理图片与页面缓存",
                    subtitle = clearedNote ?: "不影响收藏、历史记录与追更数据",
                    value = if (clearing) "清理中…" else AppCacheStore.formatBytes(cacheBytes),
                    onClick = {
                        if (clearing) return@SettingsValueRow
                        clearing = true
                        scope.launch {
                            val freed = AppCacheStore.clearCache(context)
                            cacheBytes = AppCacheStore.cacheSizeBytes(context)
                            clearedNote = if (freed > 0L) "已释放 ${AppCacheStore.formatBytes(freed)}" else "缓存已清空"
                            clearing = false
                        }
                    },
                )
                RowDivider()
                SettingsValueRow(
                    title = "检查应用更新",
                    subtitle = updateSubtitle,
                    value = updateValue,
                    onClick = onCheckUpdate,
                )
                RowDivider()
                SettingsValueRow(
                    title = "建议与反馈",
                    subtitle = if (unreadFeedbackReplies > 0) "收到 $unreadFeedbackReplies 条开发者私密回复，点击查看" else "提交功能建议、播放卡顿或查看私密回复",
                    value = if (unreadFeedbackReplies > 0) "有新回复" else "去反馈",
                    onClick = {
                        unreadFeedbackReplies = 0
                        onOpenFeedback()
                    },
                )
            }
        }
    }
}
@Composable private fun SettingsValueRow(title: String, subtitle: String, value: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(onClickLabel = title, onClick = onClick)
            .padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface)
            Spacer(Modifier.height(Space.xxs))
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant)
        }
        Spacer(Modifier.width(Space.m))
        Text(text = value, style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
        Spacer(Modifier.width(Space.xs))
        Icon(imageVector = Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = FanqieColors.OnSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}
@Composable
private fun ModuleSection(enabledTabs: Set<FanqieTab>, onModuleChange: (FanqieTab, Boolean) -> Unit, entryTab: FanqieTab?, onEntryChange: (FanqieTab?) -> Unit) {
    var pickerOpen by remember { mutableStateOf(false) }
    Column {
        Text(
            text = stringResource(R.string.settings_modules_title), style = FanqieText.SectionTitle, color = FanqieColors.OnSurface,
            modifier = Modifier.padding(bottom = Space.m))
        Surface(
            color = FanqieColors.CinemaGlass,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                ModulePlan.MODULES.forEachIndexed { index, tab ->
                    if (index > 0) { RowDivider() }
                    ModuleSwitchRow(
                        iconRes = tab.iconRes,
                        label = stringResource(tab.labelRes),
                        checked = tab in enabledTabs,
                        onCheckedChange = { onModuleChange(tab, it) },)
                }
            }
        }
        Spacer(Modifier.height(Space.m))
        Surface(
            onClick = { pickerOpen = true },
            color = FanqieColors.CinemaGlass,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
            modifier = Modifier.fillMaxWidth(),) {
            Row(modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = Icons.Rounded.Home, contentDescription = null, tint = FanqieColors.Primary, modifier = Modifier.size(Space.xl))
                Spacer(Modifier.width(Space.m))
                Text(
                    text = stringResource(R.string.settings_entry_title), style = MaterialTheme.typography.titleMedium,
                    color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                Text(
                    text = entryTab?.let { stringResource(it.labelRes) } ?: "综合首页",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FanqieColors.OnSurfaceVariant,)
                Spacer(Modifier.width(Space.xs))
                Icon(imageVector = Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = FanqieColors.OnSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
        if (pickerOpen) {
            EntryPicker(
                current = entryTab,
                onPick = { tab -> onEntryChange(tab)
                    pickerOpen = false
                },
                onDismiss = { pickerOpen = false },)
        }
    }
}
@Composable
private fun RowDivider() { Box(modifier = Modifier.fillMaxWidth().padding(start = 52.dp, end = Space.l).height(1.dp).background(FanqieColors.OutlineVariant)) }
@Composable private fun EntryPicker(current: FanqieTab?, onPick: (FanqieTab?) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_entry_title)) },
        text = {
            Column {
                val options: List<Pair<String, FanqieTab?>> = listOf("综合首页" to null) + ModulePlan.MODULES.map { stringResource(it.labelRes) to it as FanqieTab? }
                options.forEach { (label, tab) -> Row(
                        modifier = Modifier.fillMaxWidth().clickable { onPick(tab) }.padding(vertical = Space.m),
                        verticalAlignment = Alignment.CenterVertically,) {
                        Text(text = label, style = MaterialTheme.typography.bodyLarge, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                        if (tab == current) { Icon(imageVector = Icons.Rounded.Check, contentDescription = null, tint = FanqieColors.Primary) }
                    }
                }
            }
        },
        confirmButton = {},)
}
@Composable private fun ModuleSwitchRow(iconRes: Int, label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange).padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painter = painterResource(iconRes), contentDescription = null,
            tint = if (checked) FanqieColors.Primary else FanqieColors.OnSurfaceVariant, modifier = Modifier.size(Space.xl))
        Spacer(Modifier.width(Space.m))
        Text(text = label, style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
        PhoneToggle(checked = checked)
    }
}
@Composable private fun PhoneToggle(checked: Boolean) {
    val knobColor = if (checked) FanqieColors.OnPrimary else FanqieColors.OnSurfaceVariant
    val trackColor = if (checked) FanqieColors.Primary else FanqieColors.SurfaceHigh
    val ringColor = if (checked) Color.Transparent else FanqieColors.ToggleOffRing
    val progress by animateFloatAsState(targetValue = if (checked) 1f else 0f, animationSpec = tween(DesignTokens.Motion.MEDIUM_MS), label = "phoneToggleKnob")
    Box(
        modifier = Modifier.size(width = 48.dp, height = 28.dp).clip(RoundedCornerShape(14.dp)).background(trackColor).border(1.dp, ringColor, RoundedCornerShape(14.dp)).padding(4.dp),
        contentAlignment = Alignment.CenterStart) {
        Box(
            modifier = Modifier.size(20.dp).graphicsLayer { translationX = 20.dp.toPx() * progress }.clip(CircleShape).background(knobColor),)
    }
}
@Composable private fun AgreementRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(onClick = onClick).padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(R.string.settings_agreement_title), style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface)
            Spacer(Modifier.height(Space.xs))
            Text(text = stringResource(R.string.settings_agreement_subtitle), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
        }
        Spacer(Modifier.width(Space.s))
        Icon(imageVector = Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = FanqieColors.OnSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}
@Composable private fun CrowdReportRow(enabled: Boolean, onEnabledChange: (Boolean) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = 18.dp, bottom = 20.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = Space.xxxl).toggleable(value = enabled, role = Role.Switch, onValueChange = onEnabledChange),
            verticalAlignment = Alignment.CenterVertically,) {
            Text(
                text = stringResource(R.string.settings_crowd_title), style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface,
                modifier = Modifier.weight(1f))
            Spacer(Modifier.width(Space.m))
            PhoneToggle(checked = enabled)
        }
        Spacer(Modifier.height(10.dp))
        Text(text = stringResource(R.string.settings_crowd_subtitle), style = FanqieText.DetailCredits, color = FanqieColors.OnSurfaceVariant)
    }
}
