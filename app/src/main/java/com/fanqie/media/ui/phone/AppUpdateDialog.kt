package com.fanqie.media.ui.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.fanqie.media.BuildConfig
import com.fanqie.media.core.AppCacheStore
import com.fanqie.media.ui.theme.FanqieColors
import com.fanqie.media.ui.theme.Space
import com.fanqie.media.update.AppUpdateInfo
import com.fanqie.media.update.AppUpdateUiState

@Composable
fun AppUpdateDialog(
    state: AppUpdateUiState,
    onStartDownload: (AppUpdateInfo) -> Unit,
    onSwitchRoute: () -> Unit = {},
    onCancelDownload: () -> Unit,
    onInstall: (android.content.Context) -> Unit,
    onIgnore: (AppUpdateInfo) -> Unit,
    onDismiss: () -> Unit,
    onResumePermissionCheck: () -> Unit,
) {
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (state is AppUpdateUiState.ReadyToInstall) onResumePermissionCheck()
    }

    if (!state.isDialogVisible) return

    // Single persistent AlertDialog across Available / Downloading / ReadyToInstall / Error
    // so switching routes or transitioning to error never destroys/flashes the dialog window.
    AlertDialog(
        onDismissRequest = {
            when (state) {
                is AppUpdateUiState.Available -> if (!state.info.force) onDismiss()
                is AppUpdateUiState.ReadyToInstall -> if (!state.info.force) onDismiss()
                is AppUpdateUiState.Error -> onDismiss()
                else -> Unit
            }
        },
        containerColor = FanqieColors.SurfaceContainer,
        title = {
            when (state) {
                is AppUpdateUiState.Available -> {
                    val info = state.info
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Text(
                            text = "发现新版本 v${info.versionName}",
                            style = MaterialTheme.typography.titleLarge,
                            color = FanqieColors.OnSurface,
                        )
                        val meta = buildList {
                            add("当前 v${BuildConfig.VERSION_NAME}")
                            if (info.sizeBytes > 0L) add(AppCacheStore.formatBytes(info.sizeBytes))
                            add(info.source.label)
                        }.joinToString(" · ")
                        Text(text = meta, style = MaterialTheme.typography.labelMedium, color = FanqieColors.Primary)
                    }
                }

                is AppUpdateUiState.Downloading -> {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
                        Text("正在下载 v${state.info.versionName}", color = FanqieColors.OnSurface)
                        if (state.switchingRoute) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = FanqieColors.Primary,
                                )
                                val target = if (state.routeLabel.isNotBlank()) {
                                    "正在切换中…（${state.routeLabel} ${state.routeIndex + 1}/${state.totalRoutes}）"
                                } else {
                                    "正在切换中…"
                                }
                                Text(
                                    text = target,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = FanqieColors.Primary,
                                )
                            }
                        } else if (state.routeLabel.isNotBlank()) {
                            Text(
                                text = "当前线路：${state.routeLabel} (${state.routeIndex + 1}/${state.totalRoutes})",
                                style = MaterialTheme.typography.labelMedium,
                                color = FanqieColors.Primary,
                            )
                        }
                    }
                }

                is AppUpdateUiState.ReadyToInstall -> {
                    Text("新版本 v${state.info.versionName} 已就绪", color = FanqieColors.OnSurface)
                }

                is AppUpdateUiState.Error -> {
                    Text("更新下载失败", color = FanqieColors.OnSurface)
                }

                else -> Unit
            }
        },
        text = {
            when (state) {
                is AppUpdateUiState.Available -> {
                    val info = state.info
                    Column(
                        modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(Space.s),
                    ) {
                        Text(text = info.releaseNotes, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
                        if (info.force) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = FanqieColors.PrimaryContainer,
                                border = BorderStroke(1.dp, FanqieColors.Primary),
                            ) {
                                Text(
                                    text = "此版本包含重要修复，建议立即升级。",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = FanqieColors.Primary,
                                    modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s),
                                )
                            }
                        }
                    }
                }

                is AppUpdateUiState.Downloading -> {
                    val pct = state.progress
                    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
                        if (state.switchingRoute) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp),
                                color = FanqieColors.Primary,
                                trackColor = FanqieColors.SurfaceHigh,
                            )
                            Text(
                                text = "正在切换中，正在连接新加速线路…",
                                style = MaterialTheme.typography.bodySmall,
                                color = FanqieColors.OnSurfaceVariant,
                            )
                        } else if (pct != null) {
                            LinearProgressIndicator(
                                progress = { pct },
                                modifier = Modifier.fillMaxWidth().height(6.dp),
                                color = FanqieColors.Primary,
                                trackColor = FanqieColors.SurfaceHigh,
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "${AppCacheStore.formatBytes(state.downloadedBytes)} / ${AppCacheStore.formatBytes(state.totalBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FanqieColors.OnSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${(pct * 100f).toInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = FanqieColors.Primary,
                                )
                            }
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp),
                                color = FanqieColors.Primary,
                                trackColor = FanqieColors.SurfaceHigh,
                            )
                            Text(
                                text = "已下载 ${AppCacheStore.formatBytes(state.downloadedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = FanqieColors.OnSurfaceVariant,
                            )
                        }
                        if (state.switchNotice.isNotBlank()) {
                            Text(
                                text = state.switchNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = FanqieColors.Warning,
                            )
                        }
                    }
                }

                is AppUpdateUiState.ReadyToInstall -> {
                    Text(
                        text = if (state.needsInstallPermission) {
                            "安装包已下载并校验完成。首次覆盖安装需要在系统设置中开启「允许安装未知应用」，授权后返回再点立即安装即可。"
                        } else {
                            "安装包已下载并校验完成，点击立即安装即可覆盖升级，所有收藏与观看记录都会保留。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = FanqieColors.OnSurfaceVariant,
                    )
                }

                is AppUpdateUiState.Error -> {
                    Text(state.message, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
                }

                else -> Unit
            }
        },
        confirmButton = {
            when (state) {
                is AppUpdateUiState.Available -> {
                    Button(onClick = { onStartDownload(state.info) }, shape = RoundedCornerShape(50)) {
                        Text("立即更新")
                    }
                }

                is AppUpdateUiState.Downloading -> {
                    if (state.totalRoutes > 1) {
                        TextButton(onClick = onSwitchRoute) {
                            Text(
                                text = if (state.switchingRoute) "切换中…" else "切换加速线路",
                                color = FanqieColors.Primary,
                            )
                        }
                    }
                }

                is AppUpdateUiState.ReadyToInstall -> {
                    Button(onClick = { onInstall(context) }, shape = RoundedCornerShape(50)) {
                        Text(if (state.needsInstallPermission) "去授权安装" else "立即安装")
                    }
                }

                is AppUpdateUiState.Error -> {
                    val failedInfo = state.info
                    if (failedInfo != null) {
                        Button(onClick = { onStartDownload(failedInfo) }, shape = RoundedCornerShape(50)) {
                            Text("重试下载")
                        }
                    }
                }

                else -> Unit
            }
        },
        dismissButton = when (state) {
            is AppUpdateUiState.Available -> if (state.info.force) null else ({
                Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    TextButton(onClick = { onIgnore(state.info) }) {
                        Text("忽略此版", color = FanqieColors.OnSurfaceVariant)
                    }
                    TextButton(onClick = onDismiss) {
                        Text("稍后再说", color = FanqieColors.OnSurfaceVariant)
                    }
                }
            })

            is AppUpdateUiState.Downloading -> ({
                TextButton(onClick = onCancelDownload) {
                    Text("取消下载", color = FanqieColors.OnSurfaceVariant)
                }
            })

            is AppUpdateUiState.ReadyToInstall -> if (state.info.force) null else ({
                TextButton(onClick = onDismiss) {
                    Text("稍后安装", color = FanqieColors.OnSurfaceVariant)
                }
            })

            is AppUpdateUiState.Error -> ({
                TextButton(onClick = onDismiss) {
                    Text("关闭", color = FanqieColors.OnSurfaceVariant)
                }
            })

            else -> null
        },
    )
}
