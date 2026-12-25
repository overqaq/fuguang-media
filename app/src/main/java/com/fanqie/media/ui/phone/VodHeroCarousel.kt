package com.fanqie.media.ui.phone
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
import com.fanqie.media.vod.MediaSummary
import kotlinx.coroutines.delay
private const val HeroIntervalMs = 5_000L
private const val PhoneHeroHeightFraction = 0.42f
private const val PhoneHeroMinHeightDp = 280
private const val HeroBottomInsetDp = 18
private const val HeroMetaReserveDp = 72
@Composable private fun phoneHeroHeight(): Dp {
    val config = LocalConfiguration.current
    val canvasHeight = config.screenHeightDp.dp
    val proportional = canvasHeight * PhoneHeroHeightFraction
    return if (config.tvFormFactor() == TvFormFactor.Tablet) {
        minOf(maxOf(proportional, PhoneHeroMinHeightDp.dp), config.screenWidthDp.dp * TabletHeroWidthFactor)
    } else { maxOf(proportional, PhoneHeroMinHeightDp.dp) }
}
private const val TabletHeroWidthFactor = 0.5f
@OptIn(ExperimentalFoundationApi::class)
@Composable fun VodHeroCarousel(items: List<MediaSummary>, onPlay: (MediaSummary) -> Unit, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { items.size })
    val heroHeight = phoneHeroHeight()
    LaunchedEffect(pagerState, items.size) {
        if (items.size <= 1) return@LaunchedEffect
        while (true) {
            delay(HeroIntervalMs)
            if (!pagerState.isScrollInProgress) {
                pagerState.animateScrollToPage((pagerState.currentPage + 1) % items.size, animationSpec = tween(DesignTokens.Motion.MEDIUM_MS))
            }
        }
    }
    Box(modifier = modifier.fillMaxWidth().height(heroHeight)) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page -> val item = items[page]
            Box(
                modifier = Modifier.fillMaxSize().clickable(
                        onClickLabel = stringResource(R.string.vod_play_action),
                        onClick = { onPlay(item) },),) {
                PosterImage(item.cover) { MonogramPoster(item.title) }
                Box(
                    modifier = Modifier.fillMaxSize().background(
                            // craft-lint: ignore D005 - scrim keeps the title legible over poster art.
                            Brush.verticalGradient(
                                0f to FanqieColors.Ink.copy(alpha = 0.40f), 0.15f to Color.Transparent, 0.44f to Color.Transparent,
                                0.96f to FanqieColors.Ink.copy(alpha = 0.92f), 1f to FanqieColors.Ink),),)
                Column(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = Space.l, end = Space.l, bottom = HeroBottomInsetDp.dp)) {
                    Text(text = item.title, style = MaterialTheme.typography.headlineMedium, color = FanqieColors.OnSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(Space.s))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(end = HeroMetaReserveDp.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        val genres = item.genres.take(2).joinToString(" · ")
                        val year = item.year
                        if (year != null) {
                            Text(text = year.toString(), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum",), color = FanqieColors.OnMediaMuted, maxLines = 1)
                            if (genres.isNotEmpty()) { Box(modifier = Modifier.width(1.dp).height(12.dp).background(FanqieColors.OnMediaMuted.copy(alpha = 0.32f))) }
                        }
                        if (genres.isNotEmpty()) {
                            Text(text = genres, style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnMediaMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = Space.l, bottom = HeroBottomInsetDp.dp).height(20.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(items.size) { index -> val active = pagerState.currentPage == index
                Box(
                    modifier = Modifier.then(
                            if (active) {
                                Modifier.size(width = 16.dp, height = 5.dp).clip(RoundedCornerShape(3.dp))
                            } else { Modifier.size(5.dp).clip(CircleShape) },
                        ).background(
                            if (active) {
                                FanqieColors.Primary
                            } else { Color.White.copy(alpha = 0.46f) },),)
            }
        }
    }
}
