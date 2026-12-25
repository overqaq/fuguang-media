package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fanqie.media.R
import com.fanqie.media.iptv.*
import com.fanqie.media.ui.theme.*
data class LiveSourceRow(val index: Int, val url: String, val host: String, val latencyMs: Long, val isManual: Boolean, val isPlaying: Boolean, val isAuto: Boolean = false)
object LiveSourceSheetLogic {
    fun rows(channel: IptvChannel?, playingUrl: String?, manualUrl: String?): List<LiveSourceRow> {
        if (channel == null) return emptyList()
        val seen = HashSet<String>()
        val out = ArrayList<LiveSourceRow>()
        channel.urls.forEach { stream ->
            if (!seen.add(stream.url)) return@forEach
            out += LiveSourceRow(
                index = out.size + 1, url = stream.url, host = stream.host, latencyMs = stream.latencyMs,
                isManual = manualUrl != null && stream.url == manualUrl, isPlaying = playingUrl != null && stream.url == playingUrl)
        }
        return out
    }
    fun staleManualUrl(channel: IptvChannel?, manualUrl: String?): String? = manualUrl?.takeIf { url -> channel?.urls?.none { it.url == url } == true }
    fun latencyText(latencyMs: Long): String = when {
        latencyMs <= 0L -> "未测速"
        latencyMs < 1000L -> "${latencyMs} ms"
        else -> String.format(java.util.Locale.ROOT, "%.1f s", latencyMs / 1000f)
    }
    fun sourceTag(stream: StreamUrl): String = when {
        stream.source.isBlank() -> "线路 ${stream.rank}"
        else -> "${stream.source} · #${stream.rank}"
    }
    fun autoSubtitle(manualUrl: String?): String = if (manualUrl == null) "按测速和健康度自动挑最快线路" else "取消当前固定的线路，恢复自动选择"
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun LiveSourceSheet(channel: IptvChannel?, playingUrl: String?, manualUrl: String?, onSelect: (StreamUrl?) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val rows = LiveSourceSheetLogic.rows(channel, playingUrl, manualUrl)
    val staleManual = LiveSourceSheetLogic.staleManualUrl(channel, manualUrl)
    val activeManual = manualUrl?.takeIf { url -> rows.any { it.url == url } }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = FanqieColors.SurfaceLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = FanqieColors.Outline) },) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.l).padding(bottom = Space.l)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "选择播放源", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(modifier = Modifier.height(Space.xxs))
                    Text(
                        text = channel?.name ?: "当前频道", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onDismiss, modifier = Modifier.size(Space.xxxl)) {
                    Icon(imageVector = Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = FanqieColors.OnSurfaceVariant)
                }
            }
            if (staleManual != null) {
                Spacer(modifier = Modifier.height(Space.s))
                Surface(
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = FanqieColors.PrimaryContainer.copy(alpha = 0.55f),
                    contentColor = FanqieColors.OnPrimaryContainer, border = BorderStroke(1.dp, FanqieColors.OutlineVariant)) {
                    Text(text = "之前固定的线路已失效，已自动回退到智能选源。", modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s), style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(modifier = Modifier.height(Space.m))
            LazyColumn(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.s), contentPadding = PaddingValues(bottom = Space.s)) {
                item(key = "source_auto") {
                    SourceChoiceRow(
                        title = "自动选择",
                        subtitle = LiveSourceSheetLogic.autoSubtitle(activeManual),
                        badge = "推荐",
                        latency = null,
                        selected = activeManual == null,
                        playing = activeManual == null && playingUrl != null && rows.any { it.url == playingUrl },
                        onClick = { onSelect(null) },)
                }
                itemsIndexed(
                    items = rows,
                    key = { _, row -> "source_${row.url}" },
                ) { _, row ->
                    val stream = channel?.urls?.firstOrNull { it.url == row.url }
                    SourceChoiceRow(
                        title = "线路 ${row.index} · ${row.host}",
                        subtitle = stream?.let { LiveSourceSheetLogic.sourceTag(it) } ?: row.host,
                        badge = when {
                            row.isManual -> "手动"
                            row.isPlaying -> "当前播放"
                            else -> null
                        },
                        latency = LiveSourceSheetLogic.latencyText(row.latencyMs),
                        selected = row.isManual,
                        playing = row.isPlaying,
                        onClick = { stream?.let(onSelect) },)
                }
            }
            Spacer(modifier = Modifier.height(Space.s))
            Text(text = "选择后会记住这个频道的线路；自动模式始终优先挑选健康且更快的源，线路失效时自动切换。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
@Composable
private fun SourceChoiceRow(title: String, subtitle: String, badge: String?, latency: String?, selected: Boolean, playing: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(14.dp),
        color = if (selected) FanqieColors.PrimaryContainer else FanqieColors.SurfaceContainer,
        contentColor = if (selected) FanqieColors.OnPrimaryContainer else FanqieColors.OnSurface,
        border = BorderStroke(width = 1.dp, color = if (selected) FanqieColors.Primary else FanqieColors.OutlineVariant)) {
        Row(modifier = Modifier.padding(horizontal = Space.m, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    if (playing) {
                        Box(modifier = Modifier.size(Space.s).clip(CircleShape).background(if (selected) FanqieColors.Primary else FanqieColors.Success))
                    }
                    Text(
                        text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    badge?.let {
                        Surface(
                            shape = RoundedCornerShape(6.dp), color = if (selected) FanqieColors.Primary else FanqieColors.SurfaceHigh,
                            contentColor = if (selected) FanqieColors.OnPrimary else FanqieColors.Primary) {
                            Text(text = it, modifier = Modifier.padding(horizontal = Space.xs, vertical = Space.xxs), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(Space.xxs))
                Text(
                    text = subtitle, style = MaterialTheme.typography.bodySmall,
                    color = if (selected) FanqieColors.OnPrimaryContainer else FanqieColors.OnSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            latency?.let {
                Spacer(modifier = Modifier.width(Space.s))
                Text(text = it, style = MaterialTheme.typography.labelMedium, color = if (selected) FanqieColors.Primary else FanqieColors.OnSurfaceVariant, maxLines = 1)
            }
            Spacer(modifier = Modifier.width(Space.s))
            Box(
                modifier = Modifier.size(Space.xl).clip(CircleShape).background(if (selected) FanqieColors.Primary else FanqieColors.SurfaceLow),
                contentAlignment = Alignment.Center,) {
                if (selected) { Text(text = "✓", style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnPrimary, maxLines = 1) }
            }
        }
    }
}
