package com.fanqie.media.ui.phone
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fanqie.media.BuildConfig
import com.fanqie.media.R
import com.fanqie.media.core.BreakerState
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.*
import java.util.Locale
@Composable fun VodSourceListScreen(
    state: VodPoolState,
    onTripBreaker: (String) -> Unit,
    modifier: Modifier = Modifier,
    onToggleSource: (String, Boolean) -> Unit = { _, _ -> },
    onBack: (() -> Unit)? = null,) {
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onClick = onBack, modifier = Modifier.padding(end = Space.xs)) {
                        Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back), tint = FanqieColors.OnSurface)
                    }
                }
                Text(text = stringResource(R.string.vod_sources_title), style = MaterialTheme.typography.headlineSmall, color = FanqieColors.OnSurface)
            }
            Spacer(Modifier.height(Space.xs))
            Text(text = stringResource(R.string.vod_sources_subtitle), style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant)
            Spacer(Modifier.height(Space.s))
            val summary = when (state.phase) {
                "ready" -> stringResource(
                    R.string.vod_pool_summary,
                    state.poolSize,
                    state.breakerOpen,
                    state.sources.count { it.startsOk > 0 && it.breakerState != BreakerState.OPEN },)
                "error" -> stringResource(R.string.vod_pool_error)
                else -> stringResource(R.string.vod_pool_probing)
            }
            Text(text = summary, style = MaterialTheme.typography.labelMedium, color = FanqieColors.Primary)
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.s),
            contentPadding = PaddingValues(bottom = Space.xl)) {
            items(state.sources, key = { it.id }) { row -> VodSourceCard(row = row, onTripBreaker = onTripBreaker, onToggleSource = onToggleSource)
            }
        }
    }
}
@Composable private fun VodSourceCard(row: VodSourceRow, onTripBreaker: (String) -> Unit, onToggleSource: (String, Boolean) -> Unit) {
    val available = row.breakerState != BreakerState.OPEN
    val shownLatency = if (row.mediaLatencyMs > 0L) row.mediaLatencyMs else row.latencyMs
    Surface(color = FanqieColors.SurfaceContainer, shape = RoundedCornerShape(12.dp)) {
        Column(modifier = Modifier.fillMaxWidth().padding(Space.m)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = row.name, style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface, maxLines = 1, modifier = Modifier.weight(1f))
                StatusChip(available)
                Spacer(Modifier.width(Space.xs))
                Switch(
                    checked = row.enabled,
                    onCheckedChange = { onToggleSource(row.id, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = FanqieColors.OnPrimary, checkedTrackColor = FanqieColors.Primary,
                        uncheckedThumbColor = FanqieColors.OnSurfaceVariant, uncheckedTrackColor = FanqieColors.SurfaceHigh),)
            }
            Spacer(Modifier.height(Space.xs))
            Text(text = row.host, style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant)
            Spacer(Modifier.height(Space.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (shownLatency > 0) {
                        stringResource(R.string.vod_latency, shownLatency)
                    } else { stringResource(R.string.vod_latency_pending) },
                    style = MaterialTheme.typography.labelMedium,
                    color = FanqieColors.OnSurfaceVariant,)
                Spacer(Modifier.width(Space.m))
                Text(
                    text = stringResource(R.string.vod_health, String.format(Locale.US, "%.2f", row.healthScore)),
                    style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant)
                Spacer(Modifier.width(Space.m))
                Text(text = stringResource(R.string.vod_probe_count, row.hits, row.probes), style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant)
                Spacer(Modifier.weight(1f))
                if (BuildConfig.DEBUG && available) {
                    TextButton(onClick = { onTripBreaker(row.id) }) { Text(text = stringResource(R.string.vod_trip_breaker), color = FanqieColors.Primary) }
                }
            }
            if (row.starts > 0) {
                Text(
                    text = stringResource(R.string.vod_start_count, row.startsOk, row.starts), style = MaterialTheme.typography.labelSmall,
                    color = FanqieColors.OnSurfaceVariant)
            }
        }
    }
}
@Composable private fun StatusChip(available: Boolean) {
    val color = if (available) FanqieColors.Success else FanqieColors.Danger
    Box(modifier = Modifier.background(color = color.copy(alpha = 0.15f), shape = RoundedCornerShape(50),).padding(horizontal = Space.s, vertical = Space.xxs)) {
        Text(text = stringResource(if (available) R.string.vod_available else R.string.vod_unavailable), style = MaterialTheme.typography.labelSmall, color = color)
    }
}
