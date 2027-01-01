package com.vplayer.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

/**
 * One-time calm explanation dialog shown after notification permission is handled,
 * asking the user whether to exempt V-Player from battery optimization.
 * Both actions dismiss the prompt permanently so user refusal is always respected.
 */
@Composable
fun BackgroundPlaybackDialog(
    onAllowExemption: () -> Unit,
    onDismiss: () -> Unit,
) {
    val accentColor = MaterialTheme.colorScheme.primary
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 0.dp,
        modifier = Modifier.testTag("battery_opt_dialog"),
        icon = {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.30f)),
                modifier = Modifier.size(48.dp),
            ) {
                Box(
                    modifier = Modifier.background(
                        Brush.linearGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.16f),
                                MaterialTheme.colorScheme.background,
                            ),
                        ),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Battery),
                        contentDescription = null,
                        tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        },
        title = {
            Text(
                text = stringResource(DsR.string.battery_opt_dialog_title),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Text(
                text = stringResource(DsR.string.battery_opt_dialog_message),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("battery_opt_later_button"),
            ) {
                Text(
                    text = stringResource(DsR.string.battery_opt_dialog_later),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onAllowExemption,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("battery_opt_allow_button"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.battery_opt_dialog_allow),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        },
    )
}
