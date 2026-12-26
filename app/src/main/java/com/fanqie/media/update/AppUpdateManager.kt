package com.fanqie.media.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.fanqie.media.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AppUpdateManager(
    context: Context,
    private val scope: CoroutineScope,
    private val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val manifestUrlOverride: String = BuildConfig.UPDATE_MANIFEST_URL,
    private val sourcesBaseUrl: String = BuildConfig.SOURCES_BASE_URL,
    private val githubRepo: String = BuildConfig.UPDATE_GITHUB_REPO,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
    val state: StateFlow<AppUpdateUiState> = _state

    private var activeCheckJob: Job? = null
    private val activeDownloadCall = AtomicReference<Call?>(null)

    private val routeController: AppUpdateRouteController = AppUpdateRouteController(
        scope = scope,
        stateFlow = _state,
        routeDownloader = { info, route, onConnected, onProgress ->
            downloadSingleRoute(info, route, onConnected, onProgress)
        },
        onDownloadSuccess = { info, apkFile ->
            val needsPerm = needsUnknownSourcesPermission(appContext)
            _state.value = AppUpdateUiState.ReadyToInstall(
                info = info,
                filePath = apkFile.absolutePath,
                needsInstallPermission = needsPerm,
            )
            if (!needsPerm) {
                launchInstall(appContext, apkFile.absolutePath)
            }
        },
        onAbortActiveTransport = {
            activeDownloadCall.getAndSet(null)?.cancel()
        },
        onLog = { msg -> Log.i(TAG, msg) },
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val directDownloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(DirectRouteSpeedPolicy.DIRECT_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(DirectRouteSpeedPolicy.DIRECT_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun checkSilently() {
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (!AppUpdateThrottle.shouldAutoCheck(last, now)) return
        if (_state.value !is AppUpdateUiState.Idle) return
        activeCheckJob?.cancel()
        activeCheckJob = scope.launch {
            val outcome = fetchLatestUpdate()
            prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
            val candidate = outcome.info ?: return@launch
            if (!AppUpdateParser.isNewer(candidate, currentVersionCode, currentVersionName)) return@launch
            val ignoredCode = prefs.getInt(KEY_IGNORED_CODE, 0)
            val ignoredName = prefs.getString(KEY_IGNORED_NAME, "").orEmpty()
            if (AppUpdateThrottle.shouldSuppressPrompt(candidate, ignoredCode, ignoredName)) return@launch
            Log.i(TAG, "UPDATE_AVAILABLE source=${candidate.source} remote=${candidate.versionName}(${candidate.versionCode})")
            _state.value = AppUpdateUiState.Available(candidate)
        }
    }

    fun checkManually() {
        if (_state.value is AppUpdateUiState.Downloading) return
        activeCheckJob?.cancel()
        _state.value = AppUpdateUiState.Checking
        activeCheckJob = scope.launch {
            val outcome = fetchLatestUpdate()
            val now = System.currentTimeMillis()
            prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()
            when {
                outcome.info != null && AppUpdateParser.isNewer(outcome.info, currentVersionCode, currentVersionName) -> {
                    Log.i(TAG, "UPDATE_MANUAL_FOUND source=${outcome.info.source} version=${outcome.info.versionName}")
                    _state.value = AppUpdateUiState.Available(outcome.info)
                }
                outcome.info != null || outcome.hadSuccessfulSource -> {
                    _state.value = AppUpdateUiState.UpToDate(now)
                }
                else -> {
                    _state.value = AppUpdateUiState.Error(outcome.errorMessage ?: "无法连接更新服务器，请稍后再试")
                }
            }
        }
    }

    fun startDownload(info: AppUpdateInfo, startRouteIndex: Int = 0) {
        activeCheckJob?.cancel()
        routeController.startDownload(info, startRouteIndex = startRouteIndex, isSwitching = false)
    }

    /** Manually switches to the next accelerator mirror route during an active download. */
    fun switchDownloadRoute() {
        routeController.switchDownloadRoute()
    }

    fun cancelDownload() {
        activeCheckJob?.cancel()
        routeController.cancelDownload()
    }

    fun ignoreVersion(info: AppUpdateInfo) {
        if (info.force) return
        prefs.edit()
            .putInt(KEY_IGNORED_CODE, info.versionCode)
            .putString(KEY_IGNORED_NAME, info.versionName)
            .apply()
        _state.value = AppUpdateUiState.Idle
    }

    fun dismiss() {
        val current = _state.value
        if (current is AppUpdateUiState.Available && current.info.force) return
        if (current is AppUpdateUiState.Downloading) return
        _state.value = AppUpdateUiState.Idle
    }

    fun triggerInstall(context: Context): Boolean {
        val current = _state.value as? AppUpdateUiState.ReadyToInstall ?: return false
        val started = launchInstall(context, current.filePath)
        _state.value = current.copy(needsInstallPermission = !started)
        return started
    }

    fun refreshInstallPermissionState() {
        val current = _state.value as? AppUpdateUiState.ReadyToInstall ?: return
        _state.value = current.copy(needsInstallPermission = needsUnknownSourcesPermission(appContext))
    }

    private data class FetchOutcome(
        val info: AppUpdateInfo? = null,
        val hadSuccessfulSource: Boolean = false,
        val errorMessage: String? = null,
    )

    private suspend fun fetchLatestUpdate(): FetchOutcome = withContext(Dispatchers.IO) {
        var lastError: String? = null
        var hadSuccess = false
        var serverMirrors: List<String> = emptyList()

        // 1) Self-hosted tiny manifest (<1KB) first: gives latest version, SHA-256, and live dynamic GitHub mirrors.
        val debugOverride = if (BuildConfig.DEBUG) {
            runCatching { Settings.Global.getString(appContext.contentResolver, DEBUG_MANIFEST_URL_KEY) }
                .getOrNull()?.trim().orEmpty()
        } else {
            ""
        }
        val effectiveOverride = debugOverride.ifEmpty { manifestUrlOverride }
        val serverUrl = AppUpdateParser.resolveManifestUrl(effectiveOverride, sourcesBaseUrl)
        if (serverUrl.isNotEmpty()) {
            val serverBody = runCatching { fetchText(serverUrl, githubApi = false) }
            serverBody.onSuccess { body ->
                val parsed = AppUpdateParser.parseServerManifest(body, sourcesBaseUrl)
                if (parsed != null) {
                    hadSuccess = true
                    serverMirrors = parsed.mirrors
                    if (AppUpdateParser.isNewer(parsed, currentVersionCode, currentVersionName)) {
                        return@withContext FetchOutcome(info = parsed, hadSuccessfulSource = true)
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                lastError = "更新服务器暂不可达（${err.message ?: "网络异常"}）"
                Log.w(TAG, "UPDATE_SERVER_FAIL url=$serverUrl err=${err.message}")
            }
        }

        // 2) GitHub Releases fallback (direct API).
        val ghUrl = AppUpdateParser.githubLatestReleaseUrl(githubRepo)
        if (ghUrl.isNotEmpty()) {
            val ghBody = runCatching { fetchText(ghUrl, githubApi = true) }
            ghBody.onSuccess { body ->
                val parsed = AppUpdateParser.parseGithubRelease(body)
                if (parsed != null) {
                    hadSuccess = true
                    val merged = if (serverMirrors.isNotEmpty()) parsed.copy(mirrors = serverMirrors) else parsed
                    return@withContext FetchOutcome(info = merged, hadSuccessfulSource = true)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (lastError == null) lastError = "GitHub 更新源连接失败"
                Log.w(TAG, "UPDATE_GITHUB_FAIL url=$ghUrl err=${err.message}")
            }
        }

        if (hadSuccess) FetchOutcome(hadSuccessfulSource = true)
        else FetchOutcome(errorMessage = lastError ?: "尚未配置更新源地址")
    }

    private fun fetchText(url: String, githubApi: Boolean): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "Fuguang/$currentVersionName")
        if (githubApi) {
            builder.header("Accept", "application/vnd.github+json")
        }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private suspend fun downloadSingleRoute(
        info: AppUpdateInfo,
        route: UpdateDownloadRoute,
        onConnected: (totalBytes: Long) -> Unit,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(appContext.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val safeVersion = info.versionName.replace(Regex("[^0-9A-Za-z._-]"), "_")
        val partFile = File(dir, "fuguang-$safeVersion.apk.part")
        val finalFile = File(dir, "fuguang-$safeVersion.apk")

        val request = Request.Builder()
            .url(route.url)
            .header("User-Agent", "Fuguang/$currentVersionName")
            .build()

        val activeClient = if (route.isDirect) directDownloadClient else downloadClient
        val call = activeClient.newCall(request)
        activeDownloadCall.set(call)
        val startedAt = System.currentTimeMillis()
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) error("${route.label}返回 HTTP ${resp.code}")
                val body = resp.body ?: error("${route.label}响应为空")
                val total = body.contentLength().takeIf { it > 0L } ?: info.sizeBytes
                onConnected(total)
                val digest = if (info.sha256.isNotBlank()) MessageDigest.getInstance("SHA-256") else null
                var downloaded = 0L
                var lastEmitAt = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (!isActive || call.isCanceled()) {
                                runCatching { partFile.delete() }
                                throw CancellationException("download cancelled")
                            }
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest?.update(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (route.isDirect && DirectRouteSpeedPolicy.isDirectStalled(now - startedAt, downloaded, total)) {
                                runCatching { partFile.delete() }
                                error("${route.label}速度过慢，正在切换加速线路")
                            }
                            if (now - lastEmitAt >= PROGRESS_THROTTLE_MS || (total > 0L && downloaded >= total)) {
                                lastEmitAt = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }

                if (downloaded < MIN_VALID_APK_BYTES) {
                    runCatching { partFile.delete() }
                    error("${route.label}下载文件不完整")
                }

                if (digest != null) {
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actual.equals(info.sha256, ignoreCase = true)) {
                        runCatching { partFile.delete() }
                        error("${route.label}安装包 SHA-256 校验未通过")
                    }
                }
            }
        } finally {
            activeDownloadCall.compareAndSet(call, null)
        }

        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
        finalFile
    }

    companion object {
        private const val TAG = "FanqieUpdate"
        private const val PREFS_NAME = "fanqie_app_update"
        private const val DEBUG_MANIFEST_URL_KEY = "fanqie_debug_update_url"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_IGNORED_CODE = "ignored_version_code"
        private const val KEY_IGNORED_NAME = "ignored_version_name"
        private const val PROGRESS_THROTTLE_MS = 120L
        private const val MIN_VALID_APK_BYTES = 100_000L

        fun needsUnknownSourcesPermission(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
            return !context.packageManager.canRequestPackageInstalls()
        }

        fun launchInstall(context: Context, filePath: String): Boolean {
            val file = File(filePath)
            if (!file.exists()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(permIntent) }
                return false
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching { context.startActivity(intent); true }.getOrDefault(false)
        }
    }
}
