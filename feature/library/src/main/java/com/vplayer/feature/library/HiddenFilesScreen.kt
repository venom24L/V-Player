package com.vplayer.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import kotlinx.coroutines.launch

/**
 * Stateful full-screen destination listing user-hidden tracks so they can be restored anytime.
 */
@Composable
fun HiddenFilesRoute(
    viewModel: LibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hiddenTracks by viewModel.hiddenTracks.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    HiddenFilesScreen(
        hiddenTracks = hiddenTracks,
        snackbarHostState = snackbarHostState,
        listState = viewModel.hiddenFilesListState,
        onUnhideTrack = { track ->
            viewModel.unhideTrack(track.id)
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(DsR.string.lib_msg_track_restored),
                )
            }
        },
        onUnhideTracks = { tracks ->
            if (tracks.isNotEmpty()) {
                viewModel.unhideTracks(tracks.map { it.id })
                scope.launch {
                    val message = if (tracks.size == 1) {
                        context.getString(DsR.string.lib_msg_track_restored)
                    } else {
                        context.getString(DsR.string.hidden_files_unhide_many_fmt, tracks.size)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        },
        onDismiss = onDismiss,
        modifier = modifier,
    )
}

@Composable
fun HiddenFilesScreen(
    hiddenTracks: List<MediaTrack>,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onUnhideTrack: (MediaTrack) -> Unit,
    onUnhideTracks: (List<MediaTrack>) -> Unit = { tracks -> tracks.forEach(onUnhideTrack) },
    onDismiss: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(hiddenTracks) {
        val visibleIds = hiddenTracks.mapTo(HashSet(hiddenTracks.size)) { it.id }
        val pruned = selectedIds.filterTo(HashSet()) { it in visibleIds }
        if (pruned.size != selectedIds.size) {
            selectedIds = pruned
        }
    }

    val selectedTracks = remember(hiddenTracks, selectedIds) {
        hiddenTracks.filter { it.id in selectedIds }
    }
    val allSelected = hiddenTracks.isNotEmpty() && selectedTracks.size == hiddenTracks.size

    BackHandler {
        if (selectedIds.isNotEmpty()) {
            selectedIds = emptySet()
        } else {
            onDismiss()
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("hidden_files_screen"),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { _ ->
        Box(modifier = Modifier.fillMaxSize()) {
            NothingDotGridBackground(modifier = Modifier.fillMaxSize())

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                        ),
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NothingIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(DsR.string.hidden_files_cd_back),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = {
                            if (selectedIds.isNotEmpty()) {
                                selectedIds = emptySet()
                            } else {
                                onDismiss()
                            }
                        },
                        testTag = "hidden_files_back_button",
                    )
                    Text(
                        text = stringResource(DsR.string.hidden_files_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (hiddenTracks.isNotEmpty()) {
                        NothingIconButton(
                            icon = if (allSelected) Icons.Rounded.Deselect else Icons.Rounded.SelectAll,
                            contentDescription = stringResource(
                                if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                            ),
                            isActive = allSelected,
                            visualSize = 40.dp,
                            iconSize = 20.dp,
                            onClick = {
                                selectedIds = if (allSelected) {
                                    emptySet()
                                } else {
                                    hiddenTracks.mapTo(HashSet(hiddenTracks.size)) { it.id }
                                }
                            },
                            testTag = "hidden_files_select_all_button",
                        )
                    }
                }

                if (selectedTracks.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("hidden_files_selection_bar"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { selectedIds = emptySet() },
                                modifier = Modifier.testTag("hidden_files_selection_clear_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(DsR.string.lib_cd_clear_selection),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                )
                            }
                            Text(
                                text = stringResource(DsR.string.lib_selected_count_fmt, selectedTracks.size),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    selectedIds = if (allSelected) {
                                        emptySet()
                                    } else {
                                        hiddenTracks.mapTo(HashSet(hiddenTracks.size)) { it.id }
                                    }
                                },
                                modifier = Modifier.testTag("hidden_files_selection_toggle_all_button"),
                            ) {
                                Icon(
                                    imageVector = if (allSelected) Icons.Rounded.Deselect else Icons.Rounded.SelectAll,
                                    contentDescription = stringResource(
                                        if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                    ),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                )
                            }
                            Surface(
                                onClick = {
                                    val chosen = selectedTracks
                                    selectedIds = emptySet()
                                    onUnhideTracks(chosen)
                                },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.background,
                                border = BorderStroke(1.dp, VPlayerThemeExtras.colors.accentRed),
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .heightIn(min = 48.dp)
                                    .testTag("hidden_files_batch_unhide_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Visibility,
                                        contentDescription = null,
                                        tint = VPlayerThemeExtras.colors.accentRed,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = stringResource(
                                            DsR.string.hidden_files_unhide_selected_fmt,
                                            selectedTracks.size,
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                if (hiddenTracks.isEmpty()) {
                    CenteredStateCard(
                        icon = Icons.Rounded.VisibilityOff,
                        title = stringResource(DsR.string.hidden_files_empty_title),
                        subtitle = stringResource(DsR.string.hidden_files_empty_subtitle),
                        actionLabel = null,
                        onActionClick = null,
                        testTag = "hidden_files_empty_state",
                    )
                } else {
                    val selectionMode = selectedIds.isNotEmpty()
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                            )
                            .testTag("hidden_files_list"),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = 28.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            items = hiddenTracks,
                            key = { it.id },
                            contentType = { "hidden_track" },
                        ) { track ->
                            val isSelected = track.id in selectedIds
                            HiddenTrackRow(
                                track = track,
                                selectionMode = selectionMode,
                                isSelected = isSelected,
                                onToggleSelect = {
                                    selectedIds = if (isSelected) {
                                        selectedIds - track.id
                                    } else {
                                        selectedIds + track.id
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedIds = selectedIds + track.id
                                },
                                onUnhide = { onUnhideTrack(track) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HiddenTrackRow(
    track: MediaTrack,
    selectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onLongClick: () -> Unit,
    onUnhide: () -> Unit,
) {
    NothingSurfaceCard(
        borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() },
                onLongClick = onLongClick,
            )
            .testTag("hidden_track_row_${track.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selectionMode) {
                Icon(
                    imageVector = if (isSelected) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.RadioButtonUnchecked
                    },
                    contentDescription = stringResource(
                        if (isSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                    ),
                    tint = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .size(22.dp)
                        .testTag("hidden_select_badge_${track.id}"),
                )
            }

            AlbumArtThumbnail(
                albumArtUri = track.albumArtUri,
                customCoverPath = track.coverPath,
                contentDescription = track.title,
                size = 44.dp,
                cornerRadius = 8.dp,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = formatDurationMs(track.durationMs),
                        style = VPlayerThemeExtras.textStyles.duration,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            Surface(
                onClick = onUnhide,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, VPlayerThemeExtras.colors.accentRed),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("hidden_unhide_${track.id}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Visibility,
                        contentDescription = null,
                        tint = VPlayerThemeExtras.colors.accentRed,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(DsR.string.hidden_files_unhide),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
