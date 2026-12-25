package com.fanqie.media.ui.tv
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*
import com.fanqie.media.ui.theme.*
object TvFocusColors {
    val Ring = TvPalette.FocusRing
    val RingInner = TvPalette.Bg
}
val TvFocusRingWidth = TvDimens.FocusRingWidth
val TvFocusRingShape: Shape = TvShapes.FocusRing
private fun ContentDrawScope.drawFocusOutline(width: Dp, color: Color, shape: Shape) {
    if (width <= 0.dp) return
    val strokePx = width.toPx()
    val extra = TvDimens.FocusRingOffset.toPx() + strokePx / 2f
    val outline = shape.createOutline(Size(size.width + extra * 2f, size.height + extra * 2f), layoutDirection, this)
    translate(-extra, -extra) { drawOutline(outline, color, style = Stroke(strokePx)) }
}
@Composable fun Modifier.tvFocusRing(focused: Boolean, width: Dp = TvFocusRingWidth, shape: Shape = TvFocusRingShape): Modifier {
    val borderMs = TvMotionTokens.FOCUS_BORDER_DURATION_MS ?: 0
    val scaleMs = TvMotionTokens.FOCUS_SCALE_DURATION_MS ?: 0
    val targetW = if (focused) TvFocusRingWidth else 0.dp
    val targetC = if (focused) TvFocusColors.Ring else Color.Transparent
    val targetS = if (focused) TvDimens.FocusScale else 1f
    if (borderMs == 0 && scaleMs == 0) {
        if (!focused) return this
        val scaled = if (targetS != 1f) graphicsLayer { scaleX = targetS; scaleY = targetS } else this
        return scaled.drawWithContent { drawContent(); drawFocusOutline(targetW, targetC, shape) }
    }
    val wState = animateDpAsState(targetW, tween(borderMs), label = "tvFocusBorderWidth")
    val cState = animateColorAsState(targetC, tween(borderMs), label = "tvFocusBorderColor")
    val sState = animateFloatAsState(targetS, tween(scaleMs), label = "tvFocusScale")
    return graphicsLayer { val s = sState.value; scaleX = s; scaleY = s }.drawWithContent { drawContent(); drawFocusOutline(wState.value, cState.value, shape) }
}
object TvFocusTriple {
    fun focusBaseColor(focused: Boolean, restBase: Color): Color = if (focused) TvPalette.FocusInverseBg else restBase
    fun focusTextColor(focused: Boolean, restText: Color): Color = if (focused) TvPalette.FocusInverseOn else restText
    fun focusStrokeColor(focused: Boolean): Color = if (focused) TvPalette.FocusStrokeWhite else TvPalette.CardStrokeRest
}
@Composable fun Modifier.tvFocusBase(focused: Boolean, restBase: Color, shape: Shape = TvShapes.Card): Modifier {
    val borderMs = TvMotionTokens.FOCUS_BORDER_DURATION_MS ?: 0
    val target = TvFocusTriple.focusBaseColor(focused, restBase)
    if (borderMs == 0) return background(target, shape)
    val cState = animateColorAsState(target, tween(borderMs), label = "tvFocusBaseColor")
    return drawWithContent { drawOutline(shape.createOutline(size, layoutDirection, this), cState.value); drawContent() }
}
@Composable fun Modifier.tvFocusStroke(focused: Boolean, width: Dp, shape: Shape = TvShapes.FocusRing): Modifier {
    val borderMs = TvMotionTokens.FOCUS_BORDER_DURATION_MS ?: 0
    val targetW = if (focused) width else 0.dp
    val targetC = TvFocusTriple.focusStrokeColor(focused)
    if (borderMs == 0) {
        if (!focused || targetW <= 0.dp) return this
        return drawWithContent { drawContent(); drawFocusOutline(targetW, targetC, shape) }
    }
    val wState = animateDpAsState(targetW, tween(borderMs), label = "tvFocusStrokeWidth")
    val cState = animateColorAsState(targetC, tween(borderMs), label = "tvFocusStrokeColor")
    return drawWithContent { drawContent(); drawFocusOutline(wState.value, cState.value, shape) }
}
@Stable class TvFocusState(rowSizes: List<Int>) {
    private val sizes: List<Int> = rowSizes.toList()
    private val lastIndexPerRow: MutableList<Int> = MutableList(this.sizes.size) { 0 }
    var focusedRow by mutableStateOf(0); private set
    var focusedIndex by mutableStateOf(0); private set
    val rowCount: Int get() = sizes.size
    fun rowSize(row: Int): Int = sizes.getOrNull(row) ?: 0
    fun moveHorizontal(delta: Int): Boolean {
        val size = rowSize(focusedRow)
        if (size <= 0) return false
        val next = (focusedIndex + delta).coerceIn(0, size - 1)
        if (next == focusedIndex) return false
        focusedIndex = next
        lastIndexPerRow[focusedRow] = next
        return true
    }
    fun moveVertical(delta: Int): Boolean {
        if (sizes.isEmpty()) return false
        val nextRow = (focusedRow + delta).coerceIn(0, sizes.lastIndex)
        if (nextRow == focusedRow) return false
        focusedRow = nextRow
        val size = rowSize(nextRow)
        focusedIndex = if (size <= 0) 0 else lastIndexPerRow[nextRow].coerceIn(0, size - 1)
        return true
    }
    fun focusItem(row: Int, index: Int) {
        if (sizes.isEmpty()) return
        val safeRow = row.coerceIn(0, sizes.lastIndex)
        val size = rowSize(safeRow)
        focusedRow = safeRow
        focusedIndex = if (size <= 0) 0 else index.coerceIn(0, size - 1)
        lastIndexPerRow[safeRow] = focusedIndex
    }
}
@Composable fun rememberTvFocusState(rowSizes: List<Int>): TvFocusState = remember(rowSizes) { TvFocusState(rowSizes) }
