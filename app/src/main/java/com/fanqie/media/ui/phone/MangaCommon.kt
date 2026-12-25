package com.fanqie.media.ui.phone
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.fanqie.media.manga.MangaSummary
import com.fanqie.media.ui.theme.*
internal object MangaGrid {
    fun columns(screenWidthDp: Int): Int = when {
        screenWidthDp >= 840 -> 6
        screenWidthDp >= 600 -> 4
        else -> 3
    }
}
@Composable internal fun MangaPosterCard(item: MangaSummary, onClick: () -> Unit, modifier: Modifier = Modifier, titleMaxLines: Int = 2) {
    Column(modifier = modifier.clip(MaterialTheme.shapes.medium).clickable(onClickLabel = "打开 ${item.title}", onClick = onClick).padding(bottom = Space.s)) {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(3f / 4.2f).clip(MaterialTheme.shapes.medium)
                .background(FanqieColors.SurfaceContainer).border(1.dp, FanqieColors.CinemaGlassBorder, MaterialTheme.shapes.medium),
            contentAlignment = Alignment.Center,) {
            PosterImage(item.cover, contentDescription = item.title, widthPx = 360, heightPx = 504) { Monogram(item.title) }
            if (!item.status.isNullOrBlank()) {
                Text(
                    text = item.status, style = MaterialTheme.typography.labelSmall, color = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(Space.xs).clip(RoundedCornerShape(6.dp)).background(FanqieColors.MediaScrim).padding(horizontal = Space.xs, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(Space.xs))
        Text(text = item.title, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurface, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis)
        val hint = listOfNotNull(
            item.author?.takeIf { it.isNotBlank() },
            item.updatedAt?.takeIf { it.isNotBlank() }?.substringBefore(' '),
        ).joinToString(" · ")
        if (hint.isNotBlank()) {
            Text(text = hint, style = MaterialTheme.typography.bodySmall, color = FanqieColors.OnSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else { Spacer(Modifier.height(14.dp)) }
    }
}
@Composable private fun Monogram(title: String) {
    Box(modifier = Modifier.fillMaxSize().background(FanqieColors.SurfaceHigh), contentAlignment = Alignment.Center) {
        Text(
            text = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?", style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold, color = FanqieColors.OnSurfaceVariant, textAlign = TextAlign.Center)
    }
}
@Composable internal fun MangaTopBar(title: String, actions: @Composable () -> Unit, onBack: (() -> Unit)? = null) {
    Row(modifier = Modifier.fillMaxWidth().height(56.dp).padding(start = if (onBack != null) Space.xs else Space.l, end = Space.l), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = "返回", tint = FanqieColors.OnSurface)
            }
        }
        Text(
            text = title, style = MaterialTheme.typography.headlineSmall, color = FanqieColors.OnSurface, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}
@Composable internal fun MangaStateLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant,
        modifier = modifier.padding(horizontal = Space.l, vertical = Space.m))
}
@Composable internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text, style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = Space.l))
}
@Composable internal fun ChipRow(options: List<Pair<String, String>>, selected: String?, onSelect: (String?) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        options.forEach { (value, label) -> val on = value == selected
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (on) FanqieColors.OnPrimary else FanqieColors.OnSurfaceVariant,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .background(if (on) FanqieColors.Primary else FanqieColors.CinemaGlass)
                    .border(1.dp, if (on) FanqieColors.Primary else FanqieColors.CinemaGlassBorder, RoundedCornerShape(50))
                    .clickable(onClickLabel = label) { onSelect(value) }.padding(horizontal = Space.m, vertical = Space.s),)
        }
    }
}
@Composable internal fun mangaCardWidth(columns: Int): Dp {
    val screen = LocalConfiguration.current.screenWidthDp
    val gutters = (12 * (columns - 1) + 32) / columns
    return (screen - gutters).dp / columns
}
@Composable internal fun EmptyBox(text: String, action: (@Composable () -> Unit)? = null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, color = FanqieColors.OnSurfaceVariant, style = MaterialTheme.typography.titleMedium)
            if (action != null) { Spacer(Modifier.height(Space.s)); action() }
        }
    }
}
@Composable internal fun MangaIconLabel(icon: String, label: String, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(onClickLabel = label, onClick = onClick).padding(Space.s),) {
        Text(icon, style = MaterialTheme.typography.titleLarge, color = FanqieColors.Primary)
        Spacer(Modifier.height(2.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = FanqieColors.OnSurfaceVariant)
    }
}
@Composable internal fun SmallButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text = text, style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnPrimary,
        modifier = modifier.clip(RoundedCornerShape(50)).background(FanqieColors.Primary).clickable(onClickLabel = text, onClick = onClick).padding(horizontal = Space.l, vertical = Space.s)
    )
}
@Composable internal fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text = text, style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnSurfaceVariant,
        modifier = modifier.clip(RoundedCornerShape(50)).background(FanqieColors.CinemaGlass)
            .border(1.dp, FanqieColors.CinemaGlassBorder, RoundedCornerShape(50))
            .clickable(onClickLabel = text, onClick = onClick).padding(horizontal = Space.l, vertical = Space.s)
    )
}
@Composable internal fun MangaCoverThumb(url: String?, title: String, size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size).clip(MaterialTheme.shapes.small).background(FanqieColors.SurfaceContainer)
            .border(1.dp, FanqieColors.CinemaGlassBorder, MaterialTheme.shapes.small),
        contentAlignment = Alignment.Center,
    ) {
        PosterImage(url, contentDescription = title, widthPx = 200, heightPx = 200, loading = null) {
            Text(title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?", color = FanqieColors.OnSurfaceVariant)
        }
    }
}
