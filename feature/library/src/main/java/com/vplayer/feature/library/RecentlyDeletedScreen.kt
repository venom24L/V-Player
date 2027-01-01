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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerFastScroller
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
    var remainingSingleVideoDeleteQueue by remember { mutableStateOf<List<Pair<TrashedVideoItem, IntentSenderRequest>>>(emptyList()) }
    var sequentialDeletedVideoCount by remember { mutableIntStateOf(0) }
    var pendingInAppConfirmVideos by remember { mutableStateOf<List<TrashedVideoItem>>(emptyList()) }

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
                val message = if (keys.size == 1) {
                    context.getString(DsR.string.video_restored_done)
                } else {
                    context.resources.getQuantityString(DsR.plurals.videos_restored_count, keys.size, keys.size)
                }
                snackbarHostState.showSnackbar(message)
            }
        }
    }

    lateinit var launchNextQueuedVideoDelete: () -> Unit
    val permanentDeleteVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val keys = pendingDeleteVideoKeys
        pendingDeleteVideoKeys = emptyList()
        val remaining = remainingSingleVideoDeleteQueue
        AppErrorLog.info(
            tag = "RecentlyDeleted",
            message = "permanentDeleteVideoLauncher result resultCode=${result.resultCode} (OK=${Activity.RESULT_OK}) keys=$keys remainingQueue=${remaining.size}",
        )
        if (result.resultCode == Activity.RESULT_OK && keys.isNotEmpty()) {
            videoStore.removeTrashedVideosByKeys(keys)
            if (remaining.isNotEmpty()) {
                sequentialDeletedVideoCount += keys.size
                launchNextQueuedVideoDelete()
            } else {
                val totalDeleted = sequentialDeletedVideoCount + keys.size
                sequentialDeletedVideoCount = 0
                scope.launch {
                    val message = if (totalDeleted == 1) {
                        context.getString(DsR.string.video_deleted_forever_done)
                    } else {
                        context.resources.getQuantityString(
                            DsR.plurals.videos_deleted_forever_count,
                            totalDeleted,
                            totalDeleted,
                        )
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        } else {
            val prevCount = sequentialDeletedVideoCount
            remainingSingleVideoDeleteQueue = emptyList()
            sequentialDeletedVideoCount = 0
            if (result.resultCode != Activity.RESULT_CANCELED) {
                AppErrorLog.warn(
                    tag = "RecentlyDeleted",
                    message = "permanentDeleteVideoLauncher failed with resultCode=${result.resultCode} keys=$keys",
                )
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                }
            } else if (prevCount > 0) {
                scope.launch {
                    val message = if (prevCount == 1) {
                        context.getString(DsR.string.video_deleted_forever_done)
                    } else {
                        context.resources.getQuantityString(
                            DsR.plurals.videos_deleted_forever_count,
                            prevCount,
                            prevCount,
                        )
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        }
    }
    launchNextQueuedVideoDelete = {
        var queue = remainingSingleVideoDeleteQueue
        var launched = false
        var hadLaunchFailure = false
        while (queue.isNotEmpty() && !launched) {
            val (nextVideo, nextReq) = queue.first()
            queue = queue.drop(1)
            remainingSingleVideoDeleteQueue = queue
            pendingDeleteVideoKeys = listOf(nextVideo.video.stableKey)
            runCatching {
                permanentDeleteVideoLauncher.launch(nextReq)
            }.onSuccess {
                launched = true
            }.onFailure { t ->
                hadLaunchFailure = true
                AppErrorLog.warn(
                    tag = "RecentlyDeleted",
                    message = "Sequential permanentDeleteVideoLauncher.launch failed for key='${nextVideo.video.stableKey}'",
                    throwable = t,
                )
                pendingDeleteVideoKeys = emptyList()
            }
        }
        if (!launched && (hadLaunchFailure || sequentialDeletedVideoCount > 0)) {
            val totalDone = sequentialDeletedVideoCount
            sequentialDeletedVideoCount = 0
            remainingSingleVideoDeleteQueue = emptyList()
            scope.launch {
                val message = when {
                    totalDone == 1 -> context.getString(DsR.string.video_deleted_forever_done)
                    totalDone > 1 -> context.resources.getQuantityString(
                        DsR.plurals.videos_deleted_forever_count,
                        totalDone,
                        totalDone,
                    )
                    else -> context.getString(DsR.string.trash_action_failed)
                }
                snackbarHostState.showSnackbar(message)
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
        onRestoreVideos = { videos ->
            if (videos.isEmpty()) return@RecentlyDeletedScreen
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val request = LibraryMediaActions.createTrashRequestForVideos(
                    context = context,
                    videos = videos,
                    moveToTrash = false,
                )
                if (request != null) {
                    pendingRestoreVideoKeys = videos.map { it.video.stableKey }
                    runCatching {
                        restoreVideoLauncher.launch(request)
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
            pendingInAppConfirmVideos = listOf(item)
        },
        onPermanentDeleteVideos = { videos ->
            if (videos.isNotEmpty()) {
                pendingInAppConfirmVideos = videos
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

    if (pendingInAppConfirmVideos.isNotEmpty()) {
        val videosToConfirm = pendingInAppConfirmVideos
        val isSingleVideo = videosToConfirm.size == 1
        ConfirmDeleteDialog(
            title = if (isSingleVideo) {
                stringResource(DsR.string.confirm_delete_forever_title)
            } else {
                pluralStringResource(
                    DsR.plurals.confirm_delete_videos_title,
                    videosToConfirm.size,
                    videosToConfirm.size,
                )
            },
            message = if (isSingleVideo) {
                stringResource(DsR.string.video_delete_forever_msg, videosToConfirm.first().video.title)
            } else {
                pluralStringResource(
                    DsR.plurals.confirm_delete_videos_permanent_msg,
                    videosToConfirm.size,
                    videosToConfirm.size,
                )
            },
            dialogTestTag = "trash_video_permanent_confirm_dialog",
            onConfirm = {
                pendingInAppConfirmVideos = emptyList()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    scope.launch {
                        val prep = LibraryMediaActions.prepareMediaStoreVideoDeleteRequests(
                            context = context,
                            videos = videosToConfirm,
                        )
                        var immediateRemovedCount = 0
                        if (prep.missingVideos.isNotEmpty()) {
                            videoStore.removeTrashedVideosByKeys(prep.missingVideos.map { it.video.stableKey })
                            immediateRemovedCount += prep.missingVideos.size
                        }

                        when {
                            prep.batchRequest != null -> {
                                remainingSingleVideoDeleteQueue = emptyList()
                                sequentialDeletedVideoCount = immediateRemovedCount
                                pendingDeleteVideoKeys = prep.batchVideos.map { it.video.stableKey }
                                runCatching {
                                    permanentDeleteVideoLauncher.launch(prep.batchRequest)
                                }.onFailure { t ->
                                    pendingDeleteVideoKeys = emptyList()
                                    sequentialDeletedVideoCount = 0
                                    AppErrorLog.warn(
                                        tag = "RecentlyDeleted",
                                        message = "permanentDeleteVideoLauncher.launch FAILED for batch size=${prep.batchVideos.size}",
                                        throwable = t,
                                    )
                                    snackbarHostState.showSnackbar(context.getString(DsR.string.trash_action_failed))
                                }
                            }
                            prep.fallbackSingleRequests.isNotEmpty() -> {
                                remainingSingleVideoDeleteQueue = prep.fallbackSingleRequests
                                sequentialDeletedVideoCount = immediateRemovedCount
                                launchNextQueuedVideoDelete()
                            }
                            else -> {
                                val message = when {
                                    prep.skippedVideos.isNotEmpty() -> context.getString(DsR.string.trash_action_failed)
                                    immediateRemovedCount == 1 -> context.getString(DsR.string.video_deleted_forever_done)
                                    immediateRemovedCount > 1 -> context.resources.getQuantityString(
                                        DsR.plurals.videos_deleted_forever_count,
                                        immediateRemovedCount,
                                        immediateRemovedCount,
                                    )
                                    else -> context.getString(DsR.string.trash_action_failed)
                                }
                                snackbarHostState.showSnackbar(message)
                            }
                        }
                    }
                } else {
                    AppErrorLog.warn(
                        tag = "RecentlyDeleted",
                        message = "confirmPermanentVideos skipped sdk=${Build.VERSION.SDK_INT} count=${videosToConfirm.size}",
                    )
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_requires_android_11))
                    }
                }
            },
            onDismiss = { pendingInAppConfirmVideos = emptyList() },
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
    onRestoreVideos: (List<TrashedVideoItem>) -> Unit = { videos -> videos.forEach(onRestoreVideo) },
    onPermanentDeleteVideo: (TrashedVideoItem) -> Unit = {},
    onPermanentDeleteVideos: (List<TrashedVideoItem>) -> Unit = { videos -> videos.forEach(onPermanentDeleteVideo) },
    onDismiss: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    var activeSection by rememberSaveable { mutableStateOf(TrashSection.AUDIO) }
    var selectedIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var selectedVideoKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(trashedTracks) {
        val visibleIds = trashedTracks.mapTo(HashSet(trashedTracks.size)) { it.id }
        val pruned = selectedIds.filterTo(HashSet()) { it in visibleIds }
        if (pruned.size != selectedIds.size) {
            selectedIds = pruned
        }
    }

    LaunchedEffect(trashedVideos) {
        val visibleKeys = trashedVideos.mapTo(HashSet(trashedVideos.size)) { it.video.stableKey }
        val pruned = selectedVideoKeys.filterTo(HashSet()) { it in visibleKeys }
        if (pruned.size != selectedVideoKeys.size) {
            selectedVideoKeys = pruned
        }
    }

    val selectedTracks = remember(trashedTracks, selectedIds) {
        trashedTracks.filter { it.id in selectedIds }
    }
    val allSelected = trashedTracks.isNotEmpty() && selectedTracks.size == trashedTracks.size

    val selectedVideos = remember(trashedVideos, selectedVideoKeys) {
        trashedVideos.filter { it.video.stableKey in selectedVideoKeys }
    }
    val allVideosSelected = trashedVideos.isNotEmpty() && selectedVideos.size == trashedVideos.size

    val totalTrashCount = trashedTracks.size + trashedVideos.size
    val inAudioSelection = activeSection == TrashSection.AUDIO && selectedTracks.isNotEmpty()
    val inVideoSelection = activeSection == TrashSection.VIDEO && selectedVideos.isNotEmpty()
    val inSelectionMode = inAudioSelection || inVideoSelection
    val activeHasItems = when (activeSection) {
        TrashSection.AUDIO -> trashedTracks.isNotEmpty()
        TrashSection.VIDEO -> trashedVideos.isNotEmpty()
    }

    BackHandler {
        when {
            inAudioSelection -> selectedIds = emptySet()
            inVideoSelection -> selectedVideoKeys = emptySet()
            else -> onDismiss()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        NothingDotGridBackground(modifier = Modifier.fillMaxSize())

        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .testTag("recently_deleted_screen"),
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
            bottomBar = {
                if (inAudioSelection) {
                    TrashSelectionBottomBar(
                        allSelected = allSelected,
                        barTestTag = "recently_deleted_selection_bar",
                        toggleAllTestTag = "recently_deleted_selection_toggle_all_button",
                        restoreTestTag = "recently_deleted_batch_restore_button",
                        deleteTestTag = "recently_deleted_batch_delete_button",
                        onToggleAll = {
                            selectedIds = if (allSelected) {
                                emptySet()
                            } else {
                                trashedTracks.mapTo(HashSet(trashedTracks.size)) { it.id }
                            }
                        },
                        onRestore = {
                            val chosen = selectedTracks
                            selectedIds = emptySet()
                            onRestoreTracks(chosen)
                        },
                        onDelete = {
                            val chosen = selectedTracks
                            selectedIds = emptySet()
                            onPermanentDeleteTracks(chosen)
                        },
                    )
                } else if (inVideoSelection) {
                    TrashSelectionBottomBar(
                        allSelected = allVideosSelected,
                        barTestTag = "recently_deleted_video_selection_bar",
                        toggleAllTestTag = "recently_deleted_video_selection_toggle_all_button",
                        restoreTestTag = "recently_deleted_video_batch_restore_button",
                        deleteTestTag = "recently_deleted_video_batch_delete_button",
                        onToggleAll = {
                            selectedVideoKeys = if (allVideosSelected) {
                                emptySet()
                            } else {
                                trashedVideos.mapTo(HashSet(trashedVideos.size)) { it.video.stableKey }
                            }
                        },
                        onRestore = {
                            val chosen = selectedVideos
                            selectedVideoKeys = emptySet()
                            onRestoreVideos(chosen)
                        },
                        onDelete = {
                            val chosen = selectedVideos
                            onPermanentDeleteVideos(chosen)
                        },
                    )
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                        ),
                    ),
            ) {
                // Compact top bar: Back, Title (or Selected count), Total count
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .testTag("recently_deleted_top_bar"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    NothingIconButton(
                        painter = painterResource(
                            if (inSelectionMode) VPlayerUiIcons.Close else VPlayerUiIcons.Back,
                        ),
                        contentDescription = stringResource(
                            if (inSelectionMode) DsR.string.lib_cd_clear_selection else DsR.string.trash_cd_back,
                        ),
                        visualSize = 36.dp,
                        iconSize = 20.dp,
                        onClick = {
                            when {
                                inAudioSelection -> selectedIds = emptySet()
                                inVideoSelection -> selectedVideoKeys = emptySet()
                                else -> onDismiss()
                            }
                        },
                        testTag = "recently_deleted_back_button",
                    )

                    when {
                        inAudioSelection -> Text(
                            text = stringResource(DsR.string.lib_selected_count_fmt, selectedTracks.size),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp)
                                .testTag("recently_deleted_selected_count"),
                        )
                        inVideoSelection -> Text(
                            text = pluralStringResource(
                                DsR.plurals.trash_selected_videos_count,
                                selectedVideos.size,
                                selectedVideos.size,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp)
                                .testTag("recently_deleted_video_selected_count"),
                        )
                        else -> Text(
                            text = stringResource(DsR.string.trash_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp),
                        )
                    }

                    val totalBadgeCd = pluralStringResource(
                        DsR.plurals.trash_deleted_files_badge_cd,
                        totalTrashCount,
                        totalTrashCount,
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .height(28.dp)
                            .padding(end = if (!inSelectionMode && activeHasItems) 0.dp else 8.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = totalBadgeCd
                            }
                            .testTag("recently_deleted_total_count"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 10.dp),
                        ) {
                            Text(
                                text = totalTrashCount.toString(),
                                style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                                    textDirection = TextDirection.Ltr,
                                ),
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }

                    if (!inSelectionMode && activeHasItems) {
                        NothingIconButton(
                            painter = painterResource(VPlayerUiIcons.SelectAll),
                            contentDescription = stringResource(DsR.string.trash_select_all),
                            visualSize = 36.dp,
                            iconSize = 20.dp,
                            onClick = {
                                if (activeSection == TrashSection.AUDIO) {
                                    selectedIds = trashedTracks.mapTo(HashSet(trashedTracks.size)) { it.id }
                                } else {
                                    selectedVideoKeys = trashedVideos.mapTo(HashSet(trashedVideos.size)) { it.video.stableKey }
                                }
                            },
                            testTag = "recently_deleted_select_all_button",
                        )
                    }
                }

                // Small segmented control for Audio / Video
                TrashSegmentedControl(
                    audioLabel = stringResource(DsR.string.trash_section_audio_fmt, trashedTracks.size),
                    videoLabel = stringResource(DsR.string.trash_section_video_fmt, trashedVideos.size),
                    activeSection = activeSection,
                    onSelectAudio = {
                        selectedVideoKeys = emptySet()
                        activeSection = TrashSection.AUDIO
                    },
                    onSelectVideo = {
                        selectedIds = emptySet()
                        activeSection = TrashSection.VIDEO
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                Spacer(modifier = Modifier.height(4.dp))
                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

                when (activeSection) {
                    TrashSection.AUDIO -> {
                        if (trashedTracks.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(bottom = innerPadding.calculateBottomPadding()),
                            ) {
                                CenteredStateCard(
                                    iconPainter = painterResource(VPlayerUiIcons.Trash),
                                    title = stringResource(DsR.string.trash_empty_title),
                                    subtitle = stringResource(DsR.string.trash_empty_subtitle),
                                    actionLabel = null,
                                    onActionClick = null,
                                    testTag = "recently_deleted_empty_state",
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            ) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag("recently_deleted_list"),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 12.dp,
                                    bottom = innerPadding.calculateBottomPadding() + 16.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                        selectionMode = inAudioSelection,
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
                                VPlayerFastScroller(
                                    listState = listState,
                                    itemCount = trashedTracks.size,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(bottom = innerPadding.calculateBottomPadding()),
                                )
                            }
                        }
                    }

                    TrashSection.VIDEO -> {
                        if (trashedVideos.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(bottom = innerPadding.calculateBottomPadding()),
                            ) {
                                CenteredStateCard(
                                    iconPainter = painterResource(VPlayerUiIcons.Videocam),
                                    title = stringResource(DsR.string.trash_video_empty_title),
                                    subtitle = stringResource(DsR.string.trash_video_empty_subtitle),
                                    actionLabel = null,
                                    onActionClick = null,
                                    testTag = "recently_deleted_video_empty_state",
                                )
                            }
                        } else {
                            val videoListState = rememberLazyListState()
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            ) {
                                LazyColumn(
                                    state = videoListState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag("recently_deleted_video_list"),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 12.dp,
                                    bottom = innerPadding.calculateBottomPadding() + 16.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(
                                    items = trashedVideos,
                                    key = { it.video.stableKey },
                                    contentType = { "trashed_video" },
                                ) { item ->
                                    val key = item.video.stableKey
                                    val isSelected = key in selectedVideoKeys
                                    TrashedVideoRow(
                                        item = item,
                                        remainingDays = LibraryMediaActions.calculateRemainingDays(
                                            expiresAtMs = item.expiresAtMs,
                                            trashedAtMs = item.trashedAtMs,
                                            nowMs = nowMs,
                                        ),
                                        selectionMode = inVideoSelection,
                                        isSelected = isSelected,
                                        onToggleSelect = {
                                            selectedVideoKeys = if (isSelected) {
                                                selectedVideoKeys - key
                                            } else {
                                                selectedVideoKeys + key
                                            }
                                        },
                                        onLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selectedVideoKeys = selectedVideoKeys + key
                                        },
                                        onRestore = { onRestoreVideo(item) },
                                        onDeleteForever = { onPermanentDeleteVideo(item) },
                                    )
                                }
                            }
                                VPlayerFastScroller(
                                    listState = videoListState,
                                    itemCount = trashedVideos.size,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(bottom = innerPadding.calculateBottomPadding()),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrashSegmentedControl(
    audioLabel: String,
    videoLabel: String,
    activeSection: TrashSection,
    onSelectAudio: () -> Unit,
    onSelectVideo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("trash_section_tabs"),
        contentAlignment = Alignment.Center,
    ) {
        // Visual track: 38dp tall inside the 48dp touch area
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrashSegmentVisualPill(
                    label = audioLabel,
                    isSelected = activeSection == TrashSection.AUDIO,
                    modifier = Modifier.weight(1f),
                )
                TrashSegmentVisualPill(
                    label = videoLabel,
                    isSelected = activeSection == TrashSection.VIDEO,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Full 48dp-tall accessible touch targets aligned directly over each visual segment
        Row(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .semantics {
                        selected = activeSection == TrashSection.AUDIO
                        role = Role.Tab
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true),
                        onClick = onSelectAudio,
                    )
                    .testTag("trash_tab_audio"),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .semantics {
                        selected = activeSection == TrashSection.VIDEO
                        role = Role.Tab
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true),
                        onClick = onSelectVideo,
                    )
                    .testTag("trash_tab_video"),
            )
        }
    }
}

@Composable
private fun TrashSegmentVisualPill(
    label: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxHeight()
            .clip(CircleShape)
            .background(
                if (isSelected) MaterialTheme.colorScheme.onBackground else Color.Transparent,
            )
            .padding(horizontal = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
            ),
            color = if (isSelected) {
                MaterialTheme.colorScheme.background
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TrashSelectionBottomBar(
    allSelected: Boolean,
    barTestTag: String,
    toggleAllTestTag: String,
    restoreTestTag: String,
    deleteTestTag: String,
    onToggleAll: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(barTestTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                    ),
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outline),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrashCompactActionButton(
                    icon = painterResource(
                        if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll,
                    ),
                    label = stringResource(
                        if (allSelected) DsR.string.trash_deselect_all else DsR.string.trash_select_all,
                    ),
                    contentColor = if (allSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onBackground
                    },
                    borderColor = if (allSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outline
                    },
                    containerColor = if (allSelected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    } else {
                        MaterialTheme.colorScheme.background
                    },
                    horizontalPadding = 6.dp,
                    iconLabelGap = 4.dp,
                    compactLabel = true,
                    onClick = onToggleAll,
                    testTag = toggleAllTestTag,
                    modifier = Modifier.weight(1.25f),
                )
                TrashCompactActionButton(
                    icon = painterResource(VPlayerUiIcons.Restore),
                    label = stringResource(DsR.string.trash_restore),
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    borderColor = MaterialTheme.colorScheme.onBackground,
                    containerColor = MaterialTheme.colorScheme.background,
                    horizontalPadding = 6.dp,
                    iconLabelGap = 4.dp,
                    compactLabel = true,
                    onClick = onRestore,
                    testTag = restoreTestTag,
                    modifier = Modifier.weight(1f),
                )
                TrashCompactActionButton(
                    icon = painterResource(VPlayerUiIcons.Trash),
                    label = stringResource(DsR.string.ui_delete),
                    contentColor = VPlayerThemeExtras.colors.accentRed,
                    borderColor = VPlayerThemeExtras.colors.accentRed,
                    containerColor = MaterialTheme.colorScheme.background,
                    horizontalPadding = 6.dp,
                    iconLabelGap = 4.dp,
                    compactLabel = true,
                    onClick = onDelete,
                    testTag = deleteTestTag,
                    modifier = Modifier.weight(0.9f),
                )
            }
        }
    }
}

@Composable
private fun TrashCompactActionButton(
    icon: Painter,
    label: String,
    contentColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.background,
    horizontalPadding: androidx.compose.ui.unit.Dp = 10.dp,
    iconLabelGap: androidx.compose.ui.unit.Dp = 6.dp,
    compactLabel: Boolean = false,
) {
    // Guarantees >= 48dp touch target while keeping the visual pill slim at 36-38dp.
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag(testTag),
    ) {
        Surface(
            shape = CircleShape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = horizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(iconLabelGap, Alignment.CenterHorizontally),
            ) {
                Icon(
                    painter = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = label,
                    style = if (compactLabel) {
                        MaterialTheme.typography.labelLarge.copy(
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                        )
                    } else {
                        MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        )
                    },
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashedVideoRow(
    item: TrashedVideoItem,
    remainingDays: Int,
    selectionMode: Boolean,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    onLongClick: () -> Unit,
    onRestore: () -> Unit,
    onDeleteForever: () -> Unit,
) {
    val video = item.video
    NothingSurfaceCard(
        borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { if (selectionMode) onToggleSelect() },
                onLongClick = onLongClick,
            )
            .testTag("trash_video_row_${video.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (selectionMode) {
                    SelectableCheckBadge(
                        isSelected = isSelected,
                        contentDescription = stringResource(
                            if (isSelected) DsR.string.trash_deselect_all else DsR.string.trash_select_all,
                        ),
                        modifier = Modifier.testTag("trash_video_select_badge_${video.id}"),
                    )
                }
                Box(
                    modifier = Modifier
                        .width(64.dp)
                        .aspectRatio(16f / 9f)
                        .clip(MaterialTheme.shapes.small),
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
                            softWrap = false,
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
                        softWrap = false,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("trash_video_days_${video.id}"),
                    )
                }
            }

            DottedDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TrashCompactActionButton(
                    icon = painterResource(VPlayerUiIcons.Restore),
                    label = stringResource(DsR.string.trash_restore),
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    borderColor = MaterialTheme.colorScheme.onBackground,
                    onClick = onRestore,
                    testTag = "trash_video_restore_${video.id}",
                    modifier = Modifier.weight(1f),
                )
                TrashCompactActionButton(
                    icon = painterResource(VPlayerUiIcons.Trash),
                    label = stringResource(DsR.string.ui_delete),
                    contentColor = VPlayerThemeExtras.colors.accentRed,
                    borderColor = VPlayerThemeExtras.colors.accentRed,
                    onClick = onDeleteForever,
                    testTag = "trash_video_delete_${video.id}",
                    modifier = Modifier.weight(1f),
                )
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
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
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

                val isHearts = VPlayerThemeExtras.ornamentStyle == com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle.HEARTS
                AlbumArtThumbnail(
                    albumArtUri = track.albumArtUri,
                    customCoverPath = track.coverPath,
                    contentDescription = track.title,
                    size = 40.dp,
                    cornerRadius = if (isHearts) null else 8.dp,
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
                            softWrap = false,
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
                        softWrap = false,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("trash_days_${track.id}"),
                    )
                }
            }

            DottedDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TrashCompactActionButton(
                    icon = painterResource(VPlayerUiIcons.Restore),
                    label = stringResource(DsR.string.trash_restore),
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    borderColor = MaterialTheme.colorScheme.onBackground,
                    onClick = onRestore,
                    testTag = "trash_restore_${track.id}",
                    modifier = Modifier.weight(1f),
                )
                TrashCompactActionButton(
                    icon = painterResource(VPlayerUiIcons.Trash),
                    label = stringResource(DsR.string.ui_delete),
                    contentColor = VPlayerThemeExtras.colors.accentRed,
                    borderColor = VPlayerThemeExtras.colors.accentRed,
                    onClick = onDeleteForever,
                    testTag = "trash_delete_${track.id}",
                    modifier = Modifier.weight(1f),
                )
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
