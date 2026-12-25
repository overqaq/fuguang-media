package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.iptv.IptvChannel
import com.fanqie.media.ui.theme.*
@Composable fun SearchScreen(channels: List<IptvChannel>, onClose: () -> Unit, onPlay: (IptvChannel) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val trimmed = query.trim()
    val results = remember(trimmed, channels) {
        if (trimmed.isEmpty()) {
            emptyList()
        } else {
            channels.filter {
                    it.name.contains(trimmed, ignoreCase = true) || it.group.contains(trimmed, ignoreCase = true)
                }.take(80)
        }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.s, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back), tint = FanqieColors.OnSurface)
                }
                SearchField(
                    query = query,
                    onQueryChange = { query = it },
                    modifier = Modifier.weight(1f),)
            }
            when {
                trimmed.isEmpty() -> SearchIdle(modifier = Modifier.weight(1f))
                results.isEmpty() -> SearchEmpty(query = trimmed, modifier = Modifier.weight(1f))
                else -> {
                    Text(
                        text = stringResource(R.string.search_result_count, results.size),
                        modifier = Modifier.padding(start = Space.l, end = Space.l, top = Space.s, bottom = Space.xs),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = Space.xl)) {
                        items(results, key = { it.id }) { channel -> SearchResultRow(channel = channel, onPlay = onPlay)
                        }
                    }
                }
            }
        }
    }
}
@Composable private fun SearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focusRequester.requestFocus(); keyboard?.show() }
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.focusRequester(focusRequester),
        placeholder = {
            Text(text = stringResource(R.string.search_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        leadingIcon = { Icon(imageVector = Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(imageVector = Icons.Rounded.Clear, contentDescription = stringResource(R.string.clear_search), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        textStyle = MaterialTheme.typography.bodyMedium,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = FanqieColors.SurfaceContainer, unfocusedContainerColor = FanqieColors.SurfaceContainer,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = FanqieColors.Primary,
            focusedTextColor = MaterialTheme.colorScheme.onSurface, unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
            focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant),)
}
@Composable private fun SearchIdle(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = Space.xxl)) {
            Box(modifier = Modifier.size(64.dp).clip(CircleShape).background(FanqieColors.SurfaceContainer), contentAlignment = Alignment.Center) {
                Icon(imageVector = Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(30.dp), tint = FanqieColors.OnSurfaceVariant)
            }
            Spacer(modifier = Modifier.height(Space.l))
            Text(text = stringResource(R.string.search_idle_title), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(Space.s))
            Text(
                text = stringResource(R.string.search_idle_subtitle), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}
@Composable private fun SearchEmpty(query: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text = stringResource(R.string.search_no_result, query), modifier = Modifier.padding(horizontal = Space.xxl),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
@Composable private fun SearchResultRow(channel: IptvChannel, onPlay: (IptvChannel) -> Unit) {
    val playLabel = stringResource(R.string.play_channel)
    val latency = channelLatency(channel)
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = playLabel) { onPlay(channel) }.padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,) {
        ChannelLogo(name = channel.name, modifier = Modifier.size(40.dp))
        Spacer(modifier = Modifier.width(Space.m))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = channel.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(
                text = displayGroup(channel.group), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(modifier = Modifier.width(Space.s))
        Text(text = latencyLabel(latency), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
