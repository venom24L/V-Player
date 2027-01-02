package com.vplayer.feature.library

import android.app.Activity
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.vplayer.core.data.local.mediastore.AudioWriteRequestHelper
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.model.MediaAlbum
import com.vplayer.core.data.model.MediaArtist
import com.vplayer.core.data.model.MediaFolder
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MostPlayedTrack
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.ConfirmDeleteDialog
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.EditTrackInfoDialog
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import androidx.compose.ui.res.pluralStringResource
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.VPlayerThemeStyle
import com.vplayer.core.player.engine.UniformShuffle
import com.vplayer.core.player.model.PlaybackErrorCode
import com.vplayer.core.player.model.PlayerUiState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Stateful entry composable connecting [LibraryViewModel] and platform launchers to [LibraryScreen].
 */
@Composable
fun LibraryRoute(
    viewModel: LibraryViewModel,
    onOpenFullPlayer: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenLocalVideo: (Uri) -> Unit = {},
    suppressPlaybackErrorSnackbar: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val appPrefs by viewModel.appPreferences.collectAsStateWithLifecycle()
    val stablePlayerSnapshotFlow = remember(viewModel) {
        viewModel.playerState
            .map { state ->
                state.copy(positionMs = 0L, durationMs = state.currentTrack?.durationMs ?: 0L)
            }
            .distinctUntilChanged()
    }
    val stablePlayerSnapshot by stablePlayerSnapshotFlow.collectAsStateWithLifecycle(
        initialValue = viewModel.playerState.value.copy(positionMs = 0L),
    )

    // Pause position polling and unregister MediaStore observer whenever the screen leaves resumed state.
    LifecycleResumeEffect(viewModel) {
        viewModel.setUiVisible(true)
        viewModel.onForegroundResumed()
        onPauseOrDispose {
            viewModel.setUiVisible(false)
            viewModel.onForegroundPaused()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionResult(granted)
    }

    var pendingTrashTrackIds by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }

    val trashLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val viewModelPending = viewModel.consumePendingTrashTracks()
        val fallbackIds = pendingTrashTrackIds
        pendingTrashTrackIds = emptyList()
        val tracks = if (viewModelPending.isNotEmpty()) {
            viewModelPending
        } else if (fallbackIds.isNotEmpty()) {
            val content = uiState as? LibraryUiState.Content
            val allTracks = (content?.allAudioTracks ?: content?.tracks).orEmpty()
            val byId = allTracks.associateBy { it.id }
            fallbackIds.mapNotNull { byId[it] }
        } else {
            emptyList()
        }
        if (result.resultCode == Activity.RESULT_OK) {
            if (tracks.isNotEmpty()) {
                viewModel.markTracksTrashedConfirmed(tracks)
                scope.launch {
                    val message = if (tracks.size == 1) {
                        context.getString(DsR.string.lib_msg_moved_to_trash)
                    } else {
                        context.getString(DsR.string.lib_msg_moved_many_to_trash, tracks.size)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            } else {
                viewModel.refreshTrashedMetadata()
            }
        } else {
            viewModel.clearPendingTrashTracks()
        }
    }

    var pendingWriteTrackId by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingWriteTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingWriteFontKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingWriteCoverUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingWriteRemoveCover by rememberSaveable { mutableStateOf(false) }
    var pendingWriteEdgeSoftness by rememberSaveable { mutableStateOf<Float?>(null) }
    var pendingWriteRenameFile by rememberSaveable { mutableStateOf(false) }

    val writeRequestLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val vmPending = viewModel.consumePendingFileTitleEdit()
        val fallbackId = pendingWriteTrackId
        val fallbackTitle = pendingWriteTitle
        val fallbackFont = pendingWriteFontKey
        val fallbackCoverUri = pendingWriteCoverUri
        val fallbackRemoveCover = pendingWriteRemoveCover
        val fallbackSoftness = pendingWriteEdgeSoftness
        val fallbackRenameFile = pendingWriteRenameFile
        pendingWriteTrackId = null
        pendingWriteTitle = null
        pendingWriteFontKey = null
        pendingWriteCoverUri = null
        pendingWriteRemoveCover = false
        pendingWriteEdgeSoftness = null
        pendingWriteRenameFile = false

        val targetTrack = vmPending?.track ?: fallbackId?.let { id ->
            val content = uiState as? LibraryUiState.Content
            val allTracks = (content?.allAudioTracks ?: content?.tracks).orEmpty()
            allTracks.firstOrNull { it.id == id }
        }
        val targetTitle = vmPending?.newTitle ?: fallbackTitle
        val targetFont = vmPending?.fontKey ?: fallbackFont
        val targetCoverUri = vmPending?.pickedCoverUri ?: fallbackCoverUri
        val targetRemoveCover = vmPending?.removeCover ?: fallbackRemoveCover
        val targetSoftness = vmPending?.edgeSoftness ?: fallbackSoftness
        val targetRenameFile = vmPending?.renameFile ?: fallbackRenameFile

        if (result.resultCode == Activity.RESULT_OK && targetTrack != null) {
            val effectiveTitle = targetTitle?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: targetTrack.originalTitle.ifBlank { targetTrack.title }
            val hasCoverEdit = targetRemoveCover || !targetCoverUri.isNullOrBlank()
            if (effectiveTitle.isNotBlank() || hasCoverEdit || targetRenameFile) {
                viewModel.applyTrackTitleToFile(
                    track = targetTrack.copy(
                        contentUri = AudioWriteRequestHelper.toCanonicalAudioUri(targetTrack.contentUri),
                    ),
                    newTitle = effectiveTitle,
                    fontKey = targetFont,
                    pickedCoverUri = targetCoverUri,
                    removeCover = targetRemoveCover,
                    edgeSoftness = targetSoftness,
                    renameFile = targetRenameFile,
                    writePermissionGranted = true,
                )
            } else {
                viewModel.notifyFileEditEmptyName()
            }
        } else if (result.resultCode != Activity.RESULT_OK) {
            viewModel.notifyFileEditPermissionCancelled()
        } else {
            viewModel.notifyFileEditFailed()
        }
    }

    val fileEditMessageResId by viewModel.fileEditMessageResId.collectAsStateWithLifecycle()
    LaunchedEffect(fileEditMessageResId) {
        val resId = fileEditMessageResId ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(context.getString(resId))
        viewModel.clearFileEditMessage()
    }

    var activeRecoverableAction by remember {
        mutableStateOf<LibraryViewModel.PendingRecoverableEditAction?>(null)
    }
    val recoverableEditLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val action = activeRecoverableAction
        activeRecoverableAction = null
        if (action != null) {
            viewModel.onRecoverableEditPermissionResult(
                granted = result.resultCode == Activity.RESULT_OK,
                action = action,
            )
        }
    }
    val pendingRecoverableEdit by viewModel.pendingRecoverableEdit.collectAsStateWithLifecycle()
    LaunchedEffect(pendingRecoverableEdit) {
        val action = pendingRecoverableEdit ?: return@LaunchedEffect
        val consumed = viewModel.consumePendingRecoverableEdit() ?: return@LaunchedEffect
        activeRecoverableAction = consumed
        recoverableEditLauncher.launch(IntentSenderRequest.Builder(consumed.intentSender).build())
    }

    // Zero-permission system video picker (Play Policy compliant — avoids READ_MEDIA_VIDEO).
    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            onOpenLocalVideo(uri)
        }
    }

    LibraryScreen(
        uiState = uiState,
        playerState = stablePlayerSnapshot,
        livePlayerStateFlow = viewModel.playerState,
        showMiniPlayerTotalDuration = appPrefs.showMiniPlayerTotalDuration,
        onToggleMiniPlayerTimeDisplay = viewModel::toggleMiniPlayerTimeDisplay,
        customHomeTitle = appPrefs.customHomeTitle,
        snackbarHostState = snackbarHostState,
        onOpenSettings = onOpenSettings,
        onClearPlayerError = viewModel::clearPlayerError,
        suppressPlaybackErrorSnackbar = suppressPlaybackErrorSnackbar,
        onRequestPermission = {
            permissionLauncher.launch(MediaPermissionHelper.requiredAudioReadPermission())
        },
        onRefresh = { viewModel.refreshLibrary(initial = false) },
        onSelectTab = viewModel::selectTab,
        onSearchQueryChange = viewModel::updateSearchQuery,
        onArtistSearchQueryChange = viewModel::updateArtistSearchQuery,
        onSelectSort = viewModel::updateSortOption,
        onPlayTrack = { tracks, index ->
            if (tracks.getOrNull(index) != null) {
                viewModel.playTrack(
                    tracks = tracks,
                    startIndex = index,
                    source = viewModel.resolveCurrentPlaybackSource(),
                )
                onOpenFullPlayer()
            }
        },
        onPlayAll = { tracks ->
            if (tracks.isNotEmpty()) {
                viewModel.playAll(tracks)
                onOpenFullPlayer()
            }
        },
        onShufflePlay = { tracks ->
            if (tracks.isNotEmpty()) {
                viewModel.shufflePlay(tracks)
                onOpenFullPlayer()
            }
        },
        onPlayNextTracks = { tracks ->
            if (tracks.isNotEmpty()) {
                viewModel.playNext(tracks)
                scope.launch {
                    val message = if (tracks.size == 1) {
                        context.getString(DsR.string.lib_msg_play_next_one)
                    } else {
                        context.getString(DsR.string.lib_msg_play_next_many, tracks.size)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        },
        onOpenArtist = viewModel::openArtist,
        onCloseArtist = viewModel::closeArtist,
        onOpenAlbum = viewModel::openAlbum,
        onCloseAlbum = viewModel::closeAlbum,
        onOpenFolder = viewModel::openFolder,
        onCloseFolder = viewModel::closeFolder,
        onOpenPlaylist = viewModel::openPlaylist,
        onClosePlaylist = viewModel::closePlaylist,
        onOpenFavoritesPlaylist = viewModel::openFavoritesPlaylist,
        onCloseFavoritesPlaylist = viewModel::closeFavoritesPlaylist,
        onOpenMostPlayedPlaylist = viewModel::openMostPlayedPlaylist,
        onCloseMostPlayedPlaylist = viewModel::closeMostPlayedPlaylist,
        onOpenWithLyricsPlaylist = viewModel::openWithLyricsPlaylist,
        onCloseWithLyricsPlaylist = viewModel::closeWithLyricsPlaylist,
        onOpenRecentlyPlayedPlaylist = viewModel::openRecentlyPlayedPlaylist,
        onCloseRecentlyPlayedPlaylist = viewModel::closeRecentlyPlayedPlaylist,
        onSetTracksFavorite = { tracks, isFavorite ->
            if (tracks.isNotEmpty()) {
                viewModel.setTracksFavorite(tracks.map { it.id }, isFavorite)
                scope.launch {
                    val msg = when {
                        isFavorite && tracks.size == 1 ->
                            context.getString(DsR.string.favorites_msg_added_one)
                        isFavorite ->
                            context.getString(DsR.string.favorites_msg_added_many, tracks.size)
                        tracks.size == 1 ->
                            context.getString(DsR.string.favorites_msg_removed_one)
                        else ->
                            context.getString(DsR.string.favorites_msg_removed_many, tracks.size)
                    }
                    snackbarHostState.showSnackbar(msg)
                }
            }
        },
        onRemoveTracksFromPlaylist = { playlist, tracks ->
            viewModel.removeTracksFromPlaylist(playlist.id, tracks.map { it.id })
            scope.launch {
                val msg = if (tracks.size == 1) {
                    context.getString(DsR.string.lib_msg_removed_from_playlist)
                } else {
                    context.getString(DsR.string.lib_msg_removed_many_from_playlist, tracks.size)
                }
                snackbarHostState.showSnackbar(msg)
            }
        },
        tracksListState = viewModel.tracksListState,
        playlistsListState = viewModel.playlistsListState,
        foldersListState = viewModel.foldersListState,
        artistsListState = viewModel.artistsListState,
        albumsListState = viewModel.albumsListState,
        artistDetailListState = viewModel.artistDetailListState,
        albumDetailListState = viewModel.albumDetailListState,
        folderDetailListState = viewModel.folderDetailListState,
        playlistDetailListState = viewModel.playlistDetailListState,
        favoritesDetailListState = viewModel.favoritesDetailListState,
        mostPlayedDetailListState = viewModel.mostPlayedDetailListState,
        withLyricsDetailListState = viewModel.withLyricsDetailListState,
        recentlyPlayedDetailListState = viewModel.recentlyPlayedDetailListState,
        onCreatePlaylist = { name ->
            viewModel.createPlaylist(name)
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_playlist_created, name))
            }
        },
        onAddTrackToPlaylist = { playlist, track ->
            viewModel.addTrackToPlaylist(playlist.id, track.id, playlist.trackCount)
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(DsR.string.lib_msg_added_to_playlist, playlist.name),
                )
            }
        },
        onAddTracksToPlaylist = { playlist, tracks ->
            viewModel.addTracksToPlaylist(playlist.id, tracks.map { it.id }, playlist.trackCount)
            scope.launch {
                val msg = if (tracks.size == 1) {
                    context.getString(DsR.string.lib_msg_added_to_playlist, playlist.name)
                } else {
                    context.getString(DsR.string.lib_msg_added_many_to_playlist, tracks.size, playlist.name)
                }
                snackbarHostState.showSnackbar(msg)
            }
        },
        onDeletePlaylist = { playlist ->
            viewModel.deletePlaylist(playlist.id)
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_playlist_deleted))
            }
        },
        onDeletePlaylists = { playlistsToDelete ->
            if (playlistsToDelete.isNotEmpty()) {
                viewModel.deletePlaylists(playlistsToDelete.map { it.id })
                scope.launch {
                    val msg = if (playlistsToDelete.size == 1) {
                        context.getString(DsR.string.lib_msg_playlist_deleted)
                    } else {
                        context.getString(DsR.string.lib_msg_playlists_deleted_fmt, playlistsToDelete.size)
                    }
                    snackbarHostState.showSnackbar(msg)
                }
            }
        },
        onShareTrack = { track ->
            val ok = LibraryMediaActions.shareTrack(context, track)
            if (!ok) {
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_share_failed))
                }
            }
        },
        onShareTracks = { tracks ->
            val ok = LibraryMediaActions.shareTracks(context, tracks)
            if (!ok) {
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_share_failed))
                }
            }
        },
        onSetRingtone = { track ->
            when (val res = LibraryMediaActions.setAsRingtone(context, track)) {
                RingtoneActionResult.Success -> {
                    scope.launch {
                        snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_ringtone_set))
                    }
                }

                RingtoneActionResult.PermissionRequired -> {
                    LibraryMediaActions.openWriteSettingsScreen(context)
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            context.getString(DsR.string.lib_msg_ringtone_permission),
                        )
                    }
                }

                is RingtoneActionResult.Failure -> {
                    scope.launch { snackbarHostState.showSnackbar(res.message) }
                }
            }
        },
        onHideTrack = { track ->
            viewModel.hideTrack(track.id)
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_track_hidden))
            }
        },
        onHideTracks = { tracks ->
            tracks.forEach { viewModel.hideTrack(it.id) }
            scope.launch {
                val msg = if (tracks.size == 1) {
                    context.getString(DsR.string.lib_msg_track_hidden)
                } else {
                    context.getString(DsR.string.lib_msg_tracks_hidden_fmt, tracks.size)
                }
                snackbarHostState.showSnackbar(msg)
            }
        },
        onDeleteTrack = { track ->
            when (LibraryMediaActions.checkTrashSupport(track)) {
                TrashSupport.SUPPORTED -> {
                    val request = LibraryMediaActions.createTrashRequest(
                        context = context,
                        track = track,
                        moveToTrash = true,
                    )
                    if (request != null) {
                        pendingTrashTrackIds = listOf(track.id)
                        viewModel.setPendingTrashTracks(listOf(track))
                        trashLauncher.launch(request)
                    } else {
                        scope.launch {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_delete_failed))
                        }
                    }
                }

                TrashSupport.UNSUPPORTED_SAF -> {
                    scope.launch {
                        val capability = LibraryMediaActions.inspectSafDeleteCapability(context, track)
                        if (capability.supportsDelete && LibraryMediaActions.deleteSafDocument(context, track)) {
                            viewModel.deleteTrackRecord(track.id)
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_deleted_permanently))
                        } else {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_delete_failed))
                        }
                    }
                }

                TrashSupport.UNSUPPORTED_LEGACY_ANDROID -> {
                    scope.launch {
                        if (LibraryMediaActions.deleteTrackLegacy(context, track)) {
                            viewModel.deleteTrackRecord(track.id)
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_deleted_permanently))
                        } else {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_delete_failed))
                        }
                    }
                }
            }
        },
        onDeleteTracks = { tracks ->
            if (tracks.isNotEmpty()) {
                val trashable = tracks.filter {
                    LibraryMediaActions.checkTrashSupport(it) == TrashSupport.SUPPORTED
                }
                val nonTrashable = tracks.filter {
                    LibraryMediaActions.checkTrashSupport(it) != TrashSupport.SUPPORTED
                }
                if (trashable.isNotEmpty()) {
                    val request = LibraryMediaActions.createTrashRequestForTracks(
                        context = context,
                        tracks = trashable,
                        moveToTrash = true,
                    )
                    if (request != null) {
                        pendingTrashTrackIds = trashable.map { it.id }
                        viewModel.setPendingTrashTracks(trashable)
                        trashLauncher.launch(request)
                    } else {
                        scope.launch {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_delete_failed))
                        }
                    }
                }
                if (nonTrashable.isNotEmpty()) {
                    scope.launch {
                        var deletedCount = 0
                        nonTrashable.forEach { track ->
                            val trackSupport = LibraryMediaActions.checkTrashSupport(track)
                            val deleted = when (trackSupport) {
                                TrashSupport.UNSUPPORTED_SAF -> {
                                    val cap = LibraryMediaActions.inspectSafDeleteCapability(context, track)
                                    cap.supportsDelete && LibraryMediaActions.deleteSafDocument(context, track)
                                }
                                TrashSupport.UNSUPPORTED_LEGACY_ANDROID -> LibraryMediaActions.deleteTrackLegacy(context, track)
                                TrashSupport.SUPPORTED -> false
                            }
                            if (deleted) {
                                viewModel.deleteTrackRecord(track.id)
                                deletedCount++
                            }
                        }
                        if (trashable.isEmpty()) {
                            val message = when {
                                deletedCount == 0 -> context.getString(DsR.string.lib_msg_delete_failed)
                                deletedCount == 1 -> context.getString(DsR.string.lib_msg_deleted_permanently)
                                else -> context.getString(DsR.string.lib_msg_deleted_many_permanently, deletedCount)
                            }
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                }
            }
        },
        onSaveTrackAppearance = { track, customTitle, fontKey, _, pickedCoverUri, removeCover, edgeSoftness, renameFile ->
            val targetTitle = customTitle?.trim().orEmpty()
            val effectiveOriginal = track.originalTitle.ifBlank { track.title }.trim()
            val titleChanged = targetTitle.isNotEmpty() && targetTitle != effectiveOriginal
            val coverChanged = removeCover || !pickedCoverUri.isNullOrBlank()
            val renameRequested = renameFile && targetTitle.isNotEmpty()
            if (!titleChanged && !coverChanged && !renameRequested) {
                // Only in-app font or draw-time edge softness changed; no file rewrite required.
                viewModel.updateTrackAppearance(
                    track = track,
                    customTitle = null,
                    fontKey = fontKey,
                    pickedCoverUri = null,
                    removeCover = false,
                    edgeSoftness = edgeSoftness,
                )
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(DsR.string.edit_info_saved))
                }
            } else if (targetTitle.isEmpty()) {
                viewModel.notifyFileEditEmptyName()
            } else if (AudioWriteRequestHelper.requiresWriteRequest(track)) {
                val pendingIntent = AudioWriteRequestHelper.createWritePendingIntent(context, track)
                if (pendingIntent != null) {
                    pendingWriteTrackId = track.id
                    pendingWriteTitle = targetTitle
                    pendingWriteFontKey = fontKey
                    pendingWriteCoverUri = pickedCoverUri
                    pendingWriteRemoveCover = removeCover
                    pendingWriteEdgeSoftness = edgeSoftness
                    pendingWriteRenameFile = renameRequested
                    viewModel.setPendingFileTitleEdit(
                        track = track,
                        newTitle = targetTitle,
                        fontKey = fontKey,
                        pickedCoverUri = pickedCoverUri,
                        removeCover = removeCover,
                        edgeSoftness = edgeSoftness,
                        renameFile = renameRequested,
                    )
                    writeRequestLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
                } else {
                    viewModel.notifyFileEditFailed()
                }
            } else {
                viewModel.applyTrackTitleToFile(
                    track = track,
                    newTitle = targetTitle,
                    fontKey = fontKey,
                    pickedCoverUri = pickedCoverUri,
                    removeCover = removeCover,
                    edgeSoftness = edgeSoftness,
                    renameFile = renameRequested,
                )
            }
        },
        onResetTrackInfo = { track ->
            viewModel.resetTrackTitleAndFont(track)
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.edit_info_reset_done))
            }
        },
        onTogglePlayPause = viewModel::togglePlayPause,
        onSkipNext = viewModel::skipToNext,
        onOpenFullPlayer = onOpenFullPlayer,
        onOpenLocalVideo = onOpenLocalVideo,
        videoPlayTimeMs = appPrefs.videoPlayTimeMs,
        onPickLocalVideo = {
            videoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
            )
        },
        modifier = modifier,
    )
}

/**
 * Stateless Nothing OS main library screen handling Loading, PermissionDenied, Empty,
 * NoSearchResults, Error, and full Content tabs + persistent Mini Player.
 */
@Composable
fun LibraryScreen(
    uiState: LibraryUiState,
    playerState: PlayerUiState,
    snackbarHostState: SnackbarHostState,
    onRequestPermission: () -> Unit,
    onRefresh: () -> Unit,
    onSelectTab: (LibraryTab) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onArtistSearchQueryChange: (String) -> Unit = {},
    onSelectSort: (TrackSortOption) -> Unit,
    onPlayTrack: (List<MediaTrack>, Int) -> Unit,
    onPlayAll: (List<MediaTrack>) -> Unit = { tracks -> if (tracks.isNotEmpty()) onPlayTrack(tracks, 0) },
    onShufflePlay: (List<MediaTrack>) -> Unit = { tracks -> if (tracks.isNotEmpty()) onPlayTrack(UniformShuffle.weightedShuffleTracks(tracks, fallbackToAllIfEmpty = true), 0) },
    onOpenArtist: (MediaArtist) -> Unit = {},
    onCloseArtist: () -> Unit = {},
    onOpenAlbum: (MediaAlbum) -> Unit = {},
    onCloseAlbum: () -> Unit = {},
    onOpenFolder: (MediaFolder) -> Unit,
    onCloseFolder: () -> Unit,
    onOpenPlaylist: (Playlist) -> Unit = {},
    onClosePlaylist: () -> Unit = {},
    onOpenFavoritesPlaylist: () -> Unit = {},
    onCloseFavoritesPlaylist: () -> Unit = {},
    onOpenMostPlayedPlaylist: () -> Unit = {},
    onCloseMostPlayedPlaylist: () -> Unit = {},
    onOpenWithLyricsPlaylist: () -> Unit = {},
    onCloseWithLyricsPlaylist: () -> Unit = {},
    onOpenRecentlyPlayedPlaylist: () -> Unit = {},
    onCloseRecentlyPlayedPlaylist: () -> Unit = {},
    onSetTracksFavorite: (List<MediaTrack>, Boolean) -> Unit = { _, _ -> },
    onCreatePlaylist: (String) -> Unit,
    onAddTrackToPlaylist: (Playlist, MediaTrack) -> Unit,
    onRemoveTracksFromPlaylist: (Playlist, List<MediaTrack>) -> Unit = { _, _ -> },
    onDeletePlaylist: (Playlist) -> Unit,
    onDeletePlaylists: (List<Playlist>) -> Unit = { list -> list.forEach(onDeletePlaylist) },
    onShareTrack: (MediaTrack) -> Unit,
    onSetRingtone: (MediaTrack) -> Unit,
    onHideTrack: (MediaTrack) -> Unit = {},
    onDeleteTrack: (MediaTrack) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onOpenFullPlayer: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenLocalVideo: (Uri) -> Unit = {},
    videoPlayTimeMs: Long = 0L,
    onPickLocalVideo: () -> Unit = {},
    onClearPlayerError: () -> Unit = {},
    suppressPlaybackErrorSnackbar: Boolean = false,
    livePlayerStateFlow: StateFlow<PlayerUiState>? = null,
    showMiniPlayerTotalDuration: Boolean = false,
    onToggleMiniPlayerTimeDisplay: () -> Unit = {},
    customHomeTitle: String? = null,
    onAddTracksToPlaylist: (Playlist, List<MediaTrack>) -> Unit = { playlist, tracks ->
        tracks.forEach { onAddTrackToPlaylist(playlist, it) }
    },
    onShareTracks: (List<MediaTrack>) -> Unit = { tracks ->
        tracks.firstOrNull()?.let(onShareTrack)
    },
    onHideTracks: (List<MediaTrack>) -> Unit = { tracks ->
        tracks.forEach(onHideTrack)
    },
    onDeleteTracks: (List<MediaTrack>) -> Unit = { tracks ->
        tracks.firstOrNull()?.let(onDeleteTrack)
    },
    onPlayNextTracks: (List<MediaTrack>) -> Unit = {},
    onSaveTrackInfo: (MediaTrack, String?, String?, Boolean) -> Unit = { _, _, _, _ -> },
    onSaveTrackAppearance: ((
        track: MediaTrack,
        customTitle: String?,
        fontKey: String?,
        applyToFile: Boolean,
        pickedCoverUri: String?,
        removeCover: Boolean,
        edgeSoftness: Float?,
        renameFile: Boolean,
    ) -> Unit)? = null,
    onResetTrackInfo: (MediaTrack) -> Unit = {},
    tracksListState: LazyListState = rememberLazyListState(),
    playlistsListState: LazyListState = rememberLazyListState(),
    foldersListState: LazyListState = rememberLazyListState(),
    artistsListState: LazyListState = rememberLazyListState(),
    albumsListState: LazyListState = rememberLazyListState(),
    artistDetailListState: LazyListState = rememberLazyListState(),
    albumDetailListState: LazyListState = rememberLazyListState(),
    folderDetailListState: LazyListState = rememberLazyListState(),
    playlistDetailListState: LazyListState = rememberLazyListState(),
    favoritesDetailListState: LazyListState = rememberLazyListState(),
    mostPlayedDetailListState: LazyListState = rememberLazyListState(),
    withLyricsDetailListState: LazyListState = rememberLazyListState(),
    recentlyPlayedDetailListState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showSortSheet by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var selectedPlaylistIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showTrackMenu by remember { mutableStateOf(false) }
    var trackForInfo by remember { mutableStateOf<MediaTrack?>(null) }
    var trackForEdit by remember { mutableStateOf<MediaTrack?>(null) }
    var tracksForPlaylist by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }
    var playlistForAddingTracks by remember { mutableStateOf<Playlist?>(null) }
    var showAddTracksToFavoritesDialog by remember { mutableStateOf(false) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var tracksPendingDeleteConfirm by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }
    var playlistsPendingDeleteConfirm by remember { mutableStateOf<List<Playlist>>(emptyList()) }

    LaunchedEffect(playerState.errorCode, playerState.errorMessage, suppressPlaybackErrorSnackbar) {
        if (suppressPlaybackErrorSnackbar) return@LaunchedEffect
        val code = playerState.errorCode
        val raw = playerState.errorMessage
        if (code != null || !raw.isNullOrBlank()) {
            val localizedText = when (code) {
                PlaybackErrorCode.FILE_NOT_FOUND ->
                    context.getString(DsR.string.player_error_file_not_found)
                PlaybackErrorCode.UNSUPPORTED_OR_CORRUPTED ->
                    context.getString(DsR.string.player_error_corrupted)
                PlaybackErrorCode.CONNECTION_FAILED ->
                    context.getString(DsR.string.player_error_connection)
                PlaybackErrorCode.GENERIC ->
                    context.getString(DsR.string.player_error_generic)
                null -> raw ?: context.getString(DsR.string.player_error_generic)
            }
            snackbarHostState.showSnackbar(localizedText)
            onClearPlayerError()
        }
    }

    val contentState = uiState as? LibraryUiState.Content
    val currentTab = contentState?.selectedTab ?: LibraryTab.TRACKS
    val currentSort = contentState?.sortOption ?: TrackSortOption()
    val currentSearch = contentState?.searchQuery
        ?: (uiState as? LibraryUiState.NoSearchResults)?.query.orEmpty()
    val playlists = contentState?.playlists.orEmpty()
    val favoriteTracks = contentState?.favoriteTracks.orEmpty()
    val mostPlayedTracks = contentState?.mostPlayedTracks.orEmpty()
    val tracksWithLyrics = contentState?.tracksWithLyrics.orEmpty()
    val recentlyPlayedTracks = contentState?.recentlyPlayedTracks.orEmpty()
    val activePlaylist = contentState?.selectedPlaylist
    val isFavoritesPlaylistSelected = contentState?.isFavoritesPlaylistSelected == true
    val isMostPlayedPlaylistSelected = contentState?.isMostPlayedPlaylistSelected == true
    val isWithLyricsPlaylistSelected = contentState?.isWithLyricsPlaylistSelected == true
    val isRecentlyPlayedPlaylistSelected = contentState?.isRecentlyPlayedPlaylistSelected == true

    val currentVisibleTracks = when {
        contentState == null -> emptyList()
        contentState.selectedTab == LibraryTab.TRACKS -> contentState.tracks
        contentState.selectedTab == LibraryTab.ARTISTS && contentState.selectedArtist != null -> contentState.artistTracks
        contentState.selectedTab == LibraryTab.ALBUMS && contentState.selectedAlbum != null -> contentState.albumTracks
        contentState.selectedTab == LibraryTab.FOLDERS && contentState.selectedFolder != null -> contentState.folderTracks
        contentState.selectedTab == LibraryTab.PLAYLISTS && isMostPlayedPlaylistSelected -> mostPlayedTracks.map { it.track }
        contentState.selectedTab == LibraryTab.PLAYLISTS && isWithLyricsPlaylistSelected -> tracksWithLyrics
        contentState.selectedTab == LibraryTab.PLAYLISTS && isRecentlyPlayedPlaylistSelected -> recentlyPlayedTracks.map { it.track }
        contentState.selectedTab == LibraryTab.PLAYLISTS && isFavoritesPlaylistSelected -> favoriteTracks
        contentState.selectedTab == LibraryTab.PLAYLISTS && contentState.selectedPlaylist != null -> contentState.playlistTracks
        else -> emptyList()
    }
    val selectedTracks = remember(currentVisibleTracks, selectedTrackIds) {
        currentVisibleTracks.filter { it.id in selectedTrackIds }
    }
    val selectedPlaylists = remember(playlists, selectedPlaylistIds) {
        playlists.filter { it.id in selectedPlaylistIds }
    }

    LaunchedEffect(
        currentTab,
        contentState?.selectedArtist?.key,
        contentState?.selectedAlbum?.key,
        contentState?.selectedFolder?.path,
        contentState?.selectedPlaylist?.id,
        isFavoritesPlaylistSelected,
        isMostPlayedPlaylistSelected,
        isWithLyricsPlaylistSelected,
        isRecentlyPlayedPlaylistSelected,
    ) {
        selectedTrackIds = emptySet()
        showTrackMenu = false
        if (currentTab != LibraryTab.PLAYLISTS ||
            contentState?.selectedPlaylist != null ||
            isFavoritesPlaylistSelected ||
            isMostPlayedPlaylistSelected ||
            isWithLyricsPlaylistSelected ||
            isRecentlyPlayedPlaylistSelected
        ) {
            selectedPlaylistIds = emptySet()
        }
        if (currentTab != LibraryTab.PLAYLISTS || contentState?.selectedPlaylist == null) {
            playlistForAddingTracks = null
        }
        if (currentTab != LibraryTab.PLAYLISTS || !isFavoritesPlaylistSelected) {
            showAddTracksToFavoritesDialog = false
        }
    }

    val handleTrackClick: (List<MediaTrack>, Int) -> Unit = { tracks, idx ->
        val clicked = tracks.getOrNull(idx)
        if (selectedTrackIds.isNotEmpty() && clicked != null) {
            selectedTrackIds = if (clicked.id in selectedTrackIds) {
                selectedTrackIds - clicked.id
            } else {
                selectedTrackIds + clicked.id
            }
        } else {
            onPlayTrack(tracks, idx)
        }
    }

    val handleTrackLongClick: (MediaTrack) -> Unit = { track ->
        selectedTrackIds = selectedTrackIds + track.id
    }

    val currentArtistSearch = contentState?.artistSearchQuery.orEmpty()

    BackHandler(
        enabled = selectedTrackIds.isNotEmpty() ||
            selectedPlaylistIds.isNotEmpty() ||
            contentState?.selectedFolder != null ||
            contentState?.selectedArtist != null ||
            contentState?.selectedAlbum != null ||
            contentState?.selectedPlaylist != null ||
            isFavoritesPlaylistSelected ||
            isMostPlayedPlaylistSelected ||
            isWithLyricsPlaylistSelected ||
            isRecentlyPlayedPlaylistSelected ||
            currentTab != LibraryTab.TRACKS ||
            currentSearch.isNotBlank() ||
            currentArtistSearch.isNotBlank(),
    ) {
        when {
            selectedTrackIds.isNotEmpty() -> {
                selectedTrackIds = emptySet()
                showTrackMenu = false
            }
            selectedPlaylistIds.isNotEmpty() -> {
                selectedPlaylistIds = emptySet()
            }
            isRecentlyPlayedPlaylistSelected -> onCloseRecentlyPlayedPlaylist()
            isWithLyricsPlaylistSelected -> onCloseWithLyricsPlaylist()
            isMostPlayedPlaylistSelected -> onCloseMostPlayedPlaylist()
            isFavoritesPlaylistSelected -> onCloseFavoritesPlaylist()
            contentState?.selectedPlaylist != null -> onClosePlaylist()
            contentState?.selectedArtist != null -> onCloseArtist()
            contentState?.selectedAlbum != null -> onCloseAlbum()
            contentState?.selectedFolder != null -> onCloseFolder()
            currentTab == LibraryTab.ARTISTS && currentArtistSearch.isNotBlank() -> onArtistSearchQueryChange("")
            currentTab != LibraryTab.TRACKS -> onSelectTab(LibraryTab.TRACKS)
            currentSearch.isNotBlank() -> onSearchQueryChange("")
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("library_screen"),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (currentTab != LibraryTab.VIDEOS) {
                LiveMiniPlayerHost(
                    fallbackState = playerState,
                    livePlayerStateFlow = livePlayerStateFlow,
                    showTotalDuration = showMiniPlayerTotalDuration,
                    onToggleTimeDisplay = onToggleMiniPlayerTimeDisplay,
                    onTogglePlayPause = onTogglePlayPause,
                    onSkipNext = onSkipNext,
                    onOpenFullPlayer = onOpenFullPlayer,
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            NothingDotGridBackground(modifier = Modifier.fillMaxSize())

            val hasActiveTrackFlow = remember(livePlayerStateFlow) {
                livePlayerStateFlow
                    ?.map { it.currentTrack != null }
                    ?.distinctUntilChanged()
            }
            val liveHasActiveTrack = if (hasActiveTrackFlow != null) {
                val collected by hasActiveTrackFlow.collectAsStateWithLifecycle(
                    initialValue = livePlayerStateFlow?.value?.currentTrack != null,
                )
                collected
            } else {
                playerState.currentTrack != null
            }

            val bodyBottomModifier = if (currentTab == LibraryTab.VIDEOS || !liveHasActiveTrack) {
                Modifier.windowInsetsPadding(WindowInsets.navigationBars)
            } else {
                Modifier.padding(bottom = innerPadding.calculateBottomPadding())
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    )
                    .then(bodyBottomModifier),
            ) {
                val isVelvetTheme = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
                if (isVelvetTheme) {
                    // Distinct VelvetDusk Home header: title pinned to physical right regardless of RTL/LTR
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = VPlayerThemeExtras.spacing.screenHorizontal,
                                    vertical = VPlayerThemeExtras.spacing.rowVerticalPadding,
                                ),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val defaultHomeTitle = stringResource(DsR.string.velvet_home_greeting_title)
                            val displayedHomeTitle = customHomeTitle?.takeIf { it.isNotBlank() } ?: defaultHomeTitle
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = displayedHomeTitle,
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        textDirection = TextDirection.ContentOrRtl,
                                    ),
                                    textAlign = TextAlign.Right,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("library_home_title"),
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                NothingIconButton(
                                    painter = painterResource(VPlayerUiIcons.Refresh),
                                    contentDescription = stringResource(DsR.string.lib_cd_refresh),
                                    visualSize = 42.dp,
                                    iconSize = 20.dp,
                                    onClick = onRefresh,
                                    testTag = "library_refresh_button",
                                )
                                NothingIconButton(
                                    painter = painterResource(VPlayerUiIcons.Settings),
                                    contentDescription = stringResource(DsR.string.settings_cd_open),
                                    visualSize = 42.dp,
                                    iconSize = 20.dp,
                                    onClick = onOpenSettings,
                                    testTag = "library_settings_button",
                                )
                            }
                        }
                    }

                    // Distinct VelvetDusk chip-style tabs (no sliding Nothing pill indicator)
                    val appLayoutDirection = LocalLayoutDirection.current
                    val audioTabs = remember { LibraryTab.entries.filter { it != LibraryTab.VIDEOS } }
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 2.dp)
                                .testTag("library_tabs_bar"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompositionLocalProvider(LocalLayoutDirection provides appLayoutDirection) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    audioTabs.forEach { tab ->
                                        VelvetFilterChipTab(
                                            label = stringResource(tab.labelRes),
                                            iconRes = tab.iconRes,
                                            isSelected = currentTab == tab,
                                            onClick = { onSelectTab(tab) },
                                            testTag = "library_tab_${tab.name.lowercase()}",
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(20.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant)
                                    .testTag("library_tab_videos_divider"),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            VelvetFilterChipTab(
                                label = stringResource(LibraryTab.VIDEOS.labelRes),
                                iconRes = LibraryTab.VIDEOS.iconRes,
                                isSelected = currentTab == LibraryTab.VIDEOS,
                                onClick = { onSelectTab(LibraryTab.VIDEOS) },
                                testTag = "library_tab_videos",
                            )
                        }
                    }
                } else {
                    // Header (NothingDot - brand title pinned to physical right regardless of RTL/LTR)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = VPlayerThemeExtras.spacing.screenHorizontal,
                                    vertical = VPlayerThemeExtras.spacing.rowVerticalPadding,
                                ),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(DsR.string.ui_brand_title),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.testTag("library_home_title"),
                                )
                                NothingStatusDot(
                                    isActive = playerState.isPlaying,
                                    contentDescription = stringResource(DsR.string.lib_cd_playback_status),
                                    size = 8.dp,
                                    pulseWhenActive = true,
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                NothingIconButton(
                                    painter = painterResource(VPlayerUiIcons.Refresh),
                                    contentDescription = stringResource(DsR.string.lib_cd_refresh),
                                    visualSize = 40.dp,
                                    iconSize = 20.dp,
                                    onClick = onRefresh,
                                    testTag = "library_refresh_button",
                                )
                                NothingIconButton(
                                    painter = painterResource(VPlayerUiIcons.Settings),
                                    contentDescription = stringResource(DsR.string.settings_cd_open),
                                    visualSize = 40.dp,
                                    iconSize = 20.dp,
                                    onClick = onOpenSettings,
                                    testTag = "library_settings_button",
                                )
                            }
                        }
                    }

                    // Pill Tabs: sliding white pill indicator drawn inside drawBehind (zero relayout)
                    val animationsEnabled = LocalAnimationsEnabled.current
                    val tabBounds = remember { mutableStateMapOf<LibraryTab, Pair<Float, Float>>() }
                    val activeBounds = if (!currentTab.isComingSoon) tabBounds[currentTab] else null
                    val hasActiveBounds = activeBounds != null
                    val pillLeft = remember { Animatable(0f) }
                    val pillRight = remember { Animatable(0f) }
                    val pillInitialized = remember { mutableStateOf(false) }

                    LaunchedEffect(activeBounds, animationsEnabled) {
                        if (activeBounds == null) return@LaunchedEffect
                        val leftTarget = activeBounds.first
                        val rightTarget = activeBounds.first + activeBounds.second
                        if (!pillInitialized.value || !animationsEnabled) {
                            pillLeft.snapTo(leftTarget)
                            pillRight.snapTo(rightTarget)
                            pillInitialized.value = true
                        } else {
                            val spec = VPlayerMotion.stateFloatSpec(true)
                            launch { pillLeft.animateTo(leftTarget, animationSpec = spec) }
                            launch { pillRight.animateTo(rightTarget, animationSpec = spec) }
                        }
                    }
                    val activePillColor = MaterialTheme.colorScheme.onBackground
                    val appLayoutDirection = LocalLayoutDirection.current
                    val audioTabs = remember { LibraryTab.entries.filter { it != LibraryTab.VIDEOS } }

                    // Outer LTR guarantees the Videos tab stays pinned to the physical far-right edge
                    // in BOTH Arabic (RTL) and English (LTR), separated from audio tabs by a hairline divider.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .testTag("library_tabs_bar"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompositionLocalProvider(LocalLayoutDirection provides appLayoutDirection) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState())
                                        .drawBehind {
                                            if (hasActiveBounds && currentTab != LibraryTab.VIDEOS) {
                                                val left = pillLeft.value
                                                val right = pillRight.value
                                                val width = (right - left).coerceAtLeast(0f)
                                                if (width > 0f) {
                                                    val pillHeight = 34.dp.toPx().coerceAtMost(size.height)
                                                    val top = (size.height - pillHeight) / 2f
                                                    drawRoundRect(
                                                        color = activePillColor,
                                                        topLeft = Offset(x = left, y = top),
                                                        size = Size(width = width, height = pillHeight),
                                                        cornerRadius = CornerRadius(pillHeight / 2f, pillHeight / 2f),
                                                    )
                                                }
                                            }
                                        },
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    audioTabs.forEach { tab ->
                                        val label = stringResource(tab.labelRes)
                                        NothingPillTab(
                                            label = label,
                                            leadingIconRes = tab.iconRes,
                                            isSelected = currentTab == tab,
                                            useExternalIndicator = currentTab != LibraryTab.VIDEOS && hasActiveBounds,
                                            onClick = { onSelectTab(tab) },
                                            modifier = Modifier.onGloballyPositioned { coords ->
                                                val pos = coords.positionInParent().x
                                                val width = coords.size.width.toFloat()
                                                val existing = tabBounds[tab]
                                                if (existing?.first != pos || existing.second != width) {
                                                    tabBounds[tab] = pos to width
                                                }
                                            },
                                            testTag = "library_tab_${tab.name.lowercase()}",
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(22.dp)
                                    .background(MaterialTheme.colorScheme.outline)
                                    .testTag("library_tab_videos_divider"),
                            )
                            Spacer(modifier = Modifier.width(8.dp))

                            NothingPillTab(
                                label = stringResource(LibraryTab.VIDEOS.labelRes),
                                leadingIconRes = LibraryTab.VIDEOS.iconRes,
                                isSelected = currentTab == LibraryTab.VIDEOS,
                                useExternalIndicator = false,
                                onClick = { onSelectTab(LibraryTab.VIDEOS) },
                                testTag = "library_tab_videos",
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Dotted Search Bar + Sort Trigger (shown for track/search views)
                if (uiState !is LibraryUiState.PermissionDenied && currentTab == LibraryTab.TRACKS) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DottedSearchBar(
                            query = currentSearch,
                            onQueryChange = onSearchQueryChange,
                            modifier = Modifier.weight(1f),
                        )
                        NothingIconButton(
                            painter = painterResource(VPlayerUiIcons.Sort),
                            contentDescription = stringResource(DsR.string.lib_cd_sort),
                            visualSize = 44.dp,
                            iconSize = 20.dp,
                            onClick = { showSortSheet = true },
                            testTag = "library_sort_button",
                        )
                        if (currentVisibleTracks.isNotEmpty()) {
                            val allTracksSelected = selectedTracks.size == currentVisibleTracks.size
                            NothingIconButton(
                                painter = painterResource(
                                    if (allTracksSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll,
                                ),
                                contentDescription = stringResource(
                                    if (allTracksSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                ),
                                isActive = allTracksSelected,
                                visualSize = 44.dp,
                                iconSize = 20.dp,
                                onClick = {
                                    selectedTrackIds = if (allTracksSelected) {
                                        emptySet()
                                    } else {
                                        currentVisibleTracks.mapTo(HashSet(currentVisibleTracks.size)) { it.id }
                                    }
                                },
                                testTag = "tracks_select_all_button",
                            )
                        }
                    }
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))

                if (selectedPlaylistIds.isNotEmpty() &&
                    currentTab == LibraryTab.PLAYLISTS &&
                    activePlaylist == null &&
                    !isFavoritesPlaylistSelected &&
                    !isMostPlayedPlaylistSelected &&
                    !isWithLyricsPlaylistSelected &&
                    !isRecentlyPlayedPlaylistSelected &&
                    playlists.isNotEmpty()
                ) {
                    val allPlaylistsSelected = selectedPlaylists.size == playlists.size
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("playlist_selection_bar"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { selectedPlaylistIds = emptySet() },
                                modifier = Modifier.testTag("playlist_selection_clear_button"),
                            ) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.Close),
                                    contentDescription = stringResource(DsR.string.lib_cd_clear_selection),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Text(
                                text = stringResource(DsR.string.lib_selected_count_fmt, selectedPlaylists.size),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    selectedPlaylistIds = if (allPlaylistsSelected) {
                                        emptySet()
                                    } else {
                                        playlists.map { it.id }.toSet()
                                    }
                                },
                                modifier = Modifier.testTag("playlist_selection_toggle_all_button"),
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (allPlaylistsSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll,
                                    ),
                                    contentDescription = stringResource(
                                        if (allPlaylistsSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                    ),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(
                                onClick = { playlistsPendingDeleteConfirm = selectedPlaylists },
                                modifier = Modifier.testTag("selection_delete_playlists_button"),
                            ) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.Trash),
                                    contentDescription = stringResource(DsR.string.lib_cd_delete_selected_playlists),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                } else if (selectedTrackIds.isNotEmpty() && currentVisibleTracks.isNotEmpty()) {
                    val allSelected = selectedTracks.size == currentVisibleTracks.size
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("library_selection_bar"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    selectedTrackIds = emptySet()
                                    showTrackMenu = false
                                },
                                modifier = Modifier.testTag("selection_clear_button"),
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
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    selectedTrackIds = if (allSelected) {
                                        emptySet()
                                    } else {
                                        currentVisibleTracks.map { it.id }.toSet()
                                    }
                                },
                                modifier = Modifier.testTag("selection_toggle_all_button"),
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
                            IconButton(
                                onClick = { showTrackMenu = true },
                                modifier = Modifier.testTag("selection_actions_button"),
                            ) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.More),
                                    contentDescription = stringResource(DsR.string.lib_cd_selection_actions),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                // Body content state switcher
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (uiState) {
                        LibraryUiState.Loading -> LoadingStateView()

                        LibraryUiState.PermissionDenied -> PermissionDeniedStateView(
                            onGrantClick = onRequestPermission,
                        )

                        LibraryUiState.Empty -> EmptyLibraryStateView(
                            onRefreshClick = onRefresh,
                        )

                        is LibraryUiState.NoSearchResults -> NoSearchResultsStateView(
                            query = uiState.query,
                            onClearSearch = { onSearchQueryChange("") },
                        )

                        is LibraryUiState.Error -> ErrorStateView(
                            message = uiState.message,
                            onRetry = onRefresh,
                        )

                        is LibraryUiState.Content -> when (uiState.selectedTab) {
                            LibraryTab.TRACKS -> TracksListContent(
                                tracks = uiState.tracks,
                                activeTrackId = playerState.currentTrack?.id,
                                isPlaying = playerState.isPlaying,
                                enableItemAnimations = uiState.searchQuery.isBlank(),
                                onTrackClick = { idx ->
                                    val clicked = uiState.tracks.getOrNull(idx)
                                    if (clicked != null) {
                                        if (selectedTrackIds.isNotEmpty()) {
                                            selectedTrackIds = if (clicked.id in selectedTrackIds) {
                                                selectedTrackIds - clicked.id
                                            } else {
                                                selectedTrackIds + clicked.id
                                            }
                                        } else {
                                            val fullLibraryQueue = uiState.allAudioTracks.ifEmpty { uiState.tracks }
                                            val libraryIndex = fullLibraryQueue.indexOfFirst { it.id == clicked.id }
                                                .takeIf { it >= 0 }
                                                ?: idx.coerceIn(0, (fullLibraryQueue.size - 1).coerceAtLeast(0))
                                            onPlayTrack(fullLibraryQueue, libraryIndex)
                                        }
                                    }
                                },
                                selectedTrackIds = selectedTrackIds,
                                onTrackLongClick = handleTrackLongClick,
                                listState = tracksListState,
                            )

                            LibraryTab.ARTISTS -> ArtistsContent(
                                artists = uiState.artists,
                                selectedArtist = uiState.selectedArtist,
                                artistTracks = uiState.artistTracks,
                                activeTrackId = playerState.currentTrack?.id,
                                isPlaying = playerState.isPlaying,
                                onOpenArtist = onOpenArtist,
                                onCloseArtist = onCloseArtist,
                                onPlayAll = onPlayAll,
                                onShufflePlay = onShufflePlay,
                                onTrackClick = { idx -> handleTrackClick(uiState.artistTracks, idx) },
                                artistSearchQuery = uiState.artistSearchQuery,
                                onArtistSearchQueryChange = onArtistSearchQueryChange,
                                selectedTrackIds = selectedTrackIds,
                                onTrackLongClick = handleTrackLongClick,
                                onToggleSelectAllTracks = {
                                    val ids = uiState.artistTracks.mapTo(HashSet(uiState.artistTracks.size)) { it.id }
                                    selectedTrackIds = if (ids.isNotEmpty() && ids.all { it in selectedTrackIds }) {
                                        emptySet()
                                    } else {
                                        ids
                                    }
                                },
                                listState = artistsListState,
                                detailListState = artistDetailListState,
                            )

                            LibraryTab.ALBUMS -> AlbumsContent(
                                albums = uiState.albums,
                                selectedAlbum = uiState.selectedAlbum,
                                albumTracks = uiState.albumTracks,
                                activeTrackId = playerState.currentTrack?.id,
                                isPlaying = playerState.isPlaying,
                                onOpenAlbum = onOpenAlbum,
                                onCloseAlbum = onCloseAlbum,
                                onPlayAll = onPlayAll,
                                onShufflePlay = onShufflePlay,
                                onTrackClick = { idx -> handleTrackClick(uiState.albumTracks, idx) },
                                selectedTrackIds = selectedTrackIds,
                                onTrackLongClick = handleTrackLongClick,
                                onToggleSelectAllTracks = {
                                    val ids = uiState.albumTracks.mapTo(HashSet(uiState.albumTracks.size)) { it.id }
                                    selectedTrackIds = if (ids.isNotEmpty() && ids.all { it in selectedTrackIds }) {
                                        emptySet()
                                    } else {
                                        ids
                                    }
                                },
                                listState = albumsListState,
                                detailListState = albumDetailListState,
                            )

                            LibraryTab.FOLDERS -> FoldersContent(
                                folders = uiState.folders,
                                selectedFolder = uiState.selectedFolder,
                                folderTracks = uiState.folderTracks,
                                activeTrackId = playerState.currentTrack?.id,
                                isPlaying = playerState.isPlaying,
                                onOpenFolder = onOpenFolder,
                                onCloseFolder = onCloseFolder,
                                onTrackClick = { idx -> handleTrackClick(uiState.folderTracks, idx) },
                                selectedTrackIds = selectedTrackIds,
                                onTrackLongClick = handleTrackLongClick,
                                onToggleSelectAllTracks = {
                                    val ids = uiState.folderTracks.mapTo(HashSet(uiState.folderTracks.size)) { it.id }
                                    selectedTrackIds = if (ids.isNotEmpty() && ids.all { it in selectedTrackIds }) {
                                        emptySet()
                                    } else {
                                        ids
                                    }
                                },
                                listState = foldersListState,
                                detailListState = folderDetailListState,
                            )

                            LibraryTab.PLAYLISTS -> PlaylistsContent(
                                playlists = uiState.playlists,
                                favoriteTracks = uiState.favoriteTracks,
                                mostPlayedTracks = uiState.mostPlayedTracks,
                                tracksWithLyrics = uiState.tracksWithLyrics,
                                recentlyPlayedTracks = uiState.recentlyPlayedTracks,
                                selectedPlaylist = uiState.selectedPlaylist,
                                isFavoritesPlaylistSelected = uiState.isFavoritesPlaylistSelected,
                                isMostPlayedPlaylistSelected = uiState.isMostPlayedPlaylistSelected,
                                isWithLyricsPlaylistSelected = uiState.isWithLyricsPlaylistSelected,
                                isRecentlyPlayedPlaylistSelected = uiState.isRecentlyPlayedPlaylistSelected,
                                isScanningLyrics = uiState.isScanningLyrics,
                                playlistTracks = uiState.playlistTracks,
                                activeTrackId = playerState.currentTrack?.id,
                                isPlaying = playerState.isPlaying,
                                onOpenPlaylist = { playlist ->
                                    if (selectedPlaylistIds.isNotEmpty()) {
                                        selectedPlaylistIds = if (playlist.id in selectedPlaylistIds) {
                                            selectedPlaylistIds - playlist.id
                                        } else {
                                            selectedPlaylistIds + playlist.id
                                        }
                                    } else {
                                        onOpenPlaylist(playlist)
                                    }
                                },
                                onPlaylistLongClick = { playlist ->
                                    selectedPlaylistIds = selectedPlaylistIds + playlist.id
                                },
                                onClosePlaylist = onClosePlaylist,
                                onOpenFavoritesPlaylist = {
                                    if (selectedPlaylistIds.isEmpty()) {
                                        onOpenFavoritesPlaylist()
                                    }
                                },
                                onCloseFavoritesPlaylist = onCloseFavoritesPlaylist,
                                onOpenMostPlayedPlaylist = {
                                    if (selectedPlaylistIds.isEmpty()) {
                                        onOpenMostPlayedPlaylist()
                                    }
                                },
                                onCloseMostPlayedPlaylist = onCloseMostPlayedPlaylist,
                                onOpenWithLyricsPlaylist = {
                                    if (selectedPlaylistIds.isEmpty()) {
                                        onOpenWithLyricsPlaylist()
                                    }
                                },
                                onCloseWithLyricsPlaylist = onCloseWithLyricsPlaylist,
                                onOpenRecentlyPlayedPlaylist = {
                                    if (selectedPlaylistIds.isEmpty()) {
                                        onOpenRecentlyPlayedPlaylist()
                                    }
                                },
                                onCloseRecentlyPlayedPlaylist = onCloseRecentlyPlayedPlaylist,
                                onPlayAll = onPlayAll,
                                onShufflePlay = onShufflePlay,
                                onTrackClick = { idx ->
                                    val sourceTracks = when {
                                        uiState.isMostPlayedPlaylistSelected -> uiState.mostPlayedTracks.map { it.track }
                                        uiState.isWithLyricsPlaylistSelected -> uiState.tracksWithLyrics
                                        uiState.isRecentlyPlayedPlaylistSelected -> uiState.recentlyPlayedTracks.map { it.track }
                                        uiState.isFavoritesPlaylistSelected -> uiState.favoriteTracks
                                        else -> uiState.playlistTracks
                                    }
                                    handleTrackClick(sourceTracks, idx)
                                },
                                selectedTrackIds = selectedTrackIds,
                                onTrackLongClick = handleTrackLongClick,
                                onToggleSelectAllTracks = {
                                    val sourceTracks = if (uiState.isFavoritesPlaylistSelected) {
                                        uiState.favoriteTracks
                                    } else {
                                        uiState.playlistTracks
                                    }
                                    val ids = sourceTracks.mapTo(HashSet(sourceTracks.size)) { it.id }
                                    selectedTrackIds = if (ids.isNotEmpty() && ids.all { it in selectedTrackIds }) {
                                        emptySet()
                                    } else {
                                        ids
                                    }
                                },
                                onToggleSelectAllPlaylists = {
                                    val ids = uiState.playlists.mapTo(HashSet(uiState.playlists.size)) { it.id }
                                    selectedPlaylistIds = if (ids.isNotEmpty() && ids.all { it in selectedPlaylistIds }) {
                                        emptySet()
                                    } else {
                                        ids
                                    }
                                },
                                selectedPlaylistIds = selectedPlaylistIds,
                                onCreatePlaylistClick = { showCreatePlaylistDialog = true },
                                onAddTracksClick = {
                                    uiState.selectedPlaylist?.let { playlist ->
                                        playlistForAddingTracks = playlist
                                    }
                                },
                                onAddTracksToFavoritesClick = { showAddTracksToFavoritesDialog = true },
                                onRemoveTrackFromPlaylist = { track ->
                                    uiState.selectedPlaylist?.let { playlist ->
                                        onRemoveTracksFromPlaylist(playlist, listOf(track))
                                    }
                                },
                                onRemoveTrackFromFavorites = { track ->
                                    onSetTracksFavorite(listOf(track), false)
                                },
                                listState = playlistsListState,
                                detailListState = playlistDetailListState,
                                favoritesDetailListState = favoritesDetailListState,
                                mostPlayedDetailListState = mostPlayedDetailListState,
                                withLyricsDetailListState = withLyricsDetailListState,
                                recentlyPlayedDetailListState = recentlyPlayedDetailListState,
                            )

                            LibraryTab.VIDEOS -> VideosTabContent(
                                onOpenVideo = onOpenLocalVideo,
                                onPickLocalVideo = onPickLocalVideo,
                                videoPlayTimeMs = videoPlayTimeMs,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSortSheet) {
        SortOptionsBottomSheet(
            currentSort = currentSort,
            onSelectSort = onSelectSort,
            onDismiss = { showSortSheet = false },
        )
    }

    if (showTrackMenu && selectedTracks.isNotEmpty()) {
        val allFavorites = isFavoritesPlaylistSelected || selectedTracks.all { it.isFavorite }
        val removeFromPlaylistAction: (() -> Unit)? = when {
            isFavoritesPlaylistSelected -> {
                {
                    onSetTracksFavorite(selectedTracks, false)
                    selectedTrackIds = emptySet()
                }
            }
            activePlaylist != null -> {
                {
                    onRemoveTracksFromPlaylist(activePlaylist, selectedTracks)
                    selectedTrackIds = emptySet()
                }
            }
            else -> null
        }
        TrackActionsBottomSheet(
            tracks = selectedTracks,
            onPlayNext = {
                onPlayNextTracks(selectedTracks)
                selectedTrackIds = emptySet()
            },
            onToggleFavorite = if (!isFavoritesPlaylistSelected) {
                {
                    onSetTracksFavorite(selectedTracks, !allFavorites)
                    selectedTrackIds = emptySet()
                }
            } else {
                null
            },
            isAllFavorite = allFavorites,
            onAddToPlaylist = {
                tracksForPlaylist = selectedTracks
            },
            onRemoveFromPlaylist = removeFromPlaylistAction,
            onEditInfo = if (selectedTracks.size == 1) {
                {
                    trackForEdit = selectedTracks.firstOrNull()
                    selectedTrackIds = emptySet()
                }
            } else {
                null
            },
            onShare = {
                onShareTracks(selectedTracks)
                selectedTrackIds = emptySet()
            },
            onShowInfo = {
                trackForInfo = selectedTracks.firstOrNull()
                selectedTrackIds = emptySet()
            },
            onSetRingtone = {
                selectedTracks.firstOrNull()?.let(onSetRingtone)
                selectedTrackIds = emptySet()
            },
            onHide = {
                onHideTracks(selectedTracks)
                selectedTrackIds = emptySet()
            },
            onDelete = {
                tracksPendingDeleteConfirm = selectedTracks
            },
            onDismiss = { showTrackMenu = false },
        )
    }

    if (tracksPendingDeleteConfirm.isNotEmpty()) {
        val pending = tracksPendingDeleteConfirm
        val isTrashFlow = pending.all { LibraryMediaActions.checkTrashSupport(it) == TrashSupport.SUPPORTED }
        val title = if (pending.size == 1) {
            stringResource(DsR.string.confirm_delete_track_title)
        } else {
            stringResource(DsR.string.confirm_delete_tracks_title)
        }
        val message = when {
            pending.size == 1 && isTrashFlow ->
                stringResource(DsR.string.confirm_delete_track_trash_msg, pending.first().title)
            pending.size == 1 ->
                stringResource(DsR.string.confirm_delete_track_permanent_msg, pending.first().title)
            isTrashFlow ->
                stringResource(DsR.string.confirm_delete_tracks_trash_msg, pending.size)
            else ->
                stringResource(DsR.string.confirm_delete_tracks_permanent_msg, pending.size)
        }
        ConfirmDeleteDialog(
            title = title,
            message = message,
            dialogTestTag = "track_delete_confirm_dialog",
            confirmTestTag = "track_delete_confirm_button",
            cancelTestTag = "track_delete_cancel_button",
            onConfirm = {
                val confirmedTracks = tracksPendingDeleteConfirm
                tracksPendingDeleteConfirm = emptyList()
                selectedTrackIds = emptySet()
                onDeleteTracks(confirmedTracks)
            },
            onDismiss = { tracksPendingDeleteConfirm = emptyList() },
        )
    }

    if (playlistsPendingDeleteConfirm.isNotEmpty()) {
        val pendingPlaylists = playlistsPendingDeleteConfirm
        val title = if (pendingPlaylists.size == 1) {
            stringResource(DsR.string.confirm_delete_playlist_title)
        } else {
            stringResource(DsR.string.confirm_delete_playlists_title)
        }
        val message = if (pendingPlaylists.size == 1) {
            stringResource(DsR.string.confirm_delete_playlist_msg, pendingPlaylists.first().name)
        } else {
            stringResource(DsR.string.confirm_delete_playlists_msg, pendingPlaylists.size)
        }
        ConfirmDeleteDialog(
            title = title,
            message = message,
            dialogTestTag = "playlist_delete_confirm_dialog",
            confirmTestTag = "playlist_delete_confirm_button",
            cancelTestTag = "playlist_delete_cancel_button",
            onConfirm = {
                val toDelete = playlistsPendingDeleteConfirm
                playlistsPendingDeleteConfirm = emptyList()
                selectedPlaylistIds = emptySet()
                onDeletePlaylists(toDelete)
            },
            onDismiss = { playlistsPendingDeleteConfirm = emptyList() },
        )
    }

    trackForInfo?.let { track ->
        TrackInfoDialog(track = track, onDismiss = { trackForInfo = null })
    }

    trackForEdit?.let { track ->
        EditTrackInfoDialog(
            currentDisplayTitle = track.title,
            originalTitle = track.originalTitle.ifBlank { track.title },
            currentFontKey = track.fontKey,
            currentCoverPath = track.coverPath,
            currentEdgeSoftness = track.edgeSoftness,
            currentEmbeddedContentUri = track.contentUri.takeIf { track.mediaType == com.vplayer.core.data.model.MediaType.AUDIO },
            onSaveWithOptions = { customTitle, fontKey, applyToFile, renameFile, pickedCoverUri, removeCover, edgeSoftness ->
                val handler = onSaveTrackAppearance
                if (handler != null) {
                    handler(
                        track,
                        customTitle,
                        fontKey,
                        applyToFile,
                        pickedCoverUri,
                        removeCover,
                        edgeSoftness,
                        renameFile,
                    )
                } else {
                    onSaveTrackInfo(track, customTitle, fontKey, applyToFile)
                }
            },
            onReset = {
                onResetTrackInfo(track)
            },
            onDismiss = { trackForEdit = null },
        )
    }

    if (tracksForPlaylist.isNotEmpty()) {
        val pendingTracks = tracksForPlaylist
        PlaylistPickerDialog(
            playlists = playlists,
            onSelectPlaylist = { playlist ->
                onAddTracksToPlaylist(playlist, pendingTracks)
                selectedTrackIds = emptySet()
            },
            onCreatePlaylistClick = { showCreatePlaylistDialog = true },
            onDismiss = { tracksForPlaylist = emptyList() },
        )
    }

    if (showCreatePlaylistDialog) {
        CreatePlaylistDialog(
            onConfirm = onCreatePlaylist,
            onDismiss = { showCreatePlaylistDialog = false },
        )
    }

    playlistForAddingTracks?.let { targetPlaylist ->
        val libraryTracks = contentState?.allAudioTracks?.takeIf { it.isNotEmpty() }
            ?: contentState?.tracks.orEmpty()
        val existingIds = remember(contentState?.playlistTracks) {
            contentState?.playlistTracks?.map { it.id }?.toSet().orEmpty()
        }
        PlaylistAddTracksDialog(
            playlistName = targetPlaylist.name,
            libraryTracks = libraryTracks,
            existingTrackIds = existingIds,
            onConfirmAdd = { chosenTracks ->
                onAddTracksToPlaylist(targetPlaylist, chosenTracks)
            },
            onDismiss = { playlistForAddingTracks = null },
        )
    }

    if (showAddTracksToFavoritesDialog) {
        val libraryTracks = contentState?.allAudioTracks?.takeIf { it.isNotEmpty() }
            ?: contentState?.tracks.orEmpty()
        val existingIds = remember(favoriteTracks) {
            favoriteTracks.map { it.id }.toSet()
        }
        PlaylistAddTracksDialog(
            playlistName = stringResource(DsR.string.favorites_playlist_title),
            libraryTracks = libraryTracks,
            existingTrackIds = existingIds,
            onConfirmAdd = { chosenTracks ->
                onSetTracksFavorite(chosenTracks, true)
            },
            onDismiss = { showAddTracksToFavoritesDialog = false },
        )
    }
}

@Composable
internal fun TracksListContent(
    tracks: List<MediaTrack>,
    activeTrackId: Long?,
    isPlaying: Boolean,
    enableItemAnimations: Boolean = true,
    onTrackClick: (Int) -> Unit,
    selectedTrackIds: Set<Long> = emptySet(),
    onTrackLongClick: (MediaTrack) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    onRemoveTrack: ((MediaTrack) -> Unit)? = null,
    removeTrackContentDescription: ((MediaTrack) -> String)? = null,
    removeTrackTestTagPrefix: String? = null,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val useAnimateItem = enableItemAnimations && animationsEnabled
    val selectionMode = selectedTrackIds.isNotEmpty()
    val isVelvet = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("tracks_lazy_column"),
            contentPadding = PaddingValues(top = if (isVelvet) 4.dp else 0.dp, bottom = 16.dp),
        ) {
            itemsIndexed(
                items = tracks,
                key = { _, track -> track.id },
                contentType = { _, _ -> "track" },
            ) { index, track ->
                val itemModifier = if (useAnimateItem) {
                    Modifier.animateItem(
                        fadeInSpec = null, // No fade-in on initial load or scrolling
                        placementSpec = VPlayerMotion.stateIntOffsetSpec(true), // Sort reorder only
                        fadeOutSpec = VPlayerMotion.stateFloatSpec(true), // Delete removal only
                    )
                } else {
                    Modifier
                }
                Column(modifier = itemModifier) {
                    LibraryTrackItemRow(
                        track = track,
                        isActive = track.id == activeTrackId,
                        isPlaying = isPlaying && track.id == activeTrackId,
                        isSelected = track.id in selectedTrackIds,
                        selectionMode = selectionMode,
                        onClick = { onTrackClick(index) },
                        onLongClick = { onTrackLongClick(track) },
                        onRemoveAction = onRemoveTrack?.let { remove -> { remove(track) } },
                        removeContentDescription = removeTrackContentDescription?.invoke(track),
                        removeTestTag = removeTrackTestTagPrefix?.let { prefix -> "${prefix}_${track.id}" },
                    )
                    if (!isVelvet && index < tracks.lastIndex) {
                        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
        ElevatorFastScroller(
            listState = listState,
            itemCount = tracks.size,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

/**
 * Soft rounded chip-style tab for VelvetDusk Home.
 */
@Composable
private fun VelvetFilterChipTab(
    label: String,
    @DrawableRes iconRes: Int? = null,
    isSelected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = if (isSelected) {
        colorScheme.primary
    } else {
        colorScheme.surface
    }
    val contentColor = if (isSelected) {
        colorScheme.onPrimary
    } else {
        colorScheme.onSurfaceVariant
    }
    val border = if (isSelected) {
        null
    } else {
        BorderStroke(1.dp, colorScheme.outline)
    }

    Box(
        modifier = Modifier
            .height(48.dp)
            .widthIn(min = 48.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = containerColor,
            contentColor = contentColor,
            border = border,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(
                    horizontal = if (iconRes != null) 14.dp else 18.dp,
                    vertical = 9.dp,
                ),
            ) {
                if (iconRes != null) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FoldersContent(
    folders: List<MediaFolder>,
    selectedFolder: MediaFolder?,
    folderTracks: List<MediaTrack>,
    activeTrackId: Long?,
    isPlaying: Boolean,
    onOpenFolder: (MediaFolder) -> Unit,
    onCloseFolder: () -> Unit,
    onTrackClick: (Int) -> Unit,
    selectedTrackIds: Set<Long> = emptySet(),
    onTrackLongClick: (MediaTrack) -> Unit = {},
    onToggleSelectAllTracks: (() -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    detailListState: LazyListState = rememberLazyListState(),
) {
    if (selectedFolder != null) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onCloseFolder,
                    modifier = Modifier.testTag("folder_detail_back_button"),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Back),
                        contentDescription = stringResource(DsR.string.lib_cd_back_folders),
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    text = selectedFolder.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onToggleSelectAllTracks != null && folderTracks.isNotEmpty()) {
                    val allSelected = folderTracks.all { it.id in selectedTrackIds }
                    NothingIconButton(
                        painter = painterResource(
                            if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll,
                        ),
                        contentDescription = stringResource(
                            if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                        ),
                        isActive = allSelected,
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = onToggleSelectAllTracks,
                        testTag = "folder_detail_select_all_button",
                    )
                }
            }
            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
            TracksListContent(
                tracks = folderTracks,
                activeTrackId = activeTrackId,
                isPlaying = isPlaying,
                onTrackClick = onTrackClick,
                selectedTrackIds = selectedTrackIds,
                onTrackLongClick = onTrackLongClick,
                listState = detailListState,
            )
        }
        return
    }

    if (folders.isEmpty()) {
        CenteredStateCard(
            iconPainter = painterResource(VPlayerUiIcons.Folder),
            title = stringResource(DsR.string.lib_state_folders_empty_title),
            subtitle = stringResource(DsR.string.lib_state_folders_empty_subtitle),
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("folders_lazy_column"),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            itemsIndexed(
                items = folders,
                key = { _, folder -> folder.path },
                contentType = { _, _ -> "folder" },
            ) { index, folder ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenFolder(folder) }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("folder_row_${folder.path}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                MaterialTheme.shapes.small,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Folder),
                            contentDescription = folder.name,
                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = folder.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${pluralStringResource(DsR.plurals.tracks_count, folder.trackCount, folder.trackCount)} · ${formatDurationMs(folder.totalDurationMs)}",
                            style = VPlayerThemeExtras.textStyles.duration,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (index < folders.lastIndex) {
                    DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        ElevatorFastScroller(
            listState = listState,
            itemCount = folders.size,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistsContent(
    playlists: List<Playlist>,
    favoriteTracks: List<MediaTrack> = emptyList(),
    mostPlayedTracks: List<MostPlayedTrack> = emptyList(),
    tracksWithLyrics: List<MediaTrack> = emptyList(),
    recentlyPlayedTracks: List<MostPlayedTrack> = emptyList(),
    selectedPlaylist: Playlist? = null,
    isFavoritesPlaylistSelected: Boolean = false,
    isMostPlayedPlaylistSelected: Boolean = false,
    isWithLyricsPlaylistSelected: Boolean = false,
    isRecentlyPlayedPlaylistSelected: Boolean = false,
    isScanningLyrics: Boolean = false,
    playlistTracks: List<MediaTrack> = emptyList(),
    activeTrackId: Long? = null,
    isPlaying: Boolean = false,
    onOpenPlaylist: (Playlist) -> Unit = {},
    onPlaylistLongClick: (Playlist) -> Unit = {},
    onClosePlaylist: () -> Unit = {},
    onOpenFavoritesPlaylist: () -> Unit = {},
    onCloseFavoritesPlaylist: () -> Unit = {},
    onOpenMostPlayedPlaylist: () -> Unit = {},
    onCloseMostPlayedPlaylist: () -> Unit = {},
    onOpenWithLyricsPlaylist: () -> Unit = {},
    onCloseWithLyricsPlaylist: () -> Unit = {},
    onOpenRecentlyPlayedPlaylist: () -> Unit = {},
    onCloseRecentlyPlayedPlaylist: () -> Unit = {},
    onPlayAll: (List<MediaTrack>) -> Unit = {},
    onShufflePlay: (List<MediaTrack>) -> Unit = {},
    onTrackClick: (Int) -> Unit = {},
    selectedTrackIds: Set<Long> = emptySet(),
    onTrackLongClick: (MediaTrack) -> Unit = {},
    onToggleSelectAllTracks: (() -> Unit)? = null,
    onToggleSelectAllPlaylists: (() -> Unit)? = null,
    selectedPlaylistIds: Set<Long> = emptySet(),
    onCreatePlaylistClick: () -> Unit,
    onAddTracksClick: () -> Unit = {},
    onAddTracksToFavoritesClick: () -> Unit = {},
    onRemoveTrackFromPlaylist: (MediaTrack) -> Unit = {},
    onRemoveTrackFromFavorites: (MediaTrack) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    detailListState: LazyListState = rememberLazyListState(),
    favoritesDetailListState: LazyListState = rememberLazyListState(),
    mostPlayedDetailListState: LazyListState = rememberLazyListState(),
    withLyricsDetailListState: LazyListState = rememberLazyListState(),
    recentlyPlayedDetailListState: LazyListState = rememberLazyListState(),
) {
    if (isWithLyricsPlaylistSelected) {
        WithLyricsDetailContent(
            tracks = tracksWithLyrics,
            isScanning = isScanningLyrics,
            activeTrackId = activeTrackId,
            isPlaying = isPlaying,
            onBack = onCloseWithLyricsPlaylist,
            onPlayAll = onPlayAll,
            onShufflePlay = onShufflePlay,
            onTrackClick = onTrackClick,
            listState = withLyricsDetailListState,
        )
        return
    }

    if (isRecentlyPlayedPlaylistSelected) {
        RecentlyPlayedDetailContent(
            items = recentlyPlayedTracks,
            activeTrackId = activeTrackId,
            isPlaying = isPlaying,
            onBack = onCloseRecentlyPlayedPlaylist,
            onPlayAll = onPlayAll,
            onShufflePlay = onShufflePlay,
            onTrackClick = onTrackClick,
            listState = recentlyPlayedDetailListState,
        )
        return
    }

    if (isMostPlayedPlaylistSelected) {
        MostPlayedDetailContent(
            items = mostPlayedTracks,
            activeTrackId = activeTrackId,
            isPlaying = isPlaying,
            onBack = onCloseMostPlayedPlaylist,
            onPlayAll = onPlayAll,
            onShufflePlay = onShufflePlay,
            onTrackClick = onTrackClick,
            listState = mostPlayedDetailListState,
        )
        return
    }

    if (isFavoritesPlaylistSelected) {
        val context = LocalContext.current
        val totalDurationMs = remember(favoriteTracks) { favoriteTracks.sumOf { it.durationMs } }
        val coverArtUri = remember(favoriteTracks) { favoriteTracks.firstOrNull { !it.albumArtUri.isNullOrBlank() }?.albumArtUri }
        CollectionDetailContent(
            title = stringResource(DsR.string.favorites_playlist_title),
            subtitle = stringResource(DsR.string.favorites_playlist_subtitle),
            trackCount = favoriteTracks.size,
            totalDurationMs = totalDurationMs,
            artworkUri = coverArtUri,
            backContentDescription = stringResource(DsR.string.favorites_cd_back),
            tracks = favoriteTracks,
            activeTrackId = activeTrackId,
            isPlaying = isPlaying,
            onBack = onCloseFavoritesPlaylist,
            onPlayAll = { onPlayAll(favoriteTracks) },
            onShufflePlay = { onShufflePlay(favoriteTracks) },
            onTrackClick = onTrackClick,
            selectedTrackIds = selectedTrackIds,
            onTrackLongClick = onTrackLongClick,
            onToggleSelectAllTracks = onToggleSelectAllTracks,
            listState = favoritesDetailListState,
            onRemoveTrack = onRemoveTrackFromFavorites,
            removeTrackContentDescription = { track ->
                context.getString(DsR.string.favorites_cd_remove_track, track.title)
            },
            removeTrackTestTagPrefix = "favorites_remove_track",
            onAddTracksClick = onAddTracksToFavoritesClick,
            addTracksLabel = stringResource(DsR.string.lib_playlist_add_tracks),
            emptyContent = {
                CenteredStateCard(
                    iconPainter = painterResource(VPlayerUiIcons.HeartFilled),
                    title = stringResource(DsR.string.favorites_playlist_empty_title),
                    subtitle = stringResource(DsR.string.favorites_playlist_empty_subtitle),
                    testTag = "favorites_playlist_detail_empty",
                )
            },
            testTagPrefix = "favorites_playlist_detail",
        )
        return
    }

    if (selectedPlaylist != null) {
        val context = LocalContext.current
        val totalDurationMs = remember(playlistTracks) { playlistTracks.sumOf { it.durationMs } }
        val coverArtUri = remember(playlistTracks) { playlistTracks.firstOrNull { !it.albumArtUri.isNullOrBlank() }?.albumArtUri }
        CollectionDetailContent(
            title = selectedPlaylist.name,
            subtitle = null,
            trackCount = playlistTracks.size,
            totalDurationMs = totalDurationMs,
            artworkUri = coverArtUri,
            backContentDescription = stringResource(DsR.string.lib_cd_back_playlists),
            tracks = playlistTracks,
            activeTrackId = activeTrackId,
            isPlaying = isPlaying,
            onBack = onClosePlaylist,
            onPlayAll = { onPlayAll(playlistTracks) },
            onShufflePlay = { onShufflePlay(playlistTracks) },
            onTrackClick = onTrackClick,
            selectedTrackIds = selectedTrackIds,
            onTrackLongClick = onTrackLongClick,
            onToggleSelectAllTracks = onToggleSelectAllTracks,
            listState = detailListState,
            onRemoveTrack = onRemoveTrackFromPlaylist,
            removeTrackContentDescription = { track ->
                context.getString(DsR.string.lib_cd_remove_from_playlist, track.title)
            },
            removeTrackTestTagPrefix = "playlist_remove_track",
            onAddTracksClick = onAddTracksClick,
            addTracksLabel = stringResource(DsR.string.lib_playlist_add_tracks),
            emptyContent = {
                CenteredStateCard(
                    iconPainter = painterResource(VPlayerUiIcons.Queue),
                    title = stringResource(DsR.string.lib_playlist_empty_title),
                    subtitle = stringResource(DsR.string.lib_playlist_empty_subtitle),
                    testTag = "playlist_detail_empty",
                )
            },
            testTagPrefix = "playlist_detail",
        )
        return
    }

    val haptic = LocalHapticFeedback.current
    val selectionMode = selectedPlaylistIds.isNotEmpty()
    val hasFavorites = favoriteTracks.isNotEmpty()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(DsR.string.lib_playlists_header),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onToggleSelectAllPlaylists != null && playlists.isNotEmpty()) {
                    val allSelected = playlists.all { it.id in selectedPlaylistIds }
                    NothingIconButton(
                        painter = painterResource(
                            if (allSelected) VPlayerUiIcons.Deselect else VPlayerUiIcons.SelectAll,
                        ),
                        contentDescription = stringResource(
                            if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                        ),
                        isActive = allSelected,
                        visualSize = 40.dp,
                        iconSize = 20.dp,
                        onClick = onToggleSelectAllPlaylists,
                        testTag = "playlists_select_all_button",
                    )
                }
                NothingIconButton(
                    painter = painterResource(VPlayerUiIcons.Add),
                    contentDescription = stringResource(DsR.string.lib_cd_create_playlist),
                    isActive = true,
                    visualSize = 40.dp,
                    iconSize = 20.dp,
                    onClick = onCreatePlaylistClick,
                    testTag = "create_playlist_button",
                )
            }
        }
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

        val favoriteTotalDurationMs = remember(favoriteTracks) { favoriteTracks.sumOf { it.durationMs } }
        val totalItemCount = playlists.size + 3 + if (hasFavorites) 1 else 0
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("playlists_lazy_column"),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                // Always show the smart playlist cards so users can open them and inspect either
                // their live-updating results or their dedicated empty states.
                item(
                    key = "most_played_playlist",
                    contentType = "most_played_playlist",
                ) {
                    MostPlayedPlaylistCard(
                        trackCount = mostPlayedTracks.size,
                        enabled = !selectionMode,
                        onClick = onOpenMostPlayedPlaylist,
                    )
                }

                item(
                    key = "recently_played_playlist",
                    contentType = "recently_played_playlist",
                ) {
                    SmartPlaylistEntryCard(
                        iconPainter = painterResource(VPlayerUiIcons.History),
                        title = stringResource(DsR.string.recently_played_playlist_title),
                        emptySubtitle = stringResource(DsR.string.recently_played_playlist_subtitle),
                        trackCount = recentlyPlayedTracks.size,
                        enabled = !selectionMode,
                        onClick = onOpenRecentlyPlayedPlaylist,
                        testTag = "recently_played_playlist_card",
                    )
                }

                item(
                    key = "with_lyrics_playlist",
                    contentType = "with_lyrics_playlist",
                ) {
                    SmartPlaylistEntryCard(
                        iconPainter = painterResource(VPlayerUiIcons.Lyrics),
                        title = stringResource(DsR.string.with_lyrics_playlist_title),
                        emptySubtitle = stringResource(DsR.string.with_lyrics_playlist_subtitle),
                        trackCount = tracksWithLyrics.size,
                        enabled = !selectionMode,
                        onClick = onOpenWithLyricsPlaylist,
                        testTag = "with_lyrics_playlist_card",
                    )
                    if (hasFavorites || playlists.isNotEmpty()) {
                        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                }

                if (hasFavorites) {
                    item(
                        key = "favorites_playlist",
                        contentType = "favorites_playlist",
                    ) {
                        FavoritesPlaylistCard(
                            trackCount = favoriteTracks.size,
                            totalDurationMs = favoriteTotalDurationMs,
                            enabled = !selectionMode,
                            onClick = onOpenFavoritesPlaylist,
                        )
                        if (playlists.isNotEmpty()) {
                            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                        }
                    }
                }

                if (playlists.isEmpty() && !hasFavorites) {
                    item(
                        key = "playlists_empty_cta",
                        contentType = "playlists_empty_cta",
                    ) {
                        CenteredStateCard(
                            iconPainter = painterResource(VPlayerUiIcons.Queue),
                            title = stringResource(DsR.string.lib_state_playlists_empty_title),
                            subtitle = stringResource(DsR.string.lib_state_playlists_empty_subtitle),
                            actionLabel = stringResource(DsR.string.lib_state_playlists_empty_action),
                            onActionClick = onCreatePlaylistClick,
                        )
                    }
                } else {
                    itemsIndexed(
                        items = playlists,
                        key = { _, playlist -> playlist.id },
                        contentType = { _, _ -> "playlist" },
                    ) { index, playlist ->
                        val isSelected = playlist.id in selectedPlaylistIds
                        val cardModifier = if (isSelected) {
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f), MaterialTheme.shapes.medium)
                                .combinedClickable(
                                    onClick = { onOpenPlaylist(playlist) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onPlaylistLongClick(playlist)
                                    },
                                )
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onOpenPlaylist(playlist) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onPlaylistLongClick(playlist)
                                    },
                                )
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        }

                        Row(
                            modifier = cardModifier.testTag("playlist_row_${playlist.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selectionMode) {
                                SelectableCheckBadge(
                                    isSelected = isSelected,
                                    contentDescription = if (isSelected) {
                                        stringResource(DsR.string.lib_deselect_all)
                                    } else {
                                        stringResource(DsR.string.lib_select_all)
                                    },
                                    modifier = Modifier.testTag("playlist_select_badge_${playlist.id}"),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                                        .border(
                                            1.dp,
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                                            MaterialTheme.shapes.small,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(VPlayerUiIcons.Queue),
                                        contentDescription = playlist.name,
                                        tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = playlist.name,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        textDirection = TextDirection.ContentOrRtl,
                                    ),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = pluralStringResource(DsR.plurals.tracks_count, playlist.trackCount, playlist.trackCount),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (index < playlists.lastIndex && !isSelected) {
                            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
                }
                if (playlists.isNotEmpty()) {
                    ElevatorFastScroller(
                        listState = listState,
                        itemCount = totalItemCount,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
    }
}

@Composable
private fun FavoritesPlaylistCard(
    trackCount: Int,
    totalDurationMs: Long,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val cardShape = MaterialTheme.shapes.large
    val badgeShape = MaterialTheme.shapes.medium
    val pillShape = CircleShape
    val accentColor = MaterialTheme.colorScheme.primary
    val gradientStart = lerp(
        MaterialTheme.colorScheme.surface,
        MaterialTheme.colorScheme.primaryContainer,
        0.45f,
    )
    val gradientBrush = Brush.linearGradient(
        colors = listOf(
            gradientStart,
            MaterialTheme.colorScheme.surface,
        ),
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.55f)
            .clip(cardShape)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("favorites_playlist_card"),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.25.dp, accentColor.copy(alpha = 0.65f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(brush = gradientBrush)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(badgeShape)
                    .background(accentColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.HeartFilled),
                    contentDescription = stringResource(DsR.string.favorites_playlist_title),
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.favorites_playlist_title),
                        style = MaterialTheme.typography.titleMedium.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = pillShape,
                        color = accentColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
                    ) {
                        Text(
                            text = stringResource(DsR.string.favorites_playlist_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = accentColor,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }

                Text(
                    text = "${pluralStringResource(DsR.plurals.tracks_count, trackCount, trackCount)} · ${formatDurationMs(totalDurationMs)}",
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Icon(
                painter = painterResource(VPlayerUiIcons.ChevronRight),
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun LoadingStateView() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("library_state_loading"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.onBackground,
                strokeWidth = 2.dp,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = stringResource(DsR.string.lib_state_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PermissionDeniedStateView(onGrantClick: () -> Unit) {
    CenteredStateCard(
        iconPainter = painterResource(VPlayerUiIcons.Lock),
        title = stringResource(DsR.string.lib_state_permission_title),
        subtitle = stringResource(DsR.string.lib_state_permission_subtitle),
        actionLabel = stringResource(DsR.string.lib_state_permission_action),
        onActionClick = onGrantClick,
        testTag = "library_state_permission_denied",
    )
}

@Composable
private fun EmptyLibraryStateView(onRefreshClick: () -> Unit) {
    CenteredStateCard(
        iconPainter = painterResource(VPlayerUiIcons.MusicNote),
        title = stringResource(DsR.string.lib_state_empty_title),
        subtitle = stringResource(DsR.string.lib_state_empty_subtitle),
        actionLabel = stringResource(DsR.string.lib_state_empty_action),
        onActionClick = onRefreshClick,
        testTag = "library_state_empty",
    )
}

@Composable
private fun NoSearchResultsStateView(
    query: String,
    onClearSearch: () -> Unit,
) {
    CenteredStateCard(
        iconPainter = painterResource(VPlayerUiIcons.SearchOff),
        title = stringResource(DsR.string.lib_state_no_results_title),
        subtitle = stringResource(DsR.string.lib_state_no_results_subtitle, query),
        actionLabel = stringResource(DsR.string.lib_cd_clear_search),
        onActionClick = onClearSearch,
        testTag = "library_state_no_results",
    )
}

@Composable
private fun ErrorStateView(
    message: String,
    onRetry: () -> Unit,
) {
    CenteredStateCard(
        iconPainter = painterResource(VPlayerUiIcons.Refresh),
        title = stringResource(DsR.string.lib_state_error_title),
        subtitle = message,
        actionLabel = stringResource(DsR.string.ui_retry),
        onActionClick = onRetry,
        testTag = "library_state_error",
    )
}

@Composable
internal fun CenteredStateCard(
    icon: ImageVector? = null,
    iconPainter: Painter? = null,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    testTag: String = "library_state_card",
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        iconPainter != null -> Icon(
                            painter = iconPainter,
                            contentDescription = title,
                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                            modifier = Modifier.size(28.dp),
                        )
                        icon != null -> Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = VPlayerThemeExtras.colors.readableAccentOnSurface,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (actionLabel != null && onActionClick != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    NothingPillTab(
                        label = actionLabel,
                        isSelected = true,
                        onClick = onActionClick,
                        testTag = "${testTag}_action",
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveMiniPlayerHost(
    fallbackState: PlayerUiState,
    livePlayerStateFlow: StateFlow<PlayerUiState>?,
    showTotalDuration: Boolean,
    onToggleTimeDisplay: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onOpenFullPlayer: () -> Unit,
) {
    if (livePlayerStateFlow != null) {
        val liveState by livePlayerStateFlow.collectAsStateWithLifecycle()
        MiniPlayerBar(
            playerState = liveState,
            showTotalDuration = showTotalDuration,
            onToggleTimeDisplay = onToggleTimeDisplay,
            onTogglePlayPause = onTogglePlayPause,
            onSkipNext = onSkipNext,
            onOpenFullPlayer = onOpenFullPlayer,
        )
    } else {
        MiniPlayerBar(
            playerState = fallbackState,
            showTotalDuration = showTotalDuration,
            onToggleTimeDisplay = onToggleTimeDisplay,
            onTogglePlayPause = onTogglePlayPause,
            onSkipNext = onSkipNext,
            onOpenFullPlayer = onOpenFullPlayer,
        )
    }
}

@Preview(name = "LibraryScreen - Content RTL", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun LibraryScreenPreview() {
    val sampleTracks = listOf(
        MediaTrack(
            id = 1L,
            title = "Midnight Echo",
            artist = "فنان تجريبي",
            album = "Night",
            folderName = "Music",
            folderPath = "Music",
            durationMs = 225_000L,
            sizeBytes = 6_400_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 100L,
            contentUri = "",
            albumArtUri = null,
        ),
        MediaTrack(
            id = 2L,
            title = "هدوء الليل",
            artist = "Studio Pulse",
            album = "Sessions",
            folderName = "Podcasts",
            folderPath = "Podcasts",
            durationMs = 342_000L,
            sizeBytes = 9_100_000L,
            mimeType = "audio/flac",
            dateAddedSec = 200L,
            contentUri = "",
            albumArtUri = null,
        ),
    )
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
        LibraryScreen(
            uiState = LibraryUiState.Content(tracks = sampleTracks),
            playerState = PlayerUiState(
                currentTrack = sampleTracks.first(),
                isPlaying = true,
                positionMs = 80_000L,
                durationMs = 225_000L,
            ),
            snackbarHostState = remember { SnackbarHostState() },
            onRequestPermission = {},
            onRefresh = {},
            onSelectTab = {},
            onSearchQueryChange = {},
            onSelectSort = {},
            onPlayTrack = { _, _ -> },
            onOpenFolder = {},
            onCloseFolder = {},
            onCreatePlaylist = {},
            onAddTrackToPlaylist = { _, _ -> },
            onDeletePlaylist = {},
            onShareTrack = {},
            onSetRingtone = {},
            onDeleteTrack = {},
            onTogglePlayPause = {},
            onSkipNext = {},
            onOpenFullPlayer = {},
        )
    }
}
