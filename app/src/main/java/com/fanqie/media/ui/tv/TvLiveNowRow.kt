package com.fanqie.media.ui.tv
import android.util.Log
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import coil.size.Precision
import com.fanqie.media.ui.phone.ChannelLogoAssets
import com.fanqie.media.ui.theme.*
@Immutable data class TvLiveNowCard(val channel: TvLiveChannel, val programStartMs: Long, val programEndMs: Long, val programTitle: String)
object TvLiveNowLogic {
    const val ROW_ID = "live-now"
    const val ROW_TITLE = "正在直播"
    fun currentProgram(programmes: List<Triple<Long, Long, String>>, nowMs: Long): Triple<Long, Long, String>? {
        programmes.firstOrNull { (start, end, _) -> nowMs in start until end }?.let { return it }
        return programmes.filter { (start, _, _) -> start > nowMs }.minByOrNull { (start, _, _) -> start }
    }
    fun progressOf(startMs: Long, endMs: Long, nowMs: Long): Float? {
        if (nowMs !in startMs until endMs) return null
        val span = endMs - startMs
        if (span <= 0L) return 0f
        return ((nowMs - startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }
    fun cards(channels: List<TvLiveChannel>, programmesByChannelId: Map<String, List<Triple<Long, Long, String>>>, nowMs: Long, limit: Int = TvDimens.LiveNowCardMax): List<TvLiveNowCard> = channels.mapNotNull { channel ->
        if (!channel.canPlay) return@mapNotNull null
        val current = currentProgram(programmesByChannelId[channel.id].orEmpty(), nowMs) ?: return@mapNotNull null
        TvLiveNowCard(channel = channel, programStartMs = current.first, programEndMs = current.second, programTitle = current.third)
    }.take(limit.coerceAtLeast(0))
    fun rowVisible(cards: List<TvLiveNowCard>): Boolean = cards.isNotEmpty()
    fun playRequestOf(card: TvLiveNowCard): TvLivePlayRequest = TvLivePlayAdapter.requestOf(card.channel.copy(epgProgram = card.programTitle))
}
fun interface TvLiveNowSource {
    suspend fun load(nowMs: Long): Data
    data class Data(val channels: List<TvLiveChannel> = emptyList(), val programmesByChannelId: Map<String, List<Triple<Long, Long, String>>> = emptyMap())
}
val EmptyTvLiveNowSource: TvLiveNowSource = object : TvLiveNowSource { override suspend fun load(nowMs: Long): TvLiveNowSource.Data = TvLiveNowSource.Data() }
class EpgTvLiveNowSource(
    private val liveSource: TvLiveCatalogSource, private val epgStore: com.fanqie.media.iptv.EpgIndexStore,
    private val programRepository: com.fanqie.media.iptv.EpgProgramRepository,
    private val epgIndexUrl: String = com.fanqie.media.source.SourceContract.DEFAULT_IPTV.epgUrl.orEmpty()
) : TvLiveNowSource {
    override suspend fun load(nowMs: Long): TvLiveNowSource.Data {
        val catalog = runCatching { liveSource.load() }.getOrElse { error ->
                Log.w(TAG, "TVLIVENOW_CATALOG_FAIL err=${error.message}")
                return TvLiveNowSource.Data()
            }
        val index = epgStore.load() ?: return TvLiveNowSource.Data()
        val timezone = index.timezone.takeIf { it.isNotBlank() } ?: "Asia/Shanghai"
        val date = com.fanqie.media.ui.tv.epg.EpgGuideLogic.today(timezone, nowMs)
        val epgToChannel = com.fanqie.media.ui.tv.epg.EpgGuideLogic.epgIdsForChannels(
            index = index,
            channelIds = catalog.channels.map { it.id },
            channelNames = catalog.channels.associate { it.id to it.name },
        ).entries.associate { (channelId, epgId) -> epgId to channelId }
        val schedules = runCatching {
            programRepository.loadDay(indexUrl = epgIndexUrl, epgIds = epgToChannel.keys.toList(), date = date, timezone = timezone)
        }.getOrNull().orEmpty()
        val byChannel = schedules.mapNotNull { (epgId, schedule) -> val channelId = epgToChannel[epgId] ?: return@mapNotNull null
            val programs = com.fanqie.media.iptv.EpgProgramGuide.toTriples(schedule.programs)
            if (programs.isEmpty()) null else channelId to programs
        }.toMap()
        Log.i(TAG, "TVLIVENOW_LOAD date=$date channels=${catalog.channels.size} " + "programmes=${byChannel.size}")
        return TvLiveNowSource.Data(catalog.channels, byChannel)
    }
    private companion object { const val TAG = "FanqieTv" }
}
const val SHIMMER_PERIOD_MS: Int = 1200
const val SHIMMER_BASE_ALPHA_MIN: Float = 0.35f
const val SHIMMER_BASE_ALPHA_MAX: Float = 0.55f
const val SHIMMER_HIGHLIGHT_ALPHA_MIN: Float = 0.62f
const val SHIMMER_HIGHLIGHT_ALPHA_MAX: Float = 0.78f
@Composable fun rememberShimmerHighlightFraction(): Float {
    val transition = rememberInfiniteTransition(label = "tvShimmer")
    val fraction by transition.animateFloat(
        initialValue = -0.5f, targetValue = 1.5f,
        animationSpec = infiniteRepeatable(animation = tween(SHIMMER_PERIOD_MS, easing = LinearEasing), repeatMode = RepeatMode.Restart),
        label = "tvShimmerFraction")
    return fraction
}
@Composable fun TvShimmerBlock(modifier: Modifier = Modifier, baseColor: Color = TvPalette.Surface2) {
    val fraction = rememberShimmerHighlightFraction()
    val baseAlpha = SHIMMER_BASE_ALPHA_MIN + (SHIMMER_BASE_ALPHA_MAX - SHIMMER_BASE_ALPHA_MIN) * fraction.coerceIn(0f, 1f)
    Box(modifier = modifier.clip(TvShapes.Control).background(baseColor.copy(alpha = baseAlpha))) {
        Box(
            modifier = Modifier.matchParentSize().background(
                    Brush.linearGradient(
                        0f to Color.Transparent, 0.5f to baseColor.copy(alpha = SHIMMER_HIGHLIGHT_ALPHA_MAX), 1f to Color.Transparent,
                        start = Offset(fraction * 1000f, 0f), end = Offset(fraction * 1000f + 400f, 400f)),),)
    }
}
@Composable fun TvLiveNowRow(
    cards: List<TvLiveNowCard>, dimens: TvDimens.Scaled, focusedRow: Boolean, focus: TvFocusState, rowIndex: Int, requesters: List<FocusRequester>,
    listState: LazyListState, onActualFocus: (Int, Int) -> Unit, onActivate: (TvLiveNowCard) -> Unit) {
    val rowTitleHeight = TvDimens.rememberTextHeldHeight(dimens.rowTitleHeight, TvType.SectionTitle)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.heightIn(min = rowTitleHeight).padding(bottom = dimens.cardTitleGap), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(dimens.b1GridGutter)) {
            Box(modifier = Modifier.size(dimens.liveNowDotSize).clip(CircleShape).background(TvPalette.Live))
            Text(text = TvLiveNowLogic.ROW_TITLE, style = TvType.SectionTitle, color = TvPalette.OnSurfaceVariant)
        }
        LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(dimens.b1CardGap), modifier = Modifier.fillMaxWidth()) {
            itemsIndexed(cards, key = { _, card -> "live-now:${card.channel.id}" }) { index, card -> val focused = focusedRow && focus.focusedIndex == index
                TvLiveNowCardView(
                    card = card,
                    dimens = dimens,
                    focused = focused,
                    requester = requesters.getOrNull(index),
                    onActivate = { onActivate(card) },
                    onFocus = { focus.focusItem(rowIndex, index); onActualFocus(rowIndex, index) },)
            }
        }
    }
}
private const val LIVENOW_TAG = "FanqieTv"
@Composable
private fun TvLiveNowCardView(card: TvLiveNowCard, dimens: TvDimens.Scaled, focused: Boolean, requester: FocusRequester?, onActivate: () -> Unit, onFocus: () -> Unit) {
    val posterShape = remember(dimens.scale) { TvShapes.poster(dimens.scale) }
    val stripHeight = TvDimens.rememberLiveCardStripHeight()
    val progress = TvLiveNowLogic.progressOf(card.programStartMs, card.programEndMs, System.currentTimeMillis()) ?: 0f
    Column(
        modifier = Modifier.width(dimens.liveNowCardWidth).tvFocusBase(focused = focused, restBase = TvPalette.Surface2, shape = posterShape)
            .tvFocusStroke(focused = focused, width = dimens.focusStrokeB1, shape = posterShape).clip(posterShape)
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier).onFocusChanged { state ->
                if (state.isFocused) {
                    onFocus()
                    Log.i(LIVENOW_TAG, "TVFOCUS livenow channel=${card.channel.id}")
                }
            }.focusable(),) {
        Box(modifier = Modifier.fillMaxWidth().height(dimens.liveNowLogoHeight).background(TvPalette.Surface2)) {
            TvChannelLogo(name = card.channel.name, logo = card.channel.logo, modifier = Modifier.matchParentSize())
            Box(
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(dimens.liveNowProgressHeight)
                    .background(TvPalette.FocusInverseBg.copy(alpha = 0.6f)),
            ) { Box(modifier = Modifier.fillMaxWidth(progress).fillMaxSize().background(TvPalette.Primary)) }
        }
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = stripHeight).padding(horizontal = TvDimens.SpaceM * dimens.scale, vertical = TvDimens.SpaceS * dimens.scale),
            verticalArrangement = Arrangement.Center) {
            Text(
                text = card.channel.name, style = TvType.BodySecondary, color = TvFocusTriple.focusTextColor(focused, TvPalette.OnSurface),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(TvDimens.SpaceXs))
            Text(
                text = card.programTitle, style = TvType.Aux, color = TvFocusTriple.focusTextColor(focused, TvPalette.OnSurfaceVariant), maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}
@Composable internal fun TvChannelLogo(name: String, logo: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scale = TvDimens.LocalTvScaled.current.scale
    val bundled by produceState<Map<String, String>?>(initialValue = ChannelLogoAssets.peek(), name) {
        if (value == null) value = ChannelLogoAssets.load(context.applicationContext)
    }
    val url = logo?.takeIf { it.isNotBlank() } ?: bundled?.get(name)
    Box(modifier = modifier.clip(TvShapes.Control).background(TvPalette.Surface3), contentAlignment = Alignment.Center) {
        if (url == null) {
            Text(text = logoFallbackText(name), style = TvType.SectionTitle, color = TvPalette.OnSurfaceVariant, maxLines = 1)
        } else {
            var imgState by remember(url) { mutableStateOf<AsyncImagePainter.State>(AsyncImagePainter.State.Empty) }
            val request = remember(context, url) { ImageRequest.Builder(context).data(url).precision(Precision.INEXACT).build() }
            if (imgState !is AsyncImagePainter.State.Success) {
                Text(text = logoFallbackText(name), style = TvType.SectionTitle, color = TvPalette.OnSurfaceVariant, maxLines = 1)
            }
            AsyncImage(
                model = request,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                onState = { imgState = it },
                modifier = Modifier.fillMaxSize().padding(TvDimens.SpaceS * scale),)
        }
    }
}
internal fun logoFallbackText(name: String): String {
    val trimmed = name.trim()
    val digits = trimmed.filter { it.isDigit() }
    return if (digits.isNotEmpty()) digits.take(3) else trimmed.take(1).uppercase()
}
