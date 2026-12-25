package com.fanqie.media.ui.phone
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import com.fanqie.media.R
import com.fanqie.media.ui.theme.FanqieColors
@Composable fun ConsentDialog(onAgree: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
        containerColor = FanqieColors.SurfaceContainer,
        titleContentColor = FanqieColors.OnSurface,
        textContentColor = FanqieColors.OnSurfaceVariant,
        title = { Text(text = stringResource(R.string.agreement_dialog_title), style = MaterialTheme.typography.titleLarge) },
        text = { Text(text = stringResource(R.string.agreement_dialog_body), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onAgree) {
                Text(text = stringResource(R.string.agreement_agree), style = MaterialTheme.typography.labelLarge, color = FanqieColors.Primary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline) {
                Text(text = stringResource(R.string.agreement_decline), style = MaterialTheme.typography.labelLarge, color = FanqieColors.OnSurfaceVariant)
            }
        },)
}
