package com.fanqie.media.ui.theme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.sp
object TvType {
    val Font: FontFamily = FontFamily.SansSerif
    val Display: TextStyle = style(36, 44, FontWeight.Normal, letterSpacingSp = -0.25)
    val PageTitle: TextStyle = style(32, 40, FontWeight.Normal, letterSpacingSp = -0.25)
    val SectionTitle: TextStyle = style(24, 32, FontWeight.Normal, letterSpacingSp = -0.15)
    val CardTitle: TextStyle = style(18, 26, FontWeight.Medium)
    val Body: TextStyle = style(18, 26, FontWeight.Normal)
    val BodySecondary: TextStyle = style(16, 22, FontWeight.Normal)
    val Label: TextStyle = style(16, 22, FontWeight.Medium)
    val Aux: TextStyle = style(14, 20, FontWeight.Medium)
    val Badge: TextStyle = style(13, 18, FontWeight.Medium)
    val Hint: TextStyle = style(16, 30, FontWeight.Normal)
    private fun style(sizeSp: Int, lineHeightSp: Int, weight: FontWeight, letterSpacingSp: Double = 0.0): TextStyle = TextStyle(fontFamily = Font, fontWeight = weight, fontSize = sizeSp.sp, lineHeight = lineHeightSp.sp, letterSpacing = letterSpacingSp.sp)
}
val TvTypography = Typography(
    displaySmall = TvType.Display, headlineLarge = TvType.PageTitle, headlineMedium = TvType.SectionTitle, headlineSmall = TvType.SectionTitle,
    titleLarge = TvType.SectionTitle, titleMedium = TvType.CardTitle, titleSmall = TvType.CardTitle, bodyLarge = TvType.Body,
    bodyMedium = TvType.BodySecondary, bodySmall = TvType.Aux, labelLarge = TvType.Label, labelMedium = TvType.Aux, labelSmall = TvType.Badge)
@Composable fun TvTypeFloor(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = MaterialTheme.colorScheme, typography = TvTypography, shapes = MaterialTheme.shapes, content = content)
}
