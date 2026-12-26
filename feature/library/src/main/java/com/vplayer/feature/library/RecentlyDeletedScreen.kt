package com.vplayer.feature.library

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.ConfirmDeleteDialog
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import kotlinx.coroutines.launch

/**
 * Stateful full-screen destination listing trashed tracks so they can be restored
 * (with favorites, playlists, play count & resume position preserved) or permanently deleted
 * with system confirmation on Android 11+.
 */
@Composable
fun RecentlyDeletedRoute(
    viewModel: LibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val trashedTracks by viewModel.trashedTracks.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var pendingRestoreTrackIds by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    var pendingDeleteTrackIds by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    var confirmPermanentTrack by remember { mutableStateOf<Pair<MediaTrack, TrashSupport>?>(null) }
    var pendingInAppConfirmTracks by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }

    LaunchedEffect(Unit) {
        viewModel.refreshTrashedMetadata()
    }

    val restoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val ids = pendingRestoreTrackIds
        pendingRestoreTrackIds = emptyList()
        if (result.resultCode == Activity.RESULT_OK && ids.isNotEmpty()) {
            viewModel.restoreTrashedTracks(ids)
            scope.launch {
                val message = if (ids.size == 1) {
                    context.getString(DsR.string.lib_msg_restored_from_trash)
                } else {
                    context.getString(DsR.string.trash_restored_many_fmt, ids.size)
                }
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    val permanentDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val ids = pendingDeleteTrackIds
        pendingDeleteTrackIds = emptyList()
        if (result.resultCode == Activity.RESULT_OK && ids.isNotEmpty()) {
            viewModel.deleteTrackRecords(ids)
            scope.launch {
                val message = if (ids.size == 1) {
                    context.getString(DsR.string.lib_msg_deleted_permanently)
                } else {
                    context.getString(DsR.string.lib_msg_deleted_many_permanently, ids.size)
                }
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    RecentlyDeletedScreen(
        trashedTracks = trashedTracks,
        snackbarHostState = snackbarHostState,
        listState = viewModel.recentlyDeletedListState,
        onRestoreTrack = { track ->
            val request = LibraryMediaActions.createTrashRequest(
                context = context,
                track = track,
                moveToTrash = false,
            )
            if (request != null) {
                pendingRestoreTrackIds = listOf(track.id)
                restoreLauncher.launch(request)
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                }
            }
        },
        onRestoreTracks = { tracks ->
            val restorable = tracks.filter {
                LibraryMediaActions.checkTrashSupport(it) == TrashSupport.SUPPORTED
            }
            val request = LibraryMediaActions.createTrashRequestForTracks(
                context = context,
                tracks = restorable,
                moveToTrash = false,
            )
            if (request != null) {
                pendingRestoreTrackIds = restorable.map { it.id }
                restoreLauncher.launch(request)
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                }
            }
        },
        onPermanentDeleteTrack = { track ->
            pendingInAppConfirmTracks = listOf(track)
        },
        onPermanentDeleteTracks = { tracks ->
            if (tracks.isNotEmpty()) {
                pendingInAppConfirmTracks = tracks
            }
        },
        onDismiss = onDismiss,
        modifier = modifier,
    )

    if (pendingInAppConfirmTracks.isNotEmpty()) {
        val tracksToConfirm = pendingInAppConfirmTracks
        val isSingle = tracksToConfirm.size == 1
        ConfirmDeleteDialog(
            title = if (isSingle) {
                stringResource(DsR.string.confirm_delete_forever_title)
            } else {
                stringResource(DsR.string.confirm_delete_tracks_title)
            },
            message = if (isSingle) {
                stringResource(DsR.string.confirm_delete_forever_msg, tracksToConfirm.first().title)
            } else {
                stringResource(DsR.string.confirm_delete_tracks_permanent_msg, tracksToConfirm.size)
            },
            dialogTestTag = "trash_permanent_confirm_dialog",
            onConfirm = {
                pendingInAppConfirmTracks = emptyList()
                val mediaStoreTracks = tracksToConfirm.filter {
                    LibraryMediaActions.checkTrashSupport(it) == TrashSupport.SUPPORTED
                }
                val otherTracks = tracksToConfirm.filter {
                    LibraryMediaActions.checkTrashSupport(it) != TrashSupport.SUPPORTED
                }

                if (mediaStoreTracks.isNotEmpty()) {
                    val request = if (mediaStoreTracks.size == 1) {
                        LibraryMediaActions.createDeleteRequest(context, mediaStoreTracks.first())
                    } else {
                        LibraryMediaActions.createDeleteRequestForTracks(context, mediaStoreTracks)
                    }
                    if (request != null) {
                        pendingDeleteTrackIds = mediaStoreTracks.map { it.id }
                        permanentDeleteLauncher.launch(request)
                    } else {
                        scope.launch {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                        }
                    }
                }

                if (otherTracks.isNotEmpty()) {
                    scope.launch {
                        val deletedIds = mutableListOf<Long>()
                        otherTracks.forEach { track ->
                            val support = LibraryMediaActions.checkTrashSupport(track)
                            val deleted = if (support == TrashSupport.UNSUPPORTED_SAF) {
                                LibraryMediaActions.deleteSafDocument(context, track)
                            } else {
                                LibraryMediaActions.deleteTrackLegacy(context, track)
                            }
                            if (deleted) deletedIds.add(track.id)
                        }
                        if (deletedIds.isNotEmpty()) {
                            viewModel.deleteTrackRecords(deletedIds)
                        }
                        if (mediaStoreTracks.isEmpty()) {
                            val message = when {
                                deletedIds.isEmpty() -> context.getString(DsR.string.lib_msg_delete_failed)
                                deletedIds.size == 1 -> context.getString(DsR.string.lib_msg_deleted_permanently)
                                else -> context.getString(DsR.string.lib_msg_deleted_many_permanently, deletedIds.size)
                            }
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                }
            },
            onDismiss = { pendingInAppConfirmTracks = emptyList() },
        )
    }

    confirmPermanentTrack?.let { (track, support) ->
        PermanentDeleteWarningDialog(
            trackTitle = track.title,
            isSafUnsupported = support == TrashSupport.UNSUPPORTED_SAF,
            onConfirm = {
                confirmPermanentTrack = null
                scope.launch {
                    val deleted = if (support == TrashSupport.UNSUPPORTED_SAF) {
                        LibraryMediaActions.deleteSafDocument(context, track)
                    } else {
                        LibraryMediaActions.deleteTrackLegacy(context, track)
                    }
                    if (deleted) {
                        viewModel.deleteTrackRecord(track.id)
                        snackbarHostState.showSnackbar(
                            context.getString(DsR.string.lib_msg_deleted_permanently),
                        )
                    } else {
                        snackbarHostState.showSnackbar(
                            context.getString(DsR.string.lib_msg_delete_failed),
                        )
                    }
                }
            },
            onDismiss = { confirmPermanentTrack = null },
        )
    }
}

@Composable
fun RecentlyDeletedScreen(
    trashedTracks: List<MediaTrack>,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    nowMs: Long = System.currentTimeMillis(),
    onRestoreTrack: (MediaTrack) -> Unit,
    onRestoreTracks: (List<MediaTrack>) -> Unit = { tracks -> tracks.forEach(onRestoreTrack) },
    onPermanentDeleteTrack: (MediaTrack) -> Unit,
    onPermanentDeleteTracks: (List<MediaTrack>) -> Unit = { tracks -> tracks.forEach(onPermanentDeleteTrack) },
    onDismiss: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(trashedTracks) {
        val visibleIds = trashedTracks.mapTo(HashSet(trashedTracks.size)) { it.id }
        val pruned = selectedIds.filterTo(HashSet()) { it in visibleIds }
        if (pruned.size != selectedIds.size) {
            selectedIds = pruned
        }
    }

    val selectedTracks = remember(trashedTracks, selectedIds) {
        trashedTracks.filter { it.id in selectedIds }
    }
    val allSelected = trashedTracks.isNotEmpty() && selectedTracks.size == trashedTracks.size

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
            .testTag("recently_deleted_screen"),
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
                        contentDescription = stringResource(DsR.string.trash_cd_back),
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = {
                            if (selectedIds.isNotEmpty()) {
                                selectedIds = emptySet()
                            } else {
                                onDismiss()
                            }
                        },
                        testTag = "recently_deleted_back_button",
                    )
                    Text(
                        text = stringResource(DsR.string.trash_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (trashedTracks.isNotEmpty()) {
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
                                    trashedTracks.mapTo(HashSet(trashedTracks.size)) { it.id }
                                }
                            },
                            testTag = "recently_deleted_select_all_button",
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
                            .testTag("recently_deleted_selection_bar"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { selectedIds = emptySet() },
                                    modifier = Modifier.testTag("recently_deleted_selection_clear_button"),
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
                                            trashedTracks.mapTo(HashSet(trashedTracks.size)) { it.id }
                                        }
                                    },
                                    modifier = Modifier.testTag("recently_deleted_selection_toggle_all_button"),
                                ) {
                                    Icon(
                                        imageVector = if (allSelected) Icons.Rounded.Deselect else Icons.Rounded.SelectAll,
                                        contentDescription = stringResource(
                                            if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                        ),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Surface(
                                    onClick = {
                                        val chosen = selectedTracks
                                        selectedIds = emptySet()
                                        onRestoreTracks(chosen)
                                    },
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.background,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onBackground),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("recently_deleted_batch_restore_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.RestoreFromTrash,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onBackground,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = stringResource(
                                                DsR.string.trash_restore_selected_fmt,
                                                selectedTracks.size,
                                            ),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onBackground,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                Surface(
                                    onClick = {
                                        val chosen = selectedTracks
                                        selectedIds = emptySet()
                                        onPermanentDeleteTracks(chosen)
                                    },
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.background,
                                    border = BorderStroke(1.dp, VPlayerThemeExtras.colors.accentRed),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("recently_deleted_batch_delete_button"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteForever,
                                            contentDescription = null,
                                            tint = VPlayerThemeExtras.colors.accentRed,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Text(
                                            text = stringResource(
                                                DsR.string.trash_delete_forever_selected_fmt,
                                                selectedTracks.size,
                                            ),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = VPlayerThemeExtras.colors.accentRed,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                if (trashedTracks.isEmpty()) {
                    CenteredStateCard(
                        icon = Icons.Rounded.DeleteOutline,
                        title = stringResource(DsR.string.trash_empty_title),
                        subtitle = stringResource(DsR.string.trash_empty_subtitle),
                        actionLabel = null,
                        onActionClick = null,
                        testTag = "recently_deleted_empty_state",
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
                            .testTag("recently_deleted_list"),
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = 28.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            items = trashedTracks,
                            key = { it.id },
                            contentType = { "trashed_track" },
                        ) { track ->
                            val isSelected = track.id in selectedIds
                            TrashedTrackRow(
                                track = track,
                                remainingDays = LibraryMediaActions.calculateRemainingDays(
                                    expiresAtMs = track.trashExpiresAtMs,
                                    trashedAtMs = track.trashedAtMs,
                                    nowMs = nowMs,
                                ),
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
                                onRestore = { onRestoreTrack(track) },
                                onDeleteForever = { onPermanentDeleteTrack(track) },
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
private fun TrashedTrackRow(
    track: MediaTrack,
    remainingDays: Int,
    selectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onLongClick: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
) {
    NothingSurfaceCard(
        borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() },
                onLongClick = onLongClick,
            )
            .testTag("trash_track_row_${track.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                            .testTag("trash_select_badge_${track.id}"),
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
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Text(
                        text = pluralStringResource(DsR.plurals.days_remaining, remainingDays, remainingDays),
                        style = VPlayerThemeExtras.textStyles.monoDetail,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("trash_days_${track.id}"),
                    )
                }
            }

            DottedDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    onClick = onRestore,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onBackground),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("trash_restore_${track.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestoreFromTrash,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(DsR.string.trash_restore),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Surface(
                    onClick = onDeleteForever,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, VPlayerThemeExtras.colors.accentRed),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("trash_delete_${track.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteForever,
                            contentDescription = null,
                            tint = VPlayerThemeExtras.colors.accentRed,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(DsR.string.trash_delete_forever),
                            style = MaterialTheme.typography.labelLarge,
                            color = VPlayerThemeExtras.colors.accentRed,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Confirmation warning shown before permanent deletion when the file cannot be moved to Trash
 * (either Android 10 and below, or a SAF-selected folder/file).
 */
@Composable
fun PermanentDeleteWarningDialog(
    trackTitle: String,
    isSafUnsupported: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("permanent_delete_warning_dialog"),
        title = {
            Text(
                text = stringResource(
                    if (isSafUnsupported) {
                        DsR.string.dialog_saf_delete_title
                    } else {
                        DsR.string.dialog_legacy_delete_title
                    },
                ),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            Text(
                text = stringResource(
                    if (isSafUnsupported) {
                        DsR.string.dialog_saf_delete_message
                    } else {
                        DsR.string.dialog_legacy_delete_message
                    },
                    trackTitle,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("permanent_delete_cancel_button"),
            ) {
                Text(
                    text = stringResource(DsR.string.ui_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("permanent_delete_confirm_button"),
            ) {
                Text(
                    text = stringResource(DsR.string.dialog_permanent_delete_confirm),
                    color = VPlayerThemeExtras.colors.accentRed,
                )
            }
        },
    )
}
