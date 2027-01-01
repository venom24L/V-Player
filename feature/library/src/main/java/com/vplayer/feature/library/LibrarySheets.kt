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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.data.model.SortDirection
import com.vplayer.core.data.model.TrackSortBy
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily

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
        shape = MaterialTheme.shapes.extraLarge,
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
    onToggleFavorite: (() -> Unit)? = null,
    isAllFavorite: Boolean = false,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onEditInfo: (() -> Unit)? = null,
) {
    if (tracks.isEmpty()) return
    val isSingle = tracks.size == 1
    val singleTrack = tracks.first()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = MaterialTheme.shapes.extraLarge,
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
                val defaultSheetFont = MaterialTheme.typography.titleMedium.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                Text(
                    text = singleTrack.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = resolveTrackTitleFontFamily(singleTrack.fontKey, defaultSheetFont),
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
                iconPainter = painterResource(VPlayerUiIcons.PlaylistPlay),
                label = stringResource(DsR.string.action_play_next),
                tint = MaterialTheme.colorScheme.primary,
                onClick = {
                    onDismiss()
                    onPlayNext()
                },
                testTag = "action_play_next",
            )
            if (onToggleFavorite != null) {
                SheetActionItem(
                    iconPainter = painterResource(
                        if (isAllFavorite) VPlayerUiIcons.HeartFilled else VPlayerUiIcons.HeartOutline,
                    ),
                    label = stringResource(
                        if (isAllFavorite) DsR.string.np_menu_favorite_remove else DsR.string.np_menu_favorite_add,
                    ),
                    tint = if (isAllFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                    onClick = {
                        onDismiss()
                        onToggleFavorite()
                    },
                    testTag = "action_favorite",
                )
            }
            SheetActionItem(
                iconPainter = painterResource(VPlayerUiIcons.PlaylistAdd),
                label = stringResource(DsR.string.action_add_playlist),
                onClick = {
                    onDismiss()
                    onAddToPlaylist()
                },
                testTag = "action_add_playlist",
            )
            if (onRemoveFromPlaylist != null) {
                SheetActionItem(
                    iconPainter = painterResource(VPlayerUiIcons.RemoveCircle),
                    label = stringResource(DsR.string.action_remove_from_playlist),
                    onClick = {
                        onDismiss()
                        onRemoveFromPlaylist()
                    },
                    testTag = "action_remove_from_playlist",
                )
            }
            SheetActionItem(
                iconPainter = painterResource(VPlayerUiIcons.Share),
                label = stringResource(DsR.string.action_share),
                onClick = {
                    onDismiss()
                    onShare()
                },
                testTag = "action_share",
            )
            if (isSingle) {
                if (onEditInfo != null) {
                    SheetActionItem(
                        iconPainter = painterResource(VPlayerUiIcons.Edit),
                        label = stringResource(DsR.string.action_edit_info),
                        onClick = {
                            onDismiss()
                            onEditInfo()
                        },
                        testTag = "action_edit_info",
                    )
                }
                SheetActionItem(
                    iconPainter = painterResource(VPlayerUiIcons.Info),
                    label = stringResource(DsR.string.action_file_info),
                    onClick = {
                        onDismiss()
                        onShowInfo()
                    },
                    testTag = "action_info",
                )
                SheetActionItem(
                    iconPainter = painterResource(VPlayerUiIcons.Bell),
                    label = stringResource(DsR.string.action_set_ringtone),
                    onClick = {
                        onDismiss()
                        onSetRingtone()
                    },
                    testTag = "action_ringtone",
                )
            }
            SheetActionItem(
                iconPainter = painterResource(VPlayerUiIcons.Hidden),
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
                iconPainter = painterResource(VPlayerUiIcons.Trash),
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
    icon: ImageVector? = null,
    iconPainter: Painter? = null,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    testTag: String,
) {
    val isAccent = tint != MaterialTheme.colorScheme.onBackground
    val badgeColor = if (isAccent) {
        tint.copy(alpha = 0.12f)
    } else {
        MaterialTheme.colorScheme.onBackground.copy(alpha = 0.06f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(MaterialTheme.shapes.small)
                .background(badgeColor),
            contentAlignment = Alignment.Center,
        ) {
            when {
                iconPainter != null -> Icon(
                    painter = iconPainter,
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
                icon != null -> Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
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
                val defaultInfoFont = MaterialTheme.typography.bodyMedium.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                InfoRow(
                    label = stringResource(DsR.string.info_field_title),
                    value = track.title,
                    fontFamily = resolveTrackTitleFontFamily(track.fontKey, defaultInfoFont),
                )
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
    fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = (if (monospace) VPlayerThemeExtras.textStyles.monoDetail else MaterialTheme.typography.bodyMedium).let { base ->
                if (fontFamily != null) base.copy(fontFamily = fontFamily) else base
            },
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

@Composable
fun PlaylistAddTracksDialog(
    playlistName: String,
    libraryTracks: List<MediaTrack>,
    existingTrackIds: Set<Long>,
    onConfirmAdd: (List<MediaTrack>) -> Unit,
    onDismiss: () -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    val filteredTracks = remember(libraryTracks, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            libraryTracks
        } else {
            libraryTracks.filter { track ->
                track.title.contains(q, ignoreCase = true) ||
                    track.artist.contains(q, ignoreCase = true) ||
                    track.album.contains(q, ignoreCase = true)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .widthIn(max = 520.dp)
                .testTag("playlist_add_tracks_dialog"),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            tonalElevation = 0.dp,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(DsR.string.playlist_add_dialog_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = playlistName,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Search),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    placeholder = { Text(stringResource(DsR.string.playlist_add_search_hint)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("playlist_add_tracks_search"),
                )

                val selectableIds = remember(filteredTracks, existingTrackIds) {
                    filteredTracks.filter { it.id !in existingTrackIds }.map { it.id }.toSet()
                }
                if (selectableIds.isNotEmpty()) {
                    val allVisibleSelected = selectableIds.all { it in selectedIds }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val selectedVisibleCount = selectableIds.count { it in selectedIds }
                        Text(
                            text = stringResource(
                                DsR.string.playlist_add_selected_count_fmt,
                                selectedVisibleCount,
                                selectableIds.size,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                selectedIds = if (allVisibleSelected) {
                                    selectedIds - selectableIds
                                } else {
                                    selectedIds + selectableIds
                                }
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("playlist_add_select_all_button"),
                        ) {
                            Text(
                                text = stringResource(
                                    if (allVisibleSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                if (filteredTracks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(DsR.string.playlist_add_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    val listState = rememberLazyListState()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(min = 120.dp, max = 260.dp),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("playlist_add_tracks_list"),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                        items(
                            items = filteredTracks,
                            key = { it.id },
                        ) { track ->
                            val alreadyInPlaylist = track.id in existingTrackIds
                            val isSelected = track.id in selectedIds
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.background
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                                    } else {
                                        MaterialTheme.colorScheme.outline
                                    },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = !alreadyInPlaylist) {
                                        selectedIds = if (isSelected) {
                                            selectedIds - track.id
                                        } else {
                                            selectedIds + track.id
                                        }
                                    }
                                    .testTag("playlist_add_track_row_${track.id}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    AlbumArtThumbnail(
                                        albumArtUri = track.albumArtUri,
                                        customCoverPath = track.coverPath,
                                        contentDescription = track.title,
                                        size = 40.dp,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        val defaultPickerFont = MaterialTheme.typography.bodyMedium.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                                        Text(
                                            text = track.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontFamily = resolveTrackTitleFontFamily(track.fontKey, defaultPickerFont),
                                                textDirection = TextDirection.ContentOrRtl,
                                            ),
                                            color = if (alreadyInPlaylist) {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            } else {
                                                MaterialTheme.colorScheme.onBackground
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${track.artist} · ${formatDurationMs(track.durationMs)}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (alreadyInPlaylist) {
                                        Text(
                                            text = stringResource(DsR.string.playlist_add_already_added),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    } else {
                                        SelectableCheckBadge(
                                            isSelected = isSelected,
                                            contentDescription = null,
                                            size = 20.dp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                        VPlayerFastScroller(
                            listState = listState,
                            itemCount = filteredTracks.size,
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("playlist_add_tracks_cancel"),
                    ) {
                        Text(
                            text = stringResource(DsR.string.ui_cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    val confirmLabel = if (selectedIds.isNotEmpty()) {
                        stringResource(DsR.string.playlist_add_confirm_fmt, selectedIds.size)
                    } else {
                        stringResource(DsR.string.playlist_add_confirm)
                    }
                    TextButton(
                        enabled = selectedIds.isNotEmpty(),
                        onClick = {
                            val chosen = libraryTracks.filter { it.id in selectedIds }
                            onConfirmAdd(chosen)
                            onDismiss()
                        },
                        modifier = Modifier.testTag("playlist_add_tracks_confirm"),
                    ) {
                        Text(
                            text = confirmLabel,
                            color = if (selectedIds.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
    }
}
