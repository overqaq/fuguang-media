package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.fanqie.media.R
import com.fanqie.media.iptv.*
import com.fanqie.media.ui.FollowEntry
import com.fanqie.media.ui.FollowShelf
import com.fanqie.media.ui.theme.FanqieColors as Ink
import com.fanqie.media.ui.theme.Space
import com.fanqie.media.vod.*
import kotlinx.coroutines.*
internal enum class Hub(val label: String, val icon: Int) {
    Home("首页", R.drawable.ic_nav_home),
    Sections("分区", R.drawable.ic_nav_vod),
    Following("追更", R.drawable.ic_tab_series),
    Profile("我的", R.drawable.ic_tab_profile)
}
@Composable internal fun HubNavigation(selected: Hub, rail: Boolean, select: (Hub) -> Unit) {
    val compactLabels = LocalDensity.current.fontScale >= 1.5f
    if (rail) {
        NavigationRail(
            containerColor = Ink.CinemaGlass,
            modifier = Modifier.border(1.dp, Ink.CinemaGlassBorder),
        ) {
            Icon(painterResource(R.drawable.ic_brand_ring), null, Modifier.padding(vertical = 16.dp).size(40.dp), tint = Color.Unspecified)
            Hub.entries.forEach { dest -> NavigationRailItem(
                    selected = dest == selected, onClick = { select(dest) },
                    icon = { Icon(painterResource(dest.icon), contentDescription = dest.label) },
                    label = if (compactLabels) null else { { Text(dest.label) } },
                    colors = NavigationRailItemDefaults.colors(indicatorColor = Ink.PrimaryContainer, selectedIconColor = Ink.Primary, selectedTextColor = Ink.Primary),
                )
            }
        }
    } else {
        Box(
            Modifier.fillMaxWidth().background(Ink.Ink).navigationBarsPadding().padding(horizontal = Space.m, vertical = Space.s),
        ) {
            NavigationBar(
                containerColor = Ink.CinemaGlass,
                tonalElevation = 0.dp,
                windowInsets = WindowInsets(0, 0, 0, 0),
                modifier = Modifier.clip(RoundedCornerShape(26.dp)).border(1.dp, Ink.CinemaGlassBorder, RoundedCornerShape(26.dp)),
            ) {
                Hub.entries.forEach { dest -> NavigationBarItem(
                        selected = dest == selected, onClick = { select(dest) },
                        icon = { Icon(painterResource(dest.icon), contentDescription = dest.label) },
                        label = if (compactLabels) null else { { Text(dest.label) } },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = Ink.PrimaryContainer, selectedIconColor = Ink.Primary, selectedTextColor = Ink.Primary),
                    )
                }
            }
        }
    }
}
@Composable internal fun FollowButton(
    item: MediaSummary,
    count: Int,
    isFavorite: Boolean = false,
    onEnsureFavorite: () -> Unit = {},
) {
    if (item.mediaType == MediaType.MOVIE || count == 0) return
    val context = LocalContext.current
    val shelf = remember { FollowShelf(context) }
    var following by remember(item.stableKey) { mutableStateOf(shelf.contains(item)) }
    LaunchedEffect(item.stableKey, count) { if (following) shelf.acknowledge(item, count) }
    val actionWord = if (item.mediaType == MediaType.ANIME) "追番" else "追剧"
    Surface(
        onClick = {
            val nowFollowing = shelf.toggle(item, count)
            following = nowFollowing
            if (nowFollowing && !isFavorite) onEnsureFavorite()
        },
        shape = RoundedCornerShape(50),
        color = if (following) Ink.PrimaryContainer else Ink.CinemaGlass,
        border = BorderStroke(1.dp, if (following) Ink.Primary else Ink.CinemaGlassBorder),
        modifier = Modifier.heightIn(min = 38.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Space.m, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = if (following) Icons.Rounded.Check else Icons.Rounded.Add,
                contentDescription = null,
                tint = if (following) Ink.Primary else Ink.OnSurface,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (following) "已追更" else "$actionWord（同步收藏）",
                style = MaterialTheme.typography.labelLarge,
                color = if (following) Ink.Primary else Ink.OnSurface,
                maxLines = 1,
            )
        }
    }
}
internal enum class HomeBlock(val title: String) {
    Continue("继续播放"),
    Following("追更 · 我的订阅"),
    Recent("最近观看"),
    Collection("我的收藏 · 追更提醒"),
}
internal object HomeContent {
    val BLOCKS: List<HomeBlock> = listOf(HomeBlock.Continue, HomeBlock.Following, HomeBlock.Recent, HomeBlock.Collection)
    fun continuing(history: List<VodHistoryUi>): VodHistoryUi? = history.firstOrNull { !it.finished && it.positionMs > 0L }
    fun recent(history: List<VodHistoryUi>, limit: Int = 3): List<VodHistoryUi> = history.take(limit)
    fun favoritePreview(favorites: List<VodFavoriteUi>, limit: Int = 3): List<VodFavoriteUi> = favorites.take(limit)
    fun reminderCount(entries: List<FollowEntry>): Int = entries.count { it.changed }
}
@Composable private fun Heading(label: String, action: String = "", click: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (action.isNotEmpty()) TextButton(onClick = click) { Text(action) }
    }
}
@Composable private fun MediaTile(title: String, cover: String?, info: String, action: String, click: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.SurfaceContainer)
            .border(1.dp, Ink.CinemaGlassBorder, RoundedCornerShape(18.dp)).clickable(onClickLabel = action, onClick = click),
    ) {
        AsyncImage(cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        // craft-lint: ignore D005 - cinema hero scrim for title readability.
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Ink.Player))))
        Column(Modifier.padding(20.dp)) {
            Spacer(Modifier.height(76.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (info.isNotBlank()) Text(info, color = Ink.OnMediaMuted, modifier = Modifier.padding(vertical = 6.dp))
            Spacer(Modifier.height(8.dp))
            Row(Modifier.background(Ink.Primary, RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (action == "继续播放") Icon(painterResource(R.drawable.ic_player_play), null, tint = Ink.OnPrimary)
                Text(action, color = Ink.OnPrimary, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AggregateHome(
    hub: Hub, modules: List<FanqieTab>, ui: VodUiState, profile: VodProfileUi, actions: VodActions, active: Boolean, live: IptvUiState,
    onChannel: (IptvChannel) -> Unit, onModule: (FanqieTab) -> Unit, onHub: (Hub) -> Unit, settings: () -> Unit, search: () -> Unit) {
    val context = LocalContext.current
    val shelf = remember { FollowShelf(context) }
    var entries by remember { mutableStateOf<List<FollowEntry>>(emptyList()) }
    var retry by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val channels = remember(live.channels, live.deadIds, modules) {
        if (FanqieTab.LIVE !in modules) emptyList() else live.channels.asSequence().filter { it.id !in live.deadIds && it.urls.isNotEmpty() }.take(8).toList()
    }

    LaunchedEffect(retry, hub, active) {
        if (!active) return@LaunchedEffect
        entries = withContext(Dispatchers.IO) { runCatching { shelf.entries() }.getOrDefault(emptyList()) }
        if (hub == Hub.Sections) return@LaunchedEffect
        checking = true
        try {
            failed = shelf.refresh(force = retry > 0 && hub == Hub.Following) > 0
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        } finally {
            entries = withContext(Dispatchers.IO) { runCatching { shelf.entries() }.getOrDefault(emptyList()) }
            checking = false
        }
    }
    val continuing = HomeContent.continuing(profile.history)
    val recent = HomeContent.recent(profile.history.filterNot { it == continuing })
    val reminders = HomeContent.reminderCount(entries)
    val picks = remember(ui.movie, ui.tv, ui.anime, ui.shortDrama, modules) {
        val groups = modules.mapNotNull { tab ->
            tab.vodType()?.let { ui.home(it).rows.flatMap { row -> row.items }.take(18) }
        }
        (0 until 18).flatMap { i -> groups.mapNotNull { it.getOrNull(i) } }
            .distinctBy { it.title.trim() to it.year }.take(15)
    }
    val showHome = hub == Hub.Home
    val curated = picks.firstOrNull()
    val featured: @Composable () -> Unit = {
        if (continuing != null) {
            MediaTile(continuing.title, continuing.cover, continuing.progressLabel, "继续播放") { actions.playHistory(continuing) }
        } else if (curated != null) {
            MediaTile(curated.title, curated.cover, listOfNotNull(curated.year, curated.region).joinToString(" · "), "查看详情") { actions.openDetail(curated) }
        }
    }
    val personal: @Composable () -> Unit = {
        if (reminders > 0) {
            Heading("追更动态 · ${reminders} 部更新", "全部追更") { onHub(Hub.Following) }
            entries.filter { it.changed }.take(2).forEach { record ->
                FollowRow(record, false, { actions.openDetail(record.item) })
            }
        }
        if (recent.isNotEmpty()) {
            Heading(HomeBlock.Recent.title, "观看历史") { onHub(Hub.Profile) }
            recent.forEach { row -> HomeHistoryRow(row) { actions.playHistory(row) } }
        }
    }
    val shortcuts: @Composable () -> Unit = {
        if (modules.isEmpty()) {
            Heading("选择想看的内容", "去设置") { settings() }
        } else if (showHome) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = Space.s)) {
                val minimumWidth = maxOf(48f, 34f * LocalDensity.current.fontScale)
                val capacity = (maxWidth.value / minimumWidth).toInt().coerceAtLeast(1)
                val rows = (modules.size + capacity - 1) / capacity
                val columns = (modules.size + rows - 1) / rows
                Column {
                    modules.chunked(columns).forEach { group ->
                        Row(Modifier.fillMaxWidth()) {
                            group.forEach { tab -> ModuleShortcut(tab, Modifier.weight(1f), onModule, compact = true) }
                            repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        } else {
            Heading("全部分区", "管理") { settings() }
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                modules.chunked(4).forEach { group ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        group.forEach { tab -> ModuleShortcut(tab, Modifier.weight(1f).clip(MaterialTheme.shapes.medium).background(Ink.SurfaceContainer), onModule) }
                        repeat(4 - group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    val liveRow: @Composable () -> Unit = {
        if (channels.isNotEmpty()) {
            Heading("电视直播", "全部频道") { onModule(FanqieTab.LIVE) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(channels, key = { it.id }) { channel ->
                    Column(Modifier.width(108.dp).clip(MaterialTheme.shapes.medium).background(Ink.SurfaceContainer)
                        .clickable { onChannel(channel) }.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        ChannelLogo(channel.name, Modifier.size(64.dp, 40.dp))
                        Text(channel.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    val discovery: @Composable () -> Unit = {
        val posters = if (showHome && continuing == null) picks.drop(1) else picks
        if (posters.isNotEmpty()) {
            Heading("影视精选", if (showHome) "全部分区" else "") { onHub(Hub.Sections) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(posters, key = { it.stableKey }) { item ->
                    VodPosterCard(item = item, modifier = Modifier.width(116.dp), onClick = { actions.openDetail(item) })
                }
            }
        }
        if (picks.isEmpty() && modules.any { it.vodType() != null }) {
            val loading = modules.mapNotNull { it.vodType() }.any { ui.home(it).loading }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = Space.m))
            else Heading("推荐暂时无法加载", "重试") { modules.mapNotNull { it.vodType() }.forEach(actions.refreshHome) }
        }
    }
    val tracking: @Composable () -> Unit = {
        if (entries.isEmpty()) {
            Heading("挑一部开始追")
            val available = modules.filter { it.vodType() in setOf(MediaType.TV, MediaType.ANIME, MediaType.SHORT) }
            if (available.isEmpty()) TextButton(onClick = settings) { Text("去设置开启剧集、动漫或短剧") }
            else {
                Text("在详情页点「追剧」或「追番」，有新集时就能在这里看到。", color = Ink.OnSurfaceVariant)
                Row { available.forEach { tab -> TextButton(onClick = { onModule(tab) }) { Text(stringResource(tab.labelRes)) } } }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    items(picks.filter { it.mediaType != MediaType.MOVIE }, key = { it.stableKey }) { item ->
                        VodPosterCard(item, Modifier.width(116.dp)) { actions.openDetail(item) }
                    }
                }
            }
        } else {
            Heading(if (reminders > 0) "追更动态 · $reminders 部更新" else "追更动态", if (checking) "" else "检查更新") { retry++ }
            if (checking) Text("正在检查更新…", color = Ink.OnSurfaceVariant)
            if (failed) Text("部分剧集未能检查，保留上次结果", color = Ink.Warning)
            entries.sortedByDescending { it.changed }.forEach { record ->
                FollowRow(record, true, { actions.openDetail(record.item) }, { shelf.toggle(record.item, record.latest); entries = shelf.entries() })
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Ink.Ink).statusBarsPadding().padding(horizontal = Space.l)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
            if (LocalConfiguration.current.screenWidthDp < 720) Icon(painterResource(R.drawable.ic_brand_ring), null, Modifier.size(34.dp), tint = Color.Unspecified)
            Text(if (showHome) "浮光" else hub.label, Modifier.padding(horizontal = Space.s), style = MaterialTheme.typography.headlineSmall)
            if (modules.isNotEmpty()) {
                Row(Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(Ink.SurfaceContainer)
                    .clickable(onClickLabel = "搜索", onClick = search).heightIn(min = 46.dp).padding(horizontal = Space.m),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Icon(Icons.Rounded.Search, "搜索", tint = Ink.OnSurfaceVariant, modifier = Modifier.size(20.dp))
                    Text(searchHint(modules), style = MaterialTheme.typography.bodySmall, color = Ink.OnSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else Spacer(Modifier.weight(1f))
            IconButton(onClick = settings) { Icon(Icons.Rounded.Settings, "设置") }
        }
        val pullState = rememberPullToRefreshState()
        LaunchedEffect(pullState.isRefreshing) {
            if (pullState.isRefreshing) {
                actions.refreshProfile()
                modules.mapNotNull { it.vodType() }.forEach(actions.refreshHome)
                retry++
                delay(700L)
                pullState.endRefresh()
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().nestedScroll(pullState.nestedScrollConnection)) {
            val wide = maxWidth >= 640.dp && LocalDensity.current.fontScale < 1.5f
            if (wide && hub != Hub.Following && modules.isNotEmpty() &&
                (picks.isNotEmpty() || (if (showHome) continuing != null else channels.isNotEmpty()))) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.xl)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = Space.xxl)) {
                        if (showHome) featured()
                        if (!showHome) shortcuts()
                        if (showHome) { personal(); liveRow() }
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = Space.xxl)) {
                        if (showHome) shortcuts()
                        discovery()
                        if (!showHome) liveRow()
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Space.xxl)) {
                    if (hub == Hub.Following) tracking()
                    else {
                        if (showHome) featured()
                        shortcuts()
                        discovery()
                        liveRow()
                        if (showHome) personal()
                    }
                }
            }
            if (pullState.isRefreshing || pullState.verticalOffset > 1f) {
                PullToRefreshContainer(
                    state = pullState,
                    modifier = Modifier.align(Alignment.TopCenter),
                    containerColor = Ink.SurfaceContainer,
                    contentColor = Ink.Primary,
                )
            }
        }
    }
}

@Composable private fun ModuleShortcut(tab: FanqieTab, modifier: Modifier, onModule: (FanqieTab) -> Unit, compact: Boolean = false) {
    Column(modifier.heightIn(min = 76.dp).clickable { onModule(tab) }.padding(vertical = Space.m),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        when (tab) {
            FanqieTab.ANIME -> Icon(Icons.Rounded.Star, null, tint = Ink.Primary)
            FanqieTab.SHORTDRAMA -> Icon(Icons.Rounded.PlayArrow, null, tint = Ink.Primary)
            else -> Icon(painterResource(tab.iconRes), null, tint = Ink.Primary)
        }
        Text(if (compact && tab == FanqieTab.SERIES) "剧集" else stringResource(tab.labelRes), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
@Composable private fun FollowRow(record: FollowEntry, showRemove: Boolean, onOpen: () -> Unit, onRemove: (() -> Unit)? = null) {
    val item = record.item
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(item.cover, null, Modifier.size(84.dp, 58.dp).clip(MaterialTheme.shapes.small).background(Ink.SurfaceContainer), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(record.label, color = if (record.changed) Ink.Primary else Ink.OnSurfaceVariant)
        }
        if (showRemove && onRemove != null) TextButton(onClick = onRemove) { Text("取消追更") }
    }
}
@Composable private fun HomeHistoryRow(row: VodHistoryUi, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 76.dp).clickable(onClickLabel = "播放", onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,) {
        AsyncImage(row.cover, null, Modifier.size(56.dp, 74.dp).clip(RoundedCornerShape(10.dp)).background(Ink.SurfaceContainer), contentScale = ContentScale.Crop)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(row.progressLabel, style = MaterialTheme.typography.bodyMedium, color = Ink.OnSurfaceVariant)
        }
        Icon(Icons.Rounded.PlayArrow, null, tint = Ink.Primary)
    }
}
