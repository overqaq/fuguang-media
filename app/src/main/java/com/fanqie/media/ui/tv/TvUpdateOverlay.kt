package com.fanqie.media.ui.tv

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.fanqie.media.BuildConfig
import com.fanqie.media.core.AppCacheStore
import com.fanqie.media.ui.theme.*
import com.fanqie.media.update.AppUpdateInfo
import com.fanqie.media.update.AppUpdateUiState

@Composable
fun TvUpdateOverlay(
    state: AppUpdateUiState,
    maxWidth: androidx.compose.ui.unit.Dp,
    onStartDownload: (AppUpdateInfo) -> Unit,
    onSwitchRoute: () -> Unit = {},
    onCancelDownload: () -> Unit,
    onInstall: (Context) -> Unit,
    onIgnore: (AppUpdateInfo) -> Unit,
    onDismiss: () -> Unit,
    onResumePermissionCheck: () -> Unit,
) {
    if (!state.isDialogVisible) return

    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (state is AppUpdateUiState.ReadyToInstall) onResumePermissionCheck()
    }

    val buttonLabels = when (state) {
        is AppUpdateUiState.Available -> if (state.info.force) listOf("立即更新") else listOf("立即更新", "稍后再说", "忽略此版")
        is AppUpdateUiState.Downloading -> if (state.totalRoutes > 1) {
            listOf(if (state.switchingRoute) "切换中…" else "切换加速线路", "取消下载")
        } else {
            listOf("取消下载")
        }
        is AppUpdateUiState.ReadyToInstall -> {
            val primary = if (state.needsInstallPermission) "去授权安装" else "立即安装"
            if (state.info.force) listOf(primary) else listOf(primary, "稍后安装")
        }
        is AppUpdateUiState.Error -> listOf("重试下载", "关闭")
        else -> emptyList()
    }

    var cursor by remember(state::class, buttonLabels.size) { mutableIntStateOf(0) }
    val requester = remember { FocusRequester() }
    LaunchedEffect(state::class) { runCatching { requester.requestFocus() } }

    fun confirmAction() {
        when (state) {
            is AppUpdateUiState.Available -> when (cursor) {
                0 -> onStartDownload(state.info)
                1 -> onDismiss()
                else -> onIgnore(state.info)
            }
            is AppUpdateUiState.Downloading -> {
                if (state.totalRoutes > 1 && cursor == 0) onSwitchRoute() else onCancelDownload()
            }
            is AppUpdateUiState.ReadyToInstall -> when (cursor) {
                0 -> onInstall(context)
                else -> onDismiss()
            }
            is AppUpdateUiState.Error -> when (cursor) {
                0 -> state.info?.let(onStartDownload)
                else -> onDismiss()
            }
            else -> Unit
        }
    }

    fun handleBack() {
        when (state) {
            is AppUpdateUiState.Available -> if (!state.info.force) onDismiss()
            is AppUpdateUiState.Downloading -> onCancelDownload()
            is AppUpdateUiState.ReadyToInstall -> if (!state.info.force) onDismiss()
            is AppUpdateUiState.Error -> onDismiss()
            else -> Unit
        }
    }

    BackHandler { handleBack() }

    Box(
        modifier = Modifier.fillMaxSize().background(TvPalette.PlayerDrawerScrim)
            .focusRequester(requester).focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (tvKeyActionOf(event.key)) {
                    TvKeyAction.DpadLeft -> {
                        if (buttonLabels.isNotEmpty()) cursor = (cursor - 1).coerceAtLeast(0)
                        true
                    }
                    TvKeyAction.DpadRight -> {
                        if (buttonLabels.isNotEmpty()) cursor = (cursor + 1).coerceAtMost(buttonLabels.lastIndex)
                        true
                    }
                    TvKeyAction.Confirm -> { confirmAction(); true }
                    TvKeyAction.Back -> { handleBack(); true }
                    else -> true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = maxWidth).clip(TvShapes.Panel)
                .background(TvPalette.CinemaGlass)
                .border(TvDimens.ToggleStrokeWidth, TvPalette.CinemaGlassBorder, TvShapes.Panel)
                .padding(TvDimens.SpaceXl),
        ) {
            when (state) {
                is AppUpdateUiState.Available -> {
                    val info = state.info
                    Text(text = "发现新版本 v${info.versionName}", style = TvType.PageTitle, color = TvPalette.OnSurface)
                    Spacer(Modifier.height(TvDimens.SpaceXs))
                    val meta = buildList {
                        add("当前 v${BuildConfig.VERSION_NAME}")
                        if (info.sizeBytes > 0L) add(AppCacheStore.formatBytes(info.sizeBytes))
                        add(info.source.label)
                    }.joinToString(" · ")
                    Text(text = meta, style = TvType.Aux, color = TvPalette.Primary)
                    Spacer(Modifier.height(TvDimens.SpaceM))
                    Text(
                        text = info.releaseNotes,
                        style = TvType.Body,
                        color = TvPalette.OnSurfaceVariant,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                is AppUpdateUiState.Downloading -> {
                    val pct = state.progress
                    Text(text = "正在下载新版本 v${state.info.versionName}", style = TvType.PageTitle, color = TvPalette.OnSurface)
                    if (state.switchingRoute) {
                        Spacer(Modifier.height(TvDimens.SpaceXs))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceS),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(TvDimens.ButtonIconSize),
                                strokeWidth = TvDimens.FocusStrokeB1,
                                color = TvPalette.Primary,
                            )
                            val target = if (state.routeLabel.isNotBlank()) {
                                "正在切换中…（${state.routeLabel} ${state.routeIndex + 1}/${state.totalRoutes}）"
                            } else {
                                "正在切换中…"
                            }
                            Text(text = target, style = TvType.Aux, color = TvPalette.Primary)
                        }
                    } else if (state.routeLabel.isNotBlank()) {
                        Spacer(Modifier.height(TvDimens.SpaceXs))
                        Text(
                            text = "当前线路：${state.routeLabel} (${state.routeIndex + 1}/${state.totalRoutes})",
                            style = TvType.Aux,
                            color = TvPalette.Primary,
                        )
                    }
                    Spacer(Modifier.height(TvDimens.SpaceL))
                    if (state.switchingRoute) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(TvDimens.SpaceS).clip(TvShapes.Pill),
                            color = TvPalette.Primary,
                            trackColor = TvPalette.Surface3,
                        )
                        Spacer(Modifier.height(TvDimens.SpaceM))
                        Text(text = "正在切换中，正在连接新加速线路…", style = TvType.Label, color = TvPalette.OnSurfaceVariant)
                    } else {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(TvDimens.SpaceS).clip(TvShapes.Pill).background(TvPalette.Surface3),
                        ) {
                            Box(
                                modifier = Modifier.fillMaxHeight().fillMaxWidth(pct ?: 0.35f).clip(TvShapes.Pill).background(TvPalette.Primary),
                            )
                        }
                        Spacer(Modifier.height(TvDimens.SpaceM))
                        val statusText = if (pct != null) {
                            "${(pct * 100f).toInt()}%  ·  ${AppCacheStore.formatBytes(state.downloadedBytes)} / ${AppCacheStore.formatBytes(state.totalBytes)}"
                        } else {
                            "已下载 ${AppCacheStore.formatBytes(state.downloadedBytes)}"
                        }
                        Text(text = statusText, style = TvType.Label, color = TvPalette.Primary)
                    }
                    if (state.switchNotice.isNotBlank()) {
                        Spacer(Modifier.height(TvDimens.SpaceS))
                        Text(text = state.switchNotice, style = TvType.Aux, color = TvPalette.Warning)
                    }
                }
                is AppUpdateUiState.ReadyToInstall -> {
                    Text(text = "新版本 v${state.info.versionName} 已下载完成", style = TvType.PageTitle, color = TvPalette.OnSurface)
                    Spacer(Modifier.height(TvDimens.SpaceM))
                    Text(
                        text = if (state.needsInstallPermission) {
                            "首次升级需在系统设置中开启「允许安装未知应用」，开启后按返回键回到此处即可点击立即安装。"
                        } else {
                            "安装包已校验通过，按 OK 键立即调起系统覆盖安装，收藏与观看历史不会丢失。"
                        },
                        style = TvType.Body,
                        color = TvPalette.OnSurfaceVariant,
                    )
                }
                is AppUpdateUiState.Error -> {
                    Text(text = "更新下载失败", style = TvType.PageTitle, color = TvPalette.OnSurface)
                    Spacer(Modifier.height(TvDimens.SpaceM))
                    Text(text = state.message, style = TvType.Body, color = TvPalette.Warning)
                }
                else -> Unit
            }
            Spacer(Modifier.height(TvDimens.SpaceXl))
            Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.SpaceM)) {
                buttonLabels.forEachIndexed { idx, label ->
                    val focused = idx == cursor
                    Box(
                        modifier = Modifier.weight(1f).height(TvDimens.ControlHeight)
                            .tvFocusRing(focused)
                            .clip(TvShapes.Control)
                            .background(if (focused) TvPalette.Primary else TvPalette.Surface2),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = TvType.Label,
                            color = if (focused) TvPalette.OnPrimary else TvPalette.OnSurface,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
