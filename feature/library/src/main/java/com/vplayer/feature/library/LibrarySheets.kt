package com.vplayer.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.data.model.SortDirection
import com.vplayer.core.data.model.TrackSortBy
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

/**
 * Nothing OS Sort BottomSheet supporting NAME, DATE_ADDED, DURATION, and SIZE + direction.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SortOptionsBottomSheet(
    currentSort: TrackSortOption,
    onSelectSort: (TrackSortOption) -> Unit,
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
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(DsR.string.sort_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )

            DottedDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NothingPillTab(
                    label = stringResource(DsR.string.sort_by_name),
                    isSelected = currentSort.sortBy == TrackSortBy.NAME,
                    onClick = { onSelectSort(currentSort.copy(sortBy = TrackSortBy.NAME)) },
                    testTag = "sort_name",
                )
                NothingPillTab(
                    label = stringResource(DsR.string.sort_by_date),
                    isSelected = currentSort.sortBy == TrackSortBy.DATE_ADDED,
                    onClick = { onSelectSort(currentSort.copy(sortBy = TrackSortBy.DATE_ADDED)) },
                    testTag = "sort_date",
                )
                NothingPillTab(
                    label = stringResource(DsR.string.sort_by_duration),
                    isSelected = currentSort.sortBy == TrackSortBy.DURATION,
                    onClick = { onSelectSort(currentSort.copy(sortBy = TrackSortBy.DURATION)) },
                    testTag = "sort_duration",
                )
                NothingPillTab(
                    label = stringResource(DsR.string.sort_by_size),
                    isSelected = currentSort.sortBy == TrackSortBy.SIZE,
                    onClick = { onSelectSort(currentSort.copy(sortBy = TrackSortBy.SIZE)) },
                    testTag = "sort_size",
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NothingPillTab(
                    label = stringResource(DsR.string.sort_dir_asc),
                    isSelected = currentSort.direction == SortDirection.ASC,
                    activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                    onClick = { onSelectSort(currentSort.copy(direction = SortDirection.ASC)) },
                    testTag = "sort_asc",
                )
                NothingPillTab(
                    label = stringResource(DsR.string.sort_dir_desc),
                    isSelected = currentSort.direction == SortDirection.DESC,
                    activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                    onClick = { onSelectSort(currentSort.copy(direction = SortDirection.DESC)) },
                    testTag = "sort_desc",
                )
            }
        }
    }
}

/**
 * Context menu BottomSheet opened via long-press on any track row (single or multi-select).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionsBottomSheet(
    tracks: List<MediaTrack>,
    onAddToPlaylist: () -> Unit,
    onShare: () -> Unit,
    onShowInfo: () -> Unit,
    onSetRingtone: () -> Unit,
    onHide: () -> Unit = {},
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit = {},
    onRemoveFromPlaylist: (() -> Unit)? = null,
) {
    if (tracks.isEmpty()) return
    val isSingle = tracks.size == 1
    val singleTrack = tracks.first()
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
                .padding(bottom = 28.dp),
        ) {
            if (isSingle) {
                Text(
                    text = singleTrack.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = singleTrack.artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    text = stringResource(DsR.string.lib_selected_count_fmt, tracks.size),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            DottedDivider()
            Spacer(modifier = Modifier.height(6.dp))

            SheetActionItem(
                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                label = stringResource(DsR.string.action_play_next),
                tint = MaterialTheme.colorScheme.primary,
                onClick = {
                    onDismiss()
                    onPlayNext()
                },
                testTag = "action_play_next",
            )
            SheetActionItem(
                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                label = stringResource(DsR.string.action_add_playlist),
                onClick = {
                    onDismiss()
                    onAddToPlaylist()
                },
                testTag = "action_add_playlist",
            )
            if (onRemoveFromPlaylist != null) {
                SheetActionItem(
                    icon = Icons.Rounded.RemoveCircleOutline,
                    label = stringResource(DsR.string.action_remove_from_playlist),
                    onClick = {
                        onDismiss()
                        onRemoveFromPlaylist()
                    },
                    testTag = "action_remove_from_playlist",
                )
            }
            SheetActionItem(
                icon = Icons.Rounded.Share,
                label = stringResource(DsR.string.action_share),
                onClick = {
                    onDismiss()
                    onShare()
                },
                testTag = "action_share",
            )
            if (isSingle) {
                SheetActionItem(
                    icon = Icons.Rounded.Info,
                    label = stringResource(DsR.string.action_file_info),
                    onClick = {
                        onDismiss()
                        onShowInfo()
                    },
                    testTag = "action_info",
                )
                SheetActionItem(
                    icon = Icons.Rounded.NotificationsActive,
                    label = stringResource(DsR.string.action_set_ringtone),
                    onClick = {
                        onDismiss()
                        onSetRingtone()
                    },
                    testTag = "action_ringtone",
                )
            }
            SheetActionItem(
                icon = Icons.Rounded.VisibilityOff,
                label = stringResource(DsR.string.action_hide),
                onClick = {
                    onDismiss()
                    onHide()
                },
                testTag = "action_hide",
            )
            DottedDivider(modifier = Modifier.padding(vertical = 6.dp))
            val allTrashSupported = tracks.all {
                LibraryMediaActions.checkTrashSupport(it) == TrashSupport.SUPPORTED
            }
            val deleteLabelRes = if (allTrashSupported) {
                DsR.string.action_move_to_trash
            } else {
                DsR.string.action_delete_device
            }
            SheetActionItem(
                icon = Icons.Rounded.DeleteOutline,
                label = stringResource(deleteLabelRes),
                tint = MaterialTheme.colorScheme.primary,
                onClick = {
                    onDismiss()
                    onDelete()
                },
                testTag = "action_delete",
            )
        }
    }
}

@Composable
private fun SheetActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = tint,
        )
    }
}

@Composable
fun TrackInfoDialog(
    track: MediaTrack,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(DsR.string.info_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoRow(stringResource(DsR.string.info_field_title), track.title)
                InfoRow(stringResource(DsR.string.info_field_artist), track.artist)
                if (track.album.isNotBlank()) {
                    InfoRow(stringResource(DsR.string.info_field_album), track.album)
                }
                InfoRow(stringResource(DsR.string.info_field_folder), track.folderName)
                InfoRow(stringResource(DsR.string.info_field_path), track.folderPath, monospace = true)
                InfoRow(
                    stringResource(DsR.string.info_field_duration),
                    formatDurationMs(track.durationMs),
                    monospace = true,
                )
                InfoRow(
                    stringResource(DsR.string.info_field_size),
                    LibraryMediaActions.formatFileSize(context, track.sizeBytes),
                    monospace = true,
                )
                if (track.mimeType.isNotBlank()) {
                    InfoRow(stringResource(DsR.string.info_field_format), track.mimeType, monospace = true)
                }
                InfoRow(
                    stringResource(DsR.string.info_field_play_count),
                    track.playCount.toString(),
                    monospace = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_close),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        },
    )
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = if (monospace) VPlayerThemeExtras.textStyles.monoDetail else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun PlaylistPickerDialog(
    playlists: List<Playlist>,
    onSelectPlaylist: (Playlist) -> Unit,
    onCreatePlaylistClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(DsR.string.playlist_picker_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playlists.isEmpty()) {
                    Text(
                        text = stringResource(DsR.string.playlist_picker_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    playlists.forEach { playlist ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectPlaylist(playlist)
                                    onDismiss()
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = playlist.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                )
                                Text(
                                    text = "${playlist.trackCount}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onCreatePlaylistClick()
                },
            ) {
                Text(
                    text = stringResource(DsR.string.playlist_picker_new),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        },
    )
}

@Composable
fun CreatePlaylistDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(DsR.string.playlist_create_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text(stringResource(DsR.string.playlist_create_hint)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("create_playlist_input"),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onConfirm(name.trim())
                    onDismiss()
                },
            ) {
                Text(
                    text = stringResource(DsR.string.ui_save),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        },
    )
}
