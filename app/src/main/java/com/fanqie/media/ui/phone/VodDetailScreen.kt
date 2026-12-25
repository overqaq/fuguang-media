package com.fanqie.media.ui.phone
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
private fun Modifier.pullUp(amount: Dp): Modifier = this.layout { measurable, constraints -> val placeable = measurable.measure(constraints)
    val shift = amount.roundToPx().coerceAtMost(placeable.height)
    layout(placeable.width, placeable.height - shift) { placeable.placeRelative(0, -shift) }
}
@Composable fun VodDetailScreen(
    state: VodDetailUi,
    onBack: () -> Unit,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onToggleIntro: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSelectSource: (String) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onToggleAdMark: (String) -> Unit = {},
    modifier: Modifier = Modifier,) {
    BackHandler(enabled = state.active) { onBack() }
    Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            state.loading && state.sources.isEmpty() -> DetailLoading(state = state, onBack = onBack)
            state.error != null && state.sources.isEmpty() -> DetailError(message = state.error, onBack = onBack, onRetry = onRetry)
            else -> DetailContent(
                state = state, onBack = onBack, onPlay = onPlay, onRetry = onRetry, onToggleIntro = onToggleIntro,
                onToggleFavorite = onToggleFavorite, onSelectSource = onSelectSource, onSelectEpisode = onSelectEpisode, onToggleAdMark = onToggleAdMark)
        }
    }
}
@Composable private fun DetailContent(
    state: VodDetailUi, onBack: () -> Unit, onPlay: () -> Unit, onRetry: () -> Unit, onToggleIntro: () -> Unit, onToggleFavorite: () -> Unit,
    onSelectSource: (String) -> Unit, onSelectEpisode: (Int) -> Unit, onToggleAdMark: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 760
        val heading: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
            item(key = "hero") { DetailHero(state = state, onBack = onBack, onToggleFavorite = onToggleFavorite) }
            item(key = "title") {
                DetailTitle(state)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val favText = stringResource(if (state.favorite) R.string.vod_detail_favorite_on else R.string.vod_detail_favorite_add)
                    Surface(
                        onClick = onToggleFavorite,
                        shape = RoundedCornerShape(50),
                        color = if (state.favorite) FanqieColors.PrimaryContainer else FanqieColors.CinemaGlass,
                        border = BorderStroke(1.dp, if (state.favorite) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
                        modifier = Modifier.heightIn(min = 38.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = Space.m, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (state.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = null,
                                tint = if (state.favorite) FanqieColors.Primary else FanqieColors.OnSurface,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = favText,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (state.favorite) FanqieColors.Primary else FanqieColors.OnSurface,
                                maxLines = 1,
                            )
                        }
                    }
                    state.summary?.let {
                        FollowButton(
                            item = it,
                            count = state.episodes.size,
                            isFavorite = state.favorite,
                            onEnsureFavorite = onToggleFavorite,
                        )
                    }
                }
            }
            if (VodDetailMerge.metadataVisible(state.rating, state.director, state.actors)) {
                item(key = "meta") { DetailMeta(state) }
            }
            if (wide) {
                item(key = "wide_play") {
                    Box(modifier = Modifier.padding(horizontal = Space.l, vertical = Space.m)) {
                        DetailPlayButton(state = state, onPlay = onPlay, modifier = Modifier.widthIn(min = 200.dp, max = 340.dp))
                    }
                }
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (wide) { LazyColumn(Modifier.weight(1f), content = heading) }
            LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.xl)) {
                if (!wide) heading()
                item(key = "sources") {
                    var expanded by androidx.compose.runtime.saveable.rememberSaveable(state.summary?.stableKey) { mutableStateOf(false) }
                    if (state.sources.size == 1) {
                        val source = state.sources.single()
                        SourceRow(source, selected = true, onClick = { onSelectSource(source.sourceId) },
                            onLongClick = { onToggleAdMark(source.sourceId) })
                    } else if (state.sources.size > 1) {
                        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(horizontal = Space.s)) {
                            Text(if (expanded) "收起线路" else "播放不流畅？切换线路")
                        }
                    }
                    if (state.sources.isEmpty() || (state.sources.size > 1 && expanded)) {
                        DetailSources(sources = state.sources, selected = state.selectedSourceId, onSelect = { onSelectSource(it); expanded = false }, onRetry = onRetry, onToggleAdMark = onToggleAdMark)
                    }
                }
                if (state.episodes.isNotEmpty() && (state.episodes.size > 1 || state.summary?.mediaType != MediaType.MOVIE)) {
                    item(key = "episodes") { DetailEpisodes(state = state, onSelectEpisode = onSelectEpisode) }
                }
                state.intro?.takeIf { it.isNotBlank() }?.let { intro ->
                    item(key = "intro") {
                        DetailIntro(intro = intro, expanded = state.introExpanded, expandable = VodDetailMerge.introExpandable(intro), onToggle = onToggleIntro)
                    }
                }
            }
        }
        if (!wide) DetailPlayBar(state = state, onPlay = onPlay)
    }
}
@Composable private fun DetailHero(state: VodDetailUi, onBack: () -> Unit, onToggleFavorite: () -> Unit) {
    val summary = state.summary
    Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(FanqieColors.SurfaceContainer)) {
        PosterImage(summary?.cover) { MonogramPoster(summary?.title.orEmpty()) }
        Box(
            modifier = Modifier.fillMaxSize().background(
                    // craft-lint: ignore D005 - hero scrim, required for legible chrome over an arbitrary poster.
                    Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.67f), 0.46f to Color.Transparent, 1f to FanqieColors.Ink),),)
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.vod_detail_back), tint = FanqieColors.OnMedia,
                    modifier = Modifier.size(25.dp))
            }
            Spacer(Modifier.weight(1f))
            val favoriteLabel = stringResource(if (state.favorite) R.string.vod_detail_favorite_on else R.string.vod_detail_favorite_add)
            Row(
                modifier = Modifier.heightIn(min = Space.xxxl).clip(RoundedCornerShape(8.dp)).clickable(onClick = onToggleFavorite).padding(horizontal = Space.s)
                    .semantics { contentDescription = favoriteLabel },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,) {
                Icon(
                    imageVector = if (state.favorite) {
                        Icons.Rounded.Favorite
                    } else { Icons.Rounded.FavoriteBorder },
                    contentDescription = null,
                    tint = if (state.favorite) FanqieColors.Primary else FanqieColors.OnMedia,
                    modifier = Modifier.size(22.dp),)
                Text(text = favoriteLabel, style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnMedia, maxLines = 1)
            }
        }
        if (state.loading) { CircularProgressIndicator(color = FanqieColors.Primary, modifier = Modifier.align(Alignment.Center).size(36.dp)) }
    }
}
@Composable private fun DetailTitle(state: VodDetailUi) {
    val summary = state.summary ?: return
    Column(modifier = Modifier.fillMaxWidth().pullUp(32.dp).padding(horizontal = Space.l)) {
        Text(text = summary.title, style = FanqieText.DetailTitle, color = FanqieColors.OnSurface)
        Spacer(Modifier.height(6.dp))
        val episodeTotal = if (state.episodes.isNotEmpty() && (state.episodes.size > 1 || state.summary?.mediaType != MediaType.MOVIE)) {
            stringResource(R.string.vod_detail_episode_total, state.episodes.size)
        } else { null }
        val facts = buildList {
            summary.year?.let { add(it.toString()) }
            summary.region?.takeIf { it.isNotBlank() }?.let(::add)
            addAll(summary.genres.take(3))
            episodeTotal?.let(::add)
        }
        if (facts.isNotEmpty()) { Text(text = facts.joinToString(" · "), style = FanqieText.DetailFact, color = FanqieColors.OnSurfaceVariant) }
        summary.remarks?.takeIf { it.isNotBlank() }?.let { remarks -> Spacer(Modifier.height(Space.xs))
            Text(text = remarks, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable private fun DetailMeta(state: VodDetailUi) {
    Column(modifier = Modifier.padding(horizontal = Space.l).padding(top = 10.dp)) {
        VodDetailMerge.ratingLabel(state.rating)?.let { rating ->
            Surface(color = FanqieColors.PrimaryContainer, shape = RoundedCornerShape(8.dp)) {
                Text(
                    text = stringResource(R.string.vod_detail_rating, rating), style = MaterialTheme.typography.labelMedium,
                    color = FanqieColors.OnPrimaryContainer, modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xxs))
            }
            Spacer(Modifier.height(Space.s))
        }
        state.director?.takeIf { it.isNotBlank() }?.let { director -> Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = FanqieColors.OnSurfaceVariant)) { append("导演　") }
                    append(director)
                },
                style = FanqieText.DetailCredits, color = FanqieColors.OnSurface,)
        }
        if (state.actors.isNotEmpty()) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = FanqieColors.OnSurfaceVariant)) { append("演员　") }
                    append(state.actors.take(6).joinToString("、"))
                },
                style = FanqieText.DetailCredits, color = FanqieColors.OnSurface,)
        }
    }
}
@Composable private fun DetailSources(
    sources: List<VodDetailSourceUi>,
    selected: String?,
    onSelect: (String) -> Unit,
    onRetry: () -> Unit,
    onToggleAdMark: (String) -> Unit = {},) {
    Column(modifier = Modifier.padding(top = 20.dp)) {
        Text(
            text = stringResource(R.string.vod_detail_sources), style = FanqieText.SectionTitle, color = FanqieColors.OnSurface,
            modifier = Modifier.padding(horizontal = Space.l))
        Spacer(Modifier.height(10.dp))
        if (sources.isEmpty()) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.vod_detail_no_source), style = MaterialTheme.typography.bodyMedium,
                    color = FanqieColors.OnSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = onRetry) { Text(text = stringResource(R.string.vod_retry), color = FanqieColors.Primary) }
            }
            return
        }
        DetailSourceGroups(sources = sources, selected = selected, onSelect = onSelect, onToggleAdMark = onToggleAdMark)
    }
}
@Composable private fun DetailSourceGroups(sources: List<VodDetailSourceUi>, selected: String?, onSelect: (String) -> Unit, onToggleAdMark: (String) -> Unit) {
    val clean = sources.filterNot { it.hasAd }
    val withAds = sources.filter { it.hasAd }
    listOf(clean to "无广告线路", withAds to "有广告线路").forEach { (rows, title) ->
        if (rows.isEmpty()) return@forEach
        Column(modifier = Modifier.padding(top = 14.dp)) {
            Text(text = title, style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnSurfaceVariant, modifier = Modifier.padding(horizontal = Space.l))
            Spacer(Modifier.height(8.dp))
            Surface(
                color = FanqieColors.CinemaGlass,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l),
            ) {
                Column {
                    rows.forEachIndexed { index, source ->
                        if (index > 0) { Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(FanqieColors.OutlineVariant)) }
                        SourceRow(
                            source = source,
                            selected = source.sourceId == selected,
                            onClick = { onSelect(source.sourceId) },
                            onLongClick = { onToggleAdMark(source.sourceId) },)
                    }
                }
            }
        }
    }
}
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun SourceRow(
    source: VodDetailSourceUi,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},) {
    val description = stringResource(R.string.vod_detail_source_current)
    val available = source.episodeCount > 0
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).combinedClickable(onClick = onClick, onLongClick = onLongClick).semantics {
                contentDescription = if (selected) "${source.label}，$description" else source.label
            }.padding(horizontal = Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),) {
        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(if (available) FanqieColors.Success else FanqieColors.Warning))
        Text(
            text = source.label, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurface, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (selected) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(text = description, style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary, maxLines = 1)
                Icon(imageVector = Icons.Rounded.Check, contentDescription = null, tint = FanqieColors.Primary, modifier = Modifier.size(17.dp))
            }
        } else {
            Text(
                text = stringResource(if (available) R.string.vod_available else R.string.vod_unavailable),
                style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant, maxLines = 1)
        }
    }
}
internal data class EpisodeSegment(val label: String, val episodes: List<Episode>)

internal object EpisodeSegments {
    const val SEGMENT_SIZE = 30

    fun build(episodes: List<Episode>, reversed: Boolean, segmentSize: Int = SEGMENT_SIZE): List<EpisodeSegment> {
        if (episodes.isEmpty()) return emptyList()
        val ordered = if (reversed) episodes.asReversed() else episodes
        if (ordered.size <= segmentSize) {
            return listOf(EpisodeSegment(label = rangeLabel(ordered), episodes = ordered))
        }
        return ordered.chunked(segmentSize).map { slice ->
            EpisodeSegment(label = rangeLabel(slice), episodes = slice)
        }
    }

    fun segmentIndexFor(segments: List<EpisodeSegment>, episodeIndex: Int): Int {
        if (segments.isEmpty()) return 0
        return segments.indexOfFirst { seg -> seg.episodes.any { it.index == episodeIndex } }.coerceAtLeast(0)
    }

    private fun rangeLabel(slice: List<Episode>): String {
        val first = slice.first().index
        val last = slice.last().index
        return if (first == last) "$first" else "$first-$last"
    }
}

@Composable private fun DetailEpisodes(state: VodDetailUi, onSelectEpisode: (Int) -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    val config = LocalConfiguration.current
    val perRow = when (config.tvFormFactor()) { TvFormFactor.Tablet -> tabletGridColumns(config.screenWidthDp); else -> if (fontScale >= 1.5f) 3 else 5 }
    val selected = state.selectedSource
    var reversed by rememberSaveable(state.summary?.stableKey) { mutableStateOf(false) }
    val segments = remember(state.episodes, reversed) { EpisodeSegments.build(state.episodes, reversed) }
    var activeSegment by remember(state.summary?.stableKey, reversed, state.episodes.size) {
        mutableIntStateOf(EpisodeSegments.segmentIndexFor(segments, state.selectedEpisodeIndex))
    }
    val safeSegment = activeSegment.coerceIn(0, (segments.size - 1).coerceAtLeast(0))
    val visibleEpisodes = segments.getOrNull(safeSegment)?.episodes ?: state.episodes
    Column(modifier = Modifier.padding(top = 20.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l), verticalAlignment = Alignment.CenterVertically) {
            Text(text = stringResource(R.string.vod_detail_episodes), style = FanqieText.SectionTitle, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
            Text(text = stringResource(R.string.vod_detail_episode_count, state.episodes.size), style = FanqieText.SectionCount, color = FanqieColors.OnSurfaceVariant)
            if (state.episodes.size > 1) {
                Spacer(Modifier.width(Space.s))
                Surface(
                    onClick = { reversed = !reversed },
                    shape = RoundedCornerShape(14.dp),
                    color = FanqieColors.CinemaGlass,
                    border = BorderStroke(1.dp, FanqieColors.CinemaGlassBorder),
                ) {
                    Text(
                        text = if (reversed) "倒序" else "正序",
                        style = MaterialTheme.typography.labelMedium,
                        color = FanqieColors.Primary,
                        modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs),
                    )
                }
            }
        }
        selected?.takeIf { it.skippedSegments > 0 }?.let { row -> Text(
            text = stringResource(R.string.vod_detail_skipped, row.skippedSegments), style = MaterialTheme.typography.bodySmall,
            color = FanqieColors.Warning, modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xxs))
        }
        if (segments.size > 1) {
            Spacer(Modifier.height(Space.s))
            LazyRow(
                contentPadding = PaddingValues(horizontal = Space.l),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                itemsIndexed(segments, key = { idx, seg -> "seg:$idx:${seg.label}" }) { idx, seg ->
                    val segSelected = idx == safeSegment
                    Surface(
                        onClick = { activeSegment = idx },
                        shape = RoundedCornerShape(16.dp),
                        color = if (segSelected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
                        border = BorderStroke(1.dp, if (segSelected) FanqieColors.Primary else FanqieColors.CinemaGlassBorder),
                    ) {
                        Text(
                            text = seg.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (segSelected) FanqieColors.Primary else FanqieColors.OnSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Space.m, vertical = 6.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.m))
        Column(modifier = Modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            visibleEpisodes.chunked(perRow).forEach { rowEpisodes ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    rowEpisodes.forEach { episode -> EpisodeChip(
                            episode = episode,
                            selected = episode.index == state.selectedEpisodeIndex,
                            modifier = Modifier.weight(1f),
                            onClick = { onSelectEpisode(episode.index) },)
                    }
                    repeat(perRow - rowEpisodes.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
@Composable private fun EpisodeChip(episode: Episode, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick, color = if (selected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer, shape = RoundedCornerShape(8.dp),
        modifier = modifier.heightIn(min = 48.dp)) {
        Box(modifier = Modifier.padding(horizontal = Space.xs, vertical = Space.s), contentAlignment = Alignment.Center) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                if (selected) {
                    Icon(imageVector = Icons.Rounded.PlayArrow, contentDescription = null, tint = FanqieColors.Primary, modifier = Modifier.size(17.dp))
                }
                Text(
                    text = episode.name, style = MaterialTheme.typography.labelLarge,
                    color = if (selected) FanqieColors.Primary else FanqieColors.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
@Composable private fun DetailIntro(intro: String, expanded: Boolean, expandable: Boolean, onToggle: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = 20.dp, bottom = Space.xl)) {
        Row(modifier = Modifier.fillMaxWidth().heightIn(min = Space.xxxl), verticalAlignment = Alignment.CenterVertically) {
            Text(text = stringResource(R.string.vod_detail_intro), style = FanqieText.SectionTitle, color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
            if (expandable) {
                Box(modifier = Modifier.heightIn(min = Space.xxxl).clip(RoundedCornerShape(8.dp)).clickable(onClick = onToggle), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(if (expanded) R.string.vod_detail_collapse else R.string.vod_detail_expand),
                        style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
                }
            }
        }
        Spacer(Modifier.height(Space.s))
        Text(
            text = intro, style = FanqieText.DetailBody, color = FanqieColors.OnSurfaceVariant, maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis)
    }
}
@Composable private fun DetailPlayBar(state: VodDetailUi, onPlay: () -> Unit) {
    Surface(color = FanqieColors.SurfaceLow) {
        Row(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(start = Space.l, end = Space.l, top = Space.m, bottom = Space.xl),
            verticalAlignment = Alignment.CenterVertically,) {
            DetailPlayButton(state = state, onPlay = onPlay, modifier = Modifier.fillMaxWidth())
        }
    }
}
@Composable private fun DetailPlayButton(state: VodDetailUi, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    val enabled = state.episodes.isNotEmpty() && !state.loading
    Button(onClick = onPlay, enabled = enabled, shape = RoundedCornerShape(10.dp), modifier = modifier.heightIn(min = 48.dp)) {
        Icon(imageVector = Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Space.s))
        Text(
            text = when {
                state.loading -> "正在加载…"
                state.episodes.isEmpty() -> "暂无可用线路"
                state.episodes.size == 1 && state.summary?.mediaType == MediaType.MOVIE ->
                    if (state.resumeEpisode != null) "继续播放" else "立即播放"
                state.resumeEpisode == state.selectedEpisodeIndex -> stringResource(R.string.vod_detail_resume_episode, state.selectedEpisodeIndex)
                else -> stringResource(R.string.vod_detail_play_episode, state.selectedEpisodeIndex)
            },
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,)
    }
}
@Composable private fun DetailLoading(state: VodDetailUi, onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(FanqieColors.SurfaceContainer)) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xs)) {
                IconButton(onClick = onBack) {
                    Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.vod_detail_back), tint = FanqieColors.OnMedia)
                }
            }
            CircularProgressIndicator(color = FanqieColors.Primary, modifier = Modifier.align(Alignment.Center).size(36.dp))
        }
        Text(
            text = stringResource(R.string.vod_detail_loading), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant,
            modifier = Modifier.padding(Space.l))
        state.summary?.let { summary ->
            Text(text = summary.title, style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface, modifier = Modifier.padding(horizontal = Space.l))
        }
    }
}
@Composable private fun DetailError(message: String, onBack: () -> Unit, onRetry: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xs)) {
            IconButton(onClick = onBack) {
                Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.vod_detail_back), tint = FanqieColors.OnSurface)
            }
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text(text = message, style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
            Spacer(Modifier.height(Space.s))
            Text(text = stringResource(R.string.vod_detail_no_source_body), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
            Spacer(Modifier.height(Space.l))
            Button(onClick = onRetry) { Text(stringResource(R.string.vod_retry)) }
        }
    }
}
