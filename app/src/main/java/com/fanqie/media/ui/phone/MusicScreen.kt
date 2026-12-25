package com.fanqie.media.ui.phone

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import com.fanqie.media.R
import com.fanqie.media.core.BreakerState
import com.fanqie.media.music.*
import com.fanqie.media.ui.theme.DesignTokens
import com.fanqie.media.ui.theme.FanqieColors as Ink
import com.fanqie.media.ui.theme.Space
import kotlin.math.abs

data class MusicActions(
    val onStart: () -> Unit = {},
    val onSelectChart: (String?) -> Unit = {},
    val onSearch: (String) -> Unit = {},
    val onPlay: (List<MusicTrack>, Int) -> Unit = { _, _ -> },
    val onPlayTrack: (MusicTrack) -> Unit = {},
    val onToggle: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onPrevious: () -> Unit = {},
    val onSeek: (Long) -> Unit = {},
    val onCycleMode: () -> Unit = {},
    val onQuality: (MusicQuality) -> Unit = {},
    val onToggleFavorite: (MusicTrack) -> Unit = {},
    val onToggleLyric: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onToggleSource: (String, Boolean) -> Unit = { _, _ -> },
    val onAddSource: (MusicSourceConfig) -> Unit = {},
    val onRemoveSource: (String) -> Unit = {},
    val onLxToggle: (String, Boolean) -> Unit = { _, _ -> },
    val onLxRemove: (String) -> Unit = {},
    val onLxAdd: (String, String, (Result<LxScriptRow>) -> Unit) -> Unit = { _, _, _ -> },
    val onRefreshProfile: () -> Unit = {},
    val onSearchArtists: (String) -> Unit = {},
    val onSearchAlbums: (String) -> Unit = {},
    val onOpenArtist: (String, String?, String, String?) -> Unit = { _, _, _, _ -> },
    val onCloseArtist: () -> Unit = {},
    val onOpenAlbum: (String, String?, String, String?, String, String?) -> Unit = { _, _, _, _, _, _ -> },
    val onCloseAlbum: () -> Unit = {},
)

private enum class MusicPane(val label: String) {
    Chart("榜单"),
    Artist("歌手"),
    Album("专辑"),
    Favorite("收藏"),
    History("最近"),
}

@Composable
fun MusicScreen(state: MusicUiState, actions: MusicActions, onOpenSearch: () -> Unit, onOpenSources: () -> Unit,
    onBack: (() -> Unit)? = null, openFavorites: Boolean = false, onFavoritesOpened: () -> Unit = {}) {
    LaunchedEffect(Unit) { actions.onStart() }
    var pane by rememberSaveable { mutableStateOf(MusicPane.Chart.name) }
    LaunchedEffect(openFavorites) {
        if (openFavorites) {
            pane = MusicPane.Favorite.name
            actions.onRefreshProfile()
            onFavoritesOpened()
        }
    }
    val current = MusicPane.valueOf(pane)
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    Row(Modifier.fillMaxSize().background(Ink.Ink).statusBarsPadding()) {
        Column(Modifier.weight(if (tablet && state.hasPlayback) 0.52f else 1f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "返回") }
                Text(stringResource(R.string.tab_music), style = MaterialTheme.typography.headlineSmall, color = Ink.OnSurface, modifier = Modifier.weight(1f))
                IconButton(onClick = onOpenSearch) { Icon(Icons.Rounded.Search, stringResource(R.string.music_search), tint = Ink.OnSurface) }
                IconButton(onClick = onOpenSources) { Icon(Icons.Rounded.Settings, stringResource(R.string.music_sources), tint = Ink.OnSurface) }
            }
            LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                items(MusicPane.entries.toList()) { item -> MusicChip(item.label, current == item) { pane = item.name } }
            }
            if (current == MusicPane.Chart && state.charts.size > 1) {
                LazyRow(contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    items(state.charts, key = { it.id }) { chart: MusicChart ->
                        MusicChip(chart.name, chart.id == state.chartId) { actions.onSelectChart(chart.id) }
                    }
                }
            }
            if (current == MusicPane.Artist) {
                MusicArtistPane(state, actions)
            } else if (current == MusicPane.Album) {
                MusicAlbumPane(state, actions)
            } else {
                val tracks = when (current) {
                    MusicPane.Favorite -> state.favorites
                    MusicPane.History -> state.history
                    else -> state.chartTracks
                }
                if (current == MusicPane.Chart) state.error?.let {
                    Text(it, color = Ink.Warning, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs))
                }
                if (state.chartLoading && current == MusicPane.Chart) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Primary) }
                } else if (tracks.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            val message = when (current) {
                                MusicPane.Favorite -> "还没有收藏，点歌曲旁的爱心就能收在这里"
                                MusicPane.History -> "听过的歌曲会出现在这里"
                                else -> stringResource(R.string.music_empty_tracks)
                            }
                            Text(message, color = Ink.OnSurfaceVariant, textAlign = TextAlign.Center)
                            if (current == MusicPane.Chart) TextButton(onClick = onOpenSources) { Text("管理音乐源") }
                            else TextButton(onClick = onOpenSearch) { Text("搜歌曲") }
                        }
                    }
                } else {
                    LazyColumn(contentPadding = PaddingValues(bottom = Space.xxxl)) {
                        itemsIndexed(tracks, key = { idx, t -> "${t.stableKey}:${t.sourceId}:$idx" }, contentType = { _, _ -> "music_track" }) { index, track ->
                            MusicTrackRow(
                                track = track,
                                rank = if (current == MusicPane.Chart) index + 1 else null,
                                playing = state.current?.stableKey == track.stableKey && state.playing,
                                active = state.current?.stableKey == track.stableKey,
                                favorite = track.stableKey in state.favoriteKeys,
                                onPlay = { actions.onPlay(tracks, index) },
                                onFavorite = { actions.onToggleFavorite(track) },
                                onArtistClick = track.artistId?.let { id -> { actions.onOpenArtist(id, track.sourceId, track.artist, null) } },
                                onAlbumClick = track.albumId?.let { id -> { actions.onOpenAlbum(id, track.sourceId, track.album, track.cover, track.artist, track.artistId) } },
                            )
                        }
                    }
                }
            }
        }
        if (tablet && state.hasPlayback) {
            Box(Modifier.weight(0.48f).fillMaxHeight().border(1.dp, Ink.CinemaGlassBorder)) {
                MusicPlayerContent(state, actions, showClose = false, isTablet = true)
            }
        }
    }
}

@Composable
private fun MusicChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = Ink.CinemaGlassBorder,
            selectedBorderColor = Ink.Primary,
        ),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Ink.SurfaceContainer,
            labelColor = Ink.OnSurfaceVariant,
            selectedContainerColor = Ink.PrimaryContainer,
            selectedLabelColor = Ink.Primary,
        ),
    )
}

private val ARTIST_HINTS = listOf("周杰伦", "林俊杰", "陈奕迅", "邓紫棋", "薛之谦", "蔡依林", "五月天", "孙燕姿")
private val ALBUM_HINTS = listOf("范特西", "叶惠美", "七里香", "十一月的萧邦", "第二天堂", "U87", "摩天动物园", "最伟大的作品")

private fun musicCover(url: String?, px: Int = 320): String? {
    if (url.isNullOrBlank()) return null
    if (url.contains("music.126.net") && !url.contains("param=")) return "$url?param=${px}y${px}"
    return url
}

private fun albumYear(ms: Long): String {
    if (ms <= 0L) return ""
    val millis = if (ms in 1 until 100_000_000_000L) ms * 1000L else ms
    return runCatching { java.text.SimpleDateFormat("yyyy", java.util.Locale.getDefault()).format(java.util.Date(millis)) }.getOrDefault("")
}

@Composable
private fun MusicInlineSearch(text: String, onText: (String) -> Unit, placeholder: String, onSearch: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text,
            onValueChange = onText,
            modifier = Modifier.weight(1f),
            placeholder = { Text(placeholder) },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSearch() }),
        )
        IconButton(onClick = { keyboard?.hide(); onSearch() }) {
            Icon(Icons.Rounded.Search, stringResource(R.string.music_search), tint = Ink.Primary)
        }
    }
}

@Composable
private fun MusicArtistPane(state: MusicUiState, actions: MusicActions) {
    var text by rememberSaveable { mutableStateOf(state.artistQuery) }
    Column(Modifier.fillMaxSize()) {
        MusicInlineSearch(text, { text = it }, "搜歌手，比如 周杰伦") { actions.onSearchArtists(text) }
        state.artistError?.let {
            Text(it, color = Ink.Warning, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs))
        }
        when {
            state.artistLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Primary) }
            state.artists.isNotEmpty() -> LazyColumn(contentPadding = PaddingValues(bottom = Space.xxxl)) {
                itemsIndexed(state.artists, key = { idx, a -> "${a.id}:$idx" }) { _, artist ->
                    MusicArtistRow(artist = artist) { actions.onOpenArtist(artist.id, artist.sourceId, artist.name, artist.avatar) }
                }
            }
            !state.artistSearched -> Column(Modifier.fillMaxSize().padding(top = Space.m)) {
                Text("热门歌手", style = MaterialTheme.typography.titleSmall, color = Ink.OnSurface, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s))
                LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    items(ARTIST_HINTS, key = { "artist-hint:$it" }) { name ->
                        MusicChip(name, false) { text = name; actions.onSearchArtists(name) }
                    }
                }
                Text("点歌手进主页，看热门歌曲和专辑", style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.l))
            }
            else -> Box(Modifier.fillMaxSize().padding(top = Space.xxl), contentAlignment = Alignment.TopCenter) {
                Text("没搜到这位歌手，换个名字试试", color = Ink.OnSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MusicAlbumPane(state: MusicUiState, actions: MusicActions) {
    var text by rememberSaveable { mutableStateOf(state.albumQuery) }
    Column(Modifier.fillMaxSize()) {
        MusicInlineSearch(text, { text = it }, "搜专辑，比如 范特西") { actions.onSearchAlbums(text) }
        state.albumError?.let {
            Text(it, color = Ink.Warning, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs))
        }
        when {
            state.albumLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Primary) }
            state.albums.isNotEmpty() -> LazyColumn(contentPadding = PaddingValues(bottom = Space.xxxl)) {
                itemsIndexed(state.albums, key = { idx, a -> "${a.id}:$idx" }) { _, album ->
                    MusicAlbumRow(album = album) {
                        actions.onOpenAlbum(album.id, album.sourceId, album.name, album.cover, album.artist, album.artistId)
                    }
                }
            }
            !state.albumSearched -> Column(Modifier.fillMaxSize().padding(top = Space.m)) {
                Text("热门专辑", style = MaterialTheme.typography.titleSmall, color = Ink.OnSurface, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s))
                LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    items(ALBUM_HINTS, key = { "album-hint:$it" }) { name ->
                        MusicChip(name, false) { text = name; actions.onSearchAlbums(name) }
                    }
                }
                Text("点专辑看整张曲目，一键播放全部", style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.l))
            }
            else -> Box(Modifier.fillMaxSize().padding(top = Space.xxl), contentAlignment = Alignment.TopCenter) {
                Text("没搜到这张专辑，换个名字试试", color = Ink.OnSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MusicArtistRow(artist: MusicArtist, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = artist.name, onClick = onClick).padding(horizontal = Space.l, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(54.dp).clip(CircleShape).background(Ink.SurfaceContainer).border(1.dp, Ink.CinemaGlassBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (artist.avatar != null) {
                AsyncImage(model = musicCover(artist.avatar, 320), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(Icons.Rounded.Person, null, tint = Ink.OnSurfaceVariant, modifier = Modifier.size(26.dp))
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = Space.m)) {
            Text(artist.name, style = MaterialTheme.typography.titleMedium, color = Ink.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val stats = listOf(
                if (artist.songCount > 0) "${artist.songCount} 首歌" else "",
                if (artist.albumCount > 0) "${artist.albumCount} 张专辑" else "",
            ).filter { it.isNotBlank() }.joinToString(" · ")
            val sub = listOf(artist.alias, stats).filter { it.isNotBlank() }.joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(sub, style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.Rounded.KeyboardArrowRight, null, tint = Ink.OnSurfaceVariant)
    }
}

@Composable
private fun MusicAlbumRow(album: MusicAlbum, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = album.name, onClick = onClick).padding(horizontal = Space.l, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(Ink.SurfaceContainer).border(1.dp, Ink.CinemaGlassBorder, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (album.cover != null) {
                AsyncImage(model = musicCover(album.cover, 480), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(painterResource(R.drawable.ic_tab_music), null, tint = Ink.Primary, modifier = Modifier.size(22.dp))
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = Space.m)) {
            Text(album.name, style = MaterialTheme.typography.titleMedium, color = Ink.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOf(album.artist, albumYear(album.publishTimeMs), if (album.songCount > 0) "${album.songCount} 首" else "").filter { it.isNotBlank() }.joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(sub, style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(Icons.Rounded.KeyboardArrowRight, null, tint = Ink.OnSurfaceVariant)
    }
}

@Composable
fun MusicArtistScreen(state: MusicUiState, actions: MusicActions, onOpenPlayer: () -> Unit = {}) {
    val page = state.artistPage ?: return
    val artist = page.artist
    var descExpanded by rememberSaveable(artist.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Ink.Ink).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.s), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = actions.onCloseArtist) { Icon(Icons.Rounded.ArrowBack, stringResource(R.string.back), tint = Ink.OnSurface) }
            Text("歌手", style = MaterialTheme.typography.titleMedium, color = Ink.OnSurface, fontWeight = FontWeight.SemiBold)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = Space.xxxl)) {
            item(key = "artist_header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(104.dp).clip(CircleShape).background(Ink.SurfaceContainer).border(2.dp, Ink.CinemaGlassBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (artist.avatar != null) {
                            AsyncImage(model = musicCover(artist.avatar, 320), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(Icons.Rounded.Person, null, tint = Ink.OnSurfaceVariant, modifier = Modifier.size(48.dp))
                        }
                    }
                    Spacer(Modifier.height(Space.m))
                    Text(artist.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Ink.OnSurface, textAlign = TextAlign.Center)
                    if (artist.alias.isNotBlank()) {
                        Text(artist.alias, style = MaterialTheme.typography.bodyMedium, color = Ink.OnSurfaceVariant, textAlign = TextAlign.Center)
                    }
                    val stats = listOf(
                        if (artist.songCount > 0) "${artist.songCount} 首歌" else "",
                        if (artist.albumCount > 0) "${artist.albumCount} 张专辑" else "",
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    if (stats.isNotBlank()) {
                        Spacer(Modifier.height(Space.xs))
                        Text(stats, style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant)
                    }
                    Spacer(Modifier.height(Space.m))
                    Button(
                        onClick = { actions.onPlay(page.songs, 0) },
                        enabled = page.songs.isNotEmpty(),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Primary, contentColor = Ink.OnPrimary),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(Space.xs))
                        Text("播放热门歌曲")
                    }
                    if (artist.description.isNotBlank()) {
                        Spacer(Modifier.height(Space.m))
                        Text(
                            artist.description.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.OnSurfaceVariant,
                            maxLines = if (descExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            if (descExpanded) "收起简介" else "展开简介",
                            style = MaterialTheme.typography.labelMedium,
                            color = Ink.Primary,
                            modifier = Modifier.padding(top = Space.xs).clip(RoundedCornerShape(6.dp))
                                .clickable(onClickLabel = if (descExpanded) "收起简介" else "展开简介") { descExpanded = !descExpanded }
                                .padding(Space.xs),
                        )
                    }
                }
            }
            when {
                page.loading -> item(key = "artist_loading") {
                    Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Primary) }
                }
                page.failed -> item(key = "artist_failed") {
                    Column(Modifier.fillMaxWidth().padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("这位歌手的信息暂时拉不到", color = Ink.OnSurfaceVariant)
                        TextButton(onClick = { actions.onOpenArtist(artist.id, artist.sourceId.ifBlank { null }, artist.name, artist.avatar) }) { Text("重试", color = Ink.Primary) }
                    }
                }
                else -> {
                    if (page.albums.isNotEmpty()) {
                        item(key = "artist_albums_title") {
                            Text("专辑", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Ink.OnSurface, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s))
                        }
                        item(key = "artist_albums") {
                            LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                itemsIndexed(page.albums, key = { idx, a -> "art-alb:${a.id}:$idx" }) { _, album ->
                                    MusicAlbumCard(album = album, artistFallback = artist.name) {
                                        actions.onOpenAlbum(album.id, album.sourceId, album.name, album.cover, album.artist.ifBlank { artist.name }, album.artistId)
                                    }
                                }
                            }
                        }
                    }
                    if (page.songs.isNotEmpty()) {
                        item(key = "artist_songs_title") {
                            Text("热门歌曲", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Ink.OnSurface, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s))
                        }
                        itemsIndexed(page.songs, key = { idx, t -> "art-song:${t.stableKey}:$idx" }) { idx, track ->
                            MusicTrackRow(
                                track = track,
                                rank = idx + 1,
                                playing = state.current?.stableKey == track.stableKey && state.playing,
                                active = state.current?.stableKey == track.stableKey,
                                favorite = track.stableKey in state.favoriteKeys,
                                onPlay = { actions.onPlay(page.songs, idx) },
                                onFavorite = { actions.onToggleFavorite(track) },
                                onAlbumClick = track.albumId?.let { id -> { actions.onOpenAlbum(id, track.sourceId, track.album, track.cover, track.artist, track.artistId) } },
                            )
                        }
                    }
                }
            }
        }
        if (state.hasPlayback) {
            MusicMiniBar(state = state, onOpen = onOpenPlayer, onToggle = actions.onToggle, onClose = actions.onStop)
        }
    }
}

@Composable
private fun MusicAlbumCard(album: MusicAlbum, artistFallback: String = "", onClick: () -> Unit) {
    Column(Modifier.width(112.dp).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = album.name, onClick = onClick)) {
        Box(
            Modifier.size(112.dp).clip(RoundedCornerShape(14.dp)).background(Ink.SurfaceContainer).border(1.dp, Ink.CinemaGlassBorder, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (album.cover != null) {
                AsyncImage(model = musicCover(album.cover, 480), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(painterResource(R.drawable.ic_tab_music), null, tint = Ink.Primary, modifier = Modifier.size(30.dp))
            }
        }
        Spacer(Modifier.height(Space.xs))
        Text(album.name, style = MaterialTheme.typography.bodySmall, color = Ink.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = listOf(albumYear(album.publishTimeMs), album.artist.ifBlank { artistFallback }).filter { it.isNotBlank() }.joinToString(" · ")
        if (sub.isNotBlank()) {
            Text(sub, style = MaterialTheme.typography.labelSmall, color = Ink.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MusicArtistCard(artist: MusicArtist, onClick: () -> Unit) {
    Column(
        Modifier.width(96.dp).clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = artist.name, onClick = onClick).padding(vertical = Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(80.dp).clip(CircleShape).background(Ink.SurfaceContainer).border(1.dp, Ink.CinemaGlassBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (artist.avatar != null) {
                AsyncImage(model = musicCover(artist.avatar, 320), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(Icons.Rounded.Person, null, tint = Ink.OnSurfaceVariant, modifier = Modifier.size(34.dp))
            }
        }
        Spacer(Modifier.height(Space.xs))
        Text(artist.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = Ink.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        val sub = when {
            artist.alias.isNotBlank() -> artist.alias
            artist.songCount > 0 -> "${artist.songCount} 首歌"
            else -> ""
        }
        if (sub.isNotBlank()) {
            Text(sub, style = MaterialTheme.typography.labelSmall, color = Ink.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun MusicAlbumScreen(state: MusicUiState, actions: MusicActions, onOpenPlayer: () -> Unit = {}) {
    val page = state.albumPage ?: return
    val album = page.album
    var descExpanded by rememberSaveable(album.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Ink.Ink).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.s), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = actions.onCloseAlbum) { Icon(Icons.Rounded.ArrowBack, stringResource(R.string.back), tint = Ink.OnSurface) }
            Text("专辑", style = MaterialTheme.typography.titleMedium, color = Ink.OnSurface, fontWeight = FontWeight.SemiBold)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = Space.xxxl)) {
            item(key = "album_header") {
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(176.dp).clip(RoundedCornerShape(20.dp)).background(Ink.SurfaceContainer).border(1.dp, Ink.CinemaGlassBorder, RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (album.cover != null) {
                            AsyncImage(model = musicCover(album.cover, 480), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(painterResource(R.drawable.ic_tab_music), null, tint = Ink.Primary, modifier = Modifier.size(56.dp))
                        }
                    }
                    Spacer(Modifier.height(Space.m))
                    Text(album.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Ink.OnSurface, textAlign = TextAlign.Center)
                    if (album.artist.isNotBlank()) {
                        val artistId = album.artistId
                        Text(
                            album.artist,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (artistId != null) Ink.Primary else Ink.OnSurfaceVariant,
                            modifier = if (artistId != null) {
                                Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClickLabel = "打开歌手 ${album.artist}") {
                                    actions.onOpenArtist(artistId, album.sourceId.ifBlank { null }, album.artist, null)
                                }
                            } else Modifier,
                        )
                    }
                    val count = page.songs.size.takeIf { it > 0 } ?: album.songCount
                    val meta = listOf(albumYear(album.publishTimeMs), if (count > 0) "$count 首" else "").filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant, modifier = Modifier.padding(top = Space.xs))
                    }
                    Spacer(Modifier.height(Space.m))
                    Button(
                        onClick = { actions.onPlay(page.songs, 0) },
                        enabled = page.songs.isNotEmpty(),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = Ink.Primary, contentColor = Ink.OnPrimary),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(Space.xs))
                        Text("播放全部")
                    }
                    if (page.description.isNotBlank()) {
                        Spacer(Modifier.height(Space.m))
                        Text(
                            page.description.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.OnSurfaceVariant,
                            maxLines = if (descExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            if (descExpanded) "收起" else "展开简介",
                            style = MaterialTheme.typography.labelMedium,
                            color = Ink.Primary,
                            modifier = Modifier.padding(top = Space.xs).clip(RoundedCornerShape(6.dp))
                                .clickable(onClickLabel = if (descExpanded) "收起简介" else "展开简介") { descExpanded = !descExpanded }
                                .padding(Space.xs),
                        )
                    }
                }
            }
            when {
                page.loading -> item(key = "album_loading") {
                    Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Primary) }
                }
                page.failed -> item(key = "album_failed") {
                    Column(Modifier.fillMaxWidth().padding(Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("专辑曲目暂时拉不到", color = Ink.OnSurfaceVariant)
                        TextButton(onClick = { actions.onOpenAlbum(album.id, album.sourceId.ifBlank { null }, album.name, album.cover, album.artist, album.artistId) }) { Text("重试", color = Ink.Primary) }
                    }
                }
                else -> itemsIndexed(page.songs, key = { idx, t -> "alb-song:${t.stableKey}:$idx" }) { idx, track ->
                    MusicTrackRow(
                        track = track,
                        rank = idx + 1,
                        playing = state.current?.stableKey == track.stableKey && state.playing,
                        active = state.current?.stableKey == track.stableKey,
                        favorite = track.stableKey in state.favoriteKeys,
                        onPlay = { actions.onPlay(page.songs, idx) },
                        onFavorite = { actions.onToggleFavorite(track) },
                        onArtistClick = track.artistId?.let { id -> { actions.onOpenArtist(id, track.sourceId, track.artist, null) } },
                    )
                }
            }
        }
        if (state.hasPlayback) {
            MusicMiniBar(state = state, onOpen = onOpenPlayer, onToggle = actions.onToggle, onClose = actions.onStop)
        }
    }
}

@Composable
fun MusicTrackRow(
    track: MusicTrack,
    playing: Boolean,
    favorite: Boolean,
    onPlay: () -> Unit,
    onFavorite: () -> Unit,
    rank: Int? = null,
    active: Boolean = playing,
    onArtistClick: (() -> Unit)? = null,
    onAlbumClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = Space.m, vertical = Space.xxs)
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) Ink.PrimaryContainer.copy(alpha = 0.55f) else Color.Transparent)
            .clickable(onClickLabel = track.title, onClick = onPlay)
            .padding(horizontal = Space.s, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rank != null) {
            Text(
                text = "%02d".format(rank),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.Medium,
                color = if (rank <= 3 || active) Ink.Primary else Ink.OnSurfaceVariant,
                modifier = Modifier.width(28.dp),
                textAlign = TextAlign.Center,
            )
        }
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(12.dp)).background(Ink.SurfaceContainer).border(1.dp, Ink.CinemaGlassBorder, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (track.cover != null) {
                AsyncImage(model = musicCover(track.cover, 240), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(painterResource(R.drawable.ic_tab_music), null, tint = if (active) Ink.Primary else Ink.OnSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = Space.m)) {
            Text(
                track.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = if (active) Ink.Primary else Ink.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val showAlbum = track.album.isNotBlank() && track.album != track.artist
            if (track.artist.isNotBlank() || showAlbum) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track.artist.isNotBlank()) {
                        val link = if (onArtistClick != null) Ink.Primary else Ink.OnSurfaceVariant
                        Text(
                            track.artist, style = MaterialTheme.typography.bodySmall, color = link, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).then(
                                if (onArtistClick != null) Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClickLabel = "打开歌手 ${track.artist}", onClick = onArtistClick) else Modifier),
                        )
                    }
                    if (track.artist.isNotBlank() && showAlbum) {
                        Text(" · ", style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant)
                    }
                    if (showAlbum) {
                        val link = if (onAlbumClick != null) Ink.Primary else Ink.OnSurfaceVariant
                        Text(
                            track.album, style = MaterialTheme.typography.bodySmall, color = link, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).then(
                                if (onAlbumClick != null) Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClickLabel = "打开专辑 ${track.album}", onClick = onAlbumClick) else Modifier),
                        )
                    }
                }
            }
        }
        if (track.durationMs > 0) {
            Text(formatMusicTime(track.durationMs), style = MaterialTheme.typography.labelMedium, color = Ink.OnSurfaceVariant)
        }
        IconButton(onClick = onFavorite) {
            Icon(
                imageVector = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = stringResource(if (favorite) R.string.music_favorite_remove else R.string.music_favorite_add),
                tint = if (favorite) Ink.HeartActive else Ink.OnSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
fun MusicPlayerScreen(state: MusicUiState, actions: MusicActions) {
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    Box(Modifier.fillMaxSize().background(Ink.CinemaDeepBg)) {
        MusicPlayerContent(state, actions, showClose = true, isTablet = tablet, onClose = actions.onClose)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicPlayerContent(
    state: MusicUiState,
    actions: MusicActions,
    showClose: Boolean,
    isTablet: Boolean = false,
    onClose: () -> Unit = {},
) {
    val track = state.current
    val favorite = track != null && track.stableKey in state.favoriteKeys
    var fullLyricMode by rememberSaveable { mutableStateOf(false) }
    var queueSheetOpen by remember { mutableStateOf(false) }

    Box(
        Modifier.fillMaxSize()
            .background(
                // craft-lint: ignore D005 - cinema ambient halo behind QQ Music player cover & lyrics.
                Brush.radialGradient(
                    colors = listOf(Ink.CinemaAmbientGlow, Ink.CinemaDeepBg),
                    center = Offset(480f, 360f),
                    radius = 960f,
                ),
            )
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = Space.xl)) {
            // QQ Music Top Bar: collapse chevron + centered title/artist + Cover/Lyric pill
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showClose) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.back), tint = Ink.OnSurface, modifier = Modifier.size(28.dp))
                    }
                }
                Column(Modifier.weight(1f).padding(horizontal = Space.s), horizontalAlignment = if (showClose) Alignment.CenterHorizontally else Alignment.Start) {
                    Text(
                        track?.title ?: stringResource(R.string.tab_music),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!track?.artist.isNullOrBlank()) {
                        Text(track?.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!isTablet) {
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(if (fullLyricMode) Ink.PrimaryContainer else Ink.CinemaGlass)
                            .border(1.dp, if (fullLyricMode) Ink.Primary else Ink.CinemaGlassBorder, RoundedCornerShape(50))
                            .clickable(onClickLabel = stringResource(R.string.music_lyric_on)) { fullLyricMode = !fullLyricMode }
                            .padding(horizontal = Space.m, vertical = 6.dp),
                    ) {
                        Text(
                            text = if (fullLyricMode) "封面" else "词",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (fullLyricMode) Ink.Primary else Ink.OnSurface,
                        )
                    }
                }
            }

            // Center Stage: Tablet splits Vinyl Cover + Full QQ Lyrics; Phone toggles seamlessly
            if (isTablet && showClose) {
                Row(Modifier.weight(1f).fillMaxWidth().padding(vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.xl), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(0.45f), horizontalAlignment = Alignment.CenterHorizontally) {
                        QqVinylArtwork(cover = track?.cover, playing = state.playing, size = 248.dp, onClick = actions.onToggle)
                        Spacer(Modifier.height(Space.l))
                        MusicQualityPills(state, actions)
                    }
                    Box(Modifier.weight(0.55f).fillMaxHeight()) {
                        QqStyleLyricView(state = state, onSeek = actions.onSeek, onTapEmpty = {})
                    }
                }
            } else if (fullLyricMode) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = Space.s)) {
                    QqStyleLyricView(state = state, onSeek = actions.onSeek, onTapEmpty = { fullLyricMode = false })
                }
            } else {
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    QqVinylArtwork(
                        cover = track?.cover,
                        playing = state.playing,
                        size = if (isTablet) 176.dp else 244.dp,
                        onClick = { if (!isTablet) fullLyricMode = true else actions.onToggle() },
                    )
                    Spacer(Modifier.height(Space.xl))
                    // QQ Music Signature 2-Line Live Lyric Preview right under album artwork
                    QqTwoLineLyricPreview(
                        state = state,
                        onExpand = { if (!isTablet) fullLyricMode = true },
                    )
                }
            }

            // QQ Music Action Row: Quality + Favorite + Mode + Queue
            Row(Modifier.fillMaxWidth().padding(bottom = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                MusicQualityPills(state, actions)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (track != null) {
                        IconButton(onClick = { actions.onToggleFavorite(track) }) {
                            Icon(
                                imageVector = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = stringResource(if (favorite) R.string.music_favorite_remove else R.string.music_favorite_add),
                                tint = if (favorite) Ink.HeartActive else Ink.OnSurfaceVariant,
                            )
                        }
                    }
                    IconButton(onClick = { queueSheetOpen = true }) {
                        Icon(Icons.Rounded.List, stringResource(R.string.tab_music), tint = Ink.OnSurfaceVariant)
                    }
                }
            }

            QqMusicSeekBar(state, actions)
            QqMusicTransport(state, actions, onOpenQueue = { queueSheetOpen = true })
            Spacer(Modifier.height(Space.m))
        }
    }

    if (queueSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { queueSheetOpen = false },
            containerColor = Ink.SurfaceLow,
            contentColor = Ink.OnSurface,
        ) {
            Column(Modifier.fillMaxWidth().padding(bottom = Space.xl)) {
                Text(
                    "播放队列 · ${state.queue.size} 首",
                    style = MaterialTheme.typography.titleMedium,
                    color = Ink.OnSurface,
                    modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s),
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    itemsIndexed(state.queue, key = { idx, t -> "q:${t.stableKey}:$idx" }) { idx, item ->
                        MusicTrackRow(
                            track = item,
                            rank = idx + 1,
                            playing = state.current?.stableKey == item.stableKey && state.playing,
                            active = state.current?.stableKey == item.stableKey,
                            favorite = item.stableKey in state.favoriteKeys,
                            onPlay = {
                                actions.onPlay(state.queue, idx)
                                queueSheetOpen = false
                            },
                            onFavorite = { actions.onToggleFavorite(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QqVinylArtwork(cover: String?, playing: Boolean, size: Dp, onClick: () -> Unit) {
    val discScale by animateFloatAsState(
        targetValue = if (playing) 1f else 0.93f,
        animationSpec = tween(DesignTokens.Motion.MEDIUM_MS),
        label = "qqVinylScale",
    )
    Box(
        Modifier.size(size)
            .graphicsLayer { scaleX = discScale; scaleY = discScale }
            .clip(CircleShape)
            .background(Ink.VinylDisc)
            .border(6.dp, Ink.VinylGroove, CircleShape)
            .clickable(onClickLabel = stringResource(R.string.music_lyric_on), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size - 28.dp)
                .clip(CircleShape)
                .background(Ink.SurfaceContainer)
                .border(2.dp, Ink.CinemaGlassBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (cover != null) {
                AsyncImage(model = musicCover(cover, 640), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(painterResource(R.drawable.ic_tab_music), null, tint = Ink.Primary, modifier = Modifier.size(60.dp))
            }
        }
    }
}

@Composable
private fun QqTwoLineLyricPreview(state: MusicUiState, onExpand: () -> Unit) {
    if (!state.lyricOn) return
    val idx = state.currentLyricIndex()
    val currentLine = state.lyric.getOrNull(idx.coerceAtLeast(0))?.text
    val nextLine = if (idx >= 0) state.lyric.getOrNull(idx + 1)?.text else state.lyric.getOrNull(1)?.text
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = stringResource(R.string.music_lyric_on), onClick = onExpand)
            .padding(horizontal = Space.m, vertical = Space.s),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.lyric.isEmpty()) {
            Text(stringResource(R.string.music_no_lyric), style = MaterialTheme.typography.bodyMedium, color = Ink.OnSurfaceVariant, textAlign = TextAlign.Center)
        } else {
            Text(
                text = currentLine.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = Ink.LyricActive,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            if (!nextLine.isNullOrBlank()) {
                Spacer(Modifier.height(Space.xs))
                Text(
                    text = nextLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink.LyricNear,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * QQ音乐风格逐行高亮自动滚动歌词：
 * - 激活行居中放大加粗 + 暖琥珀光感高亮；
 * - 邻行按距离平滑衰减透明度（0.62 -> 0.30）；
 * - 点击任意歌词行直接跳转对应时间戳播放。
 */
@Composable
private fun QqStyleLyricView(state: MusicUiState, onSeek: (Long) -> Unit, onTapEmpty: () -> Unit) {
    if (!state.lyricOn || state.lyric.isEmpty()) {
        Box(
            Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.music_lyric_on), onClick = onTapEmpty),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (!state.lyricOn) "歌词已关闭" else stringResource(R.string.music_no_lyric),
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.OnSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    val activeIdx = state.currentLyricIndex()
    val listState = rememberLazyListState()
    LaunchedEffect(activeIdx, state.lyric.size) {
        if (activeIdx in state.lyric.indices) {
            listState.animateScrollToItem((activeIdx - 2).coerceAtLeast(0))
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 84.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            itemsIndexed(state.lyric, key = { pos, line -> "$pos:${line.timeMs}" }, contentType = { _, _ -> "lyric_line" }) { pos, line ->
                val dist = if (activeIdx < 0) 2 else abs(pos - activeIdx)
                val active = pos == activeIdx
                val targetColor = when {
                    active -> Ink.LyricActive
                    dist == 1 -> Ink.LyricNear
                    else -> Ink.LyricFar
                }
                val textColor by animateColorAsState(targetColor, tween(DesignTokens.Motion.MEDIUM_MS), label = "lyricColor")
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) Ink.PrimaryContainer.copy(alpha = 0.28f) else Color.Transparent)
                        .clickable(onClickLabel = line.text) { onSeek(line.timeMs) }
                        .padding(horizontal = Space.m, vertical = if (active) Space.m else Space.s),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = line.text,
                        color = textColor,
                        style = if (active) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        // Top & bottom soft cinema vignette fades so lyrics float effortlessly
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(36.dp).background(
                // craft-lint: ignore D005 - lyric edge fade scrim.
                Brush.verticalGradient(listOf(Ink.CinemaDeepBg, Color.Transparent)),
            ),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(36.dp).background(
                // craft-lint: ignore D005 - lyric edge fade scrim.
                Brush.verticalGradient(listOf(Color.Transparent, Ink.CinemaDeepBg)),
            ),
        )
    }
}

@Composable
private fun MusicQualityPills(state: MusicUiState, actions: MusicActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
        MusicQuality.entries.forEach { quality ->
            val selected = quality == state.quality
            val badge = when (quality) {
                MusicQuality.LOSSLESS -> "SQ 无损"
                MusicQuality.HIGH -> "HQ 高品"
                MusicQuality.LOW -> "标准"
            }
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (selected) Ink.PrimaryContainer else Ink.CinemaGlass)
                    .border(1.dp, if (selected) Ink.Primary else Ink.CinemaGlassBorder, RoundedCornerShape(50))
                    .clickable(onClickLabel = badge) { actions.onQuality(quality) }
                    .padding(horizontal = Space.s, vertical = Space.xs),
            ) {
                Text(
                    badge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) Ink.Primary else Ink.OnSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun QqMusicSeekBar(state: MusicUiState, actions: MusicActions) {
    val duration = state.durationMs.coerceAtLeast(1L)
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableStateOf(0f) }
    val fraction = if (dragging) dragFraction else (state.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val shownMs = if (dragging) (dragFraction * duration).toLong() else state.positionMs

    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = fraction,
            onValueChange = {
                dragging = true
                dragFraction = it
            },
            onValueChangeFinished = {
                actions.onSeek((dragFraction * duration).toLong())
                dragging = false
            },
            colors = SliderDefaults.colors(
                thumbColor = Ink.Primary,
                activeTrackColor = Ink.Primary,
                inactiveTrackColor = Ink.SurfaceHigh,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs)) {
            Text(formatMusicTime(shownMs), style = MaterialTheme.typography.labelSmall, color = Ink.OnSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(formatMusicTime(state.durationMs), style = MaterialTheme.typography.labelSmall, color = Ink.OnSurfaceVariant)
        }
    }
}

@Composable
private fun QqMusicTransport(state: MusicUiState, actions: MusicActions, onOpenQueue: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = Space.s),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = actions.onCycleMode) {
            Text(state.mode.label, style = MaterialTheme.typography.labelMedium, color = Ink.OnSurfaceVariant)
        }
        TextButton(onClick = actions.onPrevious) {
            Text(stringResource(R.string.music_previous), color = Ink.OnSurface, style = MaterialTheme.typography.titleSmall)
        }
        Box(
            Modifier.size(68.dp)
                .clip(CircleShape)
                .background(Ink.Primary)
                .border(3.dp, Ink.PrimaryContainer, CircleShape)
                .clickable(onClickLabel = stringResource(if (state.playing) R.string.music_pause else R.string.music_play), onClick = actions.onToggle),
            contentAlignment = Alignment.Center,
        ) {
            if (state.buffering) {
                CircularProgressIndicator(Modifier.size(24.dp), color = Ink.OnPrimary, strokeWidth = 2.dp)
            } else {
                Icon(
                    painterResource(if (state.playing) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                    stringResource(if (state.playing) R.string.music_pause else R.string.music_play),
                    tint = Ink.OnPrimary,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        TextButton(onClick = actions.onNext) {
            Text(stringResource(R.string.music_next), color = Ink.OnSurface, style = MaterialTheme.typography.titleSmall)
        }
        TextButton(onClick = onOpenQueue) {
            Text("队列", style = MaterialTheme.typography.labelMedium, color = Ink.OnSurfaceVariant)
        }
    }
}

@Composable
fun MusicMiniBar(state: MusicUiState, onOpen: () -> Unit, onToggle: () -> Unit, onClose: () -> Unit = {}) {
    val track = state.current ?: return
    val activeLyric = state.lyric.getOrNull(state.currentLyricIndex())?.text?.takeIf { it.isNotBlank() }
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = Space.m, vertical = Space.xs)
            .clip(RoundedCornerShape(20.dp))
            .background(Ink.CinemaGlass)
            .border(1.dp, Ink.CinemaGlassBorder, RoundedCornerShape(20.dp))
            .clickable(onClickLabel = track.title, onClick = onOpen),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(Ink.VinylDisc).border(2.dp, Ink.VinylGroove, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (track.cover != null) {
                    AsyncImage(model = musicCover(track.cover, 240), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(painterResource(R.drawable.ic_tab_music), null, tint = Ink.Primary, modifier = Modifier.size(18.dp))
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = Space.m)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Ink.OnSurface, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = activeLyric ?: track.artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (activeLyric != null) Ink.Primary else Ink.OnSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onClick = onToggle) {
                Icon(
                    painterResource(if (state.playing) R.drawable.ic_player_pause else R.drawable.ic_player_play),
                    stringResource(if (state.playing) R.string.music_pause else R.string.music_play),
                    tint = Ink.Primary,
                )
            }
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Rounded.Close,
                    stringResource(R.string.music_close),
                    tint = Ink.OnSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        LinearProgressIndicator(
            progress = { (state.positionMs.toFloat() / state.durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(2.dp),
            color = Ink.Primary,
            trackColor = Color.Transparent,
        )
    }
}

private val SEARCH_HINTS = listOf("周杰伦", "晴天", "林俊杰", "稻香", "邓紫棋", "七里香")

@Composable
private fun MusicSearchSectionHeader(title: String, suffix: String = "") {
    Row(
        Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.l, bottom = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).height(16.dp).clip(RoundedCornerShape(2.dp)).background(Ink.Primary))
        Spacer(Modifier.width(Space.s))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Ink.OnSurface)
        if (suffix.isNotBlank()) {
            Spacer(Modifier.width(Space.s))
            Text(suffix, style = MaterialTheme.typography.labelMedium, color = Ink.OnSurfaceVariant)
        }
    }
}

@Composable
private fun MusicSearchIdle(onHint: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(56.dp))
        Icon(Icons.Rounded.Search, null, tint = Ink.OnSurfaceVariant.copy(alpha = 0.45f), modifier = Modifier.size(46.dp))
        Spacer(Modifier.height(Space.m))
        Text("搜索歌曲、歌手或专辑", style = MaterialTheme.typography.titleMedium, color = Ink.OnSurface)
        Spacer(Modifier.height(Space.xs))
        Text("先找到人和专辑，再一首一首点着听", style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant)
        Spacer(Modifier.height(Space.l))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            items(SEARCH_HINTS, key = { "search-hint:$it" }) { hint ->
                MusicChip(label = hint, selected = false, onClick = { onHint(hint) })
            }
        }
    }
}

@Composable
fun MusicSearchScreen(
    onToggleFavorite: (MusicTrack) -> Unit,
    state: MusicUiState, onBack: () -> Unit, onSearch: (String) -> Unit, onPlay: (List<MusicTrack>, Int) -> Unit,
    onOpenArtist: (String, String?, String, String?) -> Unit = { _, _, _, _ -> },
    onOpenAlbum: (String, String?, String, String?, String, String?) -> Unit = { _, _, _, _, _, _ -> },
    onOpenPlayer: () -> Unit = {}, onTogglePlay: () -> Unit = {}, onStop: () -> Unit = {},
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var text by rememberSaveable { mutableStateOf(state.query) }
    val hasAny = state.searchArtists.isNotEmpty() || state.searchAlbums.isNotEmpty() || state.searchTracks.isNotEmpty()
    Column(Modifier.fillMaxSize().background(Ink.Ink).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, stringResource(R.string.back), tint = Ink.OnSurface) }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.music_search)) },
                singleLine = true,
                trailingIcon = if (text.isNotEmpty()) {
                    {
                        IconButton(onClick = { text = ""; onSearch("") }) {
                            Icon(Icons.Rounded.Close, "清空", tint = Ink.OnSurfaceVariant, modifier = Modifier.size(18.dp))
                        }
                    }
                } else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSearch(text) }),
            )
            IconButton(onClick = { keyboard?.hide(); onSearch(text) }) {
                Icon(Icons.Rounded.Search, stringResource(R.string.music_search), tint = Ink.Primary)
            }
        }
        if (state.searchPartial && state.searchTracks.isEmpty() && state.searchAlbums.isEmpty()) {
            Text(stringResource(R.string.music_partial), color = Ink.Warning, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = Space.l))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        when {
            state.query.isBlank() && !hasAny && !state.searchLoading -> MusicSearchIdle { hint ->
                text = hint
                keyboard?.hide()
                onSearch(hint)
            }
            state.searchLoading && !hasAny -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink.Primary) }
            !hasAny -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(state.error ?: stringResource(R.string.music_empty_tracks), color = Ink.OnSurfaceVariant)
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                if (state.searchArtists.isNotEmpty()) {
                    item(key = "search_artists_header") { MusicSearchSectionHeader("歌手") }
                    item(key = "search_artists_row") {
                        LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            itemsIndexed(state.searchArtists, key = { idx, a -> "search-artist:${a.id}:$idx" }) { _, artist ->
                                MusicArtistCard(artist = artist) {
                                    onOpenArtist(artist.id, artist.sourceId.ifBlank { null }, artist.name, artist.avatar)
                                }
                            }
                        }
                    }
                }
                if (state.searchAlbums.isNotEmpty()) {
                    item(key = "search_albums_header") { MusicSearchSectionHeader("专辑") }
                    item(key = "search_albums_row") {
                        LazyRow(contentPadding = PaddingValues(horizontal = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            itemsIndexed(state.searchAlbums, key = { idx, a -> "search-album:${a.id}:$idx" }) { _, album ->
                                MusicAlbumCard(album = album, artistFallback = album.artist) {
                                    onOpenAlbum(album.id, album.sourceId.ifBlank { null }, album.name, album.cover, album.artist, album.artistId)
                                }
                            }
                        }
                    }
                }
                if (state.searchTracks.isNotEmpty()) {
                    item(key = "search_tracks_header") { MusicSearchSectionHeader("歌曲", "共 ${state.searchTracks.size} 首") }
                    itemsIndexed(state.searchTracks, key = { idx, t -> "search-song:${t.stableKey}:${t.sourceId}:$idx" }) { idx, track ->
                        MusicTrackRow(
                            track = track,
                            playing = state.current?.stableKey == track.stableKey && state.playing,
                            active = state.current?.stableKey == track.stableKey,
                            favorite = track.stableKey in state.favoriteKeys,
                            onPlay = { onPlay(state.searchTracks, idx) },
                            onFavorite = { onToggleFavorite(track) },
                            onArtistClick = track.artistId?.let { id -> { onOpenArtist(id, track.sourceId, track.artist, null) } },
                            onAlbumClick = track.albumId?.let { id -> { onOpenAlbum(id, track.sourceId, track.album, track.cover, track.artist, track.artistId) } },
                        )
                    }
                }
                if (state.searchLoading) {
                    item(key = "search_loading_more") {
                        Box(Modifier.fillMaxWidth().padding(Space.l), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Ink.Primary, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    }
                }
                item(key = "search_bottom_space") { Spacer(Modifier.height(Space.xxxl)) }
            }
        }
        }
        if (state.hasPlayback) {
            MusicMiniBar(state = state, onOpen = onOpenPlayer, onToggle = onTogglePlay, onClose = onStop)
        }
    }
}

@Composable
fun MusicSourceScreen(
    rows: List<MusicSourceRow>,
    disabled: Set<String>,
    lxScripts: List<LxScriptRow>,
    onBack: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onAdd: (MusicSourceConfig) -> Unit,
    onRemove: (String) -> Unit,
    onLxToggle: (String, Boolean) -> Unit = { _, _ -> },
    onLxRemove: (String) -> Unit = {},
    onLxAdd: (String, String, (Result<LxScriptRow>) -> Unit) -> Unit = { _, _, _ -> },
) {
    var adding by remember { mutableStateOf(false) }
    var lxAdding by remember { mutableStateOf(false) }
    var lxMessage by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(Ink.Ink).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, stringResource(R.string.back), tint = Ink.OnSurface) }
            Text(stringResource(R.string.music_sources), style = MaterialTheme.typography.titleLarge, color = Ink.OnSurface, modifier = Modifier.weight(1f))
            TextButton(onClick = { adding = true }) { Text(stringResource(R.string.music_add_source)) }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Text("洛雪音源脚本", style = MaterialTheme.typography.titleSmall, color = Ink.OnSurface, modifier = Modifier.weight(1f))
                    TextButton(onClick = { lxAdding = true }) { Text("导入脚本") }
                }
            }
            if (lxMessage.isNotBlank()) {
                item { Text(lxMessage, style = MaterialTheme.typography.bodySmall, color = Ink.Primary, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.s)) }
            }
            items(lxScripts, key = { "lx-${it.id}" }) { script ->
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(script.name, color = Ink.OnSurface)
                        Text(
                            buildString {
                                append(if (script.builtin) "内置" else "我的")
                                if (script.version.isNotBlank()) append(" · ${script.version}")
                                if (script.platforms.isNotEmpty()) append(" · ${script.platforms.joinToString("/")}")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.OnSurfaceVariant,
                        )
                    }
                    if (!script.builtin) {
                        IconButton(onClick = { onLxRemove(script.id) }) {
                            Icon(Icons.Rounded.Delete, stringResource(R.string.music_source_delete), tint = Ink.OnSurfaceVariant)
                        }
                    }
                    Switch(checked = script.enabled, onCheckedChange = { onLxToggle(script.id, it) }, colors = SwitchDefaults.colors(checkedTrackColor = Ink.Primary))
                }
            }
            item { Text("内置直连源", style = MaterialTheme.typography.titleSmall, color = Ink.OnSurface, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m)) }
            items(rows, key = { it.id }) { row ->
                val unavailable = stringResource(R.string.music_source_unavailable)
                val detail = buildString {
                    append(row.host)
                    if (row.probeTotal > 0) append(" · ${row.latencyMs}ms · 健康度 ${"%.2f".format(row.health)} · 起播 ${row.startOk}/${row.startTotal}")
                    if (row.breaker == BreakerState.OPEN) append(" · $unavailable")
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row.name, color = Ink.OnSurface)
                        Text(detail, style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant)
                    }
                    if (row.userAdded) {
                        IconButton(onClick = { onRemove(row.id) }) {
                            Icon(Icons.Rounded.Delete, stringResource(R.string.music_source_delete), tint = Ink.OnSurfaceVariant)
                        }
                    }
                    Switch(checked = row.enabled && row.id !in disabled, onCheckedChange = { onToggle(row.id, it) }, colors = SwitchDefaults.colors(checkedTrackColor = Ink.Primary))
                }
            }
        }
    }
    if (adding) MusicAddSourceDialog(onDismiss = { adding = false }, onSave = { onAdd(it); adding = false })
    if (lxAdding) {
        MusicLxImportDialog(
            onDismiss = { lxAdding = false },
            onImport = { url, text, done ->
                onLxAdd(url, text) { outcome ->
                    lxMessage = outcome.fold({ "已导入：${it.name} ${it.version}" }, { "导入失败：${it.message}" })
                    done()
                }
            },
        )
    }
}

@Composable
private fun MusicLxImportDialog(onDismiss: () -> Unit, onImport: (String, String, () -> Unit) -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("导入洛雪音源脚本") },
        text = {
            Column {
                OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("脚本直链（.js）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(Space.s))
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("或粘脚本正文") }, minLines = 4, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(Space.s))
                Text(if (busy) "导入中…" else "直链优先。脚本是第三方维护，导入后取不到歌会自动跳过。", style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (url.isNotBlank() || text.isNotBlank()), onClick = { busy = true; onImport(url.trim(), text) { busy = false; onDismiss() } }) { Text("导入") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.back)) } },
    )
}

@Composable
private fun MusicAddSourceDialog(onDismiss: () -> Unit, onSave: (MusicSourceConfig) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var base by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.music_add_source)) },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.music_source_name)) }, singleLine = true)
                OutlinedTextField(value = base, onValueChange = { base = it }, label = { Text(stringResource(R.string.music_source_base)) }, singleLine = true)
                Text("首版按 meting 标准接口添加：地址填形如 https://api.i-meto.com/meting/api 的接口根地址。", style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(metingSource("user-" + System.currentTimeMillis().toString(36), name.ifBlank { base }, base.trim())) }, enabled = base.isNotBlank()) {
                Text(stringResource(R.string.music_source_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.music_source_cancel)) } },
    )
}

fun metingSource(id: String, name: String, base: String): MusicSourceConfig = MusicSourceConfig(
    id = id,
    name = name.ifBlank { base },
    base = base.trimEnd('/'),
    priority = 60,
    userAdded = true,
    capabilities = setOf(MusicCapability.SEARCH, MusicCapability.LYRIC),
    endpoints = mapOf(
        MusicCapability.SEARCH to MusicEndpoint(
            query = mapOf("server" to "netease", "type" to "search", "id" to "{q}"),
            list = "",
            fields = mapOf("name" to "title", "artist" to "author", "lyric" to "lrc"),
            capability = MusicCapability.SEARCH,
        ),
    ),
)

internal fun formatMusicTime(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val total = ms / 1000L
    return "%02d:%02d".format(total / 60, total % 60)
}
