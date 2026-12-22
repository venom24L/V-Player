package com.vplayer.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.formatPlayTimeMs
import com.vplayer.core.designsystem.theme.VPlayerDurationTextStyle
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.player.engine.AppPreferences

/**
 * Nothing OS Settings BottomSheet containing:
 * 1. UI Layout Direction toggle (RTL default / LTR) — persists in DataStore and applies live.
 * 2. Play Time readout (Total = Music + Video, Music, Video) in tabular monospace.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    appPreferences: AppPreferences,
    onSelectLayoutDirection: (isRtl: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .testTag("settings_bottom_sheet"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(DsR.string.settings_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )

            DottedDivider()

            // 1. UI Layout Direction (First option)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(DsR.string.settings_direction_label),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = stringResource(DsR.string.settings_direction_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NothingPillTab(
                        label = stringResource(DsR.string.settings_direction_rtl),
                        isSelected = appPreferences.isRtl,
                        onClick = { onSelectLayoutDirection(true) },
                        modifier = Modifier.weight(1f),
                        testTag = "settings_direction_rtl",
                    )
                    NothingPillTab(
                        label = stringResource(DsR.string.settings_direction_ltr),
                        isSelected = !appPreferences.isRtl,
                        onClick = { onSelectLayoutDirection(false) },
                        modifier = Modifier.weight(1f),
                        testTag = "settings_direction_ltr",
                    )
                }
            }

            DottedDivider()

            // 2. Play Time stats (Total = Music + Video)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(DsR.string.settings_playtime_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = stringResource(DsR.string.settings_playtime_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PlayTimeStatRow(
                            label = stringResource(DsR.string.settings_playtime_total),
                            durationMs = appPreferences.totalPlayTimeMs,
                            isHighlighted = true,
                            testTag = "settings_playtime_total",
                        )
                        DottedDivider()
                        PlayTimeStatRow(
                            label = stringResource(DsR.string.settings_playtime_music),
                            durationMs = appPreferences.musicPlayTimeMs,
                            isHighlighted = false,
                            testTag = "settings_playtime_music",
                        )
                        PlayTimeStatRow(
                            label = stringResource(DsR.string.settings_playtime_video),
                            durationMs = appPreferences.videoPlayTimeMs,
                            isHighlighted = false,
                            testTag = "settings_playtime_video",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayTimeStatRow(
    label: String,
    durationMs: Long,
    isHighlighted: Boolean,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isHighlighted) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = formatPlayTimeMs(durationMs),
            style = VPlayerDurationTextStyle,
            color = if (isHighlighted) {
                VPlayerThemeExtras.colors.accentRed
            } else {
                MaterialTheme.colorScheme.onBackground
            },
            maxLines = 1,
        )
    }
}
