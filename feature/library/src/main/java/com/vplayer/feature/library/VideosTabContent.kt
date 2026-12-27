package com.vplayer.feature.library

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoResumePolicy
import com.vplayer.core.data.video.VideoScanResult
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.data.video.VideoThumbnailLoader
import com.vplayer.core.data.video.formatVideoFileSize
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingSurfaceCard
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.components.formatPlayTimeMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

private enum class VideoSubTab {
    ALL,
    FOLDERS,
}

/**
 * Full Videos tab displaying device videos from MediaStore (newest first), folder grouping,
 * search, thumbnails, durations, resume progress indicators, and separate video watch time.
 * Completely isolated from the audio Room database, stats, and playlists.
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
    val videoStore = remember(context) { VideoPlaybackStore.getInstance(context) }
    val savedPositions by videoStore.positions.collectAsStateWithLifecycle()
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
    val allVideos = cachedVideos

    var subTab by rememberSaveable { mutableStateOf(VideoSubTab.ALL) }
    var selectedFolderPath by rememberSaveable { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val videoPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionRevision++
        if (granted) {
            forceFullScan = false
            refreshToken++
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
                        // Incremental catch-up whenever returning to the app/tab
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
        val showSpinner = !VideoLibraryCache.hasLoadedOnce || allVideos.isEmpty()
        if (showSpinner) isLoading = true
        scanError = null
        val useExisting = !forceFullScan && VideoLibraryCache.hasLoadedOnce
        forceFullScan = false
        when (
            val result = VideoScanner.syncVideosIncremental(
                context = context,
                existingVideos = if (useExisting) VideoLibraryCache.videos.value else emptyList(),
                lastGeneration = if (useExisting) VideoLibraryCache.lastGeneration else 0L,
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

    // Handle Back inside video folder or active video search before leaving the Videos tab.
    BackHandler(enabled = selectedFolder != null || searchQuery.isNotBlank()) {
        when {
            selectedFolder != null -> selectedFolderPath = null
            searchQuery.isNotBlank() -> searchQuery = ""
        }
    }

    Column(
        modifier = modifier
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

        // Search bar + Refresh button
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
                    onBack = { selectedFolderPath = null },
                    onVideoClick = { video -> onOpenVideo(Uri.parse(video.contentUri)) },
                )
            }

            subTab == VideoSubTab.FOLDERS -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("video_folders_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(folders, key = { it.path }) { folder ->
                        VideoFolderRow(
                            folder = folder,
                            onClick = { selectedFolderPath = folder.path },
                        )
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("video_all_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filteredVideos, key = { it.stableKey }) { video ->
                        val savedPos = savedPositions[video.stableKey] ?: 0L
                        VideoItemCard(
                            video = video,
                            savedPositionMs = savedPos,
                            onClick = { onOpenVideo(Uri.parse(video.contentUri)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoFolderDetailList(
    folder: VideoFolder,
    savedPositions: Map<String, Long>,
    onBack: () -> Unit,
    onVideoClick: (VideoItem) -> Unit,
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("video_folder_detail_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(folder.videos, key = { it.stableKey }) { video ->
                VideoItemCard(
                    video = video,
                    savedPositionMs = savedPositions[video.stableKey] ?: 0L,
                    onClick = { onVideoClick(video) },
                )
            }
        }
    }
}

@Composable
private fun VideoItemCard(
    video: VideoItem,
    savedPositionMs: Long,
    onClick: () -> Unit,
) {
    val resumeFraction = remember(savedPositionMs, video.durationMs) {
        VideoResumePolicy.progressFraction(savedPositionMs, video.durationMs)
    }

    NothingSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("video_item_${video.id}"),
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
                    .width(120.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                VideoThumbnail(
                    video = video,
                    modifier = Modifier.fillMaxSize(),
                )
                // Duration badge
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
                // Subtle resume progress bar along thumbnail bottom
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
private fun VideoThumbnail(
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
