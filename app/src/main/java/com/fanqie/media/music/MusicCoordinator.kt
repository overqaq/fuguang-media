package com.fanqie.media.music
import android.content.Context
import android.util.Log
import androidx.media3.common.*
import androidx.media3.session.MediaController
import com.fanqie.media.core.CoreConstants
import com.fanqie.media.data.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONObject
class MusicCoordinator(
    context: Context, private val scope: CoroutineScope, historyDao: HistoryDao?, favoriteDao: FavoriteDao?,
    private val transport: MusicTransport = OkHttpMusicTransport()) {
    private val appContext = context.applicationContext
    private val prefs = MusicPrefs(appContext)
    private val sourceStore = MusicSourceStore(appContext)
    private val store = MusicStore(historyDao, favoriteDao)
    private val queueMachine = MusicQueueMachine()
    private val lxStore = com.fanqie.media.music.lx.LxSourceStore(appContext)
    private val lxEngine = com.fanqie.media.music.lx.LxEngine(lxStore)
    private val started = AtomicBoolean(false)
    private var repository = MusicRepository(emptyList(), transport)
    private var pool: MusicPoolCoordinator? = null
    private var charts: List<MusicChart> = emptyList()
    private val chartCache = ConcurrentHashMap<String, List<MusicTrack>>()
    private var controller: MediaController? = null
    private var connecting = false
    private var ticker: Job? = null
    private var resolving: Job? = null
    private var lastErrorSource: String? = null
    private var searchJob: Job? = null
    private var artistSearchJob: Job? = null
    private var albumSearchJob: Job? = null
    private var artistPageJob: Job? = null
    private var albumPageJob: Job? = null
    private val _state = MutableStateFlow(MusicUiState(quality = prefs.quality(), lyricOn = prefs.lyricEnabled()))
    val state: StateFlow<MusicUiState> = _state.asStateFlow()
    val poolState: StateFlow<MusicPoolState> get() = pool?.state ?: EMPTY_POOL_STATE
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            val subscription = withTimeoutOrNull(LOAD_BUDGET_MS) { loadSubscription() }
            if (subscription == null) {
                _state.update { it.copy(error = "音源订阅读取失败") }
                return@launch
            }
            val merged = sourceStore.merge(subscription.sources)
            repository = MusicRepository(merged, transport)
            _state.update {
                it.copy(
                    charts = subscription.charts,
                    chartId = subscription.charts.firstOrNull()?.id,
                    sources = merged.map { source -> source.id to source.name },
                    lxScripts = lxScripts(),)
            }
            charts = subscription.charts
            val coordinator = MusicPoolCoordinator(appContext, scope, repository, prefs, subscription.hitProbes)
            pool = coordinator
            coordinator.start()
            selectChart(_state.value.chartId)
            refreshProfile()
            refreshDispatch()
        }
    }
    fun refreshDispatch() {
        scope.launch {
            delay(DISPATCH_DELAY_MS)
            val (applied, remoteSub) = MusicRemoteDelivery(appContext).refreshUnified(lxStore)
            if (remoteSub != null && remoteSub.sources.isNotEmpty()) {
                val merged = sourceStore.merge(remoteSub.sources)
                repository = MusicRepository(merged, transport)
                val nextCharts = remoteSub.charts.ifEmpty { charts }
                charts = nextCharts
                _state.update {
                    it.copy(
                        charts = nextCharts,
                        sources = merged.map { source -> source.id to source.name },
                        lxScripts = lxScripts(),
                    )
                }
            }
            if (applied > 0) {
                lxEngine.release()
                _state.update { it.copy(lxScripts = lxScripts()) }
            }
        }
    }
    fun selectChart(chartId: String?) {
        val chart = charts.firstOrNull { it.id == chartId } ?: charts.firstOrNull()
        if (chart == null) {
            _state.update { it.copy(chartId = null, chartLoading = false, chartTracks = emptyList(), error = null) }
            return
        }
        val cached = chartCache[chart.id]
        _state.update { it.copy(chartId = chart.id, chartLoading = cached == null, chartTracks = cached.orEmpty(), error = null) }
        scope.launch {
            val source = repository.source(chart.sourceId) ?: repository.sources().firstOrNull()
            val result = source?.let { repository.chart(it, chart) }
            val fresh = result?.getOrNull().orEmpty()
            if (fresh.isNotEmpty()) chartCache[chart.id] = fresh
            _state.update { current ->
                if (current.chartId != chart.id) current else current.copy(
                    chartLoading = false, chartTracks = if (fresh.isNotEmpty()) fresh else current.chartTracks,
                    error = if (result?.isFailure == true && current.chartTracks.isEmpty()) "榜单加载失败，换个源或重试" else null)
            }
        }
    }
    fun search(query: String) {
        val cleaned = MusicKeys.searchQuery(query)
        searchJob?.cancel()
        _state.update {
            it.copy(
                query = cleaned, searchLoading = true, searchTracks = emptyList(), searchPartial = false,
                searchArtists = emptyList(), searchAlbums = emptyList(), error = null)
        }
        if (cleaned.isBlank()) {
            _state.update { it.copy(searchLoading = false) }
            return
        }
        searchJob = scope.launch {
            val available = repository.sources().filter { it.id !in prefs.disabledSources() }.filter { it.endpoint(MusicCapability.SEARCH) != null }
                .take(MAX_SEARCH_SOURCES)
            val artistSource = capabilitySource(MusicCapability.ARTIST_SEARCH)
            val albumSource = capabilitySource(MusicCapability.ALBUM_SEARCH)
            coroutineScope {
                var artistSnapshot: List<MusicArtist> = emptyList()
                var albumSnapshot: List<MusicAlbum> = emptyList()
                val artistsDeferred = async {
                    artistSource?.let { source ->
                        withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.searchArtists(source, cleaned) }?.getOrNull().orEmpty()
                    }.orEmpty()
                }
                val albumsDeferred = async {
                    albumSource?.let { source ->
                        withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.searchAlbums(source, cleaned) }?.getOrNull().orEmpty()
                    }.orEmpty()
                }
                launch {
                    val raw = artistsDeferred.await()
                    artistSnapshot = raw
                    Log.i(TAG, "MUSIC_SEARCH_ARTISTS q=$cleaned hits=${raw.size}")
                    if (raw.isNotEmpty()) {
                        _state.update { current ->
                            if (current.query != cleaned) current else current.copy(
                                searchArtists = MusicSearchRank.mergeArtists(raw, current.searchTracks, cleaned))
                        }
                    }
                }
                launch {
                    val raw = albumsDeferred.await()
                    albumSnapshot = raw
                    Log.i(TAG, "MUSIC_SEARCH_ALBUMS q=$cleaned hits=${raw.size}")
                    if (raw.isNotEmpty()) {
                        _state.update { current ->
                            if (current.query != cleaned) current else current.copy(
                                searchAlbums = MusicSearchRank.mergeAlbums(raw, current.searchTracks, cleaned))
                        }
                    }
                }
                val bySource = HashMap<String, List<MusicTrack>>()
                val tracks = mutableListOf<MusicTrack>()
                val indexByKey = HashMap<String, Int>()
                val failures = mutableListOf<String>()
                val results = Channel<Pair<String, Result<List<MusicTrack>>?>>(Channel.UNLIMITED)
                val primaryId = available.firstOrNull()?.id
                val primaryReady = CompletableDeferred<Unit>()
                if (primaryId == null) primaryReady.complete(Unit)
                var enrichApplied = false
                var canonicalPrefix: List<MusicTrack> = emptyList()
                var canonicalKeys: Set<String> = emptySet()
                val enrichJob = launch {
                    val rawArtists = artistsDeferred.await()
                    val rawAlbums = albumsDeferred.await()
                    primaryReady.await()
                    if (_state.value.query != cleaned) return@launch
                    val canonical = enrichSearch(cleaned, rawArtists, artistSource?.id, albumSource?.id)
                    canonicalPrefix = canonical
                    canonicalKeys = canonical.map { it.stableKey }.toSet()
                    enrichApplied = true
                }
                available.forEach { source ->
                    launch {
                        val result = withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.search(source, cleaned) }
                        results.send(source.id to result)
                    }
                }
                repeat(available.size) { received ->
                    val (id, result) = results.receive()
                    val list = result?.getOrNull()
                    if (list == null) failures += id else bySource[id] = list
                    // 按源优先级重建列表：主源（酷狗）晚到也不能让先到的副源翻唱压在原唱前面。
                    tracks.clear()
                    indexByKey.clear()
                    available.forEach { source ->
                        bySource[source.id].orEmpty().forEach { track ->
                            val existingIndex = indexByKey[track.stableKey]
                            if (existingIndex == null) {
                                indexByKey[track.stableKey] = tracks.size
                                tracks += track
                            } else {
                                val existing = tracks[existingIndex]
                                tracks[existingIndex] = existing.copy(
                                    cover = existing.cover ?: track.cover,
                                    album = existing.album.ifBlank { track.album },
                                    artist = existing.artist.ifBlank { track.artist },
                                    durationMs = if (existing.durationMs > 0L) existing.durationMs else track.durationMs,
                                    playUrlHint = existing.playUrlHint ?: track.playUrlHint,
                                    lyricHint = existing.lyricHint ?: track.lyricHint,
                                    artistId = existing.artistId ?: track.artistId,
                                    albumId = existing.albumId ?: track.albumId,
                                )
                            }
                        }
                    }
                    val last = received == available.size - 1
                    Log.i(TAG, "MUSIC_SEARCH_STEP q=$cleaned source=$id ok=${list != null} hits=${list?.size ?: 0} total=${tracks.size}")
                    val enriched = enrichApplied
                    val rankedTracks = MusicSearchRank.rankTracks(tracks, cleaned)
                    val displayTracks = if (enriched) canonicalPrefix + rankedTracks.filterNot { it.stableKey in canonicalKeys } else rankedTracks
                    _state.update { current ->
                        if (current.query != cleaned) current else current.copy(
                            searchTracks = displayTracks, searchLoading = !last,
                            searchPartial = last && failures.isNotEmpty(),
                            searchArtists = if (enriched) current.searchArtists else MusicSearchRank.mergeArtists(artistSnapshot, tracks, cleaned),
                            searchAlbums = if (enriched) current.searchAlbums else MusicSearchRank.mergeAlbums(albumSnapshot, tracks, cleaned),
                            error = if (last && tracks.isEmpty() && failures.isNotEmpty()) "所有源都没搜到" else null)
                    }
                    if (id == primaryId || last || (list != null && primaryId in failures)) primaryReady.complete(Unit)
                }
                val rawArtists = artistsDeferred.await()
                val rawAlbums = albumsDeferred.await()
                Log.i(TAG, "MUSIC_SEARCH q=$cleaned fanout=${available.size} ok=${available.size - failures.size} hits=${tracks.size} partial=${failures.isNotEmpty()} artists=${rawArtists.size} albums=${rawAlbums.size}")
                if (!enrichApplied) {
                    val mergedArtists = MusicSearchRank.mergeArtists(rawArtists, tracks, cleaned)
                    val mergedAlbums = MusicSearchRank.mergeAlbums(rawAlbums, tracks, cleaned)
                    _state.update { current ->
                        if (current.query != cleaned) current else current.copy(
                            searchLoading = false, searchTracks = MusicSearchRank.rankTracks(tracks, cleaned), searchPartial = failures.isNotEmpty(),
                            searchArtists = mergedArtists, searchAlbums = mergedAlbums,
                            error = if (tracks.isEmpty() && mergedArtists.isEmpty() && mergedAlbums.isEmpty() && failures.isNotEmpty()) "所有源都没搜到" else null)
                    }
                } else {
                    _state.update { current ->
                        if (current.query != cleaned) current else current.copy(
                            searchLoading = false, searchPartial = failures.isNotEmpty(),
                            error = if (tracks.isEmpty() && current.searchArtists.isEmpty() && current.searchAlbums.isEmpty() && failures.isNotEmpty()) "所有源都没搜到" else null)
                    }
                }
                enrichJob.join()
            }
        }
    }
    private suspend fun enrichSearch(cleaned: String, rawArtists: List<MusicArtist>, artistSourceId: String?, albumSourceId: String?): List<MusicTrack> {
        val snapshotTracks = _state.value.searchTracks
        val topTrack = snapshotTracks.firstOrNull()
        val artistSource = capabilitySource(MusicCapability.ARTIST_SEARCH, artistSourceId)
        var artists = rawArtists.toMutableList()
        val songQuery = topTrack != null && MusicSearchRank.titleMatches(topTrack.title, cleaned)
        val exactArtist = artists.firstOrNull { MusicKeys.normalize(it.name) == MusicKeys.normalize(cleaned) }
        var discovered: MusicArtist? = null
        if (songQuery && topTrack != null && topTrack.artist.isNotBlank()) {
            // 酷狗搜歌结果不带 singerid：用歌手名反查一次，歌手分区才能点进主页。
            val known = artists.firstOrNull { MusicKeys.normalize(it.name) == MusicKeys.normalize(topTrack.artist) }
            if (known != null) {
                discovered = known
                artists.remove(known)
                artists.add(0, known)
            } else {
                val looked = artistSource?.let { src ->
                    withTimeoutOrNull(ENRICH_BUDGET_MS) { repository.searchArtists(src, topTrack.artist, limit = 5) }?.getOrNull().orEmpty()
                }.orEmpty()
                val hit = looked.firstOrNull { MusicKeys.normalize(it.name) == MusicKeys.normalize(topTrack.artist) }
                    ?: looked.firstOrNull { MusicSearchRank.nameMatches(it.name, topTrack.artist) }
                if (hit != null) {
                    discovered = hit
                    artists.add(0, hit)
                    Log.i(TAG, "MUSIC_SEARCH_ARTIST_LOOKUP q=$cleaned artist=${topTrack.artist} id=${hit.id} source=${hit.sourceId}")
                }
            }
        }
        val topArtist: MusicArtist = when {
            // 搜歌时以曲目歌手为准：搜「晴天」歌手搜索会混进同名的「晴天。」，不能让它顶掉周杰伦。
            songQuery && discovered != null -> discovered
            exactArtist != null -> exactArtist
            discovered != null -> discovered
            artists.isNotEmpty() -> artists.first()
            else -> return emptyList()
        }
        val artistMatches = if (songQuery && discovered != null) false else exactArtist != null || (!songQuery && MusicSearchRank.nameMatches(topArtist.name, cleaned))
        val baseSourceId = topArtist.sourceId.ifBlank { artistSourceId ?: albumSourceId ?: "" }
        val infoBase = if (topArtist.sourceId.isNotBlank()) sameSourceFor(MusicCapability.ARTIST_INFO, topArtist.sourceId) else capabilitySource(MusicCapability.ARTIST_INFO)
        val info = if (infoBase != null) withTimeoutOrNull(ENRICH_BUDGET_MS) { repository.artistInfo(infoBase, topArtist.id) } else null
        val enrichedTop = topArtist.copy(
            name = topArtist.name.ifBlank { info?.name.orEmpty() },
            avatar = topArtist.avatar ?: info?.avatar,
            alias = topArtist.alias.ifBlank { info?.alias.orEmpty() },
            songCount = topArtist.songCount.takeIf { it > 0 } ?: info?.songCount ?: 0,
            albumCount = topArtist.albumCount.takeIf { it > 0 } ?: info?.albumCount ?: 0,
            description = topArtist.description.ifBlank { info?.description.orEmpty() },
        )
        var extraAlbums: List<MusicAlbum> = emptyList()
        var canonical: List<MusicTrack> = emptyList()
        if (artistMatches) {
            val albumBase = capabilitySource(MusicCapability.ARTIST_ALBUMS, baseSourceId)
            if (albumBase != null) {
                extraAlbums = withTimeoutOrNull(ENRICH_BUDGET_MS) { repository.artistAlbums(albumBase, enrichedTop.id, limit = 12) }?.getOrNull()?.albums.orEmpty()
            }
            Log.i(TAG, "MUSIC_SEARCH_ARTIST_ALBUMS q=$cleaned artist=${enrichedTop.name} hits=${extraAlbums.size}")
        } else {
            val songBase = capabilitySource(MusicCapability.ARTIST_SONGS, baseSourceId)
            if (songBase != null) {
                val top = withTimeoutOrNull(ENRICH_BUDGET_MS) { repository.artistSongs(songBase, enrichedTop.id) }?.getOrNull().orEmpty()
                canonical = top.filter { MusicSearchRank.titleMatches(it.title, cleaned) }.take(3).map { track ->
                    if (MusicKeys.normalize(track.artist) == MusicKeys.normalize(enrichedTop.name)) track.copy(artistId = enrichedTop.id) else track
                }
            }
            Log.i(TAG, "MUSIC_SEARCH_CANONICAL q=$cleaned artist=${enrichedTop.name} hits=${canonical.size}")
        }
        val searched = if ((discovered != null && !artistMatches) || exactArtist != null) {
            // 搜歌只挂歌曲所属歌手；精确命中歌手名时也只留这一位，别把「十分想见周杰伦」这类路人号排一排。
            listOf(enrichedTop)
        } else {
            listOf(enrichedTop) + artists.filterNot { it.id == enrichedTop.id }.take(3)
        }
        _state.update { current ->
            if (current.query != cleaned) return@update current
            val artistKey = MusicKeys.normalize(enrichedTop.name)
            fun artistIdFor(name: String): String? =
                if (enrichedTop.id.isNotBlank() && artistKey.isNotBlank() && MusicKeys.normalize(name) == artistKey) enrichedTop.id else null
            val keys = canonical.map { it.stableKey }.toSet()
            val baseTracks = current.searchTracks.map { track ->
                val artistId = track.artistId ?: artistIdFor(track.artist)
                if (artistId != track.artistId) track.copy(artistId = artistId) else track
            }
            val mergedTracks = canonical + baseTracks.filter { it.stableKey !in keys }
            val albumSeeds = (current.searchAlbums + extraAlbums).map { album ->
                if (album.artistId == null) { val id = artistIdFor(album.artist); if (id != null) album.copy(artistId = id) else album } else album
            }
            val canonicalAlbumId = canonical.firstOrNull()?.albumId
            val rankedAlbums = MusicSearchRank.mergeAlbums(albumSeeds, mergedTracks, cleaned)
            // 原唱所在专辑和该歌手的专辑排在翻唱专辑前面。
            val mergedAlbums = rankedAlbums.sortedByDescending { album ->
                when {
                    canonicalAlbumId != null && album.id == canonicalAlbumId -> 2
                    artistKey.isNotBlank() && MusicKeys.normalize(album.artist) == artistKey -> 1
                    else -> 0
                }
            }
            val mergedArtists = if (songQuery && discovered != null) listOf(enrichedTop) else MusicSearchRank.mergeArtists(searched, mergedTracks, cleaned)
            current.copy(searchTracks = mergedTracks, searchAlbums = mergedAlbums, searchArtists = mergedArtists)
        }
        return canonical
    }
    private fun capabilitySource(capability: MusicCapability, preferId: String? = null): MusicSourceConfig? {
        val enabled = repository.sources().filter { it.id !in prefs.disabledSources() && it.endpoint(capability) != null }
        return enabled.firstOrNull { it.id == preferId } ?: enabled.firstOrNull()
    }
    /** 只在指定源自己支持该能力时才用它，避免拿 A 源的歌手 id 去请求 B 源接口。 */
    private fun sameSourceFor(capability: MusicCapability, sourceId: String): MusicSourceConfig? {
        if (sourceId.isBlank() || sourceId in prefs.disabledSources()) return null
        return repository.source(sourceId)?.takeIf { it.endpoint(capability) != null }
    }
    fun searchArtists(rawQuery: String) {
        val query = rawQuery.trim()
        artistSearchJob?.cancel()
        if (query.isBlank()) {
            _state.update { it.copy(artistQuery = "", artistLoading = false, artistSearched = false, artists = emptyList(), artistError = null) }
            return
        }
        _state.update { it.copy(artistQuery = query, artistLoading = true, artistSearched = true, artists = emptyList(), artistError = null) }
        artistSearchJob = scope.launch {
            val source = capabilitySource(MusicCapability.ARTIST_SEARCH)
            if (source == null) {
                _state.update { if (it.artistQuery != query) it else it.copy(artistLoading = false, artistError = "当前音乐源不支持搜歌手") }
                return@launch
            }
            val result = withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.searchArtists(source, query) }
            val list = result?.getOrNull()
            Log.i(TAG, "MUSIC_ARTIST_SEARCH q=$query source=${source.id} hits=${list?.size ?: -1} ok=${list != null}")
            _state.update {
                if (it.artistQuery != query) it else it.copy(
                    artistLoading = false, artists = list.orEmpty(),
                    artistError = if (list == null) "搜歌手失败，重试一下" else if (list.isEmpty()) "没搜到这位歌手" else null)
            }
        }
    }
    fun searchAlbums(rawQuery: String) {
        val query = rawQuery.trim()
        albumSearchJob?.cancel()
        if (query.isBlank()) {
            _state.update { it.copy(albumQuery = "", albumLoading = false, albumSearched = false, albums = emptyList(), albumError = null) }
            return
        }
        _state.update { it.copy(albumQuery = query, albumLoading = true, albumSearched = true, albums = emptyList(), albumError = null) }
        albumSearchJob = scope.launch {
            val source = capabilitySource(MusicCapability.ALBUM_SEARCH)
            if (source == null) {
                _state.update { if (it.albumQuery != query) it else it.copy(albumLoading = false, albumError = "当前音乐源不支持搜专辑") }
                return@launch
            }
            val result = withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.searchAlbums(source, query) }
            val list = result?.getOrNull()
            Log.i(TAG, "MUSIC_ALBUM_SEARCH q=$query source=${source.id} hits=${list?.size ?: -1} ok=${list != null}")
            _state.update {
                if (it.albumQuery != query) it else it.copy(
                    albumLoading = false, albums = list.orEmpty(),
                    albumError = if (list == null) "搜专辑失败，重试一下" else if (list.isEmpty()) "没搜到这张专辑" else null)
            }
        }
    }
    fun openArtist(artistId: String, sourceId: String? = null, nameHint: String = "", avatarHint: String? = null) {
        if (artistId.isBlank()) return
        artistPageJob?.cancel()
        _state.update {
            it.copy(
                artistPage = MusicArtistUi(artist = MusicArtist(id = artistId, name = nameHint, avatar = avatarHint, sourceId = sourceId.orEmpty()), loading = true),
                artistTop = true)
        }
        artistPageJob = scope.launch {
            val source = capabilitySource(MusicCapability.ARTIST_SONGS, sourceId)
            if (source == null) {
                _state.update { current -> current.artistPage?.takeIf { it.artist.id == artistId }?.let { current.copy(artistPage = it.copy(loading = false, failed = true)) } ?: current }
                return@launch
            }
            coroutineScope {
                val songsDeferred = async { withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.artistSongs(source, artistId) } }
                val albumsDeferred = async { withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.artistAlbums(source, artistId) } }
                val infoDeferred = async {
                    val infoBase = sameSourceFor(MusicCapability.ARTIST_INFO, source.id)
                    infoBase?.let { base -> withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.artistInfo(base, artistId) } }
                }
                val songs = songsDeferred.await()?.getOrNull()
                val albumsFull = albumsDeferred.await()?.getOrNull()
                val info = infoDeferred.await()
                val fullArtist = albumsFull?.artist
                Log.i(TAG, "MUSIC_ARTIST_OPEN id=$artistId source=${source.id} songs=${songs?.size ?: -1} albums=${albumsFull?.albums?.size ?: -1} info=${info != null}")
                _state.update { current ->
                    val page = current.artistPage ?: return@update current
                    if (page.artist.id != artistId) return@update current
                    val merged = page.artist.copy(
                        name = page.artist.name.ifBlank { info?.name.orEmpty() }.ifBlank { fullArtist?.name.orEmpty() }.ifBlank { nameHint },
                        avatar = page.artist.avatar ?: info?.avatar ?: fullArtist?.avatar,
                        alias = info?.alias?.takeIf { it.isNotBlank() } ?: fullArtist?.alias.orEmpty(),
                        songCount = info?.songCount?.takeIf { it > 0 } ?: fullArtist?.songCount ?: 0,
                        albumCount = info?.albumCount?.takeIf { it > 0 } ?: fullArtist?.albumCount ?: 0,
                        description = info?.description.orEmpty(),
                        sourceId = source.id)
                    current.copy(artistPage = page.copy(
                        artist = merged, loading = false, songs = songs.orEmpty(), albums = albumsFull?.albums.orEmpty(),
                        failed = songs == null && albumsFull == null && info == null))
                }
            }
        }
    }
    fun closeArtist() {
        artistPageJob?.cancel()
        _state.update { it.copy(artistPage = null) }
    }
    fun openAlbum(albumId: String, sourceId: String? = null, nameHint: String = "", coverHint: String? = null, artistHint: String = "", artistIdHint: String? = null) {
        if (albumId.isBlank()) return
        albumPageJob?.cancel()
        _state.update {
            it.copy(
                albumPage = MusicAlbumUi(album = MusicAlbum(id = albumId, name = nameHint, cover = coverHint, artist = artistHint, artistId = artistIdHint, sourceId = sourceId.orEmpty()), loading = true),
                artistTop = false)
        }
        albumPageJob = scope.launch {
            val source = capabilitySource(MusicCapability.ALBUM_DETAIL, sourceId)
            if (source == null) {
                _state.update { current -> current.albumPage?.takeIf { it.album.id == albumId }?.let { current.copy(albumPage = it.copy(loading = false, failed = true)) } ?: current }
                return@launch
            }
            val outcome = withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.albumDetail(source, albumId) }
            val full = outcome?.getOrNull()
            Log.i(TAG, "MUSIC_ALBUM_OPEN id=$albumId source=${source.id} songs=${full?.songs?.size ?: -1} ok=${full != null} err=${outcome?.exceptionOrNull()?.let { "${it.javaClass.simpleName}:${it.message}" } ?: if (outcome == null) "timeout" else ""}")
            _state.update { current ->
                val page = current.albumPage ?: return@update current
                if (page.album.id != albumId) return@update current
                if (full == null) {
                    current.copy(albumPage = page.copy(loading = false, failed = true))
                } else {
                    val merged = page.album.copy(
                        name = full.album.name.ifBlank { page.album.name },
                        cover = page.album.cover ?: full.album.cover,
                        artist = full.album.artist.ifBlank { page.album.artist },
                        artistId = full.album.artistId ?: page.album.artistId,
                        publishTimeMs = full.album.publishTimeMs.takeIf { it > 0L } ?: page.album.publishTimeMs,
                        songCount = full.album.songCount.takeIf { it > 0 } ?: page.album.songCount,
                        sourceId = source.id)
                    val songs = full.songs.map { track ->
                        track.copy(
                            album = track.album.ifBlank { merged.name },
                            cover = track.cover ?: merged.cover,
                            artist = track.artist.ifBlank { merged.artist },
                            artistId = track.artistId ?: merged.artistId,
                        )
                    }
                    current.copy(albumPage = page.copy(album = merged, description = full.description, songs = songs, loading = false, failed = false))
                }
            }
        }
    }
    fun closeAlbum() {
        albumPageJob?.cancel()
        _state.update { it.copy(albumPage = null) }
    }
    fun play(tracks: List<MusicTrack>, index: Int = 0) {
        if (tracks.isEmpty()) return
        resolving?.cancel()
        queueMachine.setQueue(tracks, index)
        _state.update {
            it.copy(
                active = true, queue = tracks, queueIndex = index, current = tracks.getOrNull(index), error = null, positionMs = 0L,
                durationMs = tracks.getOrNull(index)?.durationMs ?: 0L)
        }
        scope.launch {
            val track = tracks.getOrNull(index) ?: return@launch
            val target = resolveTarget(track, _state.value.quality)
            if (target == null) {
                _state.update { it.copy(error = "没有源能播整首（VIP 曲只有试听），换个源或换个版本试试", active = false) }
                return@launch
            }
            val session = ensureController() ?: run {
                _state.update { it.copy(error = "播放服务未就绪，重试", active = false) }
                return@launch
            }
            applyMode(session)
            session.setMediaItem(session.mediaItemOf(track, target))
            session.prepare()
            session.playWhenReady = true
            Log.i(TAG, "MUSIC_PLAY source=${target.sourceId} track=${track.title} quality=${target.quality.name} host=${target.url.substringAfter("://").substringBefore('/')}")
            _state.update { it.copy(quality = target.quality, buffering = true) }
            store.recordPlay(track)
            loadLyric(track)
            resolving = launch { fillQueue(tracks, index, target.sourceId) }
        }
    }
    fun playFromStore(track: MusicTrack) {
        scope.launch {
            val query = "${track.title} ${track.artist}".trim()
            val sources = repository.sources().filter { it.id !in prefs.disabledSources() }.take(MAX_SEARCH_SOURCES)
            val outcomes = coroutineScope {
                sources.map { source ->
                    async {
                        source to withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.search(source, query) }
                    }
                }.awaitAll()
            }
            val match = outcomes.firstNotNullOfOrNull { (source, result) ->
                result?.getOrNull()?.firstOrNull { it.stableKey == track.stableKey } ?: result?.getOrNull()?.firstOrNull()
            }
            if (match == null) {
                _state.update { it.copy(error = "这首在当前源里找不到了") }
                return@launch
            }
            play(listOf(match), 0)
        }
    }
    fun togglePlay() {
        val session = controller ?: return
        session.playWhenReady = !session.playWhenReady
        _state.update { it.copy(playing = session.playWhenReady) }
    }
    fun next() = advance(auto = false)
    fun previous() {
        val session = controller
        if (session != null && session.currentPosition > 3_000L) {
            session.seekTo(0L)
            _state.update { it.copy(positionMs = 0L) }
            return
        }
        queueMachine.previous() ?: return
        replayCurrent()
    }
    private fun advance(auto: Boolean) {
        val track = queueMachine.next(auto = auto)
        if (track == null) {
            controller?.pause()
            _state.update { it.copy(playing = false) }
            return
        }
        replayCurrent()
    }
    private fun replayCurrent() {
        val queue = _state.value.queue
        val index = queueMachine.index
        if (index !in queue.indices) return
        play(queue, index)
    }
    fun seek(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = positionMs) }
    }
    fun cycleMode() {
        val mode = queueMachine.cycleMode()
        prefs.setPlayMode(mode)
        controller?.let { applyMode(it) }
        _state.update { it.copy(mode = mode) }
    }
    fun setQuality(quality: MusicQuality) {
        val track = _state.value.current ?: return
        prefs.setQuality(quality)
        _state.update { it.copy(quality = quality) }
        scope.launch {
            val target = resolveTarget(track, quality) ?: return@launch
            val session = controller ?: return@launch
            val position = session.currentPosition
            val index = session.currentMediaItemIndex
            session.removeMediaItem(index)
            session.addMediaItem(index, session.mediaItemOf(track, target))
            session.seekTo(index, position)
            _state.update { it.copy(quality = target.quality) }
        }
    }
    fun toggleLyric() {
        val next = !_state.value.lyricOn
        prefs.setLyricEnabled(next)
        _state.update { it.copy(lyricOn = next) }
    }
    fun toggleFavorite(track: MusicTrack) {
        scope.launch {
            val nowFavorite = store.toggleFavorite(track)
            val keys = store.favoriteKeys()
            _state.update {
                it.copy(
                    favoriteKeys = keys,
                    favorites = if (nowFavorite) it.favorites + track else it.favorites.filterNot { item -> item.stableKey == track.stableKey },)
            }
        }
    }
    fun refreshProfile() {
        scope.launch {
            _state.update { it.copy(favorites = store.favorites(), history = store.history(HISTORY_LIMIT), favoriteKeys = store.favoriteKeys()) }
        }
    }
    fun toggleSource(id: String, enabled: Boolean) {
        pool?.setSourceEnabled(id, enabled)
        _state.update { it.copy(sourceDisabled = prefs.disabledSources()) }
    }
    fun addSource(source: MusicSourceConfig): Result<Unit> = sourceStore.add(source).also {
            if (it.isSuccess) {
                rebuildRepository()
                _state.update { state -> state.copy(
                        sources = repository.sources().map { item -> item.id to item.name },
                        sourceDisabled = prefs.disabledSources(),)
                }
            }
        }
    fun removeSource(id: String) { sourceStore.remove(id); rebuildRepository() }
    fun lxScripts(): List<LxScriptRow> = lxStore.all().map { entry ->
        LxScriptRow(id = entry.id, name = entry.name, version = entry.version, builtin = entry.builtin, enabled = entry.enabled, platforms = entry.sources)
    }
    fun lxAdd(url: String, text: String, onResult: (Result<LxScriptRow>) -> Unit) {
        scope.launch {
            val outcome = if (url.isNotBlank()) {
                lxStore.addFromUrl(url)
            } else { lxStore.addFromText(text) }
            val mapped = outcome.map { entry -> LxScriptRow(entry.id, entry.name, entry.version, false, true, entry.sources)
            }
            if (outcome.isSuccess) lxEngine.release()
            refreshLxRows()
            onResult(mapped)
        }
    }
    fun lxToggle(id: String, enabled: Boolean) {
        lxStore.setEnabled(id, enabled)
        scope.launch { lxEngine.release() }
        refreshLxRows()
    }
    fun lxRemove(id: String) {
        lxStore.remove(id)
        scope.launch { lxEngine.release() }
        refreshLxRows()
    }
    private fun refreshLxRows() {
        _state.update { it.copy(lxScripts = lxScripts()) }
    }
    fun probeSources() = pool?.start()
    fun close() {
        resolving?.cancel()
        ticker?.cancel()
        controller?.pause()
        _state.update { it.copy(active = false, playing = false) }
    }
    fun stop() {
        resolving?.cancel()
        _state.update {
            it.copy(
                active = false, playing = false, buffering = false, current = null, queue = emptyList(), queueIndex = -1,
                positionMs = 0L, durationMs = 0L, lyric = emptyList(), lyricIndex = -1, error = null)
        }
        queueMachine.clear()
        controller?.let { session ->
            session.stop()
            session.clearMediaItems()
        }
    }
    fun release() {
        searchJob?.cancel()
        ticker?.cancel()
        controller?.release()
        controller = null
    }
    private fun rebuildRepository() {
        scope.launch { val subscription = loadSubscription() ?: return@launch; repository = MusicRepository(sourceStore.merge(subscription.sources), transport) }
    }
    private suspend fun loadSubscription(): MusicSubscription? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val text = appContext.assets.open(ASSET).bufferedReader().use { it.readText() }
            MusicSubscription.parse(org.json.JSONObject(text))
        }.getOrNull()
    }
    private suspend fun ensureController(): MediaController? {
        controller?.let { if (it.isConnected) return it }
        if (connecting) return null
        connecting = true
        val result = suspendCancellableCoroutine<MediaController?> { continuation ->
            val future = MediaController.Builder(appContext, musicSessionToken(appContext)).buildAsync()
            future.addListener({
                val session = if (future.isDone && !future.isCancelled) {
                    runCatching { future.get() }.getOrNull()
                } else { null }
                if (continuation.isActive) continuation.resume(session)
            }, Executor { it.run() })
        }
        connecting = false
        controller = result
        result?.addListener(playerListener)
        if (result != null) startTicker()
        return result
    }
    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                val session = controller ?: break
                if (session.isConnected) {
                    _state.update {
                        it.copy(
                            playing = session.isPlaying, buffering = session.playbackState == Player.STATE_BUFFERING,
                            durationMs = if (session.duration > 0) session.duration else it.durationMs, positionMs = session.currentPosition)
                    }
                }
                delay(TICK_MS)
            }
        }
    }
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            Log.i(TAG, "MUSIC_PLAY_STATE playing=${if (isPlaying) 1 else 0} position_ms=${controller?.currentPosition ?: 0L}")
        }
        override fun onEvents(player: Player, events: Player.Events) {
            _state.update {
                it.copy(
                    playing = player.isPlaying, buffering = player.playbackState == Player.STATE_BUFFERING,
                    durationMs = if (player.duration > 0) player.duration else it.durationMs, positionMs = player.currentPosition)
            }
            if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) { advance(auto = true) }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val track = _state.value.current ?: return
            _state.update { it.copy(positionMs = 0L) }
            scope.launch { store.recordPlay(track); loadLyric(track) }
        }
        override fun onPlayerError(error: PlaybackException) {
            val track = _state.value.current ?: return
            Log.w(TAG, "MUSIC_PLAY_ERROR ${error.errorCodeName} source=${lastErrorSource}")
            pool?.onPlayFailure(lastErrorSource ?: track.sourceId)
            scope.launch {
                val target = resolveTarget(track, _state.value.quality) ?: return@launch
                val session = controller ?: return@launch
                val position = session.currentPosition
                val index = session.currentMediaItemIndex
                session.removeMediaItem(index)
                session.addMediaItem(index, session.mediaItemOf(track, target))
                session.seekTo(index, position)
                session.playWhenReady = true
            }
        }
    }
    private suspend fun resolveTarget(track: MusicTrack, quality: MusicQuality): MusicPlayTarget? {
        lxResolve(track, quality)?.let { return it }
        val disabled = prefs.disabledSources()
        val health = pool?.state?.value?.rows?.associate { row -> row.id to row.health }.orEmpty()
        val ordered = repository.sources().filter { source -> source.id !in disabled }.sortedByDescending { source ->
                if (source.id == track.sourceId) Int.MAX_VALUE else (health[source.id] ?: 0.0).times(100).toInt()
            }
        for (source in ordered.take(CoreConstants.PLAYBACK_FAILOVER_MAX_ATTEMPTS)) {
            val located = if (source.id == track.sourceId) track else locateIn(source, track) ?: continue
            val target = repository.playTarget(source, located, quality)
            if (target != null) {
                lastErrorSource = source.id
                pool?.onPlaySuccess(source.id)
                return target
            }
            pool?.onPlayFailure(source.id)
        }
        return null
    }
    private suspend fun lxResolve(track: MusicTrack, quality: MusicQuality): MusicPlayTarget? {
        val hit = lxEngine.musicUrl(
            title = track.title, artist = track.artist, album = track.album, platform = MusicKeys.platformOf(track.sourceId) ?: DEFAULT_LX_PLATFORM,
            extId = track.extId, quality = quality.wire, albumId = track.albumId.orEmpty()
        ) ?: return null
        return MusicPlayTarget(
            sourceId = "lx:${hit.scriptId}", url = hit.url, quality = MusicQuality.fromWire(hit.quality) ?: quality, headers = LX_PLAY_HEADERS,
            expireAtMs = System.currentTimeMillis() + LX_TTL_MS)
    }
    private suspend fun locateIn(source: MusicSourceConfig, track: MusicTrack): MusicTrack? {
        if (source.endpoint(MusicCapability.SEARCH) == null) return null
        val query = "${track.title} ${track.artist}".trim()
        val outcome = withTimeoutOrNull(SEARCH_BUDGET_MS) { repository.search(source, query) }
        val results: List<MusicTrack> = outcome?.getOrNull() ?: return null
        val wantedTitle = MusicKeys.normalize(track.title)
        return results.firstOrNull { item: MusicTrack -> item.stableKey == track.stableKey }
            ?: results.firstOrNull { item: MusicTrack -> MusicKeys.normalize(item.title) == wantedTitle }
    }
    private suspend fun fillQueue(tracks: List<MusicTrack>, startIndex: Int, firstSourceId: String) {
        val session = controller ?: return
        val pending = tracks.withIndex().filter { it.index != startIndex }.map { it.value }.take(QUEUE_RESOLVE_LIMIT)
        pending.forEach { track ->
            if (_state.value.queue.size != tracks.size) return
            val target = resolveTarget(track, _state.value.quality) ?: return@forEach
            if (session.isConnected) session.addMediaItem(session.mediaItemOf(track, target))
        }
    }
    private suspend fun loadLyric(track: MusicTrack) {
        val source = repository.source(track.sourceId) ?: repository.sources().firstOrNull()
        val lyric = source?.let { repository.lyric(it, track) }
        val lines = MusicLrc.parse(lyric?.raw)
        _state.update { it.copy(lyric = lines) }
        Log.i(TAG, "MUSIC_LYRIC source=${lyric?.sourceId ?: "-"} lines=${lines.size}")
    }
    private fun applyMode(session: MediaController) {
        when (queueMachine.mode) {
            MusicPlayMode.SINGLE_LOOP -> { session.repeatMode = Player.REPEAT_MODE_ONE; session.shuffleModeEnabled = false }
            MusicPlayMode.LIST_LOOP -> { session.repeatMode = Player.REPEAT_MODE_ALL; session.shuffleModeEnabled = false }
            MusicPlayMode.SHUFFLE -> { session.repeatMode = Player.REPEAT_MODE_ALL; session.shuffleModeEnabled = true }
            MusicPlayMode.ORDER -> { session.repeatMode = Player.REPEAT_MODE_OFF; session.shuffleModeEnabled = false }
        }
    }
    private fun MediaController.mediaItemOf(track: MusicTrack, target: MusicPlayTarget): MediaItem = MediaItem.Builder().setUri(target.url).setMediaMetadata(
                MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).setAlbumTitle(track.album)
                    .apply { track.cover?.let { url -> setArtworkUri(android.net.Uri.parse(url)) } }.setExtras(bundleOf(EXTRA_STABLE_KEY to track.stableKey))
                    .build(),
            ).build()
    private fun bundleOf(vararg pairs: Pair<String, Any>) = android.os.Bundle().apply {
        pairs.forEach { (key, value) -> putString(key, value.toString()) }
    }
    companion object {
        private const val TAG = "FanqieRoute"
        const val ASSET = "subscription.json"
        const val MAX_SEARCH_SOURCES = 6
        const val SEARCH_BUDGET_MS = 8_000L
        const val ENRICH_BUDGET_MS = 3_000L
        const val LOAD_BUDGET_MS = 6_000L
        const val QUEUE_RESOLVE_LIMIT = 20
        const val HISTORY_LIMIT = 30
        const val TICK_MS = 500L
        const val EXTRA_STABLE_KEY = "music_stable_key"
        const val LX_TTL_MS = 10 * 60_000L
        val LX_PLAY_HEADERS: Map<String, String> = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 10) lx-music",
            "Referer" to "https://music.163.com/",
        )
        const val DEFAULT_LX_PLATFORM = "wy"
        const val DISPATCH_DELAY_MS = 3_000L
        private val EMPTY_POOL_STATE = MutableStateFlow(MusicPoolState())
    }
}
data class LxScriptRow(val id: String, val name: String, val version: String, val builtin: Boolean, val enabled: Boolean, val platforms: List<String>)
data class MusicArtistUi(
    val artist: MusicArtist, val loading: Boolean = true, val songs: List<MusicTrack> = emptyList(), val albums: List<MusicAlbum> = emptyList(),
    val failed: Boolean = false)
data class MusicAlbumUi(
    val album: MusicAlbum, val loading: Boolean = true, val description: String = "", val songs: List<MusicTrack> = emptyList(),
    val failed: Boolean = false)
data class MusicUiState(
    val charts: List<MusicChart> = emptyList(), val chartId: String? = null, val chartTracks: List<MusicTrack> = emptyList(),
    val chartLoading: Boolean = false, val query: String = "", val searchTracks: List<MusicTrack> = emptyList(), val searchLoading: Boolean = false,
    val searchPartial: Boolean = false, val searchArtists: List<MusicArtist> = emptyList(), val searchAlbums: List<MusicAlbum> = emptyList(), val favorites: List<MusicTrack> = emptyList(), val history: List<MusicTrack> = emptyList(),
    val favoriteKeys: Set<String> = emptySet(), val sources: List<Pair<String, String>> = emptyList(), val sourceDisabled: Set<String> = emptySet(),
    val active: Boolean = false, val current: MusicTrack? = null, val queue: List<MusicTrack> = emptyList(), val queueIndex: Int = -1,
    val playing: Boolean = false, val buffering: Boolean = false, val positionMs: Long = 0L, val durationMs: Long = 0L,
    val quality: MusicQuality = MusicQuality.HIGH, val mode: MusicPlayMode = MusicPlayMode.ORDER, val lyric: List<MusicLrc.Line> = emptyList(),
    val lyricOn: Boolean = true, val lyricIndex: Int = -1, val error: String? = null, val lxScripts: List<LxScriptRow> = emptyList(),
    val artistQuery: String = "", val artistLoading: Boolean = false, val artistSearched: Boolean = false, val artists: List<MusicArtist> = emptyList(),
    val artistError: String? = null, val albumQuery: String = "", val albumLoading: Boolean = false, val albumSearched: Boolean = false,
    val albums: List<MusicAlbum> = emptyList(), val albumError: String? = null, val artistPage: MusicArtistUi? = null,
    val albumPage: MusicAlbumUi? = null, val artistTop: Boolean = false
) { fun currentLyricIndex(): Int = MusicLrc.lineAt(lyric, positionMs); val hasPlayback: Boolean get() = active || current != null }
private const val TIME_UNSET = C.TIME_UNSET
