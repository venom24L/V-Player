package com.vplayer.feature.video

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentSender
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.vplayer.core.data.local.mediastore.MediaPermissionHelper
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.data.video.VideoLibraryCache
import com.vplayer.core.data.video.VideoMetadataEditResult
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoScanResult
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.PlayTimeTracker
import com.vplayer.core.player.engine.PlayerController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lazy Hilt entry point resolved ONLY when [VideoPlayerRoute] enters composition.
 * Uses a dedicated standalone ExoPlayer so video playback never modifies the music queue.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface VideoPlayerEntryPoint {
    fun playerController(): PlayerController
    fun appPreferencesStore(): AppPreferencesStore
}

/**
 * Fullscreen standalone Media3 video player:
 * - Pauses music via [PlayerController.pauseForExternalVideo] without clearing the music queue.
 * - Uses an isolated ExoPlayer instance so videos never enter music Room tables, stats, or playlists.
 * - Tracks real active video watch time separately in [AppPreferencesStore.videoPlayTimeMs].
 * - Saves resume positions synchronously in [VideoPlaybackStore] on pause, app exit, switch, and dispose.
 * - Delegates gestures, swipe-down dismiss, swipe-up playlist sheet, and top 3-dot overflow menu
 *   to [VideoPlayerContent].
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerRoute(
    videoUri: Uri,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val entryPoint = remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                VideoPlayerEntryPoint::class.java,
            )
        }.onFailure { t ->
            AppErrorLog.record("VideoPlayer", "Failed resolving VideoPlayerEntryPoint", t)
        }.getOrNull()
    }
    val musicPlayerController = entryPoint?.playerController()
    val appPreferencesStore = entryPoint?.appPreferencesStore()
    val videoStore = remember(context) { VideoPlaybackStore.getInstance(context) }

    var currentVideoUri by remember(videoUri) { mutableStateOf(videoUri) }
    val videoKey = remember(currentVideoUri) { currentVideoUri.toString() }
    val defaultTitle = stringResource(DsR.string.video_default_title)
    val initErrorMsg = stringResource(DsR.string.video_error_init_msg)
    val unsupportedErrorMsg = stringResource(DsR.string.video_error_unsupported_msg)

    // Dedicated flush scope that outlives composition so watch-time saves finish cleanly on exit.
    val flushScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val watchTimeTracker = remember { PlayTimeTracker { SystemClock.elapsedRealtime() } }

    var videoTitle by remember(currentVideoUri) { mutableStateOf(defaultTitle) }
    var currentVideoMeta by remember(currentVideoUri) {
        mutableStateOf(
            VideoItem(
                id = runCatching { android.content.ContentUris.parseId(currentVideoUri) }
                    .getOrDefault(currentVideoUri.toString().hashCode().toLong()),
                title = defaultTitle,
                displayName = currentVideoUri.lastPathSegment ?: defaultTitle,
                contentUri = currentVideoUri.toString(),
                folderName = "",
                folderPath = "",
                durationMs = 0L,
                sizeBytes = 0L,
                mimeType = "video/*",
                dateAddedSec = 0L,
                dateModifiedSec = 0L,
            ),
        )
    }
    var isPlaying by remember(currentVideoUri) { mutableStateOf(false) }
    var isBuffering by remember(currentVideoUri) { mutableStateOf(true) }
    var currentPosMs by remember(currentVideoUri) { mutableLongStateOf(0L) }
    var durationMs by remember(currentVideoUri) { mutableLongStateOf(0L) }
    var resumedFromMs by remember(currentVideoUri) { mutableLongStateOf(0L) }
    var showResumeBadge by remember(currentVideoUri) { mutableStateOf(false) }
    var playbackError by remember(currentVideoUri) { mutableStateOf<String?>(null) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }

    var isSavingEdit by remember { mutableStateOf(false) }
    var editCloseNonce by remember { mutableIntStateOf(0) }
    var pendingEditRetry by remember { mutableStateOf<Pair<VideoItem, String>?>(null) }
    var pendingEditIntentSender by remember { mutableStateOf<IntentSender?>(null) }
    var editRetryTrigger by remember { mutableStateOf<Pair<VideoItem, String>?>(null) }

    val cachedVideos by VideoLibraryCache.videos.collectAsStateWithLifecycle()
    val hiddenVideos by videoStore.hiddenVideos.collectAsStateWithLifecycle()
    val trashedVideos by videoStore.trashedVideos.collectAsStateWithLifecycle()
    val playlistVideos = remember(cachedVideos, hiddenVideos, trashedVideos) {
        val hiddenKeys = hiddenVideos.mapTo(HashSet(hiddenVideos.size)) { it.stableKey }
        val trashedKeys = trashedVideos.mapTo(HashSet(trashedVideos.size)) { it.video.stableKey }
        cachedVideos.filter { it.stableKey !in hiddenKeys && it.stableKey !in trashedKeys }
    }

    val exoPlayer = remember {
        runCatching {
            ExoPlayer.Builder(context.applicationContext)
                .setLooper(Looper.getMainLooper())
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus = */ true,
                )
                .build()
        }.onFailure { t ->
            AppErrorLog.record("VideoPlayer", "Failed initializing ExoPlayer for uri=$videoUri", t)
        }.getOrNull()
    }

    LaunchedEffect(exoPlayer, entryPoint) {
        if (exoPlayer == null || entryPoint == null) {
            isBuffering = false
            playbackError = initErrorMsg
        }
    }

    fun flushWatchTime() {
        val store = appPreferencesStore ?: return
        val delta = watchTimeTracker.flushDeltas()
        if (delta.videoDeltaMs > 0L) {
            flushScope.launch {
                runCatching {
                    store.addPlayTime(musicDeltaMs = 0L, videoDeltaMs = delta.videoDeltaMs)
                }
            }
        }
    }

    fun persistCurrentPosition() {
        val player = exoPlayer ?: return
        runCatching {
            val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (dur > 0L || pos > 0L) {
                videoStore.savePositionMs(videoKey, pos, dur)
            }
        }
    }

    fun switchToVideo(targetVideo: VideoItem) {
        val targetUri = runCatching { Uri.parse(targetVideo.contentUri) }.getOrNull() ?: return
        if (targetUri.toString() == currentVideoUri.toString()) return
        watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, false)
        flushWatchTime()
        persistCurrentPosition()
        currentVideoUri = targetUri
    }

    fun seekToPosition(targetMs: Long) {
        val player = exoPlayer ?: return
        val safeTarget = targetMs.coerceAtLeast(0L)
        watchTimeTracker.onSeekOrDiscontinuity(MediaType.VIDEO)
        runCatching { player.seekTo(safeTarget) }
        currentPosMs = safeTarget
    }

    fun seekRelative(deltaMs: Long) {
        val player = exoPlayer ?: return
        runCatching {
            val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
            val basePos = player.currentPosition.coerceAtLeast(0L)
            val target = if (dur > 0L) {
                (basePos + deltaMs).coerceIn(0L, dur)
            } else {
                (basePos + deltaMs).coerceAtLeast(0L)
            }
            watchTimeTracker.onSeekOrDiscontinuity(MediaType.VIDEO)
            player.seekTo(target)
            currentPosMs = target
        }.onFailure { t ->
            AppErrorLog.warn("VideoPlayer", "seekRelative failed", t)
        }
    }

    fun toggleOrientation() {
        val act = activity ?: return
        runCatching {
            val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            act.requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }.onFailure { t ->
            AppErrorLog.warn("VideoPlayer", "toggleOrientation failed", t)
        }
    }

    fun retryVideo() {
        val player = exoPlayer ?: run {
            playbackError = initErrorMsg
            return
        }
        playbackError = null
        isBuffering = true
        runCatching {
            val resumePos = videoStore.getPositionMs(videoKey, durationMs)
            player.setMediaItem(MediaItem.fromUri(currentVideoUri))
            if (resumePos > 0L) {
                player.seekTo(resumePos)
            }
            player.prepare()
            player.playWhenReady = true
        }.onFailure { t ->
            AppErrorLog.record("VideoPlayer", "retryVideo failed for uri=$currentVideoUri", t)
            isBuffering = false
            playbackError = unsupportedErrorMsg
        }
    }

    fun submitEdit(targetVideo: VideoItem, newTitle: String, allowPermissionPrompt: Boolean = true) {
        if (isSavingEdit) return
        val clean = newTitle.trim()
        if (clean.isEmpty()) return
        isSavingEdit = true
        scope.launch {
            val result = VideoScanner.updateVideoMetadata(context, targetVideo, clean, store = videoStore)
            isSavingEdit = false
            when (result) {
                is VideoMetadataEditResult.Success -> {
                    val updated = videoStore.recordVideoMetadataEdit(targetVideo, result.updatedVideo)
                    val nextList = VideoScanner.sortNewestFirst(
                        VideoLibraryCache.videos.value.map { existing ->
                            if (existing.stableKey == targetVideo.stableKey ||
                                (targetVideo.id > 0L && existing.id == targetVideo.id)
                            ) {
                                updated
                            } else {
                                existing
                            }
                        },
                    )
                    if (nextList.isNotEmpty()) {
                        VideoLibraryCache.update(
                            videos = nextList,
                            newGeneration = maxOf(VideoLibraryCache.lastGeneration, updated.generationModified),
                        )
                    }
                    currentVideoMeta = updated
                    videoTitle = updated.title
                    editCloseNonce++
                    pendingEditRetry = null
                    snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_saved))
                }
                is VideoMetadataEditResult.PermissionRequired -> {
                    val sender = result.intentSender
                    if (allowPermissionPrompt && sender != null) {
                        pendingEditRetry = targetVideo to clean
                        pendingEditIntentSender = sender
                    } else {
                        pendingEditRetry = null
                        snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
                    }
                }
                is VideoMetadataEditResult.Failure -> {
                    pendingEditRetry = null
                    snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
                }
            }
        }
    }

    val editWriteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val retry = pendingEditRetry
        pendingEditRetry = null
        if (result.resultCode == Activity.RESULT_OK && retry != null) {
            editRetryTrigger = retry
        } else if (retry != null) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
            }
        }
    }

    LaunchedEffect(editRetryTrigger) {
        val retry = editRetryTrigger ?: return@LaunchedEffect
        editRetryTrigger = null
        submitEdit(retry.first, retry.second, allowPermissionPrompt = false)
    }

    LaunchedEffect(pendingEditIntentSender) {
        val sender = pendingEditIntentSender ?: return@LaunchedEffect
        pendingEditIntentSender = null
        runCatching {
            editWriteLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }.onFailure {
            pendingEditRetry = null
            snackbarHostState.showSnackbar(context.getString(DsR.string.mp4_edit_failed))
        }
    }

    var pendingTrashMeta by remember { mutableStateOf<VideoItem?>(null) }
    val trashCurrentVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val trashed = pendingTrashMeta
        pendingTrashMeta = null
        if (result.resultCode == Activity.RESULT_OK && trashed != null) {
            videoStore.markVideosTrashed(listOf(trashed))
            VideoLibraryCache.update(
                videos = VideoLibraryCache.videos.value.filterNot { it.stableKey == trashed.stableKey },
                newGeneration = VideoLibraryCache.lastGeneration,
            )
            onDismiss()
        }
    }

    fun trashCurrentVideo() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_requires_android_11))
            }
            return
        }
        runCatching { exoPlayer?.pause() }
        val sender = runCatching {
            MediaStore.createTrashRequest(context.contentResolver, listOf(currentVideoUri), true).intentSender
        }.getOrNull()
        if (sender == null) {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_failed))
            }
            return
        }
        pendingTrashMeta = currentVideoMeta
        runCatching {
            trashCurrentVideoLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }.onFailure {
            pendingTrashMeta = null
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(DsR.string.video_trash_failed))
            }
        }
    }

    // Enter fullscreen immersive mode & clean up ExoPlayer solely when VideoPlayerRoute leaves.
    DisposableEffect(exoPlayer) {
        val originalOrientation = runCatching {
            activity?.requestedOrientation
        }.getOrNull() ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        val insetsController = runCatching {
            activity?.window?.let { win ->
                WindowCompat.getInsetsController(win, view).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
        }.getOrNull()

        runCatching { musicPlayerController?.pauseForExternalVideo() }
            .onFailure { t -> AppErrorLog.warn("VideoPlayer", "pauseForExternalVideo failed", t) }

        val player = exoPlayer ?: return@DisposableEffect onDispose {
            runCatching {
                activity?.requestedOrientation = originalOrientation
                insetsController?.show(WindowInsetsCompat.Type.systemBars())
            }
        }

        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, playing)
                if (!playing) {
                    flushWatchTime()
                    persistCurrentPosition()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                val dur = runCatching {
                    player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                }.getOrDefault(0L)
                if (dur > 0L) durationMs = dur
                if (playbackState == Player.STATE_ENDED) {
                    watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, false)
                    flushWatchTime()
                    videoStore.clearPosition(videoKey)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                AppErrorLog.record(
                    tag = "VideoPlayer.onPlayerError",
                    message = "code=${error.errorCodeName} (${error.errorCode}) uri=$currentVideoUri",
                    throwable = error,
                )
                watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, false)
                flushWatchTime()
                isBuffering = false
                isPlaying = false
                playbackError = unsupportedErrorMsg
            }
        }
        player.addListener(listener)

        onDispose {
            watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, false)
            flushWatchTime()
            persistCurrentPosition()
            runCatching {
                player.removeListener(listener)
                player.playWhenReady = false
                player.release()
            }
            runCatching {
                activity?.requestedOrientation = originalOrientation
                insetsController?.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Prepare media item whenever currentVideoUri changes.
    LaunchedEffect(currentVideoUri, exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        isBuffering = true
        playbackError = null
        try {
            val meta = VideoScanner.resolveVideoMeta(context, currentVideoUri, defaultTitle, store = videoStore)
            currentVideoMeta = meta
            videoTitle = meta.title
            if (meta.durationMs > 0L) {
                durationMs = meta.durationMs
            }

            val savedPos = videoStore.getPositionMs(currentVideoUri.toString(), meta.durationMs)
            player.setMediaItem(MediaItem.fromUri(currentVideoUri))
            if (savedPos > 0L) {
                player.seekTo(savedPos)
                currentPosMs = savedPos
                resumedFromMs = savedPos
                showResumeBadge = true
            } else {
                currentPosMs = 0L
                resumedFromMs = 0L
                showResumeBadge = false
            }
            player.setPlaybackSpeed(playbackSpeed)
            player.prepare()
            player.playWhenReady = true
        } catch (se: SecurityException) {
            AppErrorLog.record("VideoPlayer", "SecurityException opening uri=$currentVideoUri", se)
            isBuffering = false
            playbackError = unsupportedErrorMsg
        } catch (t: Throwable) {
            AppErrorLog.record("VideoPlayer", "Failed preparing uri=$currentVideoUri", t)
            isBuffering = false
            playbackError = unsupportedErrorMsg
        }
    }

    // Pause video and persist position immediately whenever user leaves the app.
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, false)
                flushWatchTime()
                persistCurrentPosition()
                exoPlayer?.let { player ->
                    runCatching {
                        if (player.isPlaying || player.playWhenReady) {
                            player.pause()
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Smooth UI position ticker + periodic watch-time flush every ~10 seconds.
    LaunchedEffect(exoPlayer, isPlaying) {
        val player = exoPlayer ?: return@LaunchedEffect
        var elapsedTicks = 0
        while (true) {
            runCatching {
                val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                if (dur != null) durationMs = dur
                currentPosMs = player.currentPosition.coerceAtLeast(0L)
            }
            if (isPlaying) {
                elapsedTicks++
                if (elapsedTicks >= 20) {
                    elapsedTicks = 0
                    flushWatchTime()
                    persistCurrentPosition()
                }
            }
            delay(if (isPlaying) 250L else 500L)
        }
    }

    LaunchedEffect(showResumeBadge) {
        if (showResumeBadge) {
            delay(2_600L)
            showResumeBadge = false
        }
    }

    VideoPlayerContent(
        videoMeta = currentVideoMeta,
        videoTitle = videoTitle,
        currentVideoKey = currentVideoUri.toString(),
        isPlaying = isPlaying,
        isBuffering = isBuffering,
        currentPosMs = currentPosMs,
        durationMs = durationMs,
        resumedFromMs = resumedFromMs,
        showResumeBadge = showResumeBadge,
        playbackError = playbackError,
        playlistVideos = playlistVideos,
        isSavingEdit = isSavingEdit,
        editCloseNonce = editCloseNonce,
        snackbarHostState = snackbarHostState,
        currentPositionProvider = {
            runCatching { exoPlayer?.currentPosition?.coerceAtLeast(0L) }.getOrNull() ?: currentPosMs
        },
        durationProvider = {
            runCatching { exoPlayer?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } }.getOrNull() ?: durationMs
        },
        onTogglePlayPause = {
            exoPlayer?.let { player ->
                runCatching {
                    if (player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0L)
                        player.play()
                    } else if (player.isPlaying) {
                        player.pause()
                    } else {
                        player.play()
                    }
                }
            }
        },
        onSeekTo = ::seekToPosition,
        onSeekRelative = ::seekRelative,
        onSelectSpeed = { speed ->
            playbackSpeed = speed
            runCatching { exoPlayer?.setPlaybackSpeed(speed) }
        },
        onToggleOrientation = ::toggleOrientation,
        onRetry = ::retryVideo,
        onSelectPlaylistVideo = ::switchToVideo,
        onSaveEdit = { newTitle -> submitEdit(currentVideoMeta, newTitle) },
        onDeleteVideo = ::trashCurrentVideo,
        onPlaylistSheetOpened = {
            if (cachedVideos.isEmpty() && MediaPermissionHelper.hasVideoReadPermission(context)) {
                scope.launch {
                    when (val res = VideoScanner.scanVideos(context)) {
                        is VideoScanResult.Success -> VideoLibraryCache.update(res.videos, res.newGeneration)
                        else -> Unit
                    }
                }
            }
        },
        onDismiss = onDismiss,
        modifier = modifier,
        videoSurfaceContent = { isFillMode ->
            if (exoPlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        try {
                            PlayerView(ctx).apply {
                                useController = false
                                keepScreenOn = true
                                resizeMode = if (isFillMode) {
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                } else {
                                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }
                                player = exoPlayer
                            }
                        } catch (t: Throwable) {
                            AppErrorLog.record("VideoPlayer", "Failed creating/attaching PlayerView", t)
                            playbackError = initErrorMsg
                            isBuffering = false
                            android.view.View(ctx)
                        }
                    },
                    update = { viewRef ->
                        if (viewRef is PlayerView) {
                            runCatching {
                                if (viewRef.player !== exoPlayer) {
                                    viewRef.player = exoPlayer
                                }
                                val desiredMode = if (isFillMode) {
                                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                } else {
                                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }
                                if (viewRef.resizeMode != desiredMode) {
                                    viewRef.resizeMode = desiredMode
                                }
                                viewRef.keepScreenOn = isPlaying
                            }
                        }
                    },
                    onRelease = { viewRef ->
                        if (viewRef is PlayerView) {
                            runCatching { viewRef.player = null }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        },
    )
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
