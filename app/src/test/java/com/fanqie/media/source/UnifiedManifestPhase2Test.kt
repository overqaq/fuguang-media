package com.fanqie.media.source

import com.fanqie.media.manga.CopyMangaSource
import com.fanqie.media.manga.MangaSourceIds
import com.fanqie.media.manga.MangaSourceRegistry
import com.fanqie.media.manga.MangaWireParser
import com.fanqie.media.music.MusicKeys
import com.fanqie.media.music.MusicTrack
import com.fanqie.media.music.MusicWireParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多类源统一管道二期客户端契约与进度不变性守卫：
 *   1) `SourceParser` 消费四类并列（iptv/vod/music/manga）的 `/v1/sources` 零警告、不崩溃；
 *   2) `MusicWireParser` 消费统一清单 `categories.music`（L1 多源 + 榜单 + L2 脚本）；
 *   3) `MangaWireParser` 消费统一清单 `categories.manga`（多源 + `urls[]` 合并进镜像）；
 *   4) 音乐与漫画进度主键绑稳定 ID、不绑 URL/域名——换源或换域名后进度不受影响。
 */
class UnifiedManifestPhase2Test {

    private fun unifiedManifestJson(
        musicKugouBase: String = "https://m.kugou.com",
        mangaCopyApi: String = "https://api.mangacopy.com/api/v3",
        mangaCopyMirrors: String = """["api.mangacopy.com","mapi.copy20.com"]""",
    ): String = """
        {
          "version": 20260777,
          "min_client_version": "0.4.3",
          "generatedAt": 1798220000,
          "region": {"province": "unknown", "carrier": "unknown"},
          "categories": {
            "iptv": {
              "url": "asset://iptv/cn_prefiltered.m3u",
              "epg": "https://api.example.com/epg/index.json",
              "mirrors": [],
              "channels": [
                {"id": "cctv1", "name": "CCTV-1", "group": "央视", "hot": true,
                 "urls": [{"rank": 1, "url": "https://live.example/cctv1.m3u8", "state": "alive", "retryAfterMs": 0}]}
              ]
            },
            "vod": {
              "protocol": "maccms",
              "vod_version": 20270044,
              "sources": [
                {"id": "src-modu", "name": "魔都资源", "api_base": "https://www.mdzyapi.com/api.php/provide/vod/", "priority": 100}
              ]
            },
            "music": {
              "protocol": "fanqie_music_v1",
              "music_version": 20290001,
              "version": 20290001,
              "hit_probes": ["晴天", "孤勇者", "起风了"],
              "sources": [
                {
                  "id": "src-music-kugou",
                  "name": "酷狗音乐直连",
                  "base": "$musicKugouBase",
                  "priority": 110,
                  "caps": ["search", "url"],
                  "qualities": ["128k", "320k"],
                  "endpoints": {
                    "search": {"path": "https://mobiles.kugou.com/api/v3/search/song", "query": {"keyword": "{q}"}, "list": "data.info[]", "fields": {"id": "hash#lower", "name": "songname", "artist": "singername"}},
                    "url": {"path": "$musicKugouBase/app/i/getSongInfo.php", "query": {"hash": "{id}"}, "fields": {"url": "url"}}
                  }
                },
                {
                  "id": "src-music-netease",
                  "name": "网易云直连",
                  "base": "https://music.163.com",
                  "priority": 105,
                  "caps": ["search", "url", "chart"],
                  "qualities": ["128k", "320k"],
                  "endpoints": {
                    "search": {"path": "/api/cloudsearch/pc", "query": {"s": "{q}"}, "list": "result.songs[]", "fields": {"id": "id", "name": "name", "artist": "ar[0].name"}},
                    "url": {"path": "/api/song/enhance/player/url", "query": {"ids": "[{id}]"}, "fields": {"url": "data[0].url"}},
                    "chart": {"path": "/api/v6/playlist/detail", "query": {"id": "{chart_id}"}, "list": "playlist.tracks[]", "fields": {"id": "id", "name": "name", "artist": "ar[0].name"}}
                  }
                }
              ],
              "charts": [
                {"id": "hot", "name": "热歌榜", "source": "src-music-netease", "chart_id": "3778678"}
              ],
              "scripts": [
                {"id": "src-lx-doubao", "name": "豆包定制", "version": "11.11", "url": "https://api.fuguang.tv/music/doubao.js", "sha256": "abc123", "platforms": ["wy", "kg"], "qualities": ["320k"], "health": 0.85}
              ]
            },
            "manga": {
              "protocol": "fanqie_manga_v1",
              "manga_version": 20280001,
              "version": 20280001,
              "cache_hours": 6,
              "probe": {"title_probes": ["海贼", "咒术", "名侦探"]},
              "sources": [
                {
                  "id": "src-manga-copymanga",
                  "name": "拷贝漫画",
                  "protocol": "copymanga_v3",
                  "api_base": "$mangaCopyApi",
                  "mirrors": $mangaCopyMirrors,
                  "urls": [
                    {"url": "$mangaCopyApi", "rank": 1, "state": "alive"},
                    {"url": "https://api.copy3000.com/api/v3", "rank": 2, "state": "alive"},
                    {"url": "https://dead-copy.invalid/api/v3", "rank": 3, "state": "dead"}
                  ],
                  "headers": {"Version": "2026.08.21", "Origin": "https://2025copy.com", "Region": "0", "Webp": "0", "platform": "1"},
                  "rate_interval_ms": 600,
                  "image_resolution": "1500",
                  "priority": 100
                },
                {
                  "id": "src-manga-zaimanhua",
                  "name": "再漫画",
                  "protocol": "mihon_web",
                  "api_base": "https://manhua.zaimanhua.com",
                  "mirrors": ["manhua.zaimanhua.com"],
                  "rate_interval_ms": 600,
                  "priority": 90
                }
              ]
            }
          }
        }
    """.trimIndent()

    @Test
    fun `SourceParser 消费四类并列统一清单零警告`() {
        val unknownFields = mutableListOf<Pair<String, String>>()
        val payload = SourceParser.parseNetwork(
            unifiedManifestJson(),
            onUnknownField = { scope, name -> unknownFields += scope to name },
        ).getOrThrow()

        assertEquals("20260777", payload.version)
        assertEquals(1, payload.sources.size)
        assertTrue("四类并列不该打 unknown_field 警告: $unknownFields", unknownFields.isEmpty())
    }

    @Test
    fun `MusicWireParser 消费统一清单 categories_music 多源与脚本`() {
        val parsed = MusicWireParser.parseNetwork(unifiedManifestJson()).getOrThrow()
        assertEquals("20290001", parsed.version)
        assertEquals(1, parsed.scripts.size)
        assertNotNull(parsed.subscription)
        val sub = parsed.subscription!!
        assertEquals(2, sub.sources.size)
        assertEquals(listOf("src-music-kugou", "src-music-netease"), sub.sources.map { it.id })
        assertEquals("kg", MusicKeys.platformOf(sub.sources[0].id))
        assertEquals("wy", MusicKeys.platformOf(sub.sources[1].id))
        assertEquals("src-music-netease", sub.charts.single().sourceId)
    }

    @Test
    fun `MangaWireParser 消费统一清单 categories_manga 且合并活 urls 过滤死镜像`() {
        val parsed = MangaWireParser.parseNetwork(unifiedManifestJson()).getOrThrow()
        assertEquals("20280001", parsed.version)
        assertEquals(2, parsed.sources.size)
        val copyCfg = parsed.sources.first { it.id == "src-manga-copymanga" }
        assertTrue("活 urls 应并入 mirrors", "api.copy3000.com" in copyCfg.mirrors)
        assertFalse("死镜像不该进 mirrors", "dead-copy.invalid" in copyCfg.mirrors)

        val instances = MangaSourceRegistry.from(parsed.sources)
        assertEquals(1, instances.size)
        assertEquals("src-manga-copymanga", instances.first().id)
    }

    @Test
    fun `音乐换源换域名后作品进度 stableKey 完全不变`() {
        val before = MusicWireParser.parseNetwork(unifiedManifestJson(musicKugouBase = "https://m.kugou.com")).getOrThrow()
        val after = MusicWireParser.parseNetwork(unifiedManifestJson(musicKugouBase = "https://m9.kugou-alt.net")).getOrThrow()

        // 源换域名，稳定 ID 不变
        assertEquals(before.subscription!!.sources[0].id, after.subscription!!.sources[0].id)

        // 歌曲收藏与历史按 MusicKeys.stableKey 存，换源（酷狗 -> 网易云）进度键完全一致
        val fromKugou = MusicTrack(
            stableKey = MusicKeys.stableKey("晴天", "周杰伦"),
            sourceId = before.subscription!!.sources[0].id,
            extId = "hash-kugou-1",
            title = "晴天",
            artist = "周杰伦",
        )
        val fromNetease = MusicTrack(
            stableKey = MusicKeys.stableKey(" 晴天 ", "周杰伦"),
            sourceId = after.subscription!!.sources[1].id,
            extId = "186016",
            title = "晴天",
            artist = "周杰伦",
        )
        assertEquals(fromKugou.stableKey, fromNetease.stableKey)
        assertFalse(fromKugou.stableKey.contains("kugou"))
        assertFalse(fromKugou.stableKey.contains("http"))
    }

    @Test
    fun `漫画换域名换镜像及旧ID迁移后进度存储键完全不变`() {
        val before = MangaWireParser.parseNetwork(
            unifiedManifestJson(mangaCopyApi = "https://api.mangacopy.com/api/v3", mangaCopyMirrors = """["api.mangacopy.com"]"""),
        ).getOrThrow()
        val after = MangaWireParser.parseNetwork(
            unifiedManifestJson(mangaCopyApi = "https://mapi.copy20.com/api/v3", mangaCopyMirrors = """["mapi.copy20.com","api.copy4000.com"]"""),
        ).getOrThrow()

        val srcBefore = MangaSourceRegistry.from(before.sources).first()
        val srcAfter = MangaSourceRegistry.from(after.sources).first()
        assertEquals("src-manga-copymanga", srcBefore.id)
        assertEquals("src-manga-copymanga", srcAfter.id)

        // 换域名后存储键不变，且兼容老版内置 manga-copymanga 已存进度
        assertEquals(MangaSourceIds.storageId(srcBefore.id), MangaSourceIds.storageId(srcAfter.id))
        assertEquals(MangaSourceIds.storageId(CopyMangaSource.ID), MangaSourceIds.storageId(srcAfter.id))
        assertFalse(MangaSourceIds.storageId(srcAfter.id).contains("mangacopy.com"))
        assertFalse(MangaSourceIds.storageId(srcAfter.id).contains("copy20.com"))
    }
}
