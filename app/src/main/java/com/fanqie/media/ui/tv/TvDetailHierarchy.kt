package com.fanqie.media.ui.tv
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import com.fanqie.media.ui.theme.*
object TvDetailHierarchy {
    val titleStyle: TextStyle = TvType.PageTitle
    val metaStyle: TextStyle = TvType.BodySecondary
    val introStyle: TextStyle = TvType.Body
    val titleColor: Color = TvPalette.OnSurface
    val metaColor: Color = TvPalette.OnSurfaceVariant
    val introColor: Color = TvPalette.OnSurface
    val primaryFill: Color = TvPalette.Primary
    val primaryText: Color = TvPalette.OnPrimary
    val secondaryFill: Color = TvPalette.Surface3
    val secondaryText: Color = TvPalette.OnSurface
    val secondaryOutlineColor: Color = TvPalette.Divider
    val secondaryOutlineWidth: androidx.compose.ui.unit.Dp = TvDimens.FocusRingWidth
}
