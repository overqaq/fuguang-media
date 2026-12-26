package com.fanqie.media.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

/**
 * Verifies the OTA download route-switching state machine:
 *   1. Switching in progress: dialog stays continuously visible (`isDialogVisible == true`),
 *      NEVER flashes to `Idle` even when the cancelled old coroutine unwinds, and exposes
 *      `switchingRoute == true` ("正在切换中…").
 *   2. Switch success: once the new route connects & streams, `switchingRoute` flips to
 *      `false` and displays the new `routeLabel` & progress.
 *   3. Switch failure: if all routes fail, stays inside the dialog as `Error(info != null)`
 *      with `isDialogVisible == true`, never dismissing or flashing away.
 */
class AppUpdateRouteSwitchTest {

    private val sampleInfo = AppUpdateInfo(
        versionCode = 2,
        versionName = "0.0.2",
        downloadUrl = "https://github.com/overqaq/fuguang-media/releases/download/v0.0.2/fuguang-v0.0.2.apk",
        releaseNotes = "测试更新",
        sizeBytes = 20_000_000L,
        mirrors = listOf("https://mirror-a.example.com/", "https://mirror-b.example.com/"),
    )

    @Test
    fun switchRouteKeepsDialogMountedThroughSwitchingAndSuccess() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val stateFlow = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Available(sampleInfo))
        val history = Collections.synchronizedList(mutableListOf<AppUpdateUiState>())
        val collector = launch(Dispatchers.Unconfined) {
            stateFlow.collect { history += it }
        }

        val route0Started = CompletableDeferred<Unit>()
        val route1Connecting = CompletableDeferred<Unit>()
        val releaseRoute1Connect = CompletableDeferred<Unit>()
        val releaseRoute1Finish = CompletableDeferred<Unit>()
        val fakeApk = File.createTempFile("fuguang-test", ".apk").apply { deleteOnExit() }

        val controller = AppUpdateRouteController(
            scope = scope,
            stateFlow = stateFlow,
            routeDownloader = { _, route, onConnected, onProgress ->
                if (route.label == "GitHub 直连") {
                    onConnected(sampleInfo.sizeBytes)
                    onProgress(1_000_000L, sampleInfo.sizeBytes)
                    route0Started.complete(Unit)
                    // Hold route 0 open until cancelled by switchDownloadRoute()
                    CompletableDeferred<Unit>().await()
                    fakeApk
                } else {
                    route1Connecting.complete(Unit)
                    releaseRoute1Connect.await()
                    onConnected(sampleInfo.sizeBytes)
                    onProgress(2_500_000L, sampleInfo.sizeBytes)
                    releaseRoute1Finish.await()
                    fakeApk
                }
            },
            onDownloadSuccess = { info, file ->
                stateFlow.value = AppUpdateUiState.ReadyToInstall(info, file.absolutePath)
            },
        )

        // 1) Start download on route 0 (GitHub 直连 first)
        controller.startDownload(sampleInfo, startRouteIndex = 0)
        route0Started.await()
        val beforeSwitch = stateFlow.value as AppUpdateUiState.Downloading
        assertEquals("GitHub 直连", beforeSwitch.routeLabel)
        assertFalse(beforeSwitch.switchingRoute)

        // 2) Tap "切换加速线路" -> immediately enters switchingRoute=true without EVER emitting Idle
        controller.switchDownloadRoute()
        route1Connecting.await()
        // Give cancelled route 0 coroutine time to unwind with CancellationException
        delay(80L)

        val duringSwitch = stateFlow.value as? AppUpdateUiState.Downloading
        assertNotNull("切线中必须仍处于 Downloading 状态，不许消失", duringSwitch)
        assertTrue("切线中必须标记 switchingRoute=true 显示「正在切换中…」", duringSwitch!!.switchingRoute)
        assertEquals("专属加速 1", duringSwitch.routeLabel)
        assertEquals(1, duringSwitch.routeIndex)
        assertTrue("切线全过程弹窗绝不能消失", history.all { it.isDialogVisible })

        // 3) New route connects & delivers progress -> switchingRoute turns false, shows new route
        releaseRoute1Connect.complete(Unit)
        waitUntil {
            val s = stateFlow.value
            s is AppUpdateUiState.Downloading && !s.switchingRoute && s.downloadedBytes >= 2_500_000L
        }
        val afterConnect = stateFlow.value as AppUpdateUiState.Downloading
        assertFalse(afterConnect.switchingRoute)
        assertEquals("专属加速 1", afterConnect.routeLabel)
        assertEquals(2_500_000L, afterConnect.downloadedBytes)

        // 4) Download finishes -> ReadyToInstall, dialog STILL mounted continuously
        releaseRoute1Finish.complete(Unit)
        waitUntil { stateFlow.value is AppUpdateUiState.ReadyToInstall }
        assertTrue("从 Available -> 切线中 -> 新线路下载 -> ReadyToInstall 弹窗全程不销毁", history.all { it.isDialogVisible })

        collector.cancel()
        scope.cancel()
    }

    @Test
    fun switchRouteFailureStaysInsideDialogWithErrorReason() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val stateFlow = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Available(sampleInfo))
        val history = Collections.synchronizedList(mutableListOf<AppUpdateUiState>())
        val collector = launch(Dispatchers.Unconfined) {
            stateFlow.collect { history += it }
        }

        val route0Ready = CompletableDeferred<Unit>()
        val controller = AppUpdateRouteController(
            scope = scope,
            stateFlow = stateFlow,
            routeDownloader = { _, route, onConnected, _ ->
                if (route.label == "GitHub 直连" && !route0Ready.isCompleted) {
                    onConnected(sampleInfo.sizeBytes)
                    route0Ready.complete(Unit)
                    CompletableDeferred<Unit>().await()
                    error("unreachable")
                } else {
                    delay(20L)
                    error("${route.label}连接超时")
                }
            },
            onDownloadSuccess = { _, _ -> },
        )

        controller.startDownload(sampleInfo, startRouteIndex = 0)
        route0Ready.await()

        // Switch route when all subsequent routes fail -> must land on Error(info != null) without Idle flash
        controller.switchDownloadRoute()
        waitUntil { stateFlow.value is AppUpdateUiState.Error }

        val errState = stateFlow.value as AppUpdateUiState.Error
        assertNotNull("失败态必须保留 info，弹窗才能留在原位提示错误并支持重试", errState.info)
        assertTrue(errState.message.contains("连接超时"))
        assertTrue("失败后弹窗仍应保持可见", errState.isDialogVisible)
        assertTrue("切线→自动容灾→全部失败全程弹窗绝不消失", history.all { it.isDialogVisible })

        // Explicit user cancel DOES dismiss dialog to Idle
        controller.cancelDownload()
        assertEquals(AppUpdateUiState.Idle, stateFlow.value)
        assertFalse(stateFlow.value.isDialogVisible)

        collector.cancel()
        scope.cancel()
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out waiting for expected update state")
            }
            delay(15L)
        }
    }
}
