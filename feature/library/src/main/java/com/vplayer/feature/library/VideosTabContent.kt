package com.vplayer.feature.library

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.video.VideoFolder
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoLibraryCache
import com.vplayer.core.data.video.VideoMediaStoreObserver
import com.vplayer.core.data.video.VideoMetadataEditResult
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoResumePolicy
import com.vplayer.core.data.video.VideoScanResult
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.data.video.VideoThumbnailLoader
import com.vplayer.core.data.video.formatVideoFileSize
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.components.formatPlayTimeMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import kotlinx.coroutines.launch

private enum class VideoSubTab {
    ALL,
    FOLDERS,
}

/**
 * Full Videos tab displaying device videos from MediaStore (newest first), folder grouping,
 * search, thumbnails, durations, resume progress indicators, long-press multi-select
 * (Hide in app only, Share, Trash via MediaStore.createTrashRequest), MP4 metadata edit,
 * and separate video watch time. Completely isolated from the audio Room database.
 */
@Composable
internal fun VideosTabContent(
    onOpenVideo: (Uri) -> Unit,
    onPickLocalVideo: () -> Unit,
    videoPlayTimeMs: Long = 0L,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val videoStore = remember(context) { VideoPlaybackStore.getInstance(context) }
    val savedPositions by videoStore.positions.collectAsStateWithLifecycle()
    val hiddenVideos by videoStore.hiddenVideos.collectAsStateWithLifecycle()
    val trashedVideos by videoStore.trashedVideos.collectAsStateWithLifecycle()
    val cachedVideos by VideoLibraryCache.videos.collectAsStateWithLifecycle()
    val videoObserver = remember(context) {
        VideoMediaStoreObserver(context.applicationContext.contentResolver)
    }

    var permissionRevision by remember { mutableIntStateOf(0) }
    var refreshToken by remember { mutableIntStateOf(0) }
    var forceFullScan by remember { mutableStateOf(false) }
    val hasPermission = remember(permissionRevision) {
        MediaPermissionHelper.hasVideoReadPermission(context)
    }

    var isLoading by remember { mutableStateOf(!VideoLibraryCache.hasLoadedOnce) }
    var scanError by remember { mutableStateOf<String?>(null) }

    var subTab by rememberSaveable { mutableStateOf(VideoSubTab.ALL) }
    var selectedFolderPath by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedVideoKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingTrashVideos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }

    var editingMp4Video by remember { mutableStateOf<VideoItem?>(null) }
    var editingMp4Title by remember { mutableStateOf("") }
    var isSavingMp4 by remember { mutableStateOf(false) }
    var pendingMp4EditRetry by remember { mutableStateOf<Pair<VideoItem, String>?>(null) }

    val hiddenKeys = remember(hiddenVideos) {
        hiddenVideos.mapTo(HashSet(hiddenVideos.size)) { it.stableKey }
    }
    val trashedKeys = remember(trashedVideos) {
        trashedVideos.mapTo(HashSet(trashedVideos.size)) { it.video.stableKey }
    }
    val allVideos = remember(cachedVideos, hiddenKeys, trashedKeys) {
        cachedVideos.filter { it.stableKey !in hiddenKeys && it.stableKey !in trashedKeys }
    }

    val videoPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionRevision++
        if (granted) {
            forceFullScan = false
            refreshToken++
        }
    }

    val trashVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val moved = pendingTrashVideos
        pendingTrashVideos = emptyList()
        if (result.resultCode == Activity.RESULT_OK && moved.isNotEmpty()) {
            videoStore.markVideosTrashed(moved)
            selectedVideoKeys = emptySet()
            val movedKeys = moved.mapTo(HashSet(moved.size)) { it.stableKey }
            VideoLibraryCache.update(
                videos = VideoLibraryCache.videos.value.filterNot { it.stableKey in movedKeys },
                newGeneration = VideoLibraryCache.lastGeneration,
            )
            refreshToken++
            scope.launch {
                snackbarHostState.showSnackbar(
                    context.getString(DsR.string.video_trashed_done_fmt, moved.size),
                )
            }
        }
    }

    var pendingMp4IntentSender by remember { mutableStateOf<android.content.IntentSender?>(null) }
    var submitMp4AfterPermission by remember { mutableStateOf<Pair<VideoItem, String>?>(null) }

    fun submitMp4Edit(video: VideoItem, targetTitle: String, allowPermissionPrompt: Boolean = true) {
        if (isSavingMp4) return
        val clean = targetTitle.trim()
        if (clean.isEmpty()) return
        isSavingMp4 = true
        scope.launch {
            val result = VideoScanner.updateVideoMetadata(context, video, clean, store = videoStore)
            isSavingMp4 = false
            when (result) {
                is VideoMetadataEditResult.Success -> {
                    val updated = videoStore.recordVideoMetadataEdit(video, result.updatedVideo)
                    val nextList = VideoScanner.sortNewestFirst(
                        VideoLibraryCache.videos.value.map { existing ->
                            if (existing.stableKey == video.stableKey || (video.id > 0L && existing.id == video.id)) {
                                updated
                            } else {
                                existing
                            }
                        },
                    )
                    VideoLibraryCache.update(
                        videos = nextList,
                        newGeneration = maxOf(VideoLibraryCache.lastGeneration, updated.generationModified),
                    )
                    editingMp4Video = null
                    pendingMp4EditRetry = null
                    snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_saved))
                }
                is VideoMetadataEditResult.PermissionRequired -> {
                    val sender = result.intentSender
                    if (allowPermissionPrompt && sender != null) {
                        pendingMp4EditRetry = video to clean
                        pendingMp4IntentSender = sender
                    } else {
                        pendingMp4EditRetry = null
                        snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
                    }
                }
                is VideoMetadataEditResult.Failure -> {
                    pendingMp4EditRetry = null
                    snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
                }
            }
        }
    }

    val mp4WritePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val retry = pendingMp4EditRetry
        pendingMp4EditRetry = null
        if (result.resultCode == Activity.RESULT_OK && retry != null) {
            submitMp4AfterPermission = retry
        } else if (retry != null) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
            }
        }
    }

    LaunchedEffect(submitMp4AfterPermission) {
        val retry = submitMp4AfterPermission ?: return@LaunchedEffect
        submitMp4AfterPermission = null
        submitMp4Edit(retry.first, retry.second, allowPermissionPrompt = false)
    }

    LaunchedEffect(pendingMp4IntentSender) {
        val sender = pendingMp4IntentSender ?: return@LaunchedEffect
        pendingMp4IntentSender = null
        runCatching {
            mp4WritePermissionLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }.onFailure {
            pendingMp4EditRetry = null
            snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
        }
    }

    // Watch MediaStore.Video with debounce while resumed & catch up on videos added/deleted while closed.
    DisposableEffect(lifecycleOwner, videoObserver, hasPermission) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val nowGranted = MediaPermissionHelper.hasVideoReadPermission(context)
                    if (nowGranted != hasPermission) {
                        permissionRevision++
                    }
                    if (nowGranted) {
                        videoObserver.start(scope) {
                            refreshToken++
                        }
                        refreshToken++
                    }
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    videoObserver.stop()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (hasPermission && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            videoObserver.start(scope) {
                refreshToken++
            }
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            videoObserver.stop()
        }
    }

    // Incremental sync using Android 11+ GENERATION_MODIFIED whenever permission is granted or change detected.
    LaunchedEffect(hasPermission, refreshToken) {
        if (!hasPermission) {
            VideoLibraryCache.clear()
            scanError = null
            isLoading = false
            return@LaunchedEffect
        }
        val showSpinner = !VideoLibraryCache.hasLoadedOnce || cachedVideos.isEmpty()
        if (showSpinner) isLoading = true
        scanError = null
        val useExisting = !forceFullScan && VideoLibraryCache.hasLoadedOnce
        forceFullScan = false
        when (
            val result = VideoScanner.syncVideosIncremental(
                context = context,
                existingVideos = if (useExisting) VideoLibraryCache.videos.value else emptyList(),
                lastGeneration = if (useExisting) VideoLibraryCache.lastGeneration else 0L,
                store = videoStore,
            )
        ) {
            is VideoScanResult.Success -> {
                VideoLibraryCache.update(result.videos, result.newGeneration)
                isLoading = false
            }
            is VideoScanResult.PermissionDenied -> {
                VideoLibraryCache.clear()
                isLoading = false
                permissionRevision++
            }
            is VideoScanResult.Failure -> {
                scanError = result.message
                isLoading = false
            }
        }
    }

    val filteredVideos = remember(allVideos, searchQuery) {
        VideoScanner.filterVideos(allVideos, searchQuery)
    }
    val folders = remember(filteredVideos) {
        VideoScanner.groupIntoFolders(filteredVideos)
    }
    val selectedFolder = remember(folders, selectedFolderPath) {
        selectedFolderPath?.let { path -> folders.firstOrNull { it.path == path } }
    }
    val visibleSelectableVideos = selectedFolder?.videos ?: filteredVideos

    // Prune stale selections whenever visible video list changes.
    LaunchedEffect(allVideos) {
        if (selectedVideoKeys.isEmpty()) return@LaunchedEffect
        val validKeys = allVideos.mapTo(HashSet(allVideos.size)) { it.stableKey }
        val pruned = selectedVideoKeys.filterTo(HashSet()) { it in validKeys }
        if (pruned.size != selectedVideoKeys.size) {
            selectedVideoKeys = pruned
        }
    }

    val selectedVideos = remember(allVideos, selectedVideoKeys) {
        allVideos.filter { it.stableKey in selectedVideoKeys }
    }
    val selectionMode = selectedVideoKeys.isNotEmpty()
    val allVisibleSelected = visibleSelectableVideos.isNotEmpty() &&
        visibleSelectableVideos.all { it.stableKey in selectedVideoKeys }

    // Clear selection first on Back, then folder detail, then search.
    BackHandler(enabled = selectionMode || selectedFolder != null || searchQuery.isNotBlank()) {
        when {
            selectionMode -> selectedVideoKeys = emptySet()
            selectedFolder != null -> selectedFolderPath = null
            searchQuery.isNotBlank() -> searchQuery = ""
        }
    }

    fun toggleSelection(video: VideoItem) {
        selectedVideoKeys = if (video.stableKey in selectedVideoKeys) {
            selectedVideoKeys - video.stableKey
        } else {
            selectedVideoKeys + video.stableKey
        }
    }

    fun startSelection(video: VideoItem) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selectedVideoKeys = selectedVideoKeys + video.stableKey
    }

    fun shareSelectedVideos(videos: List<VideoItem>) {
        if (videos.isEmpty()) return
        val uris = ArrayList(videos.mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() })
        if (uris.isEmpty()) return
        val shareIntent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "video/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val chooser = Intent.createChooser(shareIntent, context.getString(DsR.string.video_action_share))
        runCatching { context.startActivity(chooser) }
        selectedVideoKeys = emptySet()
    }

    fun trashSelectedVideos(videos: List<VideoItem>) {
        if (videos.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_requires_android_11))
            }
            return
        }
        val uris = videos.mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() }
        if (uris.isEmpty()) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_failed))
            }
            return
        }
        val intentSender = runCatching {
            MediaStore.createTrashRequest(context.contentResolver, uris, true).intentSender
        }.getOrNull()
        if (intentSender == null) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_failed))
            }
            return
        }
        pendingTrashVideos = videos
        runCatching {
            trashVideoLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
        }.onFailure {
            pendingTrashVideos = emptyList()
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_failed))
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("videos_tab_content"),
        ) {
            if (!hasPermission) {
                VideoPermissionDeniedState(
                    onGrantPermission = {
                        videoPermissionLauncher.launch(MediaPermissionHelper.requiredVideoReadPermission())
                    },
                    onOpenSettings = {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }
                    },
                    onPickLocalVideo = onPickLocalVideo,
                )
                return@Column
            }

            // Search bar + Refresh button (replaced by selection header when multi-selecting)
            if (selectionMode) {
                VideoSelectionHeaderBar(
                    selectedCount = selectedVideos.size,
                    allSelected = allVisibleSelected,
                    onClear = { selectedVideoKeys = emptySet() },
                    onToggleAll = {
                        selectedVideoKeys = if (allVisibleSelected) {
                            selectedVideoKeys - visibleSelectableVideos.mapTo(HashSet()) { it.stableKey }
                        } else {
                            selectedVideoKeys + visibleSelectableVideos.mapTo(HashSet()) { it.stableKey }
                        }
                    },
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DottedSearchBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        placeholder = stringResource(DsR.string.video_search_placeholder),
                        barTestTag = "video_search_bar",
                        inputTestTag = "video_search_input",
                        clearTestTag = "video_search_clear",
                        clearContentDescription = stringResource(DsR.string.video_cd_clear_search),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = { refreshToken++ },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("video_refresh_button"),
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Refresh),
                            contentDescription = stringResource(DsR.string.lib_cd_refresh),
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Sub-tab pills (All / Folders) + separate watch time badge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NothingPillTab(
                    label = stringResource(DsR.string.video_tab_all),
                    isSelected = subTab == VideoSubTab.ALL && selectedFolder == null,
                    onClick = {
                        subTab = VideoSubTab.ALL
                        selectedFolderPath = null
                    },
                    testTag = "video_subtab_all",
                )
                NothingPillTab(
                    label = stringResource(DsR.string.video_tab_folders),
                    isSelected = subTab == VideoSubTab.FOLDERS || selectedFolder != null,
                    onClick = {
                        subTab = VideoSubTab.FOLDERS
                    },
                    testTag = "video_subtab_folders",
                )
                Spacer(modifier = Modifier.weight(1f))
                if (videoPlayTimeMs > 0L) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.testTag("video_watch_time_badge"),
                    ) {
                        Text(
                            text = stringResource(
                                DsR.string.video_watch_time_fmt,
                                formatPlayTimeMs(videoPlayTimeMs),
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(
                                textDirection = TextDirection.ContentOrLtr,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("video_loading_state"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(32.dp),
                                )
                                Text(
                                    text = stringResource(DsR.string.video_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    scanError != null -> {
                        CenteredStateCard(
                            iconPainter = painterResource(VPlayerUiIcons.Error),
                            title = stringResource(DsR.string.video_error_unsupported_title),
                            subtitle = scanError.orEmpty(),
                            actionLabel = stringResource(DsR.string.ui_retry),
                            onActionClick = { refreshToken++ },
                            testTag = "video_scan_error_state",
                        )
                    }

                    allVideos.isEmpty() -> {
                        CenteredStateCard(
                            iconPainter = painterResource(VPlayerUiIcons.Videocam),
                            title = stringResource(DsR.string.video_empty_title),
                            subtitle = stringResource(DsR.string.video_empty_subtitle),
                            actionLabel = stringResource(DsR.string.video_open_local_button),
                            onActionClick = onPickLocalVideo,
                            testTag = "video_empty_state",
                        )
                    }

                    filteredVideos.isEmpty() -> {
                        CenteredStateCard(
                            iconPainter = painterResource(VPlayerUiIcons.SearchOff),
                            title = stringResource(DsR.string.video_no_results_title),
                            subtitle = stringResource(DsR.string.video_no_results_subtitle, searchQuery),
                            actionLabel = stringResource(DsR.string.video_cd_clear_search),
                            onActionClick = { searchQuery = "" },
                            testTag = "video_no_results_state",
                        )
                    }

                    selectedFolder != null -> {
                        VideoFolderDetailList(
                            folder = selectedFolder,
                            savedPositions = savedPositions,
                            selectionMode = selectionMode,
                            selectedKeys = selectedVideoKeys,
                            onBack = { selectedFolderPath = null },
                            onVideoClick = { video ->
                                if (selectionMode) {
                                    toggleSelection(video)
                                } else {
                                    onOpenVideo(Uri.parse(video.contentUri))
                                }
                            },
                            onVideoLongClick = ::startSelection,
                            onEditMp4 = { video ->
                                editingMp4Video = video
                                editingMp4Title = video.title
                            },
                            bottomPadding = if (selectionMode) 88.dp else 20.dp,
                        )
                    }

                    subTab == VideoSubTab.FOLDERS -> {
                        val foldersListState = rememberLazyListState()
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = foldersListState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("video_folders_list"),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 8.dp,
                                    bottom = if (selectionMode) 88.dp else 20.dp,
                                ),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(folders, key = { it.path }) { folder ->
                                    VideoFolderRow(
                                        folder = folder,
                                        onClick = { selectedFolderPath = folder.path },
                                    )
                                }
                            }
                            VPlayerFastScroller(
                                listState = foldersListState,
                                itemCount = folders.size,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(bottom = if (selectionMode) 88.dp else 0.dp),
                            )
                        }
                    }

                    else -> {
                        val allVideosListState = rememberLazyListState()
                        Box(modifier = Modifier.fillMaxSize()) {
                            LazyColumn(
                                state = allVideosListState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("video_all_list"),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 8.dp,
                                bottom = if (selectionMode) 88.dp else 20.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(filteredVideos, key = { it.stableKey }) { video ->
                                val savedPos = savedPositions[video.stableKey] ?: 0L
                                VideoItemCard(
                                    video = video,
                                    savedPositionMs = savedPos,
                                    selectionMode = selectionMode,
                                    isSelected = video.stableKey in selectedVideoKeys,
                                    onClick = {
                                        if (selectionMode) {
                                            toggleSelection(video)
                                        } else {
                                            onOpenVideo(Uri.parse(video.contentUri))
                                        }
                                    },
                                    onLongClick = { startSelection(video) },
                                    onEditMp4 = {
                                        editingMp4Video = video
                                        editingMp4Title = video.title
                                    },
                                )
                            }
                        }
                            VPlayerFastScroller(
                                listState = allVideosListState,
                                itemCount = filteredVideos.size,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(bottom = if (selectionMode) 88.dp else 0.dp),
                            )
                        }
                    }
                }
            }

            if (selectionMode) {
                VideoSelectionBottomBar(
                    onHide = {
                        val chosen = selectedVideos
                        if (chosen.isNotEmpty()) {
                            videoStore.hideVideos(chosen)
                            selectedVideoKeys = emptySet()
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    context.getString(DsR.string.video_hidden_done_fmt, chosen.size),
                                )
                            }
                        }
                    },
                    onShare = { shareSelectedVideos(selectedVideos) },
                    onDelete = { trashSelectedVideos(selectedVideos) },
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (selectionMode) 84.dp else 12.dp),
        )
    }

    editingMp4Video?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!isSavingMp4) editingMp4Video = null },
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.testTag("mp4_edit_dialog"),
            title = {
                Text(
                    text = stringResource(DsR.string.mp4_edit_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(DsR.string.mp4_edit_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = editingMp4Title,
                        onValueChange = { editingMp4Title = it },
                        singleLine = true,
                        label = { Text(stringResource(DsR.string.mp4_edit_name_label)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mp4_edit_input"),
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { editingMp4Video = null },
                    enabled = !isSavingMp4,
                    modifier = Modifier.testTag("mp4_edit_cancel_button"),
                ) {
                    Text(
                        text = stringResource(DsR.string.ui_cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { submitMp4Edit(target, editingMp4Title) },
                    enabled = !isSavingMp4 && editingMp4Title.isNotBlank(),
                    modifier = Modifier.testTag("mp4_edit_save_button"),
                ) {
                    Text(
                        text = stringResource(DsR.string.mp4_edit_save),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            },
        )
    }
}

@Composable
private fun VideoSelectionHeaderBar(
    selectedCount: Int,
    allSelected: Boolean,
    onClear: () -> Unit,
    onToggleAll: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("video_selection_bar"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onClear,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("video_selection_clear_button"),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Close),
                    contentDescription = stringResource(DsR.string.lib_cd_clear_selection),
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = stringResource(DsR.string.lib_selected_count_fmt, selectedCount),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onToggleAll,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("video_selection_toggle_all_button"),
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
    }
}

@Composable
private fun VideoSelectionBottomBar(
    onHide: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("video_selection_bottom_bar"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VideoBottomActionButton(
                iconRes = VPlayerUiIcons.Hidden,
                label = stringResource(DsR.string.video_action_hide),
                contentColor = MaterialTheme.colorScheme.onBackground,
                borderColor = MaterialTheme.colorScheme.outline,
                onClick = onHide,
                testTag = "video_action_hide",
                modifier = Modifier.weight(1f),
            )
            VideoBottomActionButton(
                iconRes = VPlayerUiIcons.Share,
                label = stringResource(DsR.string.video_action_share),
                contentColor = MaterialTheme.colorScheme.onBackground,
                borderColor = MaterialTheme.colorScheme.outline,
                onClick = onShare,
                testTag = "video_action_share",
                modifier = Modifier.weight(1f),
            )
            VideoBottomActionButton(
                iconRes = VPlayerUiIcons.Trash,
                label = stringResource(DsR.string.video_action_delete),
                contentColor = VPlayerThemeExtras.colors.accentRed,
                borderColor = VPlayerThemeExtras.colors.accentRed,
                onClick = onDelete,
                testTag = "video_action_delete",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun VideoBottomActionButton(
    iconRes: Int,
    label: String,
    contentColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.background,
        shape = CircleShape,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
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

@Composable
private fun VideoFolderDetailList(
    folder: VideoFolder,
    savedPositions: Map<String, Long>,
    selectionMode: Boolean,
    selectedKeys: Set<String>,
    onBack: () -> Unit,
    onVideoClick: (VideoItem) -> Unit,
    onVideoLongClick: (VideoItem) -> Unit,
    onEditMp4: (VideoItem) -> Unit,
    bottomPadding: androidx.compose.ui.unit.Dp,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("video_folder_back_button"),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Back),
                    contentDescription = stringResource(DsR.string.video_cd_back_folders),
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(DsR.string.video_folder_count_fmt, folder.videoCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
        val folderVideosListState = rememberLazyListState()
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            LazyColumn(
                state = folderVideosListState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("video_folder_detail_list"),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 10.dp,
                    bottom = bottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(folder.videos, key = { it.stableKey }) { video ->
                    VideoItemCard(
                        video = video,
                        savedPositionMs = savedPositions[video.stableKey] ?: 0L,
                        selectionMode = selectionMode,
                        isSelected = video.stableKey in selectedKeys,
                        onClick = { onVideoClick(video) },
                        onLongClick = { onVideoLongClick(video) },
                        onEditMp4 = { onEditMp4(video) },
                    )
                }
            }
            VPlayerFastScroller(
                listState = folderVideosListState,
                itemCount = folder.videos.size,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(bottom = bottomPadding),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VideoItemCard(
    video: VideoItem,
    savedPositionMs: Long,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onEditMp4: () -> Unit,
) {
    val resumeFraction = remember(savedPositionMs, video.durationMs) {
        VideoResumePolicy.progressFraction(savedPositionMs, video.durationMs)
    }

    NothingSurfaceCard(
        borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .testTag("video_item_${video.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selectionMode) {
                SelectableCheckBadge(
                    isSelected = isSelected,
                    contentDescription = stringResource(
                        if (isSelected) DsR.string.lib_deselect_all else DsR.string.lib_select_all,
                    ),
                    modifier = Modifier.testTag("video_select_badge_${video.id}"),
                )
            }

            Box(
                modifier = Modifier
                    .width(112.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                VideoThumbnail(
                    video = video,
                    modifier = Modifier.fillMaxSize(),
                )
                Surface(
                    color = Color.Black.copy(alpha = 0.78f),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp),
                ) {
                    Text(
                        text = formatDurationMs(video.durationMs),
                        style = VPlayerThemeExtras.textStyles.duration.copy(
                            textDirection = TextDirection.Ltr,
                        ),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    )
                }
                if (resumeFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color.White.copy(alpha = 0.25f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(resumeFraction)
                                .height(3.dp)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = video.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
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
                        Text(
                            text = "·",
                            style = MaterialTheme.typography.bodySmall,
                            color = VPlayerThemeExtras.colors.textMuted,
                        )
                    }
                    Text(
                        text = formatVideoFileSize(video.sizeBytes),
                        style = MaterialTheme.typography.bodySmall.copy(
                            textDirection = TextDirection.Ltr,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (resumeFraction > 0f) {
                    Text(
                        text = stringResource(
                            DsR.string.video_resume_badge,
                            formatDurationMs(savedPositionMs),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (video.isMp4 && !selectionMode) {
                IconButton(
                    onClick = onEditMp4,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("video_edit_mp4_${video.id}"),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Edit),
                        contentDescription = stringResource(DsR.string.video_cd_edit_mp4),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VideoFolderRow(
    folder: VideoFolder,
    onClick: () -> Unit,
) {
    NothingSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("video_folder_${folder.name}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val preview = folder.latestVideo
                if (preview != null) {
                    VideoThumbnail(video = preview, modifier = Modifier.fillMaxSize())
                } else {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Folder),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(DsR.string.video_folder_count_fmt, folder.videoCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.bodySmall,
                        color = VPlayerThemeExtras.colors.textMuted,
                    )
                    Text(
                        text = formatDurationMs(folder.totalDurationMs),
                        style = VPlayerThemeExtras.textStyles.duration.copy(
                            textDirection = TextDirection.Ltr,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(
                painter = painterResource(VPlayerUiIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun VideoThumbnail(
    video: VideoItem,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(video.stableKey) {
        mutableStateOf<Bitmap?>(VideoThumbnailLoader.getCached(video.stableKey))
    }

    LaunchedEffect(video.stableKey) {
        if (bitmap == null || bitmap?.isRecycled == true) {
            bitmap = VideoThumbnailLoader.loadThumbnail(context, video)
        }
    }

    val currentBitmap = bitmap
    val imageBitmap = remember(currentBitmap) {
        if (currentBitmap != null && !currentBitmap.isRecycled) {
            runCatching { currentBitmap.asImageBitmap() }.getOrNull()
        } else {
            null
        }
    }
    if (imageBitmap != null && currentBitmap != null && !currentBitmap.isRecycled) {
        Image(
            bitmap = imageBitmap,
            contentDescription = video.title,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(VPlayerUiIcons.Videocam),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun VideoPermissionDeniedState(
    onGrantPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onPickLocalVideo: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("video_permission_denied_state"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.VideoLibrary),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
                Text(
                    text = stringResource(DsR.string.video_permission_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(DsR.string.video_permission_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClick = onGrantPermission)
                        .testTag("video_permission_grant_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(DsR.string.video_permission_grant),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClick = onOpenSettings)
                        .testTag("video_permission_settings_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(DsR.string.video_permission_settings),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
                Surface(
                    color = Color.Transparent,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClick = onPickLocalVideo)
                        .testTag("video_pick_local_fallback_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(DsR.string.video_open_local_button),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
