package com.fanqie.media.update

import org.json.JSONObject
import java.util.Locale

enum class UpdateSource(val label: String) {
    SERVER("官方更新源"),
    GITHUB("GitHub Releases"),
}

data class UpdateDownloadRoute(
    val label: String,
    val url: String,
    val isDirect: Boolean = false,
)

object DirectRouteSpeedPolicy {
    /** Fast-fail budgets for the direct-first GitHub attempt before falling back to accelerator mirrors. */
    const val DIRECT_CONNECT_TIMEOUT_SEC: Long = 8L
    const val DIRECT_READ_TIMEOUT_SEC: Long = 9L
    const val DIRECT_STALL_WINDOW_MS: Long = 9_000L
    const val DIRECT_MIN_BYTES_IN_WINDOW: Long = 64L * 1024L

    fun isDirectStalled(elapsedMs: Long, downloadedBytes: Long, totalBytes: Long): Boolean {
        if (elapsedMs < DIRECT_STALL_WINDOW_MS) return false
        if (totalBytes > 0L && downloadedBytes >= totalBytes) return false
        return downloadedBytes < DIRECT_MIN_BYTES_IN_WINDOW
    }
}

data class AppUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    val releaseNotes: String,
    val sha256: String = "",
    val sizeBytes: Long = 0L,
    val force: Boolean = false,
    val publishedAt: String = "",
    val source: UpdateSource = UpdateSource.SERVER,
    val mirrors: List<String> = emptyList(),
)

sealed interface AppUpdateUiState {
    /** Whether the modal update dialog/overlay should remain mounted on screen. */
    val isDialogVisible: Boolean
        get() = when (this) {
            is Available,
            is Downloading,
            is ReadyToInstall -> true
            is Error -> info != null
            Idle, Checking, is UpToDate -> false
        }

    data object Idle : AppUpdateUiState
    data object Checking : AppUpdateUiState
    data class UpToDate(val checkedAtMs: Long) : AppUpdateUiState
    data class Available(val info: AppUpdateInfo) : AppUpdateUiState
    data class Downloading(
        val info: AppUpdateInfo,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val routeLabel: String = "",
        val routeIndex: Int = 0,
        val totalRoutes: Int = 1,
        val switchingRoute: Boolean = false,
        val switchNotice: String = "",
    ) : AppUpdateUiState {
        val progress: Float?
            get() = if (!switchingRoute && totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class ReadyToInstall(
        val info: AppUpdateInfo,
        val filePath: String,
        val needsInstallPermission: Boolean = false,
    ) : AppUpdateUiState

    data class Error(
        val message: String,
        val info: AppUpdateInfo? = null,
    ) : AppUpdateUiState
}

object GithubMirrorPool {
    /** Built-in China-friendly GitHub release download accelerator prefixes (fallback when server mirrors list is empty). */
    val DEFAULT_MIRRORS: List<String> = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
    )

    fun isGithubAssetUrl(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("https://github.com/") ||
            lower.startsWith("http://github.com/") ||
            lower.startsWith("https://objects.githubusercontent.com/") ||
            lower.startsWith("https://release-assets.githubusercontent.com/") ||
            lower.startsWith("https://raw.githubusercontent.com/")
    }

    fun applyMirrorPrefix(mirrorPrefix: String, targetUrl: String): String {
        val raw = mirrorPrefix.trim()
        if (raw.isEmpty()) return ""
        if (raw.contains("{url}")) return raw.replace("{url}", targetUrl)
        val normalized = if (raw.endsWith("/")) raw else "$raw/"
        return "$normalized$targetUrl"
    }

    /**
     * Builds ordered download routes for an APK URL.
     * For GitHub URLs: direct GitHub first (Fastly CDN edge nodes are often fastest) ->
     * dynamic mirrors (from VPS update.json) -> built-in mirror pool as fallback.
     * For non-GitHub URLs (e.g. direct CDN/VPS): uses the direct URL without wrapping GitHub mirrors.
     */
    fun buildDownloadRoutes(
        downloadUrl: String,
        dynamicMirrors: List<String> = emptyList(),
        builtInMirrors: List<String> = DEFAULT_MIRRORS,
    ): List<UpdateDownloadRoute> {
        val target = downloadUrl.trim()
        if (target.isEmpty()) return emptyList()
        if (!isGithubAssetUrl(target)) {
            return listOf(UpdateDownloadRoute(label = "直连线路", url = target, isDirect = true))
        }
        val seenUrls = LinkedHashSet<String>()
        val routes = mutableListOf<UpdateDownloadRoute>()

        if (seenUrls.add(target)) {
            routes += UpdateDownloadRoute(label = "GitHub 直连", url = target, isDirect = true)
        }
        var customIdx = 0
        for (mirror in dynamicMirrors) {
            val wrapped = applyMirrorPrefix(mirror, target)
            if (wrapped.isNotEmpty() && seenUrls.add(wrapped)) {
                customIdx++
                routes += UpdateDownloadRoute(label = "专属加速 $customIdx", url = wrapped, isDirect = false)
            }
        }
        var poolIdx = 0
        for (mirror in builtInMirrors) {
            val wrapped = applyMirrorPrefix(mirror, target)
            if (wrapped.isNotEmpty() && seenUrls.add(wrapped)) {
                poolIdx++
                routes += UpdateDownloadRoute(label = "加速线路 $poolIdx", url = wrapped, isDirect = false)
            }
        }
        return routes
    }
}

object AppUpdateThrottle {
    const val AUTO_CHECK_INTERVAL_MS: Long = 12L * 60L * 60L * 1_000L

    fun shouldAutoCheck(lastCheckedMs: Long, nowMs: Long): Boolean {
        if (lastCheckedMs <= 0L) return true
        val elapsed = nowMs - lastCheckedMs
        return elapsed < 0L || elapsed >= AUTO_CHECK_INTERVAL_MS
    }

    fun shouldSuppressPrompt(
        info: AppUpdateInfo,
        ignoredVersionCode: Int,
        ignoredVersionName: String,
    ): Boolean {
        if (info.force) return false
        if (info.versionCode > 0 && ignoredVersionCode > 0 && info.versionCode == ignoredVersionCode) return true
        if (ignoredVersionName.isNotBlank() && info.versionName.equals(ignoredVersionName, ignoreCase = true)) return true
        return false
    }
}

object AppUpdateParser {
    const val DEFAULT_MANIFEST_PATH = "/v1/app/update.json"

    fun resolveManifestUrl(overrideUrl: String, sourcesBaseUrl: String): String {
        val custom = overrideUrl.trim()
        if (custom.isNotEmpty()) return custom
        val base = sourcesBaseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return ""
        return "$base$DEFAULT_MANIFEST_PATH"
    }

    fun githubLatestReleaseUrl(repo: String): String {
        val normalized = repo.trim().removePrefix("https://github.com/").removePrefix("http://github.com/").trim('/')
        if (!normalized.contains('/')) return ""
        return "https://api.github.com/repos/$normalized/releases/latest"
    }

    fun parseServerManifest(json: String, baseUrl: String = ""): AppUpdateInfo? = runCatching {
        val obj = JSONObject(json)
        val versionCode = obj.optInt("versionCode", obj.optInt("version_code", 0))
        val versionName = obj.optString("versionName", obj.optString("version_name", "")).trim().removePrefix("v").removePrefix("V")
        val rawUrl = obj.optString("downloadUrl", obj.optString("download_url", obj.optString("apkUrl", ""))).trim()
        val downloadUrl = resolveDownloadUrl(rawUrl, baseUrl)
        if (downloadUrl.isEmpty() || (versionCode <= 0 && versionName.isEmpty())) return null
        val notes = obj.optString("releaseNotes", obj.optString("release_notes", obj.optString("notes", ""))).trim()
        val sha256 = obj.optString("sha256", "").trim().lowercase(Locale.ROOT)
        val sizeBytes = obj.optLong("sizeBytes", obj.optLong("size_bytes", 0L)).coerceAtLeast(0L)
        val force = obj.optBoolean("force", obj.optBoolean("mandatory", false))
        val publishedAt = obj.optString("publishedAt", obj.optString("published_at", "")).trim()
        val mirrors = buildList {
            val arr = obj.optJSONArray("mirrors")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val m = arr.optString(i, "").trim()
                    if (m.startsWith("http://", ignoreCase = true) || m.startsWith("https://", ignoreCase = true)) {
                        add(m)
                    }
                }
            }
        }
        AppUpdateInfo(
            versionCode = versionCode,
            versionName = versionName.ifEmpty { versionCode.toString() },
            downloadUrl = downloadUrl,
            releaseNotes = notes.ifEmpty { "优化播放与使用体验，建议升级至最新版本。" },
            sha256 = sha256,
            sizeBytes = sizeBytes,
            force = force,
            publishedAt = publishedAt,
            source = if (GithubMirrorPool.isGithubAssetUrl(downloadUrl)) UpdateSource.GITHUB else UpdateSource.SERVER,
            mirrors = mirrors,
        )
    }.getOrNull()

    fun parseGithubRelease(json: String): AppUpdateInfo? = runCatching {
        val obj = JSONObject(json)
        if (obj.optBoolean("draft", false)) return null
        val tag = obj.optString("tag_name", "").trim()
        if (tag.isEmpty()) return null
        val cleanTag = tag.removePrefix("v").removePrefix("V")
        val plusParts = cleanTag.split('+', limit = 2)
        val versionName = plusParts[0].trim()
        val versionCode = plusParts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        val assets = obj.optJSONArray("assets") ?: return null
        var bestUrl = ""
        var bestSize = 0L
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").lowercase(Locale.ROOT)
            val url = asset.optString("browser_download_url", "").trim()
            if (!name.endsWith(".apk") || url.isEmpty()) continue
            val size = asset.optLong("size", 0L).coerceAtLeast(0L)
            if (bestUrl.isEmpty() || ("release" in name && "debug" !in name)) {
                bestUrl = url
                bestSize = size
            }
        }
        if (bestUrl.isEmpty()) return null
        val body = obj.optString("body", "").trim()
        val shaMatch = Regex("""(?i)sha256\s*[:=]\s*([0-9a-f]{64})""").find(body)
        val sha256 = shaMatch?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT).orEmpty()
        val force = body.contains("[force]", ignoreCase = true) || body.contains("强制更新")
        val publishedAt = obj.optString("published_at", "").take(10)
        AppUpdateInfo(
            versionCode = versionCode,
            versionName = versionName,
            downloadUrl = bestUrl,
            releaseNotes = body.ifEmpty { "发现 GitHub 新版本 v$versionName，建议更新体验。" },
            sha256 = sha256,
            sizeBytes = bestSize,
            force = force,
            publishedAt = publishedAt,
            source = UpdateSource.GITHUB,
        )
    }.getOrNull()

    fun isNewer(remote: AppUpdateInfo, currentVersionCode: Int, currentVersionName: String): Boolean {
        if (remote.versionCode > 0 && currentVersionCode > 0) {
            return remote.versionCode > currentVersionCode
        }
        return compareSemver(remote.versionName, currentVersionName) > 0
    }

    fun compareSemver(a: String, b: String): Int {
        val left = parseNumericVersion(a)
        val right = parseNumericVersion(b)
        val maxLen = maxOf(left.size, right.size)
        for (i in 0 until maxLen) {
            val l = left.getOrElse(i) { 0 }
            val r = right.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    private fun parseNumericVersion(raw: String): List<Int> {
        val clean = raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')
        if (clean.isEmpty()) return emptyList()
        return clean.split('.').map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
    }

    private fun resolveDownloadUrl(rawUrl: String, baseUrl: String): String {
        if (rawUrl.isEmpty()) return ""
        if (rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true)) {
            return rawUrl
        }
        val origin = baseUrl.trim().trimEnd('/')
        if (origin.isEmpty()) return ""
        return if (rawUrl.startsWith('/')) "$origin$rawUrl" else "$origin/$rawUrl"
    }
}
