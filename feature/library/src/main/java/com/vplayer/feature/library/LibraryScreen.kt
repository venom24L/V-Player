package com.vplayer.feature.library

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Deselect
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Videocam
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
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
import com.vplayer.core.data.model.Playlist
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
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

    var pendingTrashTracks by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }
    var confirmPermanentDelete by remember { mutableStateOf<Pair<List<MediaTrack>, TrashSupport>?>(null) }

    val trashLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val tracks = pendingTrashTracks
        pendingTrashTracks = emptyList()
        if (result.resultCode == Activity.RESULT_OK && tracks.isNotEmpty()) {
            scope.launch {
                val nowMs = System.currentTimeMillis()
                tracks.forEach { track ->
                    val expiresAtMs = LibraryMediaActions.queryTrashExpiresAtMs(context, track)
                        ?: (nowMs + LibraryMediaActions.DEFAULT_TRASH_RETENTION_MS)
                    viewModel.markTrackTrashed(
                        trackId = track.id,
                        trashedAtMs = nowMs,
                        expiresAtMs = expiresAtMs,
                    )
                }
                val message = if (tracks.size == 1) {
                    context.getString(DsR.string.lib_msg_moved_to_trash)
                } else {
                    context.getString(DsR.string.lib_msg_moved_many_to_trash, tracks.size)
                }
                snackbarHostState.showSnackbar(message)
            }
        }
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
        onSelectSort = viewModel::updateSortOption,
        onPlayTrack = { tracks, index ->
            if (tracks.getOrNull(index) != null) {
                viewModel.playTrack(tracks, index)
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
            tracks.forEachIndexed { offset, track ->
                viewModel.addTrackToPlaylist(playlist.id, track.id, playlist.trackCount + offset)
            }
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
            when (val support = LibraryMediaActions.checkTrashSupport(track)) {
                TrashSupport.SUPPORTED -> {
                    val request = LibraryMediaActions.createTrashRequest(
                        context = context,
                        track = track,
                        moveToTrash = true,
                    )
                    if (request != null) {
                        pendingTrashTracks = listOf(track)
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
                        if (capability.supportsDelete) {
                            confirmPermanentDelete = listOf(track) to support
                        } else {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_delete_failed))
                        }
                    }
                }

                TrashSupport.UNSUPPORTED_LEGACY_ANDROID -> {
                    confirmPermanentDelete = listOf(track) to support
                }
            }
        },
        onDeleteTracks = { tracks ->
            if (tracks.isNotEmpty()) {
                val trashable = tracks.filter {
                    LibraryMediaActions.checkTrashSupport(it) == TrashSupport.SUPPORTED
                }
                if (trashable.size == tracks.size) {
                    val request = LibraryMediaActions.createTrashRequestForTracks(
                        context = context,
                        tracks = trashable,
                        moveToTrash = true,
                    )
                    if (request != null) {
                        pendingTrashTracks = trashable
                        trashLauncher.launch(request)
                    } else {
                        scope.launch {
                            snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_delete_failed))
                        }
                    }
                } else {
                    val firstUnsupported = tracks.firstOrNull {
                        LibraryMediaActions.checkTrashSupport(it) != TrashSupport.SUPPORTED
                    } ?: tracks.first()
                    val support = LibraryMediaActions.checkTrashSupport(firstUnsupported)
                    if (support == TrashSupport.UNSUPPORTED_SAF) {
                        scope.launch {
                            val capability = LibraryMediaActions.inspectSafDeleteCapability(context, firstUnsupported)
                            if (capability.supportsDelete) {
                                confirmPermanentDelete = tracks to support
                            } else {
                                snackbarHostState.showSnackbar(context.getString(DsR.string.lib_msg_delete_failed))
                            }
                        }
                    } else {
                        confirmPermanentDelete = tracks to support
                    }
                }
            }
        },
        onTogglePlayPause = viewModel::togglePlayPause,
        onSkipNext = viewModel::skipToNext,
        onOpenFullPlayer = onOpenFullPlayer,
        onPickLocalVideo = {
            videoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
            )
        },
        modifier = modifier,
    )

    confirmPermanentDelete?.let { (tracks, support) ->
        val label = if (tracks.size == 1) {
            tracks.first().title
        } else {
            context.getString(DsR.string.lib_selected_count_fmt, tracks.size)
        }
        PermanentDeleteWarningDialog(
            trackTitle = label,
            isSafUnsupported = support == TrashSupport.UNSUPPORTED_SAF,
            onConfirm = {
                confirmPermanentDelete = null
                scope.launch {
                    var deletedCount = 0
                    tracks.forEach { track ->
                        val trackSupport = LibraryMediaActions.checkTrashSupport(track)
                        val deleted = if (trackSupport == TrashSupport.UNSUPPORTED_SAF) {
                            LibraryMediaActions.deleteSafDocument(context, track)
                        } else {
                            LibraryMediaActions.deleteTrackLegacy(context, track)
                        }
                        if (deleted) {
                            viewModel.deleteTrackRecord(track.id)
                            deletedCount++
                        }
                    }
                    val message = when {
                        deletedCount == 0 -> context.getString(DsR.string.lib_msg_delete_failed)
                        deletedCount == 1 -> context.getString(DsR.string.lib_msg_deleted_permanently)
                        else -> context.getString(DsR.string.lib_msg_deleted_many_permanently, deletedCount)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            },
            onDismiss = { confirmPermanentDelete = null },
        )
    }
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
    onSelectSort: (TrackSortOption) -> Unit,
    onPlayTrack: (List<MediaTrack>, Int) -> Unit,
    onPlayAll: (List<MediaTrack>) -> Unit = { tracks -> if (tracks.isNotEmpty()) onPlayTrack(tracks, 0) },
    onShufflePlay: (List<MediaTrack>) -> Unit = { tracks -> if (tracks.isNotEmpty()) onPlayTrack(tracks.shuffled(), 0) },
    onOpenArtist: (MediaArtist) -> Unit = {},
    onCloseArtist: () -> Unit = {},
    onOpenAlbum: (MediaAlbum) -> Unit = {},
    onCloseAlbum: () -> Unit = {},
    onOpenFolder: (MediaFolder) -> Unit,
    onCloseFolder: () -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onAddTrackToPlaylist: (Playlist, MediaTrack) -> Unit,
    onDeletePlaylist: (Playlist) -> Unit,
    onShareTrack: (MediaTrack) -> Unit,
    onSetRingtone: (MediaTrack) -> Unit,
    onHideTrack: (MediaTrack) -> Unit = {},
    onDeleteTrack: (MediaTrack) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onOpenFullPlayer: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onPickLocalVideo: () -> Unit = {},
    onClearPlayerError: () -> Unit = {},
    suppressPlaybackErrorSnackbar: Boolean = false,
    livePlayerStateFlow: StateFlow<PlayerUiState>? = null,
    showMiniPlayerTotalDuration: Boolean = false,
    onToggleMiniPlayerTimeDisplay: () -> Unit = {},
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
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showSortSheet by remember { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showTrackMenu by remember { mutableStateOf(false) }
    var trackForInfo by remember { mutableStateOf<MediaTrack?>(null) }
    var tracksForPlaylist by remember { mutableStateOf<List<MediaTrack>>(emptyList()) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }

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

    val currentVisibleTracks = when {
        contentState == null -> emptyList()
        contentState.selectedTab == LibraryTab.TRACKS -> contentState.tracks
        contentState.selectedTab == LibraryTab.ARTISTS && contentState.selectedArtist != null -> contentState.artistTracks
        contentState.selectedTab == LibraryTab.ALBUMS && contentState.selectedAlbum != null -> contentState.albumTracks
        contentState.selectedTab == LibraryTab.FOLDERS && contentState.selectedFolder != null -> contentState.folderTracks
        else -> emptyList()
    }
    val selectedTracks = remember(currentVisibleTracks, selectedTrackIds) {
        currentVisibleTracks.filter { it.id in selectedTrackIds }
    }

    LaunchedEffect(
        currentTab,
        contentState?.selectedArtist?.key,
        contentState?.selectedAlbum?.key,
        contentState?.selectedFolder?.path,
    ) {
        selectedTrackIds = emptySet()
        showTrackMenu = false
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
        showTrackMenu = true
    }

    BackHandler(
        enabled = selectedTrackIds.isNotEmpty() ||
            contentState?.selectedFolder != null ||
            contentState?.selectedArtist != null ||
            contentState?.selectedAlbum != null,
    ) {
        when {
            selectedTrackIds.isNotEmpty() -> {
                selectedTrackIds = emptySet()
                showTrackMenu = false
            }
            contentState?.selectedArtist != null -> onCloseArtist()
            contentState?.selectedAlbum != null -> onCloseAlbum()
            contentState?.selectedFolder != null -> onCloseFolder()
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
            LiveMiniPlayerHost(
                fallbackState = playerState,
                livePlayerStateFlow = livePlayerStateFlow,
                showTotalDuration = showMiniPlayerTotalDuration,
                onToggleTimeDisplay = onToggleMiniPlayerTimeDisplay,
                onTogglePlayPause = onTogglePlayPause,
                onSkipNext = onSkipNext,
                onOpenFullPlayer = onOpenFullPlayer,
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            NothingDotGridBackground(modifier = Modifier.fillMaxSize())

            val bodyBottomModifier = if (playerState.currentTrack == null) {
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
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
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
                        )
                        NothingStatusDot(
                            isActive = playerState.isPlaying,
                            contentDescription = stringResource(DsR.string.lib_cd_playback_status),
                            size = 8.dp,
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        NothingIconButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = stringResource(DsR.string.lib_cd_refresh),
                            visualSize = 40.dp,
                            iconSize = 20.dp,
                            onClick = onRefresh,
                            testTag = "library_refresh_button",
                        )
                        NothingIconButton(
                            icon = Icons.Rounded.Settings,
                            contentDescription = stringResource(DsR.string.settings_cd_open),
                            visualSize = 40.dp,
                            iconSize = 20.dp,
                            onClick = onOpenSettings,
                            testTag = "library_settings_button",
                        )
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .drawBehind {
                            if (hasActiveBounds) {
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
                    val comingSoonText = stringResource(DsR.string.lib_coming_soon_suffix)
                    LibraryTab.entries.forEach { tab ->
                        val baseLabel = stringResource(tab.labelRes)
                        val label = if (tab.isComingSoon) {
                            stringResource(DsR.string.lib_tab_coming_soon_fmt, baseLabel, comingSoonText)
                        } else {
                            baseLabel
                        }
                        val baseModifier = if (tab.isComingSoon) Modifier.alpha(0.45f) else Modifier
                        NothingPillTab(
                            label = label,
                            isSelected = currentTab == tab && !tab.isComingSoon,
                            useExternalIndicator = !tab.isComingSoon && hasActiveBounds,
                            onClick = { onSelectTab(tab) },
                            modifier = baseModifier.onGloballyPositioned { coords ->
                                if (!tab.isComingSoon) {
                                    val pos = coords.positionInParent().x
                                    val width = coords.size.width.toFloat()
                                    val existing = tabBounds[tab]
                                    if (existing?.first != pos || existing.second != width) {
                                        tabBounds[tab] = pos to width
                                    }
                                }
                            },
                            testTag = "library_tab_${tab.name.lowercase()}",
                        )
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
                            icon = Icons.AutoMirrored.Rounded.Sort,
                            contentDescription = stringResource(DsR.string.lib_cd_sort),
                            visualSize = 44.dp,
                            iconSize = 20.dp,
                            onClick = { showSortSheet = true },
                            testTag = "library_sort_button",
                        )
                    }
                }

                DottedDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))

                if (selectedTrackIds.isNotEmpty() && currentVisibleTracks.isNotEmpty()) {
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
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(DsR.string.lib_cd_clear_selection),
                                    tint = MaterialTheme.colorScheme.onBackground,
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
                                    imageVector = if (allSelected) {
                                        Icons.Rounded.Deselect
                                    } else {
                                        Icons.Rounded.SelectAll
                                    },
                                    contentDescription = stringResource(
                                        if (allSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                                    ),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                )
                            }
                            IconButton(
                                onClick = { showTrackMenu = true },
                                modifier = Modifier.testTag("selection_actions_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(DsR.string.lib_cd_selection_actions),
                                    tint = MaterialTheme.colorScheme.primary,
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
                                onTrackClick = { idx -> handleTrackClick(uiState.tracks, idx) },
                                selectedTrackIds = selectedTrackIds,
                                onTrackLongClick = handleTrackLongClick,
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
                                selectedTrackIds = selectedTrackIds,
                                onTrackLongClick = handleTrackLongClick,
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
                            )

                            LibraryTab.PLAYLISTS -> PlaylistsContent(
                                playlists = uiState.playlists,
                                onCreatePlaylistClick = { showCreatePlaylistDialog = true },
                                onDeletePlaylist = onDeletePlaylist,
                            )

                            LibraryTab.VIDEOS -> VideosComingSoonStateView(
                                onPickLocalVideo = onPickLocalVideo,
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
        TrackActionsBottomSheet(
            tracks = selectedTracks,
            onPlayNext = {
                onPlayNextTracks(selectedTracks)
                selectedTrackIds = emptySet()
            },
            onAddToPlaylist = {
                tracksForPlaylist = selectedTracks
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
                onDeleteTracks(selectedTracks)
                selectedTrackIds = emptySet()
            },
            onDismiss = { showTrackMenu = false },
        )
    }

    trackForInfo?.let { track ->
        TrackInfoDialog(track = track, onDismiss = { trackForInfo = null })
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
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val useAnimateItem = enableItemAnimations && animationsEnabled
    val selectionMode = selectedTrackIds.isNotEmpty()
    val listState = rememberLazyListState()

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("tracks_lazy_column"),
            contentPadding = PaddingValues(bottom = 16.dp),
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
                    )
                    if (index < tracks.lastIndex) {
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
) {
    if (selectedFolder != null) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onCloseFolder) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(DsR.string.lib_cd_back_folders),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = selectedFolder.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
            TracksListContent(
                tracks = folderTracks,
                activeTrackId = activeTrackId,
                isPlaying = isPlaying,
                onTrackClick = onTrackClick,
                selectedTrackIds = selectedTrackIds,
                onTrackLongClick = onTrackLongClick,
            )
        }
        return
    }

    if (folders.isEmpty()) {
        CenteredStateCard(
            icon = Icons.Rounded.FolderOpen,
            title = stringResource(DsR.string.lib_state_folders_empty_title),
            subtitle = stringResource(DsR.string.lib_state_folders_empty_subtitle),
        )
        return
    }

    val listState = rememberLazyListState()
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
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
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = folder.name,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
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

@Composable
private fun PlaylistsContent(
    playlists: List<Playlist>,
    onCreatePlaylistClick: () -> Unit,
    onDeletePlaylist: (Playlist) -> Unit,
) {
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
            )
            NothingIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = stringResource(DsR.string.lib_cd_create_playlist),
                isActive = true,
                visualSize = 40.dp,
                iconSize = 20.dp,
                onClick = onCreatePlaylistClick,
                testTag = "create_playlist_button",
            )
        }
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))

        if (playlists.isEmpty()) {
            CenteredStateCard(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                title = stringResource(DsR.string.lib_state_playlists_empty_title),
                subtitle = stringResource(DsR.string.lib_state_playlists_empty_subtitle),
                actionLabel = stringResource(DsR.string.lib_state_playlists_empty_action),
                onActionClick = onCreatePlaylistClick,
            )
        } else {
            val listState = rememberLazyListState()
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    itemsIndexed(
                        items = playlists,
                        key = { _, playlist -> playlist.id },
                        contentType = { _, _ -> "playlist" },
                    ) { index, playlist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = playlist.name,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = playlist.name,
                                    style = MaterialTheme.typography.titleMedium,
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
                            IconButton(onClick = { onDeletePlaylist(playlist) }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(DsR.string.lib_cd_delete_playlist, playlist.name),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        if (index < playlists.lastIndex) {
                            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
                ElevatorFastScroller(
                    listState = listState,
                    itemCount = playlists.size,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }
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
        icon = Icons.Rounded.Lock,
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
        icon = Icons.Rounded.MusicNote,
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
        icon = Icons.Rounded.SearchOff,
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
        icon = Icons.Rounded.Refresh,
        title = stringResource(DsR.string.lib_state_error_title),
        subtitle = message,
        actionLabel = stringResource(DsR.string.ui_retry),
        onActionClick = onRetry,
        testTag = "library_state_error",
    )
}

@Composable
private fun VideosComingSoonStateView(
    onPickLocalVideo: () -> Unit = {},
) {
    CenteredStateCard(
        icon = Icons.Rounded.Videocam,
        title = stringResource(DsR.string.lib_state_videos_title),
        subtitle = stringResource(DsR.string.lib_state_videos_subtitle),
        actionLabel = stringResource(DsR.string.video_open_local_button),
        onActionClick = onPickLocalVideo,
        testTag = "library_state_videos_soon",
    )
}

@Composable
internal fun CenteredStateCard(
    icon: ImageVector,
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
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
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
