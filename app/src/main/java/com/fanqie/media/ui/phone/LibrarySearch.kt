package com.fanqie.media.ui.phone

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.manga.*
import com.fanqie.media.music.MusicUiState
import com.fanqie.media.ui.theme.FanqieColors as Ink
import com.fanqie.media.ui.theme.Space
import com.fanqie.media.vod.*

internal fun FanqieTab.vodType() = when (this) {
    FanqieTab.MOVIE -> MediaType.MOVIE
    FanqieTab.SERIES -> MediaType.TV
    FanqieTab.ANIME -> MediaType.ANIME
    FanqieTab.SHORTDRAMA -> MediaType.SHORT
    else -> null
}

internal enum class SearchGroup(val label: String) { All("全部"), Video("影视"), Live("直播"), Manga("漫画"), Music("音乐") }

internal fun searchGroups(tabs: Collection<FanqieTab>) = buildList {
    if (tabs.any { it.vodType() != null }) add(SearchGroup.Video)
    if (FanqieTab.LIVE in tabs) add(SearchGroup.Live)
    if (FanqieTab.MANGA in tabs) add(SearchGroup.Manga)
    if (FanqieTab.MUSIC in tabs) add(SearchGroup.Music)
}

internal fun searchHint(tabs: Collection<FanqieTab>) = "搜" + searchGroups(tabs).joinToString("、") { it.label }

@Composable internal fun LibrarySearch(
    tabs: Set<FanqieTab>, channels: List<IptvChannel>, video: VodSearchUi, manga: MangaSearchUi, music: MusicUiState,
    vodActions: VodActions, mangaActions: MangaActions, musicActions: MusicActions,
    onBack: () -> Unit, onLive: (IptvChannel) -> Unit, onPlayer: () -> Unit,
) {
    val groups = remember(tabs) { searchGroups(tabs) }
    val choices = if (groups.size > 1) listOf(SearchGroup.All) + groups else groups
    var scope by rememberSaveable { mutableStateOf(choices.firstOrNull() ?: SearchGroup.All) }
    var draft by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var requested by remember { mutableStateOf(emptyList<String>()) }
    val context = LocalContext.current
    val historyStore = remember(context) { VodSearchHistoryStore(context) }
    var history by remember { mutableStateOf(historyStore.load()) }
    var hotQueries by remember { mutableStateOf(VodSearchHistory.DEFAULT_HOT) }
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    val list = rememberLazyListState()
    val types = remember(tabs) { tabs.mapNotNull { it.vodType() }.toSet() }
    val visible = if (scope == SearchGroup.All) groups else groups.filter { it == scope }
    LaunchedEffect(context) {
        val probes = runCatching { VodSubscriptionCache.get(context)?.hitProbes }.getOrNull().orEmpty()
            .mapNotNull { it.trim().takeIf { word -> word.isNotEmpty() } }
            .take(8)
        if (probes.isNotEmpty()) hotQueries = probes
    }
    LaunchedEffect(Unit) { if (submitted.isEmpty()) field.requestFocus() }
    fun submit(raw: String = draft) {
        val normalized = VodSearchHistory.normalizeQuery(raw)
        if (normalized.isEmpty()) return
        draft = normalized
        history = historyStore.add(normalized)
        keyboard?.hide()
        requested = emptyList()
        submitted = normalized
    }
    LaunchedEffect(submitted, scope) { list.scrollToItem(0) }
    LaunchedEffect(submitted, scope, requested, music.sources, music.error) {
        if (submitted.isEmpty()) return@LaunchedEffect
        for (group in visible) {
            if (group.name in requested) continue
            when (group) {
                SearchGroup.Video -> vodActions.search(submitted)
                SearchGroup.Manga -> mangaActions.search(submitted)
                SearchGroup.Music -> {
                    musicActions.onStart()
                    if (music.sources.isEmpty() && music.error == null) continue
                    musicActions.onSearch(submitted)
                }
                else -> Unit
            }
            requested = requested + group.name
        }
    }
    val query = submitted
    val live = remember(channels, query) {
        if (query.isBlank()) emptyList() else channels.filter { it.name.contains(query, true) || it.group.contains(query, true) }
    }
    val films = remember(video.results, query, video.query, types) {
        if (query != video.query) emptyList() else video.results.filter { it.mediaType in types }.distinctBy { it.stableKey }
    }
    Column(Modifier.fillMaxSize().background(Ink.Ink).systemBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 860.dp).fillMaxWidth().padding(vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "返回") }
            TextField(value = draft, onValueChange = { draft = it; if (it.isBlank()) submitted = "" },
                singleLine = true, placeholder = { Text(searchHint(tabs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { if (draft.isNotEmpty()) IconButton(onClick = { draft = ""; submitted = ""; field.requestFocus(); keyboard?.show() }) {
                    Icon(Icons.Rounded.Clear, "清空")
                } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                modifier = Modifier.weight(1f).focusRequester(field))
            IconButton(onClick = { submit() }, enabled = draft.isNotBlank()) { Icon(Icons.Rounded.Search, "搜索", tint = Ink.Primary) }
        }
        if (choices.size > 1) LazyRow(Modifier.widthIn(max = 860.dp).fillMaxWidth(), contentPadding = PaddingValues(horizontal = Space.l),
            horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            items(choices, key = { it.name }) { group ->
                val selected = scope == group
                FilterChip(
                    selected = selected,
                    onClick = { scope = group },
                    label = { Text(group.label) },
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
        }
        LazyColumn(Modifier.widthIn(max = 860.dp).weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(Space.l)) {
            if (query.isBlank()) {
                if (history.isNotEmpty()) {
                    item(key = "idle_hist_hdr") {
                        Row(Modifier.fillMaxWidth().padding(top = Space.s, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                            Text("最近搜索", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { history = historyStore.clear() }) { Text("清空", color = Ink.OnSurfaceVariant) }
                        }
                    }
                    item(key = "idle_hist_row") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(bottom = Space.m)) {
                            items(history, key = { "hist_$it" }) { word ->
                                Surface(
                                    onClick = { submit(word) },
                                    shape = RoundedCornerShape(50),
                                    color = Ink.SurfaceContainer,
                                    border = BorderStroke(1.dp, Ink.CinemaGlassBorder),
                                ) {
                                    Text(word, style = MaterialTheme.typography.bodyMedium, color = Ink.OnSurface, maxLines = 1, modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s))
                                }
                            }
                        }
                    }
                }
                if (hotQueries.isNotEmpty()) {
                    item(key = "idle_hot_hdr") {
                        Text("大家都在搜", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = Space.s, bottom = Space.s))
                    }
                    item(key = "idle_hot_row") {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(bottom = Space.m)) {
                            items(hotQueries, key = { "hot_$it" }) { word ->
                                Surface(
                                    onClick = { submit(word) },
                                    shape = RoundedCornerShape(50),
                                    color = Ink.PrimaryContainer,
                                    border = BorderStroke(1.dp, Ink.CinemaGlassBorder),
                                ) {
                                    Text(word, style = MaterialTheme.typography.bodyMedium, color = Ink.Primary, maxLines = 1, modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s))
                                }
                            }
                        }
                    }
                }
                if (history.isEmpty() && hotQueries.isEmpty()) {
                    item(key = "idle_hint") { Text("输入关键词，选择要搜索的分区", color = Ink.OnSurfaceVariant) }
                }
                if (SearchGroup.Live in visible && channels.isNotEmpty()) {
                    item(key = "idle_live_hdr") { Text("直播频道", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = Space.l)) }
                    items(channels.take(5), key = { "idle_live_${it.id}" }) { channel ->
                        LiveSearchHit(channel.name, channel.group) { onLive(channel) }
                    }
                }
            } else for (group in visible) {
                val waiting = group.name !in requested
                val count = when (group) {
                    SearchGroup.Video -> films.size
                    SearchGroup.Live -> live.size
                    SearchGroup.Manga -> if (manga.query == query) manga.items.size else 0
                    SearchGroup.Music -> if (music.query == query) music.searchTracks.size + music.searchArtists.size + music.searchAlbums.size else 0
                    else -> 0
                }
                val busy = waiting || when (group) {
                    SearchGroup.Video -> video.searching && video.query == query
                    SearchGroup.Manga -> manga.loading || manga.query != query
                    SearchGroup.Music -> music.searchLoading || music.query != query
                    else -> false
                }
                val failed = when (group) {
                    SearchGroup.Video -> video.query != query || video.errors > 0
                    SearchGroup.Manga -> manga.failed
                    SearchGroup.Music -> music.error != null || music.searchPartial
                    else -> false
                }
                val limit = if (scope == SearchGroup.All) 3 else Int.MAX_VALUE
                item(key = group.name) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(group.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        if (busy) Text("搜索中…", color = Ink.OnSurfaceVariant)
                        else if (count > limit) TextButton(onClick = { scope = group }) { Text("查看全部 $count 项") }
                        else if (count == 0 && !failed) Text("没有匹配结果", color = Ink.OnSurfaceVariant)
                        if (!busy && failed) TextButton(onClick = { requested = requested - group.name }) { Text(if (count == 0) "加载失败，重试" else "部分失败，重试") }
                    }
                }
                if (count == 0) continue
                when (group) {
                    SearchGroup.Video -> items(films.take(limit), key = { "vid_${it.stableKey}" }) { film ->
                        SearchHit(film.title, listOfNotNull(film.year, film.region, film.remarks).joinToString(" · "), film.cover) { vodActions.openDetail(film) }
                    }
                    SearchGroup.Live -> items(live.take(limit), key = { "live_${it.id}" }) { channel ->
                        LiveSearchHit(channel.name, channel.group) { onLive(channel) }
                    }
                    SearchGroup.Manga -> items(manga.items.take(limit), key = { "manga_${it.stableKey}" }) { book ->
                        SearchHit(book.title, book.author.orEmpty(), book.cover) { mangaActions.openDetail(book) }
                    }
                    SearchGroup.Music -> {
                        val artists = music.searchArtists.take(if (scope == SearchGroup.All) 1 else limit)
                        val albums = music.searchAlbums.take(if (scope == SearchGroup.All) 1 else limit)
                        items(artists, key = { "artist_${it.id}_${it.sourceId}" }) { a -> SearchHit(a.name, "歌手", a.avatar) { musicActions.onOpenArtist(a.id, a.sourceId, a.name, a.avatar) } }
                        items(albums, key = { "album_${it.id}_${it.sourceId}" }) { a -> SearchHit(a.name, "专辑 · " + a.artist, a.cover) { musicActions.onOpenAlbum(a.id, a.sourceId, a.name, a.cover, a.artist, a.artistId) } }
                        itemsIndexed(music.searchTracks.take((limit - artists.size - albums.size).coerceAtLeast(0)), key = { i, song -> "song_${song.stableKey}_$i" }) { i, song ->
                            SearchHit(song.title, song.artist, song.cover) { musicActions.onPlay(music.searchTracks, i); onPlayer() }
                        }
                    }
                    else -> Unit
                }
            }
        }
        if (music.hasPlayback) MusicMiniBar(music, onPlayer, musicActions.onToggle, musicActions.onStop)
    }
}

@Composable private fun SearchHit(title: String, detail: String, cover: String?, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(54.dp).clip(MaterialTheme.shapes.small).background(Ink.SurfaceContainer), contentAlignment = Alignment.Center) {
            Text(title.take(1), color = Ink.Primary)
            if (!cover.isNullOrBlank()) AsyncImage(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, color = Ink.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.KeyboardArrowRight, null, tint = Ink.OnSurfaceVariant)
    }
}

@Composable private fun LiveSearchHit(name: String, group: String, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = name, onClick = open).padding(vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(54.dp).clip(MaterialTheme.shapes.small).background(Ink.SurfaceContainer), contentAlignment = Alignment.Center) {
            ChannelLogo(name, Modifier.size(44.dp, 32.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (group.isNotBlank()) Text(group, color = Ink.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.KeyboardArrowRight, null, tint = Ink.OnSurfaceVariant)
    }
}
