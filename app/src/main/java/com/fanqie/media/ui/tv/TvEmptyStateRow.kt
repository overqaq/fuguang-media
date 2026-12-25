package com.fanqie.media.ui.tv
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.text.style.TextOverflow
import com.fanqie.media.ui.theme.*
private const val EMPTY_RETRY_LABEL = "重 试"
@Composable fun TvEmptyStateRow(
    dimens: TvDimens.Scaled,
    text: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    focused: Boolean = false,
    requester: FocusRequester? = null,
    onFocus: () -> Unit = {},) {
    Row(
        modifier = modifier.fillMaxWidth().height(dimens.controlHeight * 2f), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(dimens.gridGutter)) {
        Text(text = text, style = TvType.BodySecondary, color = TvPalette.OnSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Box(
            modifier = Modifier.height(dimens.controlHeight).width(dimens.controlHeight * 3f).tvFocusRing(focused).clip(TvShapes.Control)
                .background(TvPalette.Surface2).then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
                .onFocusChanged { state -> if (state.isFocused) onFocus() }.then(if (onRetry != null) Modifier.focusable() else Modifier)
                .then(if (onRetry != null) Modifier.clickable(onClick = onRetry) else Modifier),
            contentAlignment = Alignment.Center,
        ) { Text(text = EMPTY_RETRY_LABEL, style = TvType.Label, color = TvPalette.OnSurface) }
    }
}
