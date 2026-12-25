package com.fanqie.media.music
object MusicSearchRank {
    fun nameMatches(name: String, query: String): Boolean = textMatches(name, MusicKeys.normalize(query))
    fun titleMatches(title: String, query: String): Boolean = textMatches(title, MusicKeys.normalize(query))
    fun rankTracks(tracks: List<MusicTrack>, query: String): List<MusicTrack> {
        val q = MusicKeys.normalize(query)
        if (q.isEmpty() || tracks.size <= 1) return tracks
        return tracks.withIndex().sortedWith(
            compareByDescending<IndexedValue<MusicTrack>> { trackScore(it.value, q) }.thenBy { it.index },
        ).map { it.value }
    }
    private fun trackScore(track: MusicTrack, q: String): Int {
        val title = MusicKeys.normalize(track.title)
        val artist = MusicKeys.normalize(track.artist)
        val album = MusicKeys.normalize(track.album)
        var score = 0
        when {
            title == q -> score += 100
            title.startsWith(q) -> score += 75
            title.contains(q) -> score += 55
            title.length >= 2 && q.contains(title) -> score += 30
        }
        when {
            artist == q -> score += 65
            artist.contains(q) -> score += 40
            artist.length >= 2 && q.contains(artist) -> score += 20
        }
        when {
            album == q -> score += 25
            album.contains(q) -> score += 15
        }
        return score
    }
    fun artistsFromTracks(tracks: List<MusicTrack>): List<MusicArtist> {
        val out = LinkedHashMap<String, MusicArtist>()
        tracks.forEach { track ->
            val id = track.artistId?.takeIf { it.isNotBlank() && it != "0" } ?: return@forEach
            val name = track.artist.trim()
            if (name.isEmpty()) return@forEach
            if (!out.containsKey(id)) out[id] = MusicArtist(id = id, name = name, sourceId = track.sourceId)
        }
        return out.values.toList()
    }
    fun albumsFromTracks(tracks: List<MusicTrack>): List<MusicAlbum> {
        val out = LinkedHashMap<String, MusicAlbum>()
        tracks.forEach { track ->
            val id = track.albumId?.takeIf { it.isNotBlank() && it != "0" } ?: return@forEach
            val name = track.album.trim()
            if (name.isEmpty()) return@forEach
            if (!out.containsKey(id)) {
                out[id] = MusicAlbum(
                    id = id, name = name, cover = track.cover, artist = track.artist,
                    artistId = track.artistId, sourceId = track.sourceId,
                )
            }
        }
        return out.values.toList()
    }
    fun mergeArtists(searched: List<MusicArtist>, tracks: List<MusicTrack>, query: String, limit: Int = 6): List<MusicArtist> {
        val merged = LinkedHashMap<String, MusicArtist>()
        searched.forEach { if (!merged.containsKey(it.id)) merged[it.id] = it }
        artistsFromTracks(tracks).forEach { derived ->
            val existing = merged[derived.id]
            if (existing == null) {
                merged[derived.id] = derived
            } else {
                merged[derived.id] = existing.copy(
                    avatar = existing.avatar ?: derived.avatar,
                    alias = existing.alias.ifBlank { derived.alias },
                    songCount = if (existing.songCount > 0) existing.songCount else derived.songCount,
                    albumCount = if (existing.albumCount > 0) existing.albumCount else derived.albumCount,
                    sourceId = existing.sourceId.ifBlank { derived.sourceId },
                )
            }
        }
        if (searched.isNotEmpty()) return merged.values.take(limit)
        val q = MusicKeys.normalize(query)
        if (q.isEmpty()) return merged.values.take(limit)
        val (related, rest) = merged.values.partition { nameMatches(it.name, query) }
        return (related + rest).take(limit)
    }
    fun mergeAlbums(searched: List<MusicAlbum>, tracks: List<MusicTrack>, query: String, limit: Int = 8): List<MusicAlbum> {
        val q = MusicKeys.normalize(query)
        val matchedRank = HashMap<String, Int>()
        tracks.forEachIndexed { idx, track ->
            if (!titleMatches(track.title, query)) return@forEachIndexed
            val id = track.albumId?.takeIf { it.isNotBlank() && it != "0" } ?: return@forEachIndexed
            if (!matchedRank.containsKey(id)) matchedRank[id] = idx
        }
        val merged = LinkedHashMap<String, MusicAlbum>()
        (searched + albumsFromTracks(tracks)).forEach { album ->
            val existing = merged[album.id]
            if (existing == null) {
                merged[album.id] = album
            } else {
                merged[album.id] = existing.copy(
                    cover = existing.cover ?: album.cover,
                    artist = existing.artist.ifBlank { album.artist },
                    artistId = existing.artistId ?: album.artistId,
                    publishTimeMs = if (existing.publishTimeMs > 0L) existing.publishTimeMs else album.publishTimeMs,
                    songCount = if (existing.songCount > 0) existing.songCount else album.songCount,
                    sourceId = existing.sourceId.ifBlank { album.sourceId },
                )
            }
        }
        if (q.isEmpty()) return merged.values.take(limit)
        return merged.values.sortedByDescending { scoreAlbum(it, q, matchedRank) }.take(limit)
    }
    private fun scoreAlbum(album: MusicAlbum, q: String, matchedRank: Map<String, Int>): Int {
        var score = 0
        matchedRank[album.id]?.let { rank ->
            score += when {
                rank == 0 -> 12
                rank < 3 -> 10
                rank < 6 -> 8
                else -> 6
            }
        }
        val name = MusicKeys.normalize(album.name)
        if (name == q) score += 5 else if (textMatches(album.name, q)) score += 3
        val artist = MusicKeys.normalize(album.artist)
        if (artist == q) score += 4 else if (textMatches(album.artist, q)) score += 3
        return score
    }
    private fun textMatches(raw: String, q: String): Boolean {
        val n = MusicKeys.normalize(raw)
        if (n.isEmpty() || q.isEmpty()) return false
        return n == q || n.contains(q) || (n.length >= 2 && q.contains(n))
    }
}
