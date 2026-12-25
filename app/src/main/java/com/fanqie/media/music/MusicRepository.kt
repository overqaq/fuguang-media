package com.fanqie.media.music
import android.util.Log
import com.fanqie.media.core.SharedHttpClient
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import org.json.*
import kotlin.coroutines.resume
fun interface MusicTransport { suspend fun fetch(url: String, headers: Map<String, String>, timeoutMs: Long): Result<String> }
class OkHttpMusicTransport : MusicTransport {
    private val client = SharedHttpClient.newBuilder().connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).followRedirects(true).retryOnConnectionFailure(true).build()
    override suspend fun fetch(url: String, headers: Map<String, String>, timeoutMs: Long): Result<String> = suspendCancellableCoroutine { continuation ->
        val builder = Request.Builder().url(url).header("Accept", "application/json, */*")
        headers.forEach { (name, value) -> builder.header(name, value) }
        val callClient = if (timeoutMs == TIMEOUT_MS) client else
            client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        val call = callClient.newCall(builder.build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resume(Result.failure(e)) }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    if (!response.isSuccessful) error("HTTP ${response.code}")
                    response.body?.string()?.takeIf { it.isNotBlank() } ?: error("empty body")
                }
                response.close()
                if (continuation.isActive) continuation.resume(result)
            }
        })
    }
    companion object { const val TIMEOUT_MS = 12_000L }
}
data class MusicSearchResult(val query: String, val tracks: List<MusicTrack>, val failures: List<String> = emptyList()) {
    val partial: Boolean get() = failures.isNotEmpty()
}
data class MusicLyric(val raw: String, val sourceId: String)
class MusicRepository(
    private val sources: List<MusicSourceConfig>, private val transport: MusicTransport = OkHttpMusicTransport(),
    private val nowMs: () -> Long = System::currentTimeMillis) {
    fun sources(): List<MusicSourceConfig> = sources.sortedByDescending { it.priority }
    fun source(id: String): MusicSourceConfig? = sources.firstOrNull { it.id == id }
    suspend fun search(source: MusicSourceConfig, query: String, limit: Int = 30): Result<List<MusicTrack>> {
        val endpoint = source.endpoint(MusicCapability.SEARCH) ?: return Result.failure(IllegalStateException("no_search"))
        val url = buildUrl(source, endpoint, mapOf("q" to query, "limit" to limit.toString(), "page" to "1"))
            ?: return Result.failure(IllegalStateException("bad_url"))
        return transport.fetch(url, source.headers, TIMEOUT_MS).mapCatching { body -> parseTracks(source, endpoint, body)
        }
    }
    suspend fun chart(source: MusicSourceConfig, chart: MusicChart, limit: Int = 50): Result<List<MusicTrack>> {
        val endpoint = source.endpoint(MusicCapability.CHART) ?: return Result.failure(IllegalStateException("no_chart"))
        val url = buildUrl(source, endpoint, mapOf("chart_id" to chart.upstreamId, "id" to chart.upstreamId, "limit" to limit.toString(), "page" to "1",)) ?: return Result.failure(IllegalStateException("bad_url"))
        return transport.fetch(url, source.headers, TIMEOUT_MS).mapCatching { body -> parseTracks(source, endpoint, body)
        }
    }
    suspend fun searchArtists(source: MusicSourceConfig, query: String, limit: Int = 30): Result<List<MusicArtist>> {
        val endpoint = source.endpoint(MusicCapability.ARTIST_SEARCH) ?: return Result.failure(IllegalStateException("no_artist_search"))
        val url = buildUrl(source, endpoint, mapOf("q" to query, "limit" to limit.toString(), "page" to "1")) ?: return Result.failure(IllegalStateException("bad_url"))
        return transport.fetch(url, source.headers, TIMEOUT_MS).mapCatching { body -> parseArtists(source, endpoint, body) }
    }
    suspend fun searchAlbums(source: MusicSourceConfig, query: String, limit: Int = 30): Result<List<MusicAlbum>> {
        val endpoint = source.endpoint(MusicCapability.ALBUM_SEARCH) ?: return Result.failure(IllegalStateException("no_album_search"))
        val url = buildUrl(source, endpoint, mapOf("q" to query, "limit" to limit.toString(), "page" to "1")) ?: return Result.failure(IllegalStateException("bad_url"))
        return transport.fetch(url, source.headers, TIMEOUT_MS).mapCatching { body -> parseAlbums(source, endpoint, body) }
    }
    suspend fun artistSongs(source: MusicSourceConfig, artistId: String, limit: Int = 50): Result<List<MusicTrack>> {
        val endpoint = source.endpoint(MusicCapability.ARTIST_SONGS) ?: return Result.failure(IllegalStateException("no_artist_songs"))
        val url = buildUrl(source, endpoint, mapOf("id" to artistId, "limit" to limit.toString(), "page" to "1")) ?: return Result.failure(IllegalStateException("bad_url"))
        return transport.fetch(url, source.headers, TIMEOUT_MS).mapCatching { body -> parseTracks(source, endpoint, body) }
    }
    suspend fun artistAlbums(source: MusicSourceConfig, artistId: String, limit: Int = 30): Result<MusicArtistFull> {
        val endpoint = source.endpoint(MusicCapability.ARTIST_ALBUMS) ?: return Result.failure(IllegalStateException("no_artist_albums"))
        val url = buildUrl(source, endpoint, mapOf("id" to artistId, "limit" to limit.toString(), "page" to "1")) ?: return Result.failure(IllegalStateException("bad_url"))
        return transport.fetch(url, source.headers, TIMEOUT_MS).mapCatching { body ->
            val albums = parseAlbums(source, endpoint, body)
            val root = parseRoot(body)
            val artist = root?.let { parseArtistMeta(source, endpoint, it, artistId) } ?: MusicArtist(id = artistId, name = "", sourceId = source.id)
            MusicArtistFull(artist = artist, albums = albums)
        }
    }
    suspend fun artistInfo(source: MusicSourceConfig, artistId: String): MusicArtist? {
        val endpoint = source.endpoint(MusicCapability.ARTIST_INFO) ?: return null
        val url = buildUrl(source, endpoint, mapOf("id" to artistId)) ?: return null
        val body = transport.fetch(url, source.headers, TIMEOUT_MS).getOrNull() ?: return null
        val root = parseRoot(body) ?: return null
        return parseArtistMeta(source, endpoint, root, artistId)
    }
    private fun parseArtistMeta(source: MusicSourceConfig, endpoint: MusicEndpoint, root: JSONObject, artistId: String): MusicArtist = MusicArtist(
        id = artistId,
        name = metaString(root, endpoint, "name").orEmpty(),
        avatar = MusicKeys.coverUrl(metaString(root, endpoint, "avatar")),
        alias = metaString(root, endpoint, "alias").orEmpty(),
        songCount = metaString(root, endpoint, "songCount")?.trim()?.toIntOrNull() ?: 0,
        albumCount = metaString(root, endpoint, "albumCount")?.trim()?.toIntOrNull() ?: 0,
        sourceId = source.id,
        description = metaString(root, endpoint, "description").orEmpty().trim(),
    )
    suspend fun albumDetail(source: MusicSourceConfig, albumId: String): Result<MusicAlbumFull> {
        val endpoint = source.endpoint(MusicCapability.ALBUM_DETAIL) ?: return Result.failure(IllegalStateException("no_album_detail"))
        val url = buildUrl(source, endpoint, mapOf("id" to albumId, "limit" to "100", "page" to "1")) ?: return Result.failure(IllegalStateException("bad_url"))
        return transport.fetch(url, source.headers, TIMEOUT_MS).mapCatching { body ->
            val songs = parseTracks(source, endpoint, body)
            val root = parseRoot(body)
            val base = root?.let { albumMeta(source, endpoint, it, albumId, songs.size) }
                ?: AlbumMeta(MusicAlbum(id = albumId, name = "", songCount = songs.size, sourceId = source.id), "")
            val info = albumInfo(source, albumId)
            val merged = base.album.copy(
                name = base.album.name.ifBlank { info?.album?.name.orEmpty() },
                cover = base.album.cover ?: info?.album?.cover,
                artist = base.album.artist.ifBlank { info?.album?.artist.orEmpty() },
                artistId = base.album.artistId ?: info?.album?.artistId,
                publishTimeMs = base.album.publishTimeMs.takeIf { it > 0L } ?: info?.album?.publishTimeMs ?: 0L,
                songCount = base.album.songCount.takeIf { it > 0 } ?: info?.album?.songCount?.takeIf { it > 0 } ?: songs.size,
            )
            MusicAlbumFull(album = merged, description = base.description.ifBlank { info?.description.orEmpty() }, songs = songs)
        }
    }
    private data class AlbumMeta(val album: MusicAlbum, val description: String)
    private fun albumMeta(source: MusicSourceConfig, endpoint: MusicEndpoint, root: JSONObject, albumId: String, songCount: Int = 0): AlbumMeta {
        val album = MusicAlbum(
            id = albumId,
            name = metaString(root, endpoint, "name").orEmpty(),
            cover = MusicKeys.coverUrl(metaString(root, endpoint, "cover")),
            artist = metaString(root, endpoint, "artist").orEmpty(),
            artistId = metaString(root, endpoint, "artist_id")?.trim()?.takeIf { it.isNotBlank() && it != "0" },
            publishTimeMs = MusicKeys.publishTimeMs(metaString(root, endpoint, "publishTime")),
            songCount = metaString(root, endpoint, "songCount")?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: songCount,
            sourceId = source.id)
        return AlbumMeta(album, metaString(root, endpoint, "description").orEmpty().trim())
    }
    private suspend fun albumInfo(source: MusicSourceConfig, albumId: String): AlbumMeta? {
        val endpoint = source.endpoint(MusicCapability.ALBUM_INFO) ?: return null
        val url = buildUrl(source, endpoint, mapOf("id" to albumId)) ?: return null
        val body = transport.fetch(url, source.headers, TIMEOUT_MS).getOrNull() ?: return null
        val root = parseRoot(body) ?: return null
        return albumMeta(source, endpoint, root, albumId)
    }
    internal fun parseArtists(source: MusicSourceConfig, endpoint: MusicEndpoint, body: String): List<MusicArtist> {
        val root = parseRoot(body) ?: return emptyList()
        val fields = endpoint.fields
        return MusicJsonPath.listItems(root, endpoint.list).mapNotNull { item ->
            val id = MusicJsonPath.field(item, fields["id"] ?: "id") ?: return@mapNotNull null
            val name = MusicJsonPath.field(item, fields["name"] ?: "name") ?: return@mapNotNull null
            MusicArtist(
                id = id, name = name,
                avatar = MusicKeys.coverUrl(MusicJsonPath.field(item, fields["avatar"] ?: "avatar")),
                alias = MusicJsonPath.field(item, fields["alias"] ?: "alias").orEmpty(),
                songCount = MusicJsonPath.field(item, fields["songCount"] ?: "songCount")?.trim()?.toIntOrNull() ?: 0,
                albumCount = MusicJsonPath.field(item, fields["albumCount"] ?: "albumCount")?.trim()?.toIntOrNull() ?: 0,
                sourceId = source.id)
        }.distinctBy { it.id }
    }
    internal fun parseAlbums(source: MusicSourceConfig, endpoint: MusicEndpoint, body: String): List<MusicAlbum> {
        val root = parseRoot(body) ?: return emptyList()
        val fields = endpoint.fields
        return MusicJsonPath.listItems(root, endpoint.list).mapNotNull { item ->
            val id = MusicJsonPath.field(item, fields["id"] ?: "id") ?: return@mapNotNull null
            val name = MusicJsonPath.field(item, fields["name"] ?: "name") ?: return@mapNotNull null
            MusicAlbum(
                id = id, name = name,
                cover = MusicKeys.coverUrl(MusicJsonPath.field(item, fields["cover"] ?: "cover")),
                artist = MusicJsonPath.field(item, fields["artist"] ?: "artist").orEmpty(),
                artistId = MusicJsonPath.field(item, fields["artist_id"] ?: "artist_id")?.trim()?.takeIf { it.isNotBlank() && it != "0" },
                publishTimeMs = MusicKeys.publishTimeMs(MusicJsonPath.field(item, fields["publishTime"] ?: "publishTime")),
                songCount = MusicJsonPath.field(item, fields["songCount"] ?: "songCount")?.trim()?.toIntOrNull() ?: 0,
                sourceId = source.id)
        }.distinctBy { it.id }
    }
    private fun parseRoot(body: String): JSONObject? = runCatching { JSONObject(body.trim()) }.getOrNull()
    private fun metaString(root: JSONObject, endpoint: MusicEndpoint, key: String): String? = endpoint.meta[key]?.let { MusicJsonPath.string(root, it) }
    suspend fun playTarget(source: MusicSourceConfig, track: MusicTrack, preferred: MusicQuality): MusicPlayTarget? {
        track.playUrlHint?.takeIf { it.isNotBlank() }?.let { hint -> return MusicPlayTarget(source.id, hint, preferred, source.headers, nowMs() + HINT_TTL_MS)
        }
        val endpoint = source.endpoint(MusicCapability.URL) ?: return null
        var quality = source.bestQuality(preferred)
        repeat(2) {
            val url = buildUrl(source, endpoint, mapOf("id" to track.extId, "quality" to quality.wire, "br" to (quality.bitrate * 1000).toString(),)) ?: return null
            val body = transport.fetch(url, source.headers, TIMEOUT_MS).getOrNull() ?: return@repeat
            val direct = parsePlayHit(body)
            if (direct != null) {
                if (direct.trialSec > 0) {
                    Log.i(TAG, "MUSIC_TRIAL_SKIP source=${source.id} track=${track.title} sec=${direct.trialSec}")
                } else {
                    return MusicPlayTarget(sourceId = source.id, url = direct.url, quality = quality, headers = source.headers, expireAtMs = nowMs() + PLAY_TTL_MS)
                }
            }
            val next = MusicQuality.downgrade(quality)
            if (next == quality) return null
            quality = next
        }
        return null
    }
    suspend fun lyric(source: MusicSourceConfig, track: MusicTrack): MusicLyric? {
        track.lyricHint?.takeIf { it.isNotBlank() }?.let { hint -> return transport.fetch(hint, source.headers, TIMEOUT_MS).getOrNull()
                ?.let { MusicLyric(it, source.id) }
        }
        val endpoint = source.endpoint(MusicCapability.LYRIC) ?: return null
        val duration = track.durationMs.coerceAtLeast(0L).toString()
        val url = buildUrl(source, endpoint, mapOf("id" to track.extId, "duration" to duration, "ms" to duration)) ?: return null
        val body = transport.fetch(url, source.headers, TIMEOUT_MS).getOrNull() ?: return null
        val text = parseLyric(body) ?: return null
        return MusicLyric(text, source.id)
    }
    internal fun buildUrl(source: MusicSourceConfig, endpoint: MusicEndpoint, vars: Map<String, String>): String? {
        val path = substitute(endpoint.path, vars) ?: return null
        val absolute = path.startsWith("https://") || path.startsWith("http://")
        val builder = if (absolute) {
            StringBuilder(path)
        } else {
            StringBuilder(source.base).also { base ->
                if (path.isNotEmpty()) {
                    if (!path.startsWith("/")) base.append('/')
                    base.append(path)
                }
            }
        }
        if (endpoint.query.isNotEmpty()) {
            builder.append(if (builder.indexOf("?") < 0) '?' else '&')
            val parts = mutableListOf<String>()
            for ((key, template) in endpoint.query) {
                val value = substitute(template, vars) ?: return null
                parts += "${encode(key)}=${encode(value)}"
            }
            builder.append(parts.joinToString("&"))
        }
        return builder.toString()
    }
    internal fun substitute(template: String, vars: Map<String, String>): String? {
        if (template.indexOf('{') < 0) return template
        val builder = StringBuilder()
        var index = 0
        while (index < template.length) {
            val open = template.indexOf('{', index)
            if (open < 0) { builder.append(template.substring(index)); break }
            val close = template.indexOf('}', open + 1)
            if (close < 0) return null
            builder.append(template, index, open)
            val value = vars[template.substring(open + 1, close)] ?: return null
            builder.append(value)
            index = close + 1
        }
        return builder.toString()
    }
    internal fun parseTracks(source: MusicSourceConfig, endpoint: MusicEndpoint, body: String): List<MusicTrack> {
        val root = runCatching {
            val text = body.trim()
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
        }.getOrNull() ?: return emptyList()
        val items = MusicJsonPath.listItems(root, endpoint.list)
        val fields = endpoint.fields
        val tracks = items.mapNotNull { item -> val title = MusicJsonPath.field(item, fields["name"] ?: "name") ?: return@mapNotNull null
            val artist = MusicJsonPath.field(item, fields["artist"] ?: "artist").orEmpty()
            val stableKey = MusicKeys.stableKey(title, artist)
            val extId = MusicJsonPath.field(item, fields["id"] ?: "id") ?: stableKey
            MusicTrack(
                stableKey = stableKey,
                sourceId = source.id,
                extId = extId,
                title = title,
                artist = artist,
                album = MusicJsonPath.field(item, fields["album"] ?: "album").orEmpty(),
                durationMs = MusicJsonPath.durationMs(item, fields["duration"] ?: "duration"),
                cover = MusicKeys.coverUrl(MusicJsonPath.field(item, fields["cover"] ?: "cover")),
                playUrlHint = fields["url"]?.let { MusicJsonPath.string(item, it) }?.takeIf { it.startsWith("http") },
                lyricHint = fields["lyric"]?.let { MusicJsonPath.string(item, it) }?.takeIf { it.startsWith("http") },
                maxQuality = MusicQuality.fromWire(MusicJsonPath.string(item, fields["quality"] ?: "quality")),
                artistId = fields["artist_id"]?.let { MusicJsonPath.field(item, it) }?.trim()?.takeIf { it.isNotBlank() && it != "0" },
                albumId = fields["album_id"]?.let { MusicJsonPath.field(item, it) }?.trim()?.takeIf { it.isNotBlank() && it != "0" },)
        }
        if (tracks.isEmpty() && items.isNotEmpty()) {
            Log.w(TAG, "MUSIC_PARSE_EMPTY source=${source.id} items=${items.size} list=${endpoint.list}")
        }
        return tracks
    }
    internal fun parsePlayUrl(body: String): String? = parsePlayHit(body)?.url
    internal fun parsePlayHit(body: String): PlayUrlHit? {
        val text = body.trim()
        if (text.startsWith("http")) return PlayUrlHit(text, 0)
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        var trialSec = 0
        CANDIDATE_TRIAL_FIELDS.forEach { path ->
            if (trialSec == 0) {
                MusicJsonPath.string(json, path)?.trim()?.toIntOrNull()?.let { if (it > 0) trialSec = it }
            }
        }
        CANDIDATE_URL_FIELDS.forEach { path ->
            MusicJsonPath.string(json, path)?.takeIf { it.startsWith("http") }?.let { return PlayUrlHit(it, trialSec) }
        }
        return null
    }
    internal fun parseLyric(body: String): String? {
        val text = body.trim()
        if (text.startsWith("{")) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            CANDIDATE_LYRIC_FIELDS.forEach { path ->
                MusicJsonPath.string(json, path)?.takeIf { it.contains("[") }?.let { return it }
            }
            return null
        }
        return if (text.contains("[0")) text else null
    }
    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    companion object {
        private const val TAG = "FanqieRoute"
        const val TIMEOUT_MS = 10_000L
        const val HINT_TTL_MS = 30 * 60_000L
        const val PLAY_TTL_MS = 20 * 60_000L
        val CANDIDATE_URL_FIELDS = listOf("url", "data[0].url", "data.url", "play_url", "mp3Url", "songurl")
        val CANDIDATE_LYRIC_FIELDS = listOf("lyric", "lrc.lyric", "data.lyric", "lrc")
        val CANDIDATE_TRIAL_FIELDS = listOf("data[0].freeTrialInfo.end", "freeTrialInfo.end", "trial.end")
    }
}
data class PlayUrlHit(val url: String, val trialSec: Int)
