package com.fanqie.media.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateModelsTest {
    @Test
    fun resolvesServerManifestUrlFromOverrideOrSourcesBase() {
        assertEquals(
            "https://api.example.com/v1/app/update.json",
            AppUpdateParser.resolveManifestUrl("", "https://api.example.com/"),
        )
        assertEquals(
            "https://cdn.example.com/custom.json",
            AppUpdateParser.resolveManifestUrl("https://cdn.example.com/custom.json", "https://api.example.com"),
        )
        assertEquals("", AppUpdateParser.resolveManifestUrl("", ""))
    }

    @Test
    fun parsesServerManifestWithRelativeAndAbsoluteDownloadUrls() {
        val json = """
            {
              "versionCode": 9,
              "versionName": "v0.5.0",
              "downloadUrl": "/v1/app/fuguang-0.5.0.apk",
              "sha256": "ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789",
              "sizeBytes": 28451200,
              "force": true,
              "releaseNotes": "1. 优化电视端追更\n2. 新增画中画",
              "publishedAt": "2026-12-25"
            }
        """.trimIndent()
        val info = AppUpdateParser.parseServerManifest(json, "https://api.example.com/")
        assertNotNull(info)
        assertEquals(9, info!!.versionCode)
        assertEquals("0.5.0", info.versionName)
        assertEquals("https://api.example.com/v1/app/fuguang-0.5.0.apk", info.downloadUrl)
        assertEquals("abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789", info.sha256)
        assertEquals(28451200L, info.sizeBytes)
        assertTrue(info.force)
        assertEquals(UpdateSource.SERVER, info.source)
    }

    @Test
    fun parsesGithubLatestReleaseAndPicksReleaseApkAsset() {
        val ghJson = """
            {
              "tag_name": "v0.6.0+10",
              "draft": false,
              "published_at": "2026-12-25T10:00:00Z",
              "body": "新功能上线\nSHA256: 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
              "assets": [
                {
                  "name": "fuguang-debug.apk",
                  "size": 1000,
                  "browser_download_url": "https://github.com/demo/app/releases/download/v0.6.0/fuguang-debug.apk"
                },
                {
                  "name": "fuguang-release.apk",
                  "size": 25000000,
                  "browser_download_url": "https://github.com/demo/app/releases/download/v0.6.0/fuguang-release.apk"
                }
              ]
            }
        """.trimIndent()
        val info = AppUpdateParser.parseGithubRelease(ghJson)
        assertNotNull(info)
        assertEquals(10, info!!.versionCode)
        assertEquals("0.6.0", info.versionName)
        assertEquals("https://github.com/demo/app/releases/download/v0.6.0/fuguang-release.apk", info.downloadUrl)
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", info.sha256)
        assertEquals(25000000L, info.sizeBytes)
        assertEquals(UpdateSource.GITHUB, info.source)
        assertFalse(info.force)

        assertNull(AppUpdateParser.parseGithubRelease("""{"tag_name":"v0.6.0","draft":true,"assets":[]}"""))
        assertEquals(
            "https://api.github.com/repos/owner/repo/releases/latest",
            AppUpdateParser.githubLatestReleaseUrl("https://github.com/owner/repo/"),
        )
    }

    @Test
    fun comparesVersionsByCodeFirstThenSemver() {
        val byCode = AppUpdateInfo(versionCode = 8, versionName = "0.4.3", downloadUrl = "http://x/a.apk", releaseNotes = "")
        assertTrue(AppUpdateParser.isNewer(byCode, currentVersionCode = 7, currentVersionName = "0.4.3"))
        assertFalse(AppUpdateParser.isNewer(byCode, currentVersionCode = 8, currentVersionName = "0.4.3"))

        val bySemver = AppUpdateInfo(versionCode = 0, versionName = "0.5.0", downloadUrl = "http://x/a.apk", releaseNotes = "")
        assertTrue(AppUpdateParser.isNewer(bySemver, currentVersionCode = 7, currentVersionName = "0.4.3"))
        assertFalse(AppUpdateParser.isNewer(bySemver, currentVersionCode = 7, currentVersionName = "0.5.0"))
        assertFalse(AppUpdateParser.isNewer(bySemver, currentVersionCode = 7, currentVersionName = "1.0.0"))
    }

    @Test
    fun throttleRespects12HourWindowAndForceOverride() {
        val now = 2_000_000_000L
        assertTrue(AppUpdateThrottle.shouldAutoCheck(0L, now))
        assertFalse(AppUpdateThrottle.shouldAutoCheck(now - 60_000L, now))
        assertTrue(AppUpdateThrottle.shouldAutoCheck(now - AppUpdateThrottle.AUTO_CHECK_INTERVAL_MS, now))

        val normal = AppUpdateInfo(8, "0.5.0", "http://x/a.apk", "", force = false)
        assertTrue(AppUpdateThrottle.shouldSuppressPrompt(normal, ignoredVersionCode = 8, ignoredVersionName = ""))
        assertTrue(AppUpdateThrottle.shouldSuppressPrompt(normal, ignoredVersionCode = 0, ignoredVersionName = "0.5.0"))
        assertFalse(AppUpdateThrottle.shouldSuppressPrompt(normal, ignoredVersionCode = 7, ignoredVersionName = "0.4.3"))

        val forced = normal.copy(force = true)
        assertFalse(AppUpdateThrottle.shouldSuppressPrompt(forced, ignoredVersionCode = 8, ignoredVersionName = "0.5.0"))
    }

    @Test
    fun mirrorPoolBuildsPrioritizedAcceleratedRoutesForGithubAndDirectForNonGithub() {
        val ghUrl = "https://github.com/overqaq/fuguang-media/releases/download/v0.5.0+8/fuguang-0.5.0.apk"
        val routes = GithubMirrorPool.buildDownloadRoutes(
            downloadUrl = ghUrl,
            dynamicMirrors = listOf("https://dl.example.com/", "https://ghfast.top/"),
        )
        assertEquals("https://dl.example.com/$ghUrl", routes[0].url)
        assertEquals("专属加速 1", routes[0].label)
        // Duplicate ghfast.top between dynamic and built-in is deduplicated
        assertEquals(routes.map { it.url }.distinct().size, routes.size)
        // Official GitHub direct URL is always the last fallback
        assertEquals(ghUrl, routes.last().url)
        assertEquals("GitHub 直连", routes.last().label)

        // Non-GitHub URL stays single direct route
        val direct = GithubMirrorPool.buildDownloadRoutes("https://api.example.com/v1/app/fuguang.apk")
        assertEquals(1, direct.size)
        assertEquals("https://api.example.com/v1/app/fuguang.apk", direct[0].url)
    }

    @Test
    fun parsesDynamicMirrorsFromServerManifest() {
        val json = """
            {
              "versionCode": 8,
              "versionName": "0.5.0",
              "downloadUrl": "https://github.com/overqaq/fuguang-media/releases/download/v0.5.0+8/fuguang-0.5.0.apk",
              "mirrors": ["https://dl.example.com/", "https://ghfast.top/"]
            }
        """.trimIndent()
        val info = AppUpdateParser.parseServerManifest(json)
        assertNotNull(info)
        assertEquals(UpdateSource.GITHUB, info!!.source)
        assertEquals(listOf("https://dl.example.com/", "https://ghfast.top/"), info.mirrors)
    }
}
