package com.fanqie.media.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.fanqie.media.ui.tv.TvRowGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * S-A5 phase two P0 token gate. Every assertion names the UI report (v1.2, SHA-256 `b2ad4ffa…`)
 * section/line it checks, so a failed test points at the token that drifted.
 */
class TvTokenTest {

    // The process-wide `TvDimens.scale` was retired in the normalization: every runtime size is now
    // derived from `TvDimens.scaled(width, height)` / `Scaled`, so tests need no reset hook.

    // ---- §5.1 colour palette + contrast (L237-L255) ----

    @Test
    fun paletteMatchesReportSection51() {
        assertEquals(argb(0xFF0B0B0C), TvPalette.Bg.toArgb())
        assertEquals(argb(0xFF101010), TvPalette.Surface1.toArgb())
        assertEquals(argb(0xFF151718), TvPalette.Surface2.toArgb())
        assertEquals(argb(0xFF1C2026), TvPalette.Surface3.toArgb())
        assertEquals(argb(0xFF303030), TvPalette.Placeholder.toArgb())
        assertEquals(argb(0xFFF1F4F8), TvPalette.OnSurface.toArgb())
        assertEquals(argb(0xFFAEB9C6), TvPalette.OnSurfaceVariant.toArgb())
        assertEquals(argb(0xFFE6B08C), TvPalette.Primary.toArgb())
        assertEquals(argb(0xFF2B160C), TvPalette.OnPrimary.toArgb())
        assertEquals(argb(0xFF3A2418), TvPalette.PrimaryContainer.toArgb())
        assertEquals(argb(0xFFF1F4F8), TvPalette.FocusRing.toArgb())
        assertEquals(argb(0xFFE6B08C), TvPalette.FocusRingAlt.toArgb())
        assertEquals(argb(0xFF2A333D), TvPalette.Divider.toArgb())
        assertEquals(argb(0xAA000000), TvPalette.ScrimHero.toArgb())
        assertEquals(argb(0x97000000), TvPalette.ScrimBar.toArgb())
        assertEquals(argb(0x74000000), TvPalette.ScrimCard.toArgb())
        assertEquals(argb(0xFFEF4444), TvPalette.Live.toArgb())
        assertEquals(argb(0xFF303030), TvPalette.Skeleton.toArgb())
        assertEquals(argb(0xFFE0A0A0), TvPalette.Danger.toArgb())
        assertEquals(argb(0xFF8FC7A8), TvPalette.Success.toArgb())
        assertEquals(argb(0xFFD9B26F), TvPalette.Warning.toArgb())
    }

    @Test
    fun focusRingContrastIsAtLeastThreeToOne() {
        // Report §5.1 L247: #F1F4F8 on card #1C2026 = 14.83:1.
        assertEquals(14.83, contrast(TvPalette.FocusRing, TvPalette.Surface3), 0.02)
        assertTrue("focus ring must stay >= 3:1", contrast(TvPalette.FocusRing, TvPalette.Surface3) >= 3.0)
        // §5.1 L248: warm alternative is also >= 3:1 (8.53:1 on card).
        assertTrue(contrast(TvPalette.FocusRingAlt, TvPalette.Surface3) >= 3.0)
        // §5.1 L242/L244: body + ember contrast numbers from the report.
        assertEquals(17.83, contrast(TvPalette.OnSurface, TvPalette.Bg), 0.02)
        assertEquals(10.26, contrast(TvPalette.Primary, TvPalette.Bg), 0.02)
        // §5.1 L247 hard gate: legacy Outline #3A4653 is 2.04:1 and must never be the focus ring.
        assertEquals(2.04, contrast(TvPalette.LegacyOutline, TvPalette.Bg), 0.02)
        assertTrue(contrast(TvPalette.LegacyOutline, TvPalette.Bg) < 3.0)
        assertNotEquals(TvPalette.LegacyOutline, TvPalette.FocusRing)
    }

    // ---- §5.2 type ladder (L265-L274) ----
    // vodwire 增补二（fontfix_ `a0462ff2…`）：TV 视距重定档——CardTitle/Body 18/26、
    // BodySecondary/Label 16/22、Aux 14/20、Badge 13/18；大标题三档不动。九档逐档钉死。

    @Test
    fun typeLadderMatchesReportSection52() {
        assertEquals(36, TvType.Display.fontSize.value.roundToInt())
        assertEquals(44, TvType.Display.lineHeight.value.roundToInt())
        assertEquals(32, TvType.PageTitle.fontSize.value.roundToInt())
        assertEquals(40, TvType.PageTitle.lineHeight.value.roundToInt())
        assertEquals(24, TvType.SectionTitle.fontSize.value.roundToInt())
        assertEquals(32, TvType.SectionTitle.lineHeight.value.roundToInt())
        assertEquals(18, TvType.CardTitle.fontSize.value.roundToInt())
        assertEquals(26, TvType.CardTitle.lineHeight.value.roundToInt())
        assertEquals(18, TvType.Body.fontSize.value.roundToInt())
        assertEquals(26, TvType.Body.lineHeight.value.roundToInt())
        assertEquals(16, TvType.BodySecondary.fontSize.value.roundToInt())
        assertEquals(22, TvType.BodySecondary.lineHeight.value.roundToInt())
        assertEquals(16, TvType.Label.fontSize.value.roundToInt())
        assertEquals(22, TvType.Label.lineHeight.value.roundToInt())
        assertEquals(14, TvType.Aux.fontSize.value.roundToInt())
        assertEquals(20, TvType.Aux.lineHeight.value.roundToInt())
        assertEquals(13, TvType.Badge.fontSize.value.roundToInt())
        assertEquals(18, TvType.Badge.lineHeight.value.roundToInt())
        assertEquals(FontFamily.SansSerif, TvType.Font)
    }

    @Test
    fun typeLadderRespectsElevenSpFloorAndChineseLineHeight() {
        val sizes = listOf(
            TvType.Display, TvType.PageTitle, TvType.SectionTitle, TvType.CardTitle, TvType.Body,
            TvType.BodySecondary, TvType.Label, TvType.Aux, TvType.Badge,
        ).map { it.fontSize.value }
        // vodwire 增补二：11sp 档在 TV 面退役，绝对下限 = 13sp（Badge 即下限本身）。
        assertEquals(
            "13sp is the absolute floor (vodwire fontfix a0462ff2)",
            TvSizeTokens.TV_MIN_FONT_SP.toFloat(),
            sizes.min(),
            0f,
        )
        // Running text needs 1.4–1.5x line height for Chinese. vodwire 增补二（`a0462ff2…`）
        // 表格钉死的新初值里 BodySecondary/Label = 16/22（1.375x）、Badge = 13/18（1.385x）：
        // 增补二把旧 14/20（1.43x）的轨标签档改为 16/22，行高比按增补二表格为准（主人看图微调
        // 初值）；正文两档（CardTitle/Body 18/26 = 1.44x）仍守 1.4 中文下限。
        listOf(TvType.CardTitle, TvType.Body)
            .forEach { style ->
                val ratio = style.lineHeight.value / style.fontSize.value
                assertTrue(
                    "line-height ratio ${ratio}x for ${style.fontSize} is below the 1.4 Chinese floor",
                    ratio >= 1.4f,
                )
            }
        // 13sp is only allowed for badges: every body/aux token is larger.
        assertTrue(TvType.Aux.fontSize.value >= 14f)
        assertTrue(TvType.Body.fontSize.value >= 18f)
    }

    // ---- §5.3 spacing / safe area, §5.4 geometry (L283-L304) ----

    @Test
    fun spacingSafeAreaAndCardGeometryMatchReport() {
        assertEquals(4.dp, TvDimens.SpaceXs)
        assertEquals(8.dp, TvDimens.SpaceS)
        assertEquals(12.dp, TvDimens.SpaceM)
        assertEquals(16.dp, TvDimens.SpaceL)
        assertEquals(24.dp, TvDimens.SpaceXl)
        assertEquals(32.dp, TvDimens.SpaceXxl)
        assertEquals(48.dp, TvDimens.SpaceXxxl)
        assertEquals(24.dp, TvDimens.Section)
        assertEquals(16.dp, TvDimens.GridGutter)
        assertEquals(58.dp, TvDimens.SafeHorizontal)
        assertEquals(28.dp, TvDimens.SafeVertical)
        assertEquals(48.dp, TvDimens.SafeHorizontalMin)

        assertEquals(960, TvDimens.CanvasWidthDp)
        assertEquals(540, TvDimens.CanvasHeightDp)
        assertEquals(0.76f, TvDimens.PosterAspectRatio, 0f)
        assertEquals(16f / 9f, TvDimens.LandscapeAspectRatio, 0.0001f)
        assertEquals(5, TvDimens.PosterColumns)
        assertEquals(4, TvDimens.LandscapeColumns)
        assertEquals(156.dp, TvDimens.PosterWidth5Col)
        assertEquals(205.dp, TvDimens.PosterHeight5Col)
        assertEquals(199.dp, TvDimens.PosterWidth4Col)
        assertEquals(262.dp, TvDimens.PosterHeight4Col)
        // Plan review 2026-12-09: the live landscape card is the with-rail caliber 179×101 × s
        // (s = 1 here); the no-rail 199×112 was the report's §5.4 L300 figure and is retired.
        assertEquals(179.dp, TvDimens.LandscapeWidth4Col)
        assertEquals(101.dp, TvDimens.LandscapeHeight4Col)
        assertEquals(130.dp, TvDimens.ChannelStripWidth)
        assertEquals(54.dp, TvDimens.ChannelStripHeight)
        assertEquals(16.dp, TvDimens.RowGap)
        assertEquals(324.dp, TvDimens.HeroHeight)
    }

    @Test
    fun cardBoxesFollowTheReportFormula() {
        // §5.4 L298: (960 - 58x2 - 16x4) / 5 = 156; 156 / 0.76 = 205.
        val poster5 = (960 - 58 * 2 - 16 * 4) / 5
        assertEquals(156, poster5)
        assertEquals(205, (poster5 / TvDimens.PosterAspectRatio).roundToInt())
        // §5.4 L299: (960 - 58x2 - 16x3) / 4 = 199; 199 / 0.76 = 262.
        val poster4 = (960 - 58 * 2 - 16 * 3) / 4
        assertEquals(199, poster4)
        assertEquals(262, (poster4 / TvDimens.PosterAspectRatio).roundToInt())
        // §5.4 L300 no-rail figure: 199 / (16/9) = 112. Kept only to document the old caliber.
        assertEquals(112, (poster4 / TvDimens.LandscapeAspectRatio).roundToInt())
        // With-rail live caliber (plan review 2026-12-09): 960 − 58×2 − 64 rail − 16 rail gutter
        // = 764; (764 − 16×3) / 4 = 179; 179 × 9/16 = 100.7 → 101.
        val liveWithRail = (960 - 58 * 2 - 64 - 16 - 16 * 3) / 4
        assertEquals(179, liveWithRail)
        assertEquals(179, TvDimens.LandscapeWidth4Col.value.roundToInt())
        assertEquals(101, (liveWithRail / TvDimens.LandscapeAspectRatio).roundToInt())
        assertEquals(101, TvDimens.LandscapeHeight4Col.value.roundToInt())

        // The runtime helper must produce the same 156x205 box from the same tokens.
        val row = TvRowGeometry.of(
            availableWidth = (TvDimens.CanvasWidthDp - TvDimens.SafeHorizontal.value.toInt() * 2).dp,
            cardSpacing = TvDimens.GridGutter,
            cards = TvDimens.PosterColumns,
            posterAspectRatio = TvDimens.PosterAspectRatio,
        )
        assertEquals(156f, row.cardWidth.value, 0.01f)
        assertEquals(205.26f, row.cardHeight.value, 0.05f)
    }

    // ---- §5.5 radii / focus (L314-L322) ----

    @Test
    fun shapesAndFocusDimensionsMatchReport() {
        assertEquals(12.dp, TvShapes.CardRadius)
        assertEquals(8.dp, TvShapes.ControlRadius)
        assertEquals(28.dp, TvShapes.PanelRadius)
        assertEquals(2.dp, TvDimens.FocusRingWidth)
        assertEquals(1.0f, TvDimens.FocusScale, 0f)
        assertEquals(0f, TvDimens.FocusGlow, 0f)
        assertEquals(0.30f, TvDimens.FocusDim, 0f)
        assertEquals(0.dp, TvDimens.FocusInset)
        assertEquals(0.dp, TvDimens.ShadowElevation)
    }

    // ---- §5.7 timers (L355-L360) ----

    @Test
    fun timersAreSingleListedAndOutOfTheMotionTiers() {
        assertEquals(5_000L, TvTimers.CONTROL_BAR_HIDE_MS)
        assertEquals(3_000L, TvTimers.LONG_PRESS_COOLDOWN_MS)
        assertEquals(300L, TvTimers.SEEK_DEBOUNCE_MS)
        assertEquals(800L, TvTimers.BACKGROUND_CROSSFADE_MS)
        assertEquals(8_000L, TvTimers.HERO_AUTOPLAY_MS)
        assertEquals(10_000L, TvTimers.SEEK_STEP_MS)
    }

    // ---- §5.6 motion gate: three slots filled from DesignTokens (流畅B merged into main) ----
    // ui_polish_20261221：焦点反馈收紧到 100ms（SHORT 档），FOCUS_SCALE/OVERLAY 仍走
    // MEDIUM_MS / LONG_MS；三项都来自 DesignTokens.Motion，不另造时长。

    @Test
    fun motionTokensAreFilledFromDesignTokens() {
        assertEquals(DesignTokens.Motion.MEDIUM_MS, TvMotionTokens.FOCUS_SCALE_DURATION_MS)
        assertEquals(DesignTokens.Motion.SHORT_MS, TvMotionTokens.FOCUS_BORDER_DURATION_MS)
        assertEquals(DesignTokens.Motion.LONG_MS, TvMotionTokens.FOCUS_OVERLAY_DURATION_MS)
        assertTrue(TvMotionTokens.isReady)
    }

    // ---- helpers ----

    private fun argb(value: Long): Int = value.toInt()

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(color: Color): Double {
        val argb = color.toArgb()
        fun channel(shift: Int): Double {
            val srgb = ((argb shr shift) and 0xFF) / 255.0
            return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
