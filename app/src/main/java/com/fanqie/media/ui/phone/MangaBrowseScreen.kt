package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.fanqie.media.manga.*
import com.fanqie.media.ui.theme.*
@Composable fun MangaBrowseScreen(
    state: MangaBrowseUi, onBack: () -> Unit, onSelectTag: (String?) -> Unit, onSelectOrdering: (String) -> Unit, onLoadMore: () -> Unit,
    onRetry: () -> Unit, onClear: () -> Unit, onOpen: (MangaSummary) -> Unit) {
    val columns = MangaGrid.columns(LocalConfiguration.current.screenWidthDp)
    val gridState = rememberLazyGridState()
    LaunchedEffect(state.tag, state.ordering) { gridState.scrollToItem(0) }
    LaunchedEffect(gridState, state.items.size, state.loading, state.hasMore, columns) {
        if (state.loading || !state.hasMore || state.items.isEmpty()) return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .first { it != null && it >= state.items.size - columns * 2 }
        onLoadMore()
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()) {
        MangaTopBar(stringResourceBrowse(), onBack = onBack, actions = {})
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            ChipRow(
                options = MangaBrowseUi.ORDERINGS,
                selected = state.ordering,
                onSelect = { if (it != null) onSelectOrdering(it) },)
            if (state.tags.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    items(listOf(MangaTagUi("", "全部")) + state.tags.map { MangaTagUi(it.path, it.name) }, key = { it.path }) { tag ->
                        val on = (state.tag ?: "") == tag.path
                        Text(
                            text = tag.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (on) FanqieColors.OnPrimary else FanqieColors.OnSurfaceVariant,
                            modifier = Modifier
                                .background(if (on) FanqieColors.Primary else FanqieColors.SurfaceContainer, androidx.compose.foundation.shape.RoundedCornerShape(50))
                                .clickable(onClickLabel = tag.name) { onSelectTag(tag.path.ifEmpty { null }) }.padding(horizontal = Space.m, vertical = Space.s),)
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.s))
        when {
            state.items.isEmpty() && state.loading -> MangaStateLine("正在拉取分类…")
            state.items.isEmpty() -> Column(Modifier.fillMaxSize()) {
                MangaStateLine(if (state.failed) "加载失败，请重试" else "没有符合条件的漫画")
                if (state.failed) GhostButton("重试", onRetry, modifier = Modifier.padding(horizontal = Space.l))
                if (state.tag != null || state.ordering != MangaBrowseUi.DEFAULT_ORDERING) {
                    GhostButton("清除筛选", onClear, modifier = Modifier.padding(horizontal = Space.l))
                }
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(columns), state = gridState,
                contentPadding = PaddingValues(start = Space.l, end = Space.l, bottom = Space.xxxl),
                horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m),
                modifier = Modifier.fillMaxSize()) {
                items(state.items, key = { it.stableKey }) { item ->
                    MangaPosterCard(item = item, modifier = Modifier.fillMaxWidth(), onClick = { onOpen(item) })
                }
                if (state.loading) {
                    item { MangaStateLine("加载中…") }
                } else if (state.failed) {
                    item { GhostButton("重新加载下一页", onRetry) }
                }
            }
        }
    }
}
private data class MangaTagUi(val path: String, val name: String)
@Composable private fun stringResourceBrowse() = "漫画分类"
@Composable fun MangaSearchScreen(state: MangaSearchUi, onBack: () -> Unit, onSearch: (String) -> Unit, onRetry: () -> Unit, onOpen: (MangaSummary) -> Unit) {
    val columns = MangaGrid.columns(LocalConfiguration.current.screenWidthDp)
    var text by rememberSaveable { mutableStateOf(state.query) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var submitJob by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val submit = {
        val query = text.trim()
        if (query.isNotEmpty()) {
            keyboard?.hide()
            submitJob?.cancel()
            submitJob = scope.launch {
                delay(350)
                onSearch(query)
            }
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = Space.xs, end = Space.l), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "返回", tint = FanqieColors.OnSurface)
            }
            TextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("搜漫画名 / 作者") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = FanqieColors.SurfaceContainer, unfocusedContainerColor = FanqieColors.SurfaceContainer,
                    focusedIndicatorColor = FanqieColors.Primary, unfocusedIndicatorColor = FanqieColors.OutlineVariant,
                    cursorColor = FanqieColors.Primary),
                modifier = Modifier.weight(1f).focusRequester(focus),)
            IconButton(onClick = { submit() }) {
                Icon(Icons.Rounded.Search, contentDescription = "搜索", tint = FanqieColors.Primary, modifier = Modifier.size(23.dp))
            }
        }
        when {
            state.loading -> MangaStateLine("正在搜索…")
            state.items.isEmpty() && state.done -> Column(Modifier.fillMaxSize()) {
                MangaStateLine(if (state.failed) "搜索失败，请重试" else "没搜到「${state.query}」，换个词试试")
                GhostButton("重试", onRetry, modifier = Modifier.padding(horizontal = Space.l))
            }
            state.items.isEmpty() -> MangaStateLine("输入书名开始搜索")
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(columns), contentPadding = PaddingValues(Space.l), horizontalArrangement = Arrangement.spacedBy(Space.m),
                verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.fillMaxSize()) {
                items(state.items, key = { it.stableKey }) { item ->
                    MangaPosterCard(item = item, modifier = Modifier.fillMaxWidth(), onClick = { onOpen(item) })
                }
            }
        }
    }
}
