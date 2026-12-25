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
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
@Composable
fun VodSearchScreen(state: VodSearchUi, onBack: () -> Unit, onSearch: (String) -> Unit, onRetry: () -> Unit, onPlay: (MediaSummary) -> Unit, modifier: Modifier = Modifier) {
    var query by rememberSaveable { mutableStateOf(state.query) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val context = LocalContext.current
    val historyStore = remember(context) { VodSearchHistoryStore(context) }
    var history by remember { mutableStateOf(historyStore.load()) }
    var hotQueries by remember { mutableStateOf(VodSearchHistory.DEFAULT_HOT) }
    val submit: (String) -> Unit = { raw -> val normalized = VodSearchHistory.normalizeQuery(raw)
        if (normalized.isNotEmpty()) {
            query = normalized
            history = historyStore.add(normalized)
            keyboard?.hide()
            onSearch(normalized)
        }
    }
    LaunchedEffect(context) {
        val probes = runCatching { VodSubscriptionCache.get(context)?.hitProbes }.getOrNull().orEmpty().mapNotNull { it.trim().takeIf { word -> word.isNotEmpty() } }
            .take(6)
        if (probes.isNotEmpty()) hotQueries = probes
    }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xs, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back), tint = FanqieColors.OnSurface)
            }
            TextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = {
                    Text(text = stringResource(R.string.vod_search_hint), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(imageVector = Icons.Rounded.Clear, contentDescription = stringResource(R.string.clear_search), tint = FanqieColors.OnSurfaceVariant)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { submit(query) },),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = FanqieColors.SurfaceContainer, unfocusedContainerColor = FanqieColors.SurfaceContainer,
                    focusedIndicatorColor = FanqieColors.Primary, unfocusedIndicatorColor = FanqieColors.OutlineVariant,
                    focusedTextColor = FanqieColors.OnSurface, unfocusedTextColor = FanqieColors.OnSurface, cursorColor = FanqieColors.Primary),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).focusRequester(focusRequester),)
            IconButton(
                onClick = { submit(query) },
            ) { Icon(imageVector = Icons.Rounded.Search, contentDescription = stringResource(R.string.vod_search_action), tint = FanqieColors.Primary) }
        }
        when {
            state.searching -> SearchSkeleton()
            state.searched && state.results.isEmpty() -> SearchEmpty(query = state.query, onRetry = onRetry)
            state.results.isNotEmpty() -> SearchResults(state = state, onRetry = onRetry, onPlay = onPlay)
            else -> SearchSuggestions(
                history = history,
                hotQueries = hotQueries,
                onPick = submit,
                onClearHistory = { history = historyStore.clear() },)
        }
    }
}
@Composable private fun SearchSuggestions(history: List<String>, hotQueries: List<String>, onPick: (String) -> Unit, onClearHistory: () -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxl)) {
        if (history.isNotEmpty()) {
            item(key = "recent-title") {
                Row(modifier = Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.l), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.vod_search_recent), style = MaterialTheme.typography.titleSmall,
                        color = FanqieColors.OnSurface, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClearHistory) { Text(text = stringResource(R.string.vod_search_clear), color = FanqieColors.OnSurfaceVariant) }
                }
            }
            item(key = "recent-chips") {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.xs),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),) {
                    history.forEach { word ->
                        SearchSuggestionChip(word = word, onClick = { onPick(word) })
                    }
                }
            }
        }
        if (hotQueries.isNotEmpty()) {
            item(key = "hot-title") {
                Text(
                    text = stringResource(R.string.vod_search_hot), style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface,
                    modifier = Modifier.padding(start = Space.l, end = Space.l, top = Space.l))
            }
            item(key = "hot-chips") {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.xs),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),) {
                    hotQueries.forEach { word ->
                        SearchSuggestionChip(word = word, onClick = { onPick(word) })
                    }
                }
            }
        }
        if (history.isEmpty() && hotQueries.isEmpty()) {
            item(key = "idle") { SearchIdle() }
        }
    }
}
@Composable private fun SearchSuggestionChip(word: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(50), color = FanqieColors.SurfaceContainer, contentColor = FanqieColors.OnSurface) {
        Text(
            text = word, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s))
    }
}
@Composable private fun PartialBanner(state: VodSearchUi, onRetry: () -> Unit) {
    Surface(
        color = FanqieColors.Warning.copy(alpha = 0.14f), shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs)) {
        Row(modifier = Modifier.padding(start = Space.m, top = Space.xs, bottom = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.vod_search_partial, state.errors), style = MaterialTheme.typography.bodySmall,
                color = FanqieColors.Warning, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) {
                Text(text = stringResource(R.string.vod_retry), style = MaterialTheme.typography.labelMedium, color = FanqieColors.Warning)
            }
        }
    }
}
@Composable private fun SearchResults(state: VodSearchUi, onRetry: () -> Unit, onPlay: (MediaSummary) -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (state.partial) PartialBanner(state = state, onRetry = onRetry)
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxl)) {
            items(state.results, key = { it.stableKey }) { item ->
                VodSearchRow(item = item, onClick = { onPlay(item) })
            }
        }
    }
}
@Composable private fun VodSearchRow(item: MediaSummary, onClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.vod_play_action), onClick = onClick).padding(horizontal = Space.l, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.width(56.dp).height(84.dp).clip(RoundedCornerShape(8.dp)).background(FanqieColors.SurfaceContainer)) {
            PosterImage(item.cover, widthPx = 168, heightPx = 252) { MonogramPoster(item.title) }
        }
        Spacer(Modifier.width(Space.m))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = item.title, style = MaterialTheme.typography.titleSmall, color = FanqieColors.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(Space.xxs))
            item.year?.let { year ->
                Text(text = year.toString(), style = MaterialTheme.typography.labelSmall, color = FanqieColors.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(Space.s))
        Column(horizontalAlignment = Alignment.End) {
            Surface(color = FanqieColors.PrimaryContainer, shape = RoundedCornerShape(50)) {
                Text(
                    text = stringResource(R.string.vod_source_badge, item.sourceCount), style = MaterialTheme.typography.labelSmall,
                    color = FanqieColors.OnPrimaryContainer, modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xxs))
            }
        }
    }
}
@Composable private fun SearchSkeleton() {
    Column(modifier = Modifier.fillMaxSize().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        repeat(6) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.width(56.dp).height(84.dp).background(FanqieColors.SurfaceContainer, RoundedCornerShape(8.dp)))
                Spacer(Modifier.width(Space.m))
                Column {
                    Box(modifier = Modifier.width(180.dp).height(14.dp).background(FanqieColors.SurfaceContainer, RoundedCornerShape(4.dp)))
                    Spacer(Modifier.height(Space.s))
                    Box(modifier = Modifier.width(96.dp).height(10.dp).background(FanqieColors.SurfaceContainer, RoundedCornerShape(4.dp)))
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), color = FanqieColors.Primary, strokeWidth = 2.dp)
        }
    }
}
@Composable private fun SearchEmpty(query: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text = stringResource(R.string.vod_search_empty_title, query), style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        Spacer(Modifier.height(Space.s))
        Text(text = stringResource(R.string.vod_search_empty_body), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
        Spacer(Modifier.height(Space.l))
        Button(onClick = onRetry) { Text(stringResource(R.string.vod_retry)) }
    }
}
@Composable private fun SearchIdle() {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.xxl), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Text(text = stringResource(R.string.vod_search_idle_title), style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        Spacer(Modifier.height(Space.s))
        Text(text = stringResource(R.string.vod_search_idle_body), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant)
    }
}
