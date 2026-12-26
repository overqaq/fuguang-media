package com.fanqie.media.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin state machine managing OTA download & accelerator route switching.
 *
 * Key invariant:
 *   During route switching (manual switch or automatic failover), the state NEVER
 *   reverts to [AppUpdateUiState.Idle]. Each download session carries a monotonic
 *   session ID so a cancelled previous route coroutine unwinding with
 *   [CancellationException] cannot clear or overwrite the newly started route state.
 */
class AppUpdateRouteController(
    private val scope: CoroutineScope,
    private val stateFlow: MutableStateFlow<AppUpdateUiState>,
    private val routeDownloader: suspend (
        info: AppUpdateInfo,
        route: UpdateDownloadRoute,
        onConnected: (totalBytes: Long) -> Unit,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) -> File,
    private val onDownloadSuccess: (info: AppUpdateInfo, apkFile: File) -> Unit,
    private val onAbortActiveTransport: () -> Unit = {},
    private val onLog: (String) -> Unit = {},
) {
    private val sessionSeq = AtomicLong(0L)
    private var activeJob: Job? = null
    private var activeDownloadInfo: AppUpdateInfo? = null

    fun currentSessionId(): Long = sessionSeq.get()

    fun startDownload(
        info: AppUpdateInfo,
        startRouteIndex: Int = 0,
        isSwitching: Boolean = false,
    ) {
        val routes = GithubMirrorPool.buildDownloadRoutes(info.downloadUrl, info.mirrors)
        if (routes.isEmpty()) {
            invalidateSession()
            stateFlow.value = AppUpdateUiState.Error("更新下载地址无效", info)
            return
        }
        val normalizedStart = ((startRouteIndex % routes.size) + routes.size) % routes.size
        activeDownloadInfo = info

        // Bump session ID and update UI state BEFORE cancelling the previous job
        // so the dialog remains continuously mounted with zero Idle flash.
        val sessionId = sessionSeq.incrementAndGet()
        val prevJob = activeJob
        stateFlow.value = AppUpdateUiState.Downloading(
            info = info,
            downloadedBytes = 0L,
            totalBytes = info.sizeBytes,
            routeLabel = routes[normalizedStart].label,
            routeIndex = normalizedStart,
            totalRoutes = routes.size,
            switchingRoute = isSwitching,
            switchNotice = "",
        )
        onAbortActiveTransport()
        prevJob?.cancel()

        activeJob = scope.launch {
            val result = runCatching {
                downloadWithFailover(
                    sessionId = sessionId,
                    info = info,
                    routes = routes,
                    startIndex = normalizedStart,
                    initialSwitching = isSwitching,
                )
            }
            if (sessionSeq.get() != sessionId) {
                // Superseded by a route switch or explicit cancel; never touch UI state.
                return@launch
            }
            result.onSuccess { apkFile ->
                onDownloadSuccess(info, apkFile)
            }.onFailure { err ->
                if (err is CancellationException) {
                    // Only clear if we are STILL the active session (not superseded).
                    return@onFailure
                }
                onLog("UPDATE_DOWNLOAD_FAIL err=${err.message}")
                stateFlow.value = AppUpdateUiState.Error(
                    message = err.message ?: "所有下载线路均失败，请稍后重试",
                    info = info,
                )
            }
        }
    }

    fun switchDownloadRoute() {
        val current = stateFlow.value as? AppUpdateUiState.Downloading ?: return
        if (current.totalRoutes <= 1) return
        val info = activeDownloadInfo ?: current.info
        val nextIndex = (current.routeIndex + 1) % current.totalRoutes
        onLog("UPDATE_SWITCH_ROUTE from=${current.routeIndex} to=$nextIndex total=${current.totalRoutes}")
        startDownload(info, startRouteIndex = nextIndex, isSwitching = true)
    }

    fun cancelDownload() {
        invalidateSession()
        activeDownloadInfo = null
        stateFlow.value = AppUpdateUiState.Idle
    }

    fun invalidateSession() {
        sessionSeq.incrementAndGet()
        onAbortActiveTransport()
        activeJob?.cancel()
        activeJob = null
    }

    private suspend fun downloadWithFailover(
        sessionId: Long,
        info: AppUpdateInfo,
        routes: List<UpdateDownloadRoute>,
        startIndex: Int,
        initialSwitching: Boolean,
    ): File {
        var lastError: Throwable? = null
        var switchNotice = ""
        for (offset in routes.indices) {
            if (!scope.isActive || sessionSeq.get() != sessionId) {
                throw CancellationException("download session superseded")
            }
            val idx = (startIndex + offset) % routes.size
            val route = routes[idx]
            val switchingNow = initialSwitching || offset > 0
            emitIfCurrent(
                sessionId,
                AppUpdateUiState.Downloading(
                    info = info,
                    downloadedBytes = 0L,
                    totalBytes = info.sizeBytes,
                    routeLabel = route.label,
                    routeIndex = idx,
                    totalRoutes = routes.size,
                    switchingRoute = switchingNow,
                    switchNotice = switchNotice,
                ),
            )
            onLog("UPDATE_DOWNLOAD_TRY route=${route.label} idx=$idx/${routes.size} url=${route.url}")
            val attempt = runCatching {
                routeDownloader(
                    info,
                    route,
                    { totalBytes ->
                        emitIfCurrent(
                            sessionId,
                            AppUpdateUiState.Downloading(
                                info = info,
                                downloadedBytes = 0L,
                                totalBytes = totalBytes,
                                routeLabel = route.label,
                                routeIndex = idx,
                                totalRoutes = routes.size,
                                switchingRoute = false,
                                switchNotice = "",
                            ),
                        )
                    },
                    { downloadedBytes, totalBytes ->
                        emitIfCurrent(
                            sessionId,
                            AppUpdateUiState.Downloading(
                                info = info,
                                downloadedBytes = downloadedBytes,
                                totalBytes = totalBytes,
                                routeLabel = route.label,
                                routeIndex = idx,
                                totalRoutes = routes.size,
                                switchingRoute = false,
                                switchNotice = "",
                            ),
                        )
                    },
                )
            }
            if (attempt.isSuccess) return attempt.getOrThrow()
            val err = attempt.exceptionOrNull()
            if (err is CancellationException || sessionSeq.get() != sessionId) {
                throw (err as? CancellationException ?: CancellationException("download session superseded"))
            }
            lastError = err
            val reason = err?.message?.takeIf { it.isNotBlank() } ?: "连接失败"
            switchNotice = "${route.label}不可用（$reason），正在切换下一线路…"
            onLog("UPDATE_ROUTE_FAIL route=${route.label} err=$reason")
        }
        throw IllegalStateException(lastError?.message ?: "所有加速线路均下载失败，请稍后重试")
    }

    private fun emitIfCurrent(sessionId: Long, next: AppUpdateUiState) {
        if (sessionSeq.get() == sessionId) {
            stateFlow.value = next
        }
    }
}
