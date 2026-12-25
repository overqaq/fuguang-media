package com.fanqie.media.music

import com.fanqie.media.music.MusicWireParser
import com.fanqie.media.music.lx.LxResult
import com.fanqie.media.music.lx.LxScript
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音乐板块纯逻辑守卫（规格 §7 各阶段验收线里「可机检」那部分）。
 *
 * 覆盖：JSON 路径子集、LRC 解析与同步、队列与播放模式、音质阶梯映射、
 * 订阅文件 `categories.music` 的出厂形态、模板引擎的 URL 拼装与响应解析。
 * 全部不碰网络、不碰 Android 框架。
 */
class MusicCoreTest {

    // ---- JSON 路径子集 ----

    @Test
    fun `路径逐层取字段与数组下标`() {
        val root = org.json.JSONObject(
            """{"result":{"songs":[{"name":"晴天","artists":[{"name":"周杰伦"}],"duration":270738}]}}""",
        )
        assertEquals("晴天", MusicJsonPath.string(root, "result.songs[0].name"))
        assertEquals("周杰伦", MusicJsonPath.string(root, "result.songs[0].artists[0].name"))
        assertEquals(270738L, MusicJsonPath.durationMs(root, "result.songs[0].duration"))
        assertNull(MusicJsonPath.string(root, "result.songs[9].name"))
        assertNull(MusicJsonPath.string(root, "result.missing.name"))
    }

    @Test
    fun `列表路径取数组元素`() {
        val root = org.json.JSONObject("""{"data":[{"url":"https://a"},{"url":"https://b"}]}""")
        val items = MusicJsonPath.listItems(root, "data")
        assertEquals(2, items.size)
        assertEquals("https://a", MusicJsonPath.string(items.first(), "url"))
    }

    @Test
    fun `根数组列表路径`() {
        val root = org.json.JSONArray("""[{"name":"甲"},{"name":"乙"}]""")
        assertEquals(2, MusicJsonPath.listItems(root, "").size)
        assertEquals("乙", MusicJsonPath.string(MusicJsonPath.listItems(root, "")[1], "name"))
    }

    @Test
    fun `非法路径写法被拒绝`() {
        assertTrue(MusicJsonPath.isValidPath("result.songs[]"))
        assertTrue(MusicJsonPath.isValidPath("ar[0].name"))
        assertTrue(MusicJsonPath.isValidPath(""))
        assertFalse(MusicJsonPath.isValidPath("a..b"))
        assertFalse(MusicJsonPath.isValidPath("\$.book.title"))
    }

    // ---- LRC ----

    @Test
    fun `LRC 一行多时间标签与 offset`() {
        val lines = MusicLrc.parse(
            """
                [ti:晴天]
                [offset:500]
                [00:01.00][00:31.00]副歌来了
                [00:02.50]第二行
            """.trimIndent(),
        )
        // 按时间排序后：1.0s(+0.5 offset)=1.5s 副歌、2.5s 第二行、31.5s 副歌
        assertEquals(3, lines.size)
        assertEquals(1_500L, lines[0].timeMs)
        assertEquals("副歌来了", lines[0].text)
        assertEquals(3_000L, lines[1].timeMs)
        assertEquals("第二行", lines[1].text)
        assertEquals(31_500L, lines[2].timeMs)
    }

    @Test
    fun `LRC 当前行二分定位`() {
        val lines = MusicLrc.parse("[00:10.00]甲\n[00:20.00]乙\n[00:30.00]丙")
        assertEquals(-1, MusicLrc.lineAt(lines, 5_000L))
        assertEquals(0, MusicLrc.lineAt(lines, 10_000L))
        assertEquals(0, MusicLrc.lineAt(lines, 19_999L))
        assertEquals(2, MusicLrc.lineAt(lines, 90_000L))
        assertEquals(-1, MusicLrc.lineAt(emptyList(), 1_000L))
    }

    // ---- 队列与播放模式 ----

    private fun tracks(vararg names: String) = names.map {
        MusicTrack(MusicKeys.stableKey(it, "歌手"), "s", it, it, "歌手")
    }

    @Test
    fun `顺序播放到底停_列表循环回首曲`() {
        val queue = MusicQueueMachine().apply { setQueue(tracks("甲", "乙", "丙")) }
        // ORDER：到底不循环（自动与手点同口径，避免手点最后一首时静默回首曲）。
        queue.setMode(MusicPlayMode.ORDER)
        queue.jumpTo(2)
        assertNull(queue.next(auto = true))
        assertNull(queue.next(auto = false))

        queue.setMode(MusicPlayMode.LIST_LOOP)
        queue.jumpTo(2)
        assertEquals(tracks("甲")[0].stableKey, queue.next(auto = true)?.stableKey)
    }

    @Test
    fun `单曲循环自动重播_手点仍走下一曲`() {
        val queue = MusicQueueMachine().apply { setQueue(tracks("甲", "乙")) }
        queue.setMode(MusicPlayMode.SINGLE_LOOP)
        queue.jumpTo(0)
        assertEquals("甲", queue.next(auto = true)?.title)
        assertEquals("乙", queue.next(auto = false)?.title)
    }

    @Test
    fun `随机一轮不重复`() {
        val queue = MusicQueueMachine(random = { 42 }).apply { setQueue(tracks("甲", "乙", "丙", "丁")) }
        queue.setMode(MusicPlayMode.SHUFFLE)
        queue.jumpTo(0)
        val seen = mutableListOf<String>()
        repeat(4) { seen += queue.next(auto = true)?.title ?: "空" }
        assertEquals("随机一轮不该重复", 4, seen.toSet().size)
    }

    @Test
    fun `删除当前项后下标跟着走`() {
        val queue = MusicQueueMachine().apply { setQueue(tracks("甲", "乙", "丙")) }
        queue.jumpTo(1)
        // 删掉当前项之前的甲：当前仍是乙，下标从 1 降到 0。
        queue.removeAt(0)
        assertEquals("乙", queue.current()?.title)
        assertEquals(0, queue.index)
        // 删当前项本身：顶上来的丙变成当前，不跳位。
        queue.removeAt(0)
        assertEquals("丙", queue.current()?.title)
        assertEquals(0, queue.index)
    }

    @Test
    fun `播放模式循环顺序固定`() {
        assertEquals(MusicPlayMode.LIST_LOOP, MusicPlayMode.nextOf(MusicPlayMode.ORDER))
        assertEquals(MusicPlayMode.SINGLE_LOOP, MusicPlayMode.nextOf(MusicPlayMode.LIST_LOOP))
        assertEquals(MusicPlayMode.SHUFFLE, MusicPlayMode.nextOf(MusicPlayMode.SINGLE_LOOP))
        assertEquals(MusicPlayMode.ORDER, MusicPlayMode.nextOf(MusicPlayMode.SHUFFLE))
    }

    // ---- 音质阶梯 ----

    @Test
    fun `市面音质标签全部映射得到`() {
        // 实测市面标签（outputs/music_sources_market_probe_20261224.md）逐个钉住。
        assertEquals(MusicQuality.LOW, MusicQuality.fromWire("128k"))
        assertEquals(MusicQuality.LOW, MusicQuality.fromWire("128s"))
        assertEquals(MusicQuality.HIGH, MusicQuality.fromWire("320k"))
        assertEquals(MusicQuality.HIGH, MusicQuality.fromWire("320s"))
        listOf("flac", "flac24bit", "24bit", "master", "hires", "atmos", "atmos_plus", "atmos_2", "jymaster")
            .forEach { assertEquals("$it 应归无损", MusicQuality.LOSSLESS, MusicQuality.fromWire(it)) }
        assertNull(MusicQuality.fromWire("磁带"))
        assertNull(MusicQuality.fromWire(null))
    }

    @Test
    fun `音质降级链与源能力`() {
        assertEquals(MusicQuality.HIGH, MusicQuality.downgrade(MusicQuality.LOSSLESS))
        assertEquals(MusicQuality.LOW, MusicQuality.downgrade(MusicQuality.HIGH))
        assertEquals(MusicQuality.LOW, MusicQuality.downgrade(MusicQuality.LOW))
        val source = MusicSourceConfig(
            id = "s", name = "s", base = "https://x",
            qualities = setOf(MusicQuality.LOW),
        )
        assertEquals(MusicQuality.LOW, source.bestQuality(MusicQuality.LOSSLESS))
    }

    // ---- 订阅文件 ----

    private fun bundledMusic(): MusicSubscription {
        val file = listOf(
            File("src/main/assets/subscription.json"),
            File("app/src/main/assets/subscription.json"),
        ).firstOrNull { it.isFile }
        assertNotNull("subscription.json 找不到", file)
        return MusicSubscription.parse(org.json.JSONObject(file!!.readText()))
    }

    @Test
    fun `出厂音乐订阅形态达标`() {
        val music = bundledMusic()
        assertTrue("内置音乐源 ≥4，实际 ${music.sources.size}", music.sources.size >= 4)
        assertTrue("内置榜单 ≥3，实际 ${music.charts.size}", music.charts.size >= 3)
        assertTrue("探针曲名 = 3，实际 ${music.hitProbes.size}", music.hitProbes.size == 3)
        val netease = music.source("m-netease")
        assertNotNull("必须有网易直连源", netease)
        setOf(MusicCapability.SEARCH, MusicCapability.URL, MusicCapability.LYRIC, MusicCapability.CHART)
            .forEach { assertTrue("网易源缺能力 $it", it in netease!!.capabilities) }
        music.sources.forEach { source ->
            source.endpoints.values.forEach { endpoint ->
                assertTrue("${source.id} ${endpoint.capability} 列表路径非法", MusicJsonPath.isValidPath(endpoint.list))
                endpoint.fields.values.forEach { path ->
                    assertTrue("${source.id} ${endpoint.capability} 字段路径非法: $path", MusicJsonPath.isValidPath(path))
                }
            }
        }
        println("MUSIC_SUBSCRIPTION sources=${music.sources.size} charts=${music.charts.size} probes=${music.hitProbes.size}")
    }

    @Test
    fun `未知协议整块不启用`() {
        val block = org.json.JSONObject("""{"protocol":"fanqie_music_v99","sources":[{"id":"a","base":"https://a"}]}""")
        assertEquals(0, MusicSubscription.parseBlock(block).sources.size)
    }

    // ---- 模板引擎 ----

    private val repo = MusicRepository(
        listOf(
            MusicSourceConfig(
                id = "m-netease",
                name = "网易云直连",
                base = "https://music.163.com",
                capabilities = setOf(MusicCapability.SEARCH, MusicCapability.URL, MusicCapability.LYRIC),
                endpoints = mapOf(
                    MusicCapability.SEARCH to MusicEndpoint(
                        path = "/api/search/get/web",
                        query = mapOf("s" to "{q}", "type" to "1", "limit" to "{limit}"),
                        list = "result.songs[]",
                        fields = mapOf(
                            "id" to "id", "name" to "name", "artist" to "artists[0].name",
                            "album" to "album.name", "duration" to "duration",
                        ),
                    ),
                    MusicCapability.URL to MusicEndpoint(
                        path = "/api/song/enhance/player/url",
                        query = mapOf("ids" to "[{id}]", "br" to "{br}"),
                        fields = mapOf("url" to "data[0].url"),
                    ),
                ),
            ),
        ),
        transport = { _, _, _ -> Result.success("") },
    )

    @Test
    fun `URL 拼装与占位替换`() {
        val source = repo.sources().first()
        val endpoint = source.endpoint(MusicCapability.SEARCH)!!
        val url = repo.buildUrl(source, endpoint, mapOf("q" to "晴天 周杰伦", "limit" to "30"))
        assertNotNull(url)
        assertTrue("中文要百分号编码: $url", url!!.contains("%E6%99%B4%E5%A4%A9"))
        assertTrue(url.startsWith("https://music.163.com/api/search/get/web?s="))
        // 未知占位符必须报错，不能静默发出带 {xxx} 的错请求。
        assertNull(repo.buildUrl(source, endpoint, mapOf("limit" to "30")))
    }

    @Test
    fun `取址查询里的方括号原样保留`() {
        val source = repo.sources().first()
        val endpoint = source.endpoint(MusicCapability.URL)!!
        val url = repo.buildUrl(source, endpoint, mapOf("id" to "123", "br" to "320000"))
        assertNotNull(url)
        assertTrue("ids=[123] 要保留方括号: $url", url!!.contains("ids=%5B123%5D"))
    }

    @Test
    fun `网易搜索响应解析`() {
        val source = repo.sources().first()
        val endpoint = source.endpoint(MusicCapability.SEARCH)!!
        val body = """
            {"result":{"songs":[
              {"id":186016,"name":"晴天","artists":[{"name":"周杰伦"}],"album":{"name":"叶惠美"},"duration":269000},
              {"id":1,"name":"没歌手"},
              {"name":"缺id也算一条"}
            ]}}
        """.trimIndent()
        val tracks = repo.parseTracks(source, endpoint, body)
        assertEquals(3, tracks.size)
        val first = tracks.first()
        assertEquals("晴天", first.title)
        assertEquals("周杰伦", first.artist)
        assertEquals("186016", first.extId)
        assertEquals(269_000L, first.durationMs)
        assertEquals(first.stableKey, MusicKeys.stableKey("晴天", "周杰伦"))
        // 缺 id 用 stableKey 顶上（市面不少接口只给 title/author）。
        assertEquals(tracks[2].stableKey, tracks[2].extId)
    }

    @Test
    fun `出厂网易搜索走 cloudsearch 且带封面歌手专辑`() {
        val music = bundledMusic()
        val netease = music.source("m-netease")
        assertNotNull(netease)
        val search = netease!!.endpoint(MusicCapability.SEARCH)
        assertNotNull(search)
        assertEquals("/api/cloudsearch/pc", search!!.path)
        val repo = MusicRepository(listOf(netease), transport = { _, _, _ -> Result.success("") })
        val endpoint = MusicEndpoint(
            path = search.path, query = search.query, list = search.list, fields = search.fields, capability = MusicCapability.SEARCH,)
        val body = """{"result":{"songs":[{"id":2668397359,"name":"晴天","ar":[{"name":"周杰伦"}],"al":{"name":"叶惠美","picUrl":"http://p1.music.126.net/x/1.jpg"},"dt":270738}]}}"""
        val tracks = repo.parseTracks(netease, endpoint, body)
        assertEquals(1, tracks.size)
        val track = tracks.first()
        assertEquals("晴天", track.title)
        assertEquals("周杰伦", track.artist)
        assertEquals("叶惠美", track.album)
        assertEquals("http://p1.music.126.net/x/1.jpg", track.cover)
        assertEquals(270_738L, track.durationMs)
    }

    @Test
    fun `meting 封面字段 pic 映射到 cover`() {
        val music = bundledMusic()
        listOf("m-meting-netease", "m-meting-kugou").forEach { id ->
            val source = music.source(id)
            assertNotNull("$id missing", source)
            val search = source!!.endpoint(MusicCapability.SEARCH)
            assertNotNull("$id search missing", search)
            assertEquals("$id cover field", "pic", search!!.fields["cover"])
        }
    }

    @Test
    fun `出厂网易源支持歌手与专辑`() {
        val music = bundledMusic()
        val netease = music.source("m-netease")
        assertNotNull(netease)
        listOf(
            MusicCapability.ARTIST_SEARCH, MusicCapability.ARTIST_SONGS, MusicCapability.ARTIST_ALBUMS,
            MusicCapability.ALBUM_SEARCH, MusicCapability.ALBUM_DETAIL,
        ).forEach { assertTrue("网易源缺能力 $it", it in netease!!.capabilities) }
        netease!!.endpoints.values.forEach { endpoint ->
            endpoint.meta.values.forEach { path ->
                assertTrue("${endpoint.capability} meta 路径非法: $path", MusicJsonPath.isValidPath(path))
            }
        }
    }

    @Test
    fun `歌手搜索与详情解析`() {
        val music = bundledMusic()
        val netease = music.source("m-netease")!!
        val artistBody = """{"result":{"artistCount":1,"artists":[{"id":6452,"name":"周杰伦","picUrl":"https://p2.music.126.net/a.jpg","alias":["Jay Chou","周董"],"albumSize":46,"musicSize":591}]}}"""
        var requested = ""
        val repo = MusicRepository(listOf(netease), transport = { url, _, _ -> requested = url; Result.success(artistBody) })
        val artists = kotlinx.coroutines.runBlocking { repo.searchArtists(netease, "周杰伦") }.getOrThrow()
        assertTrue("应走 cloudsearch 搜歌手: $requested", requested.contains("/api/cloudsearch/pc") && requested.contains("type=100"))
        assertEquals(1, artists.size)
        val artist = artists.first()
        assertEquals("6452", artist.id)
        assertEquals("周杰伦", artist.name)
        assertEquals("https://p2.music.126.net/a.jpg", artist.avatar)
        assertEquals("Jay Chou", artist.alias)
        assertEquals(591, artist.songCount)
        assertEquals(46, artist.albumCount)

        val songsBody = """{"code":200,"songs":[{"name":"布拉格广场","id":210049,"ar":[{"id":7219,"name":"蔡依林"},{"id":6452,"name":"周杰伦"}],"al":{"id":21349,"name":"看我72变","picUrl":"https://p1.music.126.net/x.jpg"},"dt":300000}]}"""
        val songsRepo = MusicRepository(listOf(netease), transport = { _, _, _ -> Result.success(songsBody) })
        val songs = kotlinx.coroutines.runBlocking { songsRepo.artistSongs(netease, "6452") }.getOrThrow()
        assertEquals(1, songs.size)
        val track = songs.first()
        assertEquals("布拉格广场", track.title)
        assertEquals("蔡依林", track.artist)
        assertEquals("7219", track.artistId)
        assertEquals("看我72变", track.album)
        assertEquals("21349", track.albumId)
        assertEquals("https://p1.music.126.net/x.jpg", track.cover)
        assertEquals(300_000L, track.durationMs)
    }

    @Test
    fun `歌手专辑列表解析`() {
        val music = bundledMusic()
        val netease = music.source("m-netease")!!
        val body = """{"code":200,"artist":{"name":"周杰伦","id":6452,"picUrl":"https://p2.music.126.net/avatar.jpg","alias":["Jay Chou","周董"],"musicSize":591,"albumSize":49},"hotAlbums":[{"name":"太阳之子","id":403900711,"size":13,"publishTime":1774409488576,"picUrl":"https://p2.music.126.net/cover.jpg","artists":[{"name":"周杰伦","id":6452}]}]}"""
        var requested = ""
        val repo = MusicRepository(listOf(netease), transport = { url, _, _ -> requested = url; Result.success(body) })
        val full = kotlinx.coroutines.runBlocking { repo.artistAlbums(netease, "6452") }.getOrThrow()
        assertTrue("应请求歌手专辑列表: $requested", requested.contains("/api/artist/albums/6452"))
        assertEquals("周杰伦", full.artist.name)
        assertEquals("https://p2.music.126.net/avatar.jpg", full.artist.avatar)
        assertEquals("Jay Chou", full.artist.alias)
        assertEquals(591, full.artist.songCount)
        assertEquals(49, full.artist.albumCount)
        assertEquals(1, full.albums.size)
        val album = full.albums.first()
        assertEquals("403900711", album.id)
        assertEquals("太阳之子", album.name)
        assertEquals("https://p2.music.126.net/cover.jpg", album.cover)
        assertEquals("周杰伦", album.artist)
        assertEquals("6452", album.artistId)
        assertEquals(1774409488576L, album.publishTimeMs)
        assertEquals(13, album.songCount)
    }

    @Test
    fun `专辑搜索与专辑详情解析`() {
        val music = bundledMusic()
        val netease = music.source("m-netease")!!
        val searchBody = """{"result":{"albums":[{"id":372081313,"name":"叶惠美","picUrl":"https://p2.music.126.net/y.jpg","publishTime":1777219200000,"size":18,"artist":{"id":0,"name":""},"artists":[{"id":6452,"name":"周杰伦"}]}]}}"""
        var searchUrl = ""
        val searchRepo = MusicRepository(listOf(netease), transport = { url, _, _ -> searchUrl = url; Result.success(searchBody) })
        val albums = kotlinx.coroutines.runBlocking { searchRepo.searchAlbums(netease, "叶惠美") }.getOrThrow()
        assertTrue("应走 cloudsearch 搜专辑: $searchUrl", searchUrl.contains("/api/cloudsearch/pc") && searchUrl.contains("type=10"))
        assertEquals(1, albums.size)
        assertEquals("叶惠美", albums.first().name)
        assertEquals("周杰伦", albums.first().artist)
        assertEquals("6452", albums.first().artistId)
        assertEquals(1777219200000L, albums.first().publishTimeMs)
        assertEquals(18, albums.first().songCount)

        val detailBody = """{"album":{"name":"范特西","picUrl":"https://p2.music.126.net/z.jpg","publishTime":1000396800000,"description":"专辑简介","size":2,"artists":[{"name":"周杰伦","id":6452}]},"songs":[{"id":186114,"name":"爱在西元前","ar":[{"id":6452,"name":"周杰伦"}],"al":{"id":18915,"name":"范特西","picUrl":"https://p2.music.126.net/z.jpg"},"dt":234253}]}"""
        var detailUrl = ""
        val detailRepo = MusicRepository(listOf(netease), transport = { url, _, _ -> detailUrl = url; Result.success(detailBody) })
        val full = kotlinx.coroutines.runBlocking { detailRepo.albumDetail(netease, "18915") }.getOrThrow()
        assertTrue("应请求专辑详情: $detailUrl", detailUrl.contains("/api/v1/album/18915"))
        assertEquals("范特西", full.album.name)
        assertEquals("周杰伦", full.album.artist)
        assertEquals("6452", full.album.artistId)
        assertEquals("https://p2.music.126.net/z.jpg", full.album.cover)
        assertEquals(1000396800000L, full.album.publishTimeMs)
        assertEquals("专辑简介", full.description)
        assertEquals(2, full.album.songCount)
        assertEquals(1, full.songs.size)
        assertEquals("爱在西元前", full.songs.first().title)
        assertEquals("18915", full.songs.first().albumId)
    }

    // ---- 搜索分区排序（歌手 / 专辑 / 歌曲）----

    private fun rankTrack(
        title: String, artist: String, artistId: String?, album: String = "", albumId: String? = null, source: String = "m-netease",
        cover: String? = null,
    ) = MusicTrack(
        stableKey = MusicKeys.stableKey(title, artist), sourceId = source, extId = "1", title = title, artist = artist,
        album = album, cover = cover, artistId = artistId, albumId = albumId,
    )

    @Test
    fun `歌手分区优先官方搜索结果再补歌曲歌手`() {
        val searched = listOf(
            MusicArtist(id = "6452", name = "周杰伦", avatar = "https://a/jay.jpg", songCount = 591, albumCount = 46, sourceId = "m-netease"),
            MusicArtist(id = "95904730", name = "晴天", sourceId = "m-netease"),
        )
        val tracks = listOf(
            rankTrack("晴天 (原唱 周杰伦)", "RyaVocal", artistId = "3001"),
            rankTrack("以父之名", "周杰伦", artistId = "6452"),
        )
        val merged = MusicSearchRank.mergeArtists(searched, tracks, "晴天")
        assertEquals(listOf("周杰伦", "晴天", "RyaVocal"), merged.map { it.name })
        assertEquals("官方结果的头像与统计要保留", "https://a/jay.jpg", merged.first().avatar)
        assertEquals(591, merged.first().songCount)

        val fallback = MusicSearchRank.mergeArtists(emptyList(), tracks, "晴天")
        assertEquals(listOf("RyaVocal", "周杰伦"), fallback.map { it.name })
    }

    @Test
    fun `搜歌时歌曲所属专辑排在同名无关专辑前面`() {
        val searched = listOf(
            MusicAlbum(id = "9001", name = "晴天", artist = "江辞言", songCount = 1, publishTimeMs = 1700000000000L, sourceId = "m-netease"),
            MusicAlbum(id = "1001", name = "晴天", artist = "RyaVocal", sourceId = "m-netease"),
        )
        val tracks = listOf(
            rankTrack("晴天 (原唱 周杰伦)", "RyaVocal", artistId = "3001", album = "晴天", albumId = "1001", cover = "https://a/cover.jpg"),
            rankTrack("晴天", "舟子", artistId = "3002", album = "冬日", albumId = "2002"),
            rankTrack("七里香", "周杰伦", artistId = "6452", album = "七里香", albumId = "18903"),
        )
        val merged = MusicSearchRank.mergeAlbums(searched, tracks, "晴天")
        assertEquals("歌曲所属专辑排最前，其次是同名专辑", listOf("1001", "2002", "9001", "18903"), merged.map { it.id })
        assertEquals("同 id 的专辑要补上封面", "https://a/cover.jpg", merged.first().cover)
        assertEquals(1700000000000L, merged.first { it.id == "9001" }.publishTimeMs)
    }

    @Test
    fun `搜歌手时该歌手的专辑排在前面`() {
        val searched = listOf(
            MusicAlbum(id = "18915", name = "范特西", artist = "周杰伦", artistId = "6452"),
            MusicAlbum(id = "7001", name = "天台", artist = "周杰伦", artistId = "6452"),
            MusicAlbum(id = "7002", name = "周杰伦翻唱合集", artist = "路人", artistId = "9"),
        )
        val tracks = listOf(rankTrack("屋顶", "周杰伦", artistId = "6452", album = "男女情歌对唱冠军全记录", albumId = "8001"))
        val merged = MusicSearchRank.mergeAlbums(searched, tracks, "周杰伦")
        assertEquals(listOf("18915", "7001", "8001", "7002"), merged.map { it.id })
    }

    @Test
    fun `关键词匹配判断区分歌手名与歌名`() {
        assertTrue(MusicSearchRank.nameMatches("周杰伦", "周杰伦"))
        assertFalse(MusicSearchRank.nameMatches("周杰伦", "晴天"))
        assertTrue(MusicSearchRank.titleMatches("晴天 (原唱 周杰伦)", "晴天"))
        assertTrue(MusicSearchRank.titleMatches("稻香", "稻香"))
        assertFalse(MusicSearchRank.titleMatches("稻香", "晴天"))
    }

    @Test
    fun `meting 标准响应解析`() {
        val source = MusicSourceConfig(
            id = "m-meting", name = "meting", base = "https://api.i-meto.com/meting/api",
            capabilities = setOf(MusicCapability.SEARCH),
            endpoints = mapOf(
                MusicCapability.SEARCH to MusicEndpoint(
                    query = mapOf("server" to "netease", "type" to "search", "id" to "{q}"),
                    fields = mapOf("name" to "title", "artist" to "author", "lyric" to "lrc"),
                ),
            ),
        )
        val repo = MusicRepository(listOf(source), transport = { _, _, _ -> Result.success("") })
        val tracks = repo.parseTracks(
            source,
            source.endpoint(MusicCapability.SEARCH)!!,
            """[{"title":"晴天","author":"周杰伦","url":"https://api.i-meto.com/meting/api?server=netease&type=url&id=1","lrc":"https://api.i-meto.com/lrc"}]""",
        )
        assertEquals(1, tracks.size)
        assertEquals("晴天", tracks.first().title)
        assertNull("meting 的 url 字段没映射成直链（该站取址坏）", tracks.first().playUrlHint)
        assertEquals("https://api.i-meto.com/lrc", tracks.first().lyricHint)
    }

    @Test
    fun `试听片段被直接过滤`() {
        // 实测：网易无登录对 VIP 曲给 freeTrialInfo（《葡萄成熟时》end=30、《愿与愁》end=45）。
        val trial = """{"data":[{"id":1,"url":"https://a/try.mp3","freeTrialInfo":{"start":0,"end":30}}]}"""
        val hit = repo.parsePlayHit(trial)
        assertEquals("https://a/try.mp3", hit?.url)
        assertEquals(30, hit?.trialSec)
        // 主人口径：不要试听标识，要么整首要么不播 → playTarget 直接不交试听 URL。
        val trialRepo = MusicRepository(
            listOf(
                MusicSourceConfig(
                    id = "m-trial", name = "t", base = "https://x",
                    capabilities = setOf(MusicCapability.URL),
                    endpoints = mapOf(
                        MusicCapability.URL to MusicEndpoint(
                            path = "/api/url",
                            query = mapOf("id" to "{id}"),
                            fields = mapOf("url" to "data[0].url"),
                        ),
                    ),
                ),
            ),
            transport = { _, _, _ -> Result.success(trial) },
        )
        val source = trialRepo.sources().first()
        val track = MusicTrack("k", "m-trial", "1", "葡萄成熟时", "陈奕迅")
        val target = kotlinx.coroutines.runBlocking { trialRepo.playTarget(source, track, MusicQuality.HIGH) }
        assertNull("只有试听时必须当播不了", target)
        // 整首响应不能误判成试听（freeTrialInfo 为 null）。
        val full = """{"data":[{"id":1,"url":"https://a/full.mp3","freeTrialInfo":null}]}"""
        assertEquals(0, repo.parsePlayHit(full)?.trialSec)
        assertEquals("https://a/full.mp3", repo.parsePlayHit(full)?.url)
        // 裸文本直链没有试听信息。
        assertEquals(0, repo.parsePlayHit("https://a/x.mp3")?.trialSec)
    }

    @Test
    fun `取址响应字段候选与歌词响应`() {
        assertEquals("https://a/1.mp3", repo.parsePlayUrl("""{"data":[{"url":"https://a/1.mp3"}]}"""))
        assertEquals("https://a/2.mp3", repo.parsePlayUrl("""{"url":"https://a/2.mp3"}"""))
        assertEquals("https://a/3.mp3", repo.parsePlayUrl("https://a/3.mp3"))
        assertNull(repo.parsePlayUrl("""{"code":500}"""))
        assertEquals("[00:00.00]词", repo.parseLyric("""{"lrc":{"lyric":"[00:00.00]词"}}"""))
        assertEquals("[00:01.00]裸文本", repo.parseLyric("[00:01.00]裸文本"))
        assertNull(repo.parseLyric("""{"code":404}"""))
    }

    // ---- 收藏/历史编码 ----

    @Test
    fun `收藏标题编解码可逆`() {
        val track = MusicTrack("k", "s", "e", "晴天", "周杰伦")
        val encoded = MusicStore.encodeTitle(track)
        assertEquals("晴天 — 周杰伦", encoded)
        assertEquals("晴天" to "周杰伦", MusicStore.decodeTitle(encoded))
        val noArtist = MusicTrack("k", "s", "e", "无名", "")
        assertEquals("无名" to "", MusicStore.decodeTitle(MusicStore.encodeTitle(noArtist)))
    }

    @Test
    fun `stableKey 与源无关`() {
        val a = MusicTrack(MusicKeys.stableKey("晴天", "周杰伦"), "m-netease", "1", "晴天", "周杰伦")
        val b = MusicTrack(MusicKeys.stableKey("晴天", "周杰伦"), "m-gdstudio", "2", "晴天", "周杰伦")
        assertEquals("换源不改变 stableKey", a.stableKey, b.stableKey)
        assertEquals("大小写/空格差异归一", MusicKeys.normalize(" 晴天 "), MusicKeys.normalize("晴天"))
    }

    // ---- 洛雪脚本层 ----

    @Test
    fun `内置源 id 映射到洛雪平台代号`() {
        assertEquals("wy", MusicKeys.platformOf("m-netease"))
        assertEquals("wy", MusicKeys.platformOf("m-gdstudio"))
        assertEquals("kg", MusicKeys.platformOf("m-meting-kugou"))
        assertEquals("tx", MusicKeys.platformOf("m-meting-tencent"))
        assertEquals("kw", MusicKeys.platformOf("m-kuwo"))
        assertEquals("认不出给 null 让调用方兜底", null, MusicKeys.platformOf("m-unknown"))
        assertEquals(null, MusicKeys.platformOf(null))
    }

    @Test
    fun `脚本头解析出名字版本与声明平台`() {
        val raw = """
            /*
             * @name 测试音源
             * @version 1.2.3
             * @description 只给网易取址
             */
            const { EVENT_NAMES, on, send } = globalThis.lx
            send(EVENT_NAMES.inited, { status: true, sources: { wy: { name: '网易', type: 'music', actions: ['musicUrl'] } } })
        """.trimIndent()
        val script = LxScript.parse("t", raw)
        assertNotNull(script)
        assertEquals("测试音源", script!!.name)
        assertEquals("1.2.3", script.version)
        assertEquals(listOf("wy"), script.sources)
    }

    @Test
    fun `非洛雪脚本被拒`() {
        assertNull(LxScript.parse("t", "console.log('hi')"))
    }

    @Test
    fun `脚本回传的直链两种形状都能取`() {
        val bare = LxResult("musicUrl", "http://a.com/1.mp3")
        assertEquals("http://a.com/1.mp3", bare.musicUrl())
        val wrapped = LxResult("musicUrl", """{"url":"http://a.com/2.mp3","quality":"flac"}""")
        assertEquals("http://a.com/2.mp3", wrapped.musicUrl())
        assertEquals("flac", wrapped.qualityOf())
        assertEquals("裸链没有音质字段", "", bare.qualityOf())
        assertEquals("给不出链返回 null", null, LxResult("musicUrl", "").musicUrl())
    }

    // ---- 服务器派发（§M4）----

    @Test
    fun `下发清单形态客户端吃得下`() {
        val json = """
            {"music_version":"202612241759","min_client_version":"","scripts":[
              {"url":"https://api.example.com/music/doubao.js","name":"豆包","version":"11.11",
               "sha256":"c630fa29c6f7","platforms":["wy","tx"],"qualities":["320k"],"health":0.856}
            ]}
        """.trimIndent()
        val payload = MusicWireParser.parseNetwork(json).getOrThrow()
        assertEquals("202612241759", payload.version)
        assertEquals(1, payload.entryCount)
        val script = payload.scripts.first()
        assertEquals("https://api.example.com/music/doubao.js", script.url)
        assertEquals("c630fa29c6f7", script.sha256)
        assertEquals(listOf("wy", "tx"), script.platforms)
        assertEquals(0.856, script.health, 0.0001)
    }

    @Test
    fun `下发清单缺 scripts 或空池都算解析失败`() {
        // 宁可用缓存也不能把「没解析出来」当成「源池空了」。
        assertTrue(MusicWireParser.parseNetwork("{}").isFailure)
        assertTrue(MusicWireParser.parseNetwork("""{"music_version":"1","scripts":[]}""").isFailure)
        assertTrue(
            MusicWireParser.parseNetwork("""{"music_version":"1","scripts":[{"url":"没协议"}]}""").isFailure,
        )
    }

    @Test
    fun `检测员产物能直接被客户端解析`() {
        // 定向检测员→合并器→下发口→客户端，四段共用一份形态；这里直接拿真产物跑一遍。
        val file = File("outputs/evidence/lx_probe/music_sources.json")
        if (!file.isFile) return
        val payload = MusicWireParser.parseNetwork(file.readText()).getOrThrow()
        assertTrue("清单不能是空池", payload.scripts.isNotEmpty())
        assertTrue("每条都得有 sha256", payload.scripts.all { it.sha256.isNotBlank() })
        assertTrue("每条都得是 http 直链", payload.scripts.all { it.url.startsWith("http") })
    }

    // ---- 酷狗完整曲库源（周杰伦 / 晴天）----

    @Test
    fun `出厂酷狗源盖过网易且能力齐全`() {
        val music = bundledMusic()
        val kugou = music.source("m-kugou")
        assertNotNull("必须内置酷狗源", kugou)
        val netease = music.source("m-netease")!!
        assertTrue("酷狗优先级要高于网易，主搜主源才会用酷狗完整曲库", kugou!!.priority > netease.priority)
        setOf(
            MusicCapability.SEARCH, MusicCapability.URL, MusicCapability.LYRIC,
            MusicCapability.ARTIST_SEARCH, MusicCapability.ARTIST_SONGS, MusicCapability.ARTIST_ALBUMS, MusicCapability.ARTIST_INFO,
            MusicCapability.ALBUM_SEARCH, MusicCapability.ALBUM_DETAIL, MusicCapability.ALBUM_INFO,
        ).forEach { assertTrue("酷狗源缺能力 $it", it in kugou.capabilities) }
        assertTrue(kugou.base.startsWith("https://"))
        kugou.endpoints.values.forEach { endpoint ->
            assertTrue("${endpoint.capability} 端点应走 https: ${endpoint.path}", endpoint.path.startsWith("https://"))
            endpoint.meta.values.forEach { path ->
                assertTrue("${endpoint.capability} meta 路径非法: $path", MusicJsonPath.isValidPath(path))
            }
        }
        assertEquals("kg", MusicKeys.platformOf(kugou.id))
    }

    @Test
    fun `字段变换拆文件名_大小写与封面归一`() {
        val root = org.json.JSONObject("""{"filename":"周杰伦 - 晴天 (Live)","hash":"B3A52A7A","album_name":"叶惠美"}""")
        assertEquals("周杰伦", MusicJsonPath.field(root, "filename#artist"))
        assertEquals("晴天 (Live)", MusicJsonPath.field(root, "filename#title"))
        assertEquals("b3a52a7a", MusicJsonPath.field(root, "hash#lower"))
        assertTrue(MusicJsonPath.isValidPath("filename#title"))
        assertFalse(MusicJsonPath.isValidPath("filename#bogus"))
        assertFalse(MusicJsonPath.isValidPath("#title"))
        assertEquals("https://imge.kugou.com/stdmusic/400/20230920/a.jpg", MusicKeys.coverUrl("http://imge.kugou.com/stdmusic/{size}/20230920/a.jpg"))
        assertEquals("https://singerimg.kugou.com/uploadpic/softhead/400/a.jpg", MusicKeys.coverUrl("http://singerimg.kugou.com/uploadpic/softhead/{size}/a.jpg"))
        assertEquals("https://a/b.jpg", MusicKeys.coverUrl("https://a/b.jpg"))
        assertNull(MusicKeys.coverUrl(" "))
        assertTrue(MusicKeys.publishTimeMs("2003-07-31 00:00:00") > 0L)
        assertEquals(1774409488576L, MusicKeys.publishTimeMs("1774409488576"))
    }

    @Test
    fun `酷狗搜索解析出原唱晴天与完整封面`() {
        val music = bundledMusic()
        val kugou = music.source("m-kugou")!!
        val body = """{"status":1,"errcode":0,"data":{"total":480,"info":[{"hash":"b3a52a7a958bf0aed0ebfba2e9a818b7","songname":"晴天","singername":"周杰伦","album_name":"叶惠美","album_id":"966846","duration":269,"filename":"周杰伦 - 晴天","trans_param":{"union_cover":"http://imge.kugou.com/stdmusic/{size}/20230920/20230920142503632013.jpg"}}]}}"""
        var requested = ""
        val repo = MusicRepository(listOf(kugou), transport = { url, _, _ -> requested = url; Result.success(body) })
        val tracks = kotlinx.coroutines.runBlocking { repo.search(kugou, "晴天") }.getOrThrow()
        assertTrue("应走酷狗搜歌接口: $requested", requested.startsWith("https://mobiles.kugou.com/api/v3/search/song?") && requested.contains("keyword=%E6%99%B4%E5%A4%A9"))
        assertEquals(1, tracks.size)
        val track = tracks.first()
        assertEquals("晴天", track.title)
        assertEquals("周杰伦", track.artist)
        assertEquals("叶惠美", track.album)
        assertEquals("966846", track.albumId)
        assertEquals("b3a52a7a958bf0aed0ebfba2e9a818b7", track.extId)
        assertEquals(269_000L, track.durationMs)
        assertEquals("https://imge.kugou.com/stdmusic/400/20230920/20230920142503632013.jpg", track.cover)
    }

    @Test
    fun `酷狗歌手歌曲专辑与资料解析`() {
        val music = bundledMusic()
        val kugou = music.source("m-kugou")!!
        val songBody = """{"status":1,"errcode":0,"data":{"total":1904,"info":[{"hash":"B3A52A7A958BF0AED0EBFBA2E9A818B7","filename":"周杰伦 - 晴天","album_name":"叶惠美","album_id":"966846","duration":269,"trans_param":{"union_cover":"http://imge.kugou.com/stdmusic/{size}/20230920/20230920142503632013.jpg"}}]}}"""
        var songUrl = ""
        val songsRepo = MusicRepository(listOf(kugou), transport = { url, _, _ -> songUrl = url; Result.success(songBody) })
        val songs = kotlinx.coroutines.runBlocking { songsRepo.artistSongs(kugou, "3520") }.getOrThrow()
        assertTrue("应走酷狗歌手歌曲接口: $songUrl", songUrl.contains("/api/v3/singer/song?") && songUrl.contains("singerid=3520"))
        assertEquals(1, songs.size)
        val song = songs.first()
        assertEquals("晴天", song.title)
        assertEquals("周杰伦", song.artist)
        assertEquals("叶惠美", song.album)
        assertEquals("966846", song.albumId)
        assertEquals("b3a52a7a958bf0aed0ebfba2e9a818b7", song.extId)
        assertEquals(269_000L, song.durationMs)
        assertTrue(song.cover!!.startsWith("https://imge.kugou.com/stdmusic/400/"))

        val albumBody = """{"status":1,"errcode":0,"data":{"total":49,"info":[{"albumid":179652761,"albumname":"太阳之子","singername":"周杰伦","singerid":3520,"songcount":13,"publishtime":"2026-03-25 00:00:00","imgurl":"http://imge.kugou.com/stdmusic/{size}/20260325/a.jpg"}]}}"""
        val albumsRepo = MusicRepository(listOf(kugou), transport = { _, _, _ -> Result.success(albumBody) })
        val full = kotlinx.coroutines.runBlocking { albumsRepo.artistAlbums(kugou, "3520") }.getOrThrow()
        assertEquals(49, full.artist.albumCount)
        assertEquals(1, full.albums.size)
        val album = full.albums.first()
        assertEquals("太阳之子", album.name)
        assertEquals("3520", album.artistId)
        assertEquals(13, album.songCount)
        assertTrue(album.publishTimeMs > 0L)
        assertEquals("https://imge.kugou.com/stdmusic/400/20260325/a.jpg", album.cover)

        val infoBody = """{"status":1,"errcode":0,"data":{"singername":"周杰伦","songcount":1904,"albumcount":49,"alias":"","imgurl":"http://singerimg.kugou.com/uploadpic/softhead/{size}/a.jpg","intro":"华语流行歌手"}}"""
        val infoRepo = MusicRepository(listOf(kugou), transport = { _, _, _ -> Result.success(infoBody) })
        val info = kotlinx.coroutines.runBlocking { infoRepo.artistInfo(kugou, "3520") }
        assertNotNull(info)
        assertEquals("周杰伦", info!!.name)
        assertEquals(1904, info.songCount)
        assertEquals(49, info.albumCount)
        assertEquals("华语流行歌手", info.description)
        assertEquals("https://singerimg.kugou.com/uploadpic/softhead/400/a.jpg", info.avatar)
    }

    @Test
    fun `酷狗专辑详情合并专辑资料且歌词带时长`() {
        val music = bundledMusic()
        val kugou = music.source("m-kugou")!!
        val songBody = """{"status":1,"errcode":0,"data":{"total":11,"info":[{"hash":"DBC0207490EB51153EF933EF5A7E98E4","filename":"周杰伦 - 以父之名","album_id":"966846","duration":342,"trans_param":{"union_cover":"http://imge.kugou.com/stdmusic/{size}/20230920/cover.jpg"}},{"hash":"ABC","filename":"周杰伦 - 晴天","album_id":"966846","duration":269}]}}"""
        val infoBody = """{"status":1,"errcode":0,"data":{"albumname":"叶惠美","singername":"周杰伦","singerid":3520,"songcount":0,"publishtime":"2003-07-31 00:00:00","imgurl":"http://imge.kugou.com/stdmusic/{size}/20230920/cover.jpg","intro":"周杰伦第四张专辑"}}"""
        val calls = mutableListOf<String>()
        val bodies = mutableListOf(songBody, infoBody)
        val repo = MusicRepository(listOf(kugou), transport = { url, _, _ -> calls += url; Result.success(bodies.removeAt(0)) })
        val full = kotlinx.coroutines.runBlocking { repo.albumDetail(kugou, "966846") }.getOrThrow()
        assertEquals(2, calls.size)
        assertTrue(calls[0].contains("/api/v3/album/song?") && calls[0].contains("albumid=966846"))
        assertTrue(calls[1].contains("/api/v3/album/info?") && calls[1].contains("albumid=966846"))
        assertEquals("叶惠美", full.album.name)
        assertEquals("周杰伦", full.album.artist)
        assertEquals("3520", full.album.artistId)
        assertEquals("周杰伦第四张专辑", full.description)
        assertEquals("https://imge.kugou.com/stdmusic/400/20230920/cover.jpg", full.album.cover)
        assertTrue(full.album.publishTimeMs > 0L)
        assertEquals(2, full.album.songCount)
        assertEquals(2, full.songs.size)
        assertEquals("以父之名", full.songs[0].title)
        assertEquals("周杰伦", full.songs[0].artist)
        assertEquals("dbc0207490eb51153ef933ef5a7e98e4", full.songs[0].extId)
        assertEquals("晴天", full.songs[1].title)
        assertNull(full.songs[1].cover)

        var lyricUrl = ""
        val lyricRepo = MusicRepository(listOf(kugou), transport = { url, _, _ -> lyricUrl = url; Result.success("[ti:晴天]\r\n[00:00.00]晴天 - 周杰伦\r\n") })
        val track = MusicTrack("k", "m-kugou", "b3a52a7a958bf0aed0ebfba2e9a818b7", "晴天", "周杰伦", "叶惠美", 269_000L)
        val lyric = kotlinx.coroutines.runBlocking { lyricRepo.lyric(kugou, track) }
        assertNotNull(lyric)
        assertTrue("歌词请求要带 timelength: $lyricUrl", lyricUrl.startsWith("https://m.kugou.com/app/i/krc.php?") && lyricUrl.contains("timelength=269000"))
        assertTrue(lyric!!.raw.contains("晴天"))

        var playUrl = ""
        val playRepo = MusicRepository(listOf(kugou), transport = { url, _, _ -> playUrl = url; Result.success("""{"url":"","status":0,"error":"需要付费"}""") })
        assertNull("付费曲取址返回空要当拿不到，留给洛雪脚本兜底", kotlinx.coroutines.runBlocking { playRepo.playTarget(kugou, track, MusicQuality.HIGH) })
        assertTrue(playUrl.contains("/app/i/getSongInfo.php"))
        val freeRepo = MusicRepository(listOf(kugou), transport = { _, _, _ -> Result.success("""{"url":"https://fs.kugou.com/a.mp3"}""") })
        assertEquals("https://fs.kugou.com/a.mp3", kotlinx.coroutines.runBlocking { freeRepo.playTarget(kugou, track, MusicQuality.HIGH) }?.url)
    }
}
