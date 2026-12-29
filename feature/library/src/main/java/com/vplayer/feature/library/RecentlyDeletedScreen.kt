package com.vplayer.feature.library

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.local.mediastore.AudioWriteRequestHelper
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.video.TrashedVideoItem
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.ConfirmDeleteDialog
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import kotlinx.coroutines.launch

private enum class TrashSection {
    AUDIO,
    VIDEO,
}

/**
 * Stateful full-screen destination listing trashed audio tracks and trashed videos
 * (separated into two sections) with restore, confirmed permanent delete, and remaining days.
 */
@Composable
fun RecentlyDeletedRoute(
    viewModel: LibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val videoStore = remember(context) { VideoPlaybackStore.getInstance(context) }
    val trashedTracks by viewModel.trashedTracks.collectAsStateWithLifecycle()
    val trashedVideos by videoStore.trashedVideos.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var pendingRestoreTrackIds by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    var pendingDeleteTrackIds by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    var pendingDeleteTracks by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }
    var remainingSingleDeleteQueue by remember { mutableStateOf<List<Pair<MediaTrack, IntentSenderRequest>>>(emptyList()) }
    var sequentialDeletedCount by remember { mutableIntStateOf(0) }
    var confirmPermanentTrack by remember { mutableStateOf<Pair<MediaTrack, TrashSupport>?>(null) }
    var pendingInAppConfirmTracks by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }

    var pendingRestoreVideoKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingDeleteVideoKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmPermanentVideo by remember { mutableStateOf<TrashedVideoItem?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshTrashedMetadata()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            MediaPermissionHelper.hasVideoReadPermission(context)
        ) {
            val systemTrashed = VideoScanner.scanTrashedVideos(context)
            videoStore.reconcileTrashedVideos(systemTrashed)
        }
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

    lateinit var launchNextQueuedDelete: () -> Unit
    val permanentDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val ids = pendingDeleteTrackIds
        val tracks = pendingDeleteTracks
        pendingDeleteTrackIds = emptyList()
        pendingDeleteTracks = emptyList()
        val remaining = remainingSingleDeleteQueue
        AppErrorLog.info(
            tag = "RecentlyDeleted",
            message = "permanentDeleteLauncher result resultCode=${result.resultCode} (OK=${Activity.RESULT_OK}) " +
                "ids=$ids uris=${tracks.map { it.contentUri }} remainingQueue=${remaining.size}",
        )
        if (result.resultCode == Activity.RESULT_OK && ids.isNotEmpty()) {
            val resolvedTracks = if (tracks.isNotEmpty()) tracks else trashedTracks.filter { it.id in ids }
            if (resolvedTracks.isNotEmpty()) {
                viewModel.onPermanentDeleteCompleted(resolvedTracks)
            } else {
                viewModel.deleteTrackRecords(ids)
            }
            if (remaining.isNotEmpty()) {
                sequentialDeletedCount += ids.size
                launchNextQueuedDelete()
            } else {
                val totalDeleted = sequentialDeletedCount + ids.size
                sequentialDeletedCount = 0
                scope.launch {
                    val message = if (totalDeleted == 1) {
                        context.getString(DsR.string.lib_msg_deleted_permanently)
                    } else {
                        context.getString(DsR.string.lib_msg_deleted_many_permanently, totalDeleted)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        } else {
            // Stop any remaining sequential delete queue and NEVER clear un-deleted tracks.
            val prevCount = sequentialDeletedCount
            remainingSingleDeleteQueue = emptyList()
            sequentialDeletedCount = 0
            if (result.resultCode != Activity.RESULT_CANCELED) {
                AppErrorLog.warn(
                    tag = "RecentlyDeleted",
                    message = "permanentDeleteLauncher failed with resultCode=${result.resultCode} ids=$ids",
                )
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                }
            } else if (prevCount > 0) {
                scope.launch {
                    val message = if (prevCount == 1) {
                        context.getString(DsR.string.lib_msg_deleted_permanently)
                    } else {
                        context.getString(DsR.string.lib_msg_deleted_many_permanently, prevCount)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        }
    }
    launchNextQueuedDelete = {
        var queue = remainingSingleDeleteQueue
        var launched = false
        var hadLaunchFailure = false
        while (queue.isNotEmpty() && !launched) {
            val (nextTrack, nextReq) = queue.first()
            queue = queue.drop(1)
            remainingSingleDeleteQueue = queue
            pendingDeleteTrackIds = listOf(nextTrack.id)
            pendingDeleteTracks = listOf(nextTrack)
            runCatching {
                permanentDeleteLauncher.launch(nextReq)
            }.onSuccess {
                launched = true
            }.onFailure { t ->
                hadLaunchFailure = true
                AppErrorLog.warn(
                    tag = "RecentlyDeleted",
                    message = "Sequential permanentDeleteLauncher.launch failed for id=${nextTrack.id} uri='${nextTrack.contentUri}'",
                    throwable = t,
                )
                pendingDeleteTrackIds = emptyList()
                pendingDeleteTracks = emptyList()
            }
        }
        if (!launched && (hadLaunchFailure || sequentialDeletedCount > 0)) {
            val totalDone = sequentialDeletedCount
            sequentialDeletedCount = 0
            remainingSingleDeleteQueue = emptyList()
            scope.launch {
                val message = when {
                    totalDone == 1 -> context.getString(DsR.string.lib_msg_deleted_permanently)
                    totalDone > 1 -> context.getString(DsR.string.lib_msg_deleted_many_permanently, totalDone)
                    else -> context.getString(DsR.string.trash_action_failed)
                }
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    val restoreVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val keys = pendingRestoreVideoKeys
        pendingRestoreVideoKeys = emptyList()
        if (result.resultCode == Activity.RESULT_OK && keys.isNotEmpty()) {
            videoStore.removeTrashedVideosByKeys(keys)
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_restored_done))
            }
        }
    }

    val permanentDeleteVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val keys = pendingDeleteVideoKeys
        pendingDeleteVideoKeys = emptyList()
        AppErrorLog.info(
            tag = "RecentlyDeleted",
            message = "permanentDeleteVideoLauncher result resultCode=${result.resultCode} (OK=${Activity.RESULT_OK}) keys=$keys",
        )
        if (result.resultCode == Activity.RESULT_OK && keys.isNotEmpty()) {
            videoStore.removeTrashedVideosByKeys(keys)
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_deleted_forever_done))
            }
        } else if (result.resultCode != Activity.RESULT_CANCELED) {
            AppErrorLog.warn(
                tag = "RecentlyDeleted",
                message = "permanentDeleteVideoLauncher failed with resultCode=${result.resultCode} keys=$keys",
            )
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
            }
        }
    }

    RecentlyDeletedScreen(
        trashedTracks = trashedTracks,
        trashedVideos = trashedVideos,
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
        onRestoreVideo = { item ->
            val uri = runCatching { Uri.parse(item.video.contentUri) }.getOrNull()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri != null) {
                val sender = runCatching {
                    MediaStore.createTrashRequest(context.contentResolver, listOf(uri), false).intentSender
                }.getOrNull()
                if (sender != null) {
                    pendingRestoreVideoKeys = listOf(item.video.stableKey)
                    runCatching {
                        restoreVideoLauncher.launch(IntentSenderRequest.Builder(sender).build())
                    }.onFailure {
                        pendingRestoreVideoKeys = emptyList()
                        scope.launch {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                        }
                    }
                } else {
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                    }
                }
            } else {
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_requires_android_11))
                }
            }
        },
        onPermanentDeleteVideo = { item ->
            confirmPermanentVideo = item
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
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        LibraryMediaActions.isMediaStoreUri(it.contentUri)
                }
                val otherTracks = tracksToConfirm.filterNot { it in mediaStoreTracks }
                AppErrorLog.info(
                    tag = "RecentlyDeleted",
                    message = "Permanent delete confirmed total=${tracksToConfirm.size} " +
                        "mediaStore=${mediaStoreTracks.size} other=${otherTracks.size} " +
                        "uris=${tracksToConfirm.map { it.contentUri }}",
                )

                scope.launch {
                    var immediateRemovedCount = 0

                    if (otherTracks.isNotEmpty()) {
                        val deletedOtherIds = mutableListOf<Long>()
                        otherTracks.forEach { track ->
                            val isBackup = LibraryMediaActions.isAppBackupTrack(context, track)
                            val support = LibraryMediaActions.checkTrashSupport(track)
                            AppErrorLog.info(
                                tag = "RecentlyDeleted",
                                message = "Permanent delete non-MediaStore track id=${track.id} " +
                                    "uri='${track.contentUri}' isBackup=$isBackup support=$support",
                            )
                            val deleted = when {
                                isBackup -> {
                                    val fileDeleted = LibraryMediaActions.deleteAppBackupFile(context, track)
                                    if (fileDeleted) {
                                        viewModel.onAppBackupDeleted(track)
                                    }
                                    fileDeleted
                                }
                                support == TrashSupport.UNSUPPORTED_SAF -> {
                                    LibraryMediaActions.deleteSafDocument(context, track)
                                }
                                else -> {
                                    LibraryMediaActions.deleteTrackLegacy(context, track)
                                }
                            }
                            if (deleted) {
                                deletedOtherIds.add(track.id)
                            }
                        }
                        val nonBackupDeletedIds = otherTracks
                            .filter { !LibraryMediaActions.isAppBackupTrack(context, it) && it.id in deletedOtherIds }
                            .map { it.id }
                        if (nonBackupDeletedIds.isNotEmpty()) {
                            viewModel.deleteTrackRecords(nonBackupDeletedIds)
                        }
                        immediateRemovedCount += deletedOtherIds.size
                    }

                    if (mediaStoreTracks.isNotEmpty()) {
                        val prep = LibraryMediaActions.prepareMediaStoreDeleteRequests(
                            context = context,
                            tracks = mediaStoreTracks,
                        )
                        if (prep.missingTracks.isNotEmpty()) {
                            AppErrorLog.info(
                                tag = "RecentlyDeleted",
                                message = "Removing ${prep.missingTracks.size} already-missing MediaStore rows from Recently Deleted without delete request: " +
                                    "ids=${prep.missingTracks.map { it.id }}",
                            )
                            viewModel.onPermanentDeleteCompleted(prep.missingTracks)
                            immediateRemovedCount += prep.missingTracks.size
                        }

                        when {
                            prep.batchRequest != null -> {
                                remainingSingleDeleteQueue = emptyList()
                                sequentialDeletedCount = immediateRemovedCount
                                pendingDeleteTrackIds = prep.batchTracks.map { it.id }
                                pendingDeleteTracks = prep.batchTracks
                                runCatching {
                                    permanentDeleteLauncher.launch(prep.batchRequest)
                                }.onFailure { t ->
                                    pendingDeleteTrackIds = emptyList()
                                    pendingDeleteTracks = emptyList()
                                    sequentialDeletedCount = 0
                                    AppErrorLog.warn(
                                        tag = "RecentlyDeleted",
                                        message = "permanentDeleteLauncher.launch failed for ids=${prep.batchTracks.map { it.id }}",
                                        throwable = t,
                                    )
                                    snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                                }
                            }
                            prep.fallbackSingleRequests.isNotEmpty() -> {
                                remainingSingleDeleteQueue = prep.fallbackSingleRequests
                                sequentialDeletedCount = immediateRemovedCount
                                launchNextQueuedDelete()
                            }
                            else -> {
                                val message = when {
                                    prep.skippedTracks.isNotEmpty() -> context.getString(DsR.string.trash_action_failed)
                                    immediateRemovedCount == 1 -> context.getString(DsR.string.lib_msg_deleted_permanently)
                                    immediateRemovedCount > 1 -> context.getString(DsR.string.lib_msg_deleted_many_permanently, immediateRemovedCount)
                                    else -> context.getString(DsR.string.trash_action_failed)
                                }
                                snackbarHostState.showSnackbar(message)
                            }
                        }
                    } else {
                        val message = when {
                            immediateRemovedCount == 0 -> context.getString(DsR.string.lib_msg_delete_failed)
                            immediateRemovedCount == 1 -> context.getString(DsR.string.lib_msg_deleted_permanently)
                            else -> context.getString(DsR.string.lib_msg_deleted_many_permanently, immediateRemovedCount)
                        }
                        snackbarHostState.showSnackbar(message)
                    }
                }
            },
            onDismiss = { pendingInAppConfirmTracks = emptyList() },
        )
    }

    confirmPermanentVideo?.let { targetVideo ->
        ConfirmDeleteDialog(
            title = stringResource(DsR.string.confirm_delete_forever_title),
            message = stringResource(DsR.string.video_delete_forever_msg, targetVideo.video.title),
            dialogTestTag = "trash_video_permanent_confirm_dialog",
            onConfirm = {
                confirmPermanentVideo = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    scope.launch {
                        when (
                            val prep = LibraryMediaActions.prepareMediaStoreVideoDeleteRequest(
                                context = context,
                                contentUri = targetVideo.video.contentUri,
                            )
                        ) {
                            SingleUriDeletePreparation.AlreadyMissing -> {
                                AppErrorLog.info(
                                    tag = "RecentlyDeleted",
                                    message = "Video already missing from MediaStore; clearing from Recently Deleted key='${targetVideo.video.stableKey}'",
                                )
                                videoStore.removeTrashedVideosByKeys(listOf(targetVideo.video.stableKey))
                                snackbarHostState.showSnackbar(context.getString(DsR.string.video_deleted_forever_done))
                            }
                            is SingleUriDeletePreparation.Ready -> {
                                pendingDeleteVideoKeys = listOf(targetVideo.video.stableKey)
                                runCatching {
                                    permanentDeleteVideoLauncher.launch(prep.request)
                                }.onFailure { t ->
                                    pendingDeleteVideoKeys = emptyList()
                                    AppErrorLog.warn(
                                        tag = "RecentlyDeleted",
                                        message = "permanentDeleteVideoLauncher.launch FAILED for video uri=${prep.uri}",
                                        throwable = t,
                                    )
                                    snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                                }
                            }
                            is SingleUriDeletePreparation.Failed -> {
                                AppErrorLog.warn(
                                    tag = "RecentlyDeleted",
                                    message = "Video delete request preparation failed for key='${targetVideo.video.stableKey}' uri=${prep.uri}; keeping entry",
                                    throwable = prep.error,
                                )
                                snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                            }
                        }
                    }
                } else {
                    AppErrorLog.warn(
                        tag = "RecentlyDeleted",
                        message = "confirmPermanentVideo skipped sdk=${Build.VERSION.SDK_INT} uri='${targetVideo.video.contentUri}'",
                    )
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_requires_android_11))
                    }
                }
            },
            onDismiss = { confirmPermanentVideo = null },
        )
    }

    confirmPermanentTrack?.let { (track, support) ->
        PermanentDeleteWarningDialog(
            trackTitle = track.title,
            isSafUnsupported = support == TrashSupport.UNSUPPORTED_SAF,
            onConfirm = {
                confirmPermanentTrack = null
                scope.launch {
                    val isBackup = LibraryMediaActions.isAppBackupTrack(context, track)
                    AppErrorLog.info(
                        tag = "RecentlyDeleted",
                        message = "PermanentDeleteWarningDialog confirm id=${track.id} uri='${track.contentUri}' isBackup=$isBackup support=$support",
                    )
                    val deleted = when {
                        isBackup -> {
                            val fileDeleted = LibraryMediaActions.deleteAppBackupFile(context, track)
                            if (fileDeleted) {
                                viewModel.onAppBackupDeleted(track)
                            }
                            fileDeleted
                        }
                        support == TrashSupport.UNSUPPORTED_SAF -> {
                            LibraryMediaActions.deleteSafDocument(context, track)
                        }
                        else -> {
                            LibraryMediaActions.deleteTrackLegacy(context, track)
                        }
                    }
                    if (deleted) {
                        if (!isBackup) {
                            viewModel.deleteTrackRecord(track.id)
                        }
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
    trashedVideos: List<TrashedVideoItem> = emptyList(),
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    nowMs: Long = System.currentTimeMillis(),
    onRestoreTrack: (MediaTrack) -> Unit,
    onRestoreTracks: (List<MediaTrack>) -> Unit = { tracks -> tracks.forEach(onRestoreTrack) },
    onPermanentDeleteTrack: (MediaTrack) -> Unit,
    onPermanentDeleteTracks: (List<MediaTrack>) -> Unit = { tracks -> tracks.forEach(onPermanentDeleteTrack) },
    onRestoreVideo: (TrashedVideoItem) -> Unit = {},
    onPermanentDeleteVideo: (TrashedVideoItem) -> Unit = {},
    onDismiss: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    var activeSection by rememberSaveable { mutableStateOf(TrashSection.AUDIO) }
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
                        painter = painterResource(VPlayerUiIcons.Back),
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
                    if (activeSection == TrashSection.AUDIO && trashedTracks.isNotEmpty()) {
                        NothingIconButton(
                            painter = painterResource(if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll),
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

                // Segmented section pills: Audio vs Videos
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("trash_section_tabs"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NothingPillTab(
                        label = stringResource(DsR.string.trash_section_audio_fmt, trashedTracks.size),
                        isSelected = activeSection == TrashSection.AUDIO,
                        onClick = { activeSection = TrashSection.AUDIO },
                        testTag = "trash_tab_audio",
                    )
                    NothingPillTab(
                        label = stringResource(DsR.string.trash_section_video_fmt, trashedVideos.size),
                        isSelected = activeSection == TrashSection.VIDEO,
                        onClick = {
                            selectedIds = emptySet()
                            activeSection = TrashSection.VIDEO
                        },
                        testTag = "trash_tab_video",
                    )
                }

                if (activeSection == TrashSection.AUDIO && selectedTracks.isNotEmpty()) {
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
                                        painter = painterResource(VPlayerUiIcons.Close),
                                        contentDescription = stringResource(DsR.string.lib_cd_clear_selection),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(20.dp),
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
                                        painter = painterResource(
                                            if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll,
                                        ),
                                        contentDescription = stringResource(
                                            if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                        ),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(20.dp),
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
                                            painter = painterResource(VPlayerUiIcons.Restore),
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
                                            painter = painterResource(VPlayerUiIcons.Trash),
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

                when (activeSection) {
                    TrashSection.AUDIO -> {
                        if (trashedTracks.isEmpty()) {
                            CenteredStateCard(
                                iconPainter = painterResource(VPlayerUiIcons.Trash),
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

                    TrashSection.VIDEO -> {
                        if (trashedVideos.isEmpty()) {
                            CenteredStateCard(
                                iconPainter = painterResource(VPlayerUiIcons.Videocam),
                                title = stringResource(DsR.string.trash_video_empty_title),
                                subtitle = stringResource(DsR.string.trash_video_empty_subtitle),
                                actionLabel = null,
                                onActionClick = null,
                                testTag = "recently_deleted_video_empty_state",
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .windowInsetsPadding(
                                        WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                                    )
                                    .testTag("recently_deleted_video_list"),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 14.dp,
                                    bottom = 28.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(
                                    items = trashedVideos,
                                    key = { it.video.stableKey },
                                    contentType = { "trashed_video" },
                                ) { item ->
                                    TrashedVideoRow(
                                        item = item,
                                        remainingDays = LibraryMediaActions.calculateRemainingDays(
                                            expiresAtMs = item.expiresAtMs,
                                            trashedAtMs = item.trashedAtMs,
                                            nowMs = nowMs,
                                        ),
                                        onRestore = { onRestoreVideo(item) },
                                        onDeleteForever = { onPermanentDeleteVideo(item) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrashedVideoRow(
    item: TrashedVideoItem,
    remainingDays: Int,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
) {
    val video = item.video
    NothingSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trash_video_row_${video.id}"),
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
                Box(
                    modifier = Modifier
                        .width(72.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(8.dp)),
                ) {
                    VideoThumbnail(
                        video = video,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = video.title,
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
                        if (video.folderName.isNotBlank()) {
                            Text(
                                text = video.folderName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        Text(
                            text = formatDurationMs(video.durationMs),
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
                            .testTag("trash_video_days_${video.id}"),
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
                        .testTag("trash_video_restore_${video.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Restore),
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
                        .testTag("trash_video_delete_${video.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Trash),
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
                    SelectableCheckBadge(
                        isSelected = isSelected,
                        contentDescription = stringResource(
                            if (isSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                        ),
                        modifier = Modifier.testTag("trash_select_badge_${track.id}"),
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
                    val defaultTitleFont = MaterialTheme.typography.titleSmall.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = resolveTrackTitleFontFamily(track.fontKey, defaultTitleFont),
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
                            painter = painterResource(VPlayerUiIcons.Restore),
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
                            painter = painterResource(VPlayerUiIcons.Trash),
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
