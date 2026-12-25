package com.fanqie.media.ui.theme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
object FanqieColors {
    val Ink = Color(0xFF080A0F)
    val Surface = Color(0xFF0F131C)
    val SurfaceLow = Color(0xFF121722)
    val SurfaceContainer = Color(0xFF171D2A)
    val SurfaceHigh = Color(0xFF202838)
    val Player = Color(0xFF05070B)
    val OnSurface = Color(0xFFF4F6FA)
    val OnSurfaceVariant = Color(0xFF9EAAC0)
    val Primary = Color(0xFFF2B880)
    val OnPrimary = Color(0xFF1E1106)
    val PrimaryContainer = Color(0xFF3A2416)
    val OnPrimaryContainer = Color(0xFFFCE2C8)
    val Outline = Color(0xFF364254)
    val OutlineVariant = Color(0xFF252E3C)
    val Success = Color(0xFF7FD1A6)
    val Warning = Color(0xFFE5B96D)
    val Danger = Color(0xFFE88D8D)
    val OnMedia = Color(0xFFFFFFFF)
    val OnMediaMuted = Color(0xFFD6DEE7)
    val MediaScrim = Color(0xE0000000)
    val ReaderPageDim = Color(0xFF10131A)
    val ReaderOverlayMuted = Color(0x8CFFFFFF)
    val ReaderOverlaySecondary = Color(0xB3FFFFFF)
    val ReaderOverlayHint = Color(0x99FFFFFF)
    val ToggleOffRing = Color(0xFF7A8896)
    val CinemaGlass = Color(0xDB121722)
    val CinemaGlassBorder = Color(0x1EFFFFFF)
    val CinemaAmbientGlow = Color(0x2BF2B880)
    val CinemaDeepBg = Color(0xFF06080D)
    val LyricActive = Color(0xFFF7D5B0)
    val LyricNear = Color(0x9EF4F6FA)
    val LyricFar = Color(0x4DF4F6FA)
    val VinylDisc = Color(0xFF0E1118)
    val VinylGroove = Color(0x22FFFFFF)
    val HeartActive = Color(0xFFF07178)
    val PlayerGlass = Color(0xCC0D1119)
    val PlayerGlassStrong = Color(0xE80D1119)
    val PlayerTrackBg = Color(0x38FFFFFF)
    val PlayerTrackBuffered = Color(0x70FFFFFF)
    val PlayerBadgeBg = Color(0x33F2B880)
    val PlayerScrimTop = Color(0xCC000000)
    val PlayerScrimBottom = Color(0xDB000000)
    val PlayerHudBg = Color(0xD90A0D14)
}
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp
}
object PhonePosterMetrics {
    const val LARGE_FONT_SCALE: Float = 1.5f
    const val LARGE_FONT_WIDTH_FACTOR: Float = 4f / 3f
    fun posterCardWidth(screenWidthDp: Int, fontScale: Float): Dp {
        val spec = TvSizeTokens.Phone
        val columns = spec.gridColumns
        val gutterTotal = (Space.l * 2f) + Space.m * (columns - 1)
        val base = ((screenWidthDp.dp - gutterTotal) / columns).coerceAtLeast(Space.xxxl)
        return if (fontScale >= LARGE_FONT_SCALE) base * LARGE_FONT_WIDTH_FACTOR else base
    }
}
private val UiFont = FontFamily.SansSerif
val FanqieTypography = Typography(
    headlineMedium = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 40.sp, letterSpacing = (-0.25).sp),
    headlineSmall = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 24.sp),
    titleSmall = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum"),
    labelLarge = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum"),
    labelSmall = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum"),)
val FanqieShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp))
object FanqieText {
    val SectionTitle = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp)
    val DetailTitle = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 36.sp)
    val DetailFact = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val DetailCredits = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 23.sp)
    val DetailBody = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 22.sp)
    val SectionCount = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val PlayerTitle = TextStyle(fontFamily = UiFont, fontWeight = FontWeight.Medium, fontSize = 18.sp, lineHeight = 24.sp)
}
private val FanqieDarkScheme = darkColorScheme(
    primary = FanqieColors.Primary, onPrimary = FanqieColors.OnPrimary, primaryContainer = FanqieColors.PrimaryContainer,
    onPrimaryContainer = FanqieColors.OnPrimaryContainer, background = FanqieColors.Ink, onBackground = FanqieColors.OnSurface,
    surface = FanqieColors.Surface, onSurface = FanqieColors.OnSurface, surfaceVariant = FanqieColors.SurfaceContainer,
    onSurfaceVariant = FanqieColors.OnSurfaceVariant, outline = FanqieColors.Outline, outlineVariant = FanqieColors.OutlineVariant,
    error = FanqieColors.Danger, onError = Color(0xFF3B0A0A), scrim = Color(0xFF000000))
@Composable fun FanqieTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = FanqieDarkScheme, typography = FanqieTypography, shapes = FanqieShapes) {
        CompositionLocalProvider(LocalContentColor provides FanqieColors.OnSurface, content = content)
    }
}
