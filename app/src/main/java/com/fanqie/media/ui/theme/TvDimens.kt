package com.fanqie.media.ui.theme
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
object TvDimens {
    val SpaceXs: Dp = 4.dp
    val SpaceS: Dp = 8.dp
    val SpaceM: Dp = 12.dp
    val SpaceL: Dp = 16.dp
    val SpaceXl: Dp = 24.dp
    val SpaceXxl: Dp = 32.dp
    val SpaceXxxl: Dp = 48.dp
    val Section: Dp = 24.dp
    val GridGutter: Dp = 16.dp
    val B1GridGutter: Dp = SpaceS
    val B1CardGap: Dp = SpaceM
    val B1ListPadding: Dp = 15.dp
    val B1PageMargin: Dp = 20.dp
    val CardStrokeRest: Dp = 0.5.dp
    val FocusStrokeB1: Dp = 2.dp
    val FocusRingOffset: Dp = 2.dp
    val LiveNowCardWidth: Dp = 201.dp
    val LiveNowLogoHeight: Dp = 88.dp
    val LiveNowProgressHeight: Dp = SpaceXs
    const val LiveNowCardMax: Int = 4
    val B2EpisodeRowHeight: Dp = 112.dp
    val SelectorRowHeight: Dp = 64.dp
    val SettingRowHeight: Dp = 72.dp
    val SettingPillWidth: Dp = 56.dp
    val SettingPillHeight: Dp = 30.dp
    val SettingMenuWidth: Dp = 480.dp
    val SettingCardHeight: Dp = 120.dp
    val SettingIconSize: Dp = 27.dp
    val SettingPreviewWidth: Dp = 260.dp
    val SettingPreviewRowHeight: Dp = 54.dp
    val SettingPreviewIconSize: Dp = 22.dp
    val RailIconSize: Dp = 25.dp
    val ButtonIconSize: Dp = 20.dp
    val LiveNowDotSize: Dp = 6.dp
    val PreviewIconGap: Dp = 14.dp
    val ToggleStrokeWidth: Dp = 1.dp
    val MusicRowArtSize: Dp = 44.dp
    val MusicArtSize: Dp = 84.dp
    val MusicDiscSize: Dp = 104.dp
    val MusicDiscStroke: Dp = 4.dp
    val MusicFullscreenDiscSize: Dp = 236.dp
    val MusicFullscreenArtSize: Dp = 196.dp
    val MusicFullscreenDiscStroke: Dp = 8.dp
    val MusicGlassBorder: Dp = 1.dp
    val MusicProgressHeight: Dp = 5.dp
    val MusicLyricHeight: Dp = 240.dp
    val MusicPillRadius: Dp = 24.dp
    val HeroArtHeight: Dp = 228.dp
    val HeroTextInset: Dp = 28.dp
    val HeroTextBottomInset: Dp = 26.dp
    val HeroTitleMetaGap: Dp = 6.dp
    val HeroActionsTopGap: Dp = 20.dp
    val DetailIntroMaxWidth: Dp = 452.dp
    val DetailEpisodeHeight: Dp = 64.dp
    val DetailEpisodeGap: Dp = 12.dp
    val PlayerProgressThumb: Dp = 12.dp
    val PlayerSettingsPanelWidth: Dp = 360.dp
    val PlayerLiveDotSize: Dp = 8.dp
    val PlayerTopScrimHeight: Dp = 132.dp
    val PlayerBottomScrimHeight: Dp = 188.dp
    val PlayerSeekBubbleGap: Dp = 10.dp
    val EpgChannelColumnWidth: Dp = 172.dp
    val ConsentCardMaxWidth: Dp = 640.dp
    val EpgLeftPaneFraction: Float = 0.36f
    val EpgProgramTimeWidth: Dp = 128.dp
    val EpgProgramRowHeight: Dp = 56.dp
    val EpgChannelCardHeight: Dp = 74.dp
    val EpgHeaderCardMinHeight: Dp = 112.dp
    val TvKeyboardKeyHeight: Dp = 40.dp
    val TvKeyboardWidth: Dp = 360.dp
    val TvQrSize: Dp = 200.dp
    val TvQrPanelWidth: Dp = 320.dp
    val SafeHorizontal: Dp = 58.dp
    val SafeVertical: Dp = 28.dp
    val SafeHorizontalMin: Dp = 48.dp
    const val CanvasWidthDp: Int = 960
    const val CanvasHeightDp: Int = 540
    const val PosterAspectRatio: Float = 0.76f
    const val LandscapeAspectRatio: Float = 16f / 9f
    const val PosterColumns: Int = 5
    const val LandscapeColumns: Int = 4
    const val EpisodeColumns: Int = 6
    val PosterWidth5Col: Dp = 156.dp
    val PosterHeight5Col: Dp = 205.dp
    val PosterWidth4Col: Dp = 199.dp
    val PosterHeight4Col: Dp = 262.dp
    val LandscapeWidth4Col: Dp = 179.dp
    val LandscapeHeight4Col: Dp = 101.dp
    val ChannelStripWidth: Dp = 130.dp
    val ChannelStripHeight: Dp = 54.dp
    val RowGap: Dp = 16.dp
    val HeroHeight: Dp = 324.dp
    val FocusRingWidth: Dp = 2.dp
    const val FocusScale: Float = 1.0f
    const val FocusGlow: Float = 0f
    const val FocusDim: Float = 0.30f
    val FocusInset: Dp = 0.dp
    val ShadowElevation: Dp = 0.dp
    val LiveProgressHeight: Dp = 2.dp
    val LiveRailWidth: Dp = 64.dp
    val LiveRailGutter: Dp = 16.dp
    val LiveGridGap: Dp = 16.dp
    val LiveContentWidth: Dp = 764.dp
    val LiveTabHeight: Dp = 48.dp
    val LiveInfoBarHeight: Dp = 48.dp
    val LiveCategoryWidth: Dp = 132.dp
    val LiveChannelListWidth: Dp = 236.dp
    val LiveChannelRowHeight: Dp = ChannelStripHeight
    val LiveChannelBadgeWidth: Dp = 40.dp
    val LiveChannelBadgeHeight: Dp = 24.dp
    fun textHeldHeight(scaledBase: Dp, textLineHeight: Dp): Dp = maxOf(scaledBase, textLineHeight)
    fun textLineHeightDp(lineHeightSp: Float, fontScale: Float): Dp {
        val safeScale = if (fontScale.isFinite() && fontScale > 0f) fontScale else 1f
        return (lineHeightSp * safeScale).dp
    }
    @Composable fun rememberTextHeldHeight(scaledBase: Dp, style: TextStyle): Dp {
        val canvasWidthDp = LocalConfiguration.current.screenWidthDp
        val fontScale = LocalDensity.current.fontScale
        val lineHeightSp = lineHeightSpOf(style)
        return remember(canvasWidthDp, fontScale, scaledBase, style) { textHeldHeight(scaledBase, textLineHeightDp(lineHeightSp, fontScale)) }
    }
    fun liveCardStripHeight(nameLineHeight: Dp, epgLineHeight: Dp, verticalPadding: Dp): Dp = nameLineHeight + epgLineHeight + verticalPadding + verticalPadding
    @Composable fun rememberLiveCardStripHeight(): Dp {
        val fontScale = LocalDensity.current.fontScale
        val nameLineHeight = lineHeightSpOf(TvType.BodySecondary)
        val epgLineHeight = lineHeightSpOf(TvType.Aux)
        return remember(fontScale) { liveCardStripHeight(textLineHeightDp(nameLineHeight, fontScale), textLineHeightDp(epgLineHeight, fontScale), SpaceXs) }
    }
    private const val FALLBACK_LINE_RATIO = 1.4f
    private fun lineHeightSpOf(style: TextStyle): Float = if (style.lineHeight.isSp) style.lineHeight.value else style.fontSize.value * FALLBACK_LINE_RATIO
    val LocalTvScaled = staticCompositionLocalOf { TvDimens.Scaled(1f) }
    private const val TAG = "TvDimens"
    private const val CINEMA_ASPECT = 9f / 16f
    private const val ASPECT_TOLERANCE = 0.05f
    private val aspectWarned = AtomicBoolean(false)
    fun scaleOf(canvasWidthDp: Float, canvasHeightDp: Float = canvasWidthDp * CINEMA_ASPECT): Float {
        if (!canvasWidthDp.isFinite() || canvasWidthDp <= 0f) return 1f
        val widthDp = canvasWidthDp
        val heightDp = canvasHeightDp.coerceAtLeast(1f)
        val aspect = heightDp / widthDp
        if (abs(aspect - CINEMA_ASPECT) > ASPECT_TOLERANCE && aspectWarned.compareAndSet(false, true)) {
            Log.w(TAG, "TVSCALE non-16:9 canvas ${widthDp}dp x ${heightDp}dp (h/w=$aspect): " + "safe.v = 28 x s is calibrated for 16:9, vertical overscan will drift")
        }
        return widthDp / CanvasWidthDp.toFloat()
    }
    val RailWidth: Dp = 64.dp
    val RailGap: Dp = 16.dp
    val RailItemHeight: Dp = 64.dp
    val PosterWidthRailed: Dp = 140.dp
    val HeroMinHeight: Dp = 300.dp
    val CardTitleGap: Dp = 8.dp
    val RowTitleHeight: Dp = 32.dp
    val ControlHeight: Dp = 48.dp
    val ControlMinWidth: Dp = 120.dp
    const val HeroHeightNumerator: Float = 3f
    const val HeroHeightDenominator: Float = 5f
    const val HeroArtNumerator: Float = 19f
    const val HeroArtDenominator: Float = 45f
    val HeroArtMinHeight: Dp = 180.dp
    @Immutable class Scaled(val scale: Float) {
        val safeHorizontal: Dp = SafeHorizontal * scale
        val safeVertical: Dp = SafeVertical * scale
        val railWidth: Dp = RailWidth * scale
        val railGap: Dp = RailGap * scale
        val railItemHeight: Dp = RailItemHeight * scale
        val gridGutter: Dp = GridGutter * scale
        val railIconSize: Dp = RailIconSize * scale
        val buttonIconSize: Dp = ButtonIconSize * scale
        val liveNowDotSize: Dp = LiveNowDotSize * scale
        val previewIconGap: Dp = PreviewIconGap * scale
        val b1GridGutter: Dp = B1GridGutter * scale
        val b1CardGap: Dp = B1CardGap * scale
        val b1ListPadding: Dp = B1ListPadding * scale
        val b1PageMargin: Dp = B1PageMargin * scale
        val cardStrokeRest: Dp = CardStrokeRest * scale
        val focusStrokeB1: Dp = FocusStrokeB1 * scale
        val focusRingOffset: Dp = FocusRingOffset * scale
        val b2EpisodeRowHeight: Dp = B2EpisodeRowHeight * scale
        val liveNowLogoHeight: Dp = LiveNowLogoHeight * scale
        val settingPreviewRowHeight: Dp = SettingPreviewRowHeight * scale
        val settingPreviewIconSize: Dp = SettingPreviewIconSize * scale
        val heroTextInset: Dp = HeroTextInset * scale
        val heroTextBottomInset: Dp = HeroTextBottomInset * scale
        val heroTitleMetaGap: Dp = HeroTitleMetaGap * scale
        val heroActionsTopGap: Dp = HeroActionsTopGap * scale
        val detailIntroMaxWidth: Dp = DetailIntroMaxWidth * scale
        val detailEpisodeHeight: Dp = DetailEpisodeHeight * scale
        val detailEpisodeGap: Dp = DetailEpisodeGap * scale
        val playerProgressThumb: Dp = PlayerProgressThumb * scale
        val playerSettingsPanelWidth: Dp = PlayerSettingsPanelWidth * scale
        val playerLiveDotSize: Dp = PlayerLiveDotSize * scale
        val playerTopScrimHeight: Dp = PlayerTopScrimHeight * scale
        val playerBottomScrimHeight: Dp = PlayerBottomScrimHeight * scale
        val playerSeekBubbleGap: Dp = PlayerSeekBubbleGap * scale
        val epgChannelColumnWidth: Dp = EpgChannelColumnWidth * scale
        val consentCardMaxWidth: Dp = ConsentCardMaxWidth * scale
        val epgProgramTimeWidth: Dp = EpgProgramTimeWidth * scale
        val epgProgramRowHeight: Dp = EpgProgramRowHeight * scale
        val epgChannelCardHeight: Dp = EpgChannelCardHeight * scale
        val epgHeaderCardMinHeight: Dp = EpgHeaderCardMinHeight * scale
        val tvKeyboardKeyHeight: Dp = TvKeyboardKeyHeight * scale
        val tvKeyboardWidth: Dp = TvKeyboardWidth * scale
        val heroArtHeightToken: Dp = HeroArtHeight * scale
        val selectorRowHeight: Dp = SelectorRowHeight * scale
        val liveNowCardWidth: Dp = LiveNowCardWidth * scale
        val liveNowProgressHeight: Dp = LiveNowProgressHeight * scale
        val sectionGap: Dp = Section * scale
        val cardTitleGap: Dp = CardTitleGap * scale
        val rowTitleHeight: Dp = RowTitleHeight * scale
        val controlHeight: Dp = ControlHeight * scale
        val controlMinWidth: Dp = ControlMinWidth * scale
        val posterWidth: Dp = PosterWidthRailed * scale
        val posterHeight: Dp = posterWidth / PosterAspectRatio
        val focusRingWidth: Dp = FocusRingWidth * scale
        val safeHorizontalMin: Dp = SafeHorizontalMin * scale
        val landscapeWidth: Dp = LandscapeWidth4Col * scale
        val landscapeHeight: Dp = LandscapeHeight4Col * scale
        val liveProgressHeight: Dp = LiveProgressHeight * scale
        val liveRailWidth: Dp = LiveRailWidth * scale
        val liveRailGutter: Dp = LiveRailGutter * scale
        val liveGridGap: Dp = LiveGridGap * scale
        val liveContentWidth: Dp = LiveContentWidth * scale
        val channelColumnWidth: Dp = ChannelStripWidth * scale
        val channelRowHeight: Dp = ChannelStripHeight * scale
        val liveTabHeight: Dp = LiveTabHeight * scale
        val liveInfoBarHeight: Dp = LiveInfoBarHeight * scale
        val liveCategoryWidth: Dp = LiveCategoryWidth * scale
        val liveChannelListWidth: Dp = LiveChannelListWidth * scale
        val liveChannelRowHeight: Dp = LiveChannelRowHeight * scale
        val liveChannelBadgeWidth: Dp = LiveChannelBadgeWidth * scale
        val liveChannelBadgeHeight: Dp = LiveChannelBadgeHeight * scale
        val heroHeightFloor: Dp = HeroMinHeight * scale
        fun heroHeight(canvasHeight: Dp): Dp = maxOf(canvasHeight * HeroHeightNumerator / HeroHeightDenominator, heroHeightFloor)
        fun heroArtHeight(canvasHeight: Dp): Dp = maxOf(canvasHeight * HeroArtNumerator / HeroArtDenominator, HeroArtMinHeight * scale)
    }
    fun scaled(canvasWidthDp: Float, canvasHeightDp: Float = canvasWidthDp * CINEMA_ASPECT): Scaled = Scaled(scaleOf(canvasWidthDp, canvasHeightDp))
}
