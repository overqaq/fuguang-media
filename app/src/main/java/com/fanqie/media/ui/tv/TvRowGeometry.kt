package com.fanqie.media.ui.tv
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
@Immutable data class TvRowGeometry(val cardWidth: Dp, val cardHeight: Dp, val cardSpacing: Dp) {
    companion object {
        private const val MIN_CARDS = 1
        fun of(availableWidth: Dp, cardSpacing: Dp, cards: Int, posterAspectRatio: Float): TvRowGeometry {
            val count = cards.coerceAtLeast(MIN_CARDS)
            val totalSpacing = cardSpacing * (count - 1)
            val width = (availableWidth - totalSpacing) / count.toFloat()
            val safeAspect = if (posterAspectRatio > 0f) posterAspectRatio else 1f
            return TvRowGeometry(cardWidth = width, cardHeight = width / safeAspect, cardSpacing = cardSpacing)
        }
    }
}
