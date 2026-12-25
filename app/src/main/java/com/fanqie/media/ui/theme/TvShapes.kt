package com.fanqie.media.ui.theme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.*
object TvShapes {
    val CardRadius: Dp = 12.dp
    val ControlRadius: Dp = 8.dp
    val PanelRadius: Dp = 28.dp
    val Card: Shape = RoundedCornerShape(CardRadius)
    val Control: Shape = RoundedCornerShape(ControlRadius)
    val Panel: Shape = RoundedCornerShape(PanelRadius)
    val Pill: Shape = RoundedCornerShape(50)
    val FocusRing: Shape = Card
    val PosterRadiusB1: Dp = 8.dp
    fun poster(scale: Float): Shape = RoundedCornerShape(PosterRadiusB1 * scale)
}
