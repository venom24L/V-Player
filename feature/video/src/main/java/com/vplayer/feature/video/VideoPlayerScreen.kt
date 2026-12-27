package com.vplayer.feature.video

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.video.VideoPlaybackStore
import com.vplayer.core.data.video.VideoScanner
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.GlyphProgressBar
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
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
import kotlin.math.abs
import kotlin.math.roundToInt

private const val SEEK_STEP_MS = 10_000L
private const val AUTO_HIDE_CONTROLS_MS = 3_500L
private val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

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

private enum class DoubleTapFeedback {
    NONE,
    BACK_10,
    FORWARD_10,
}

/**
 * Fullscreen standalone Media3 video player:
 * - Pauses music via [PlayerController.pauseForExternalVideo] without clearing the music queue.
 * - Uses an isolated ExoPlayer instance so videos never enter music Room tables, stats, or playlists.
 * - Tracks real active video watch time separately in [AppPreferencesStore.videoPlayTimeMs].
 * - Saves resume positions synchronously in [VideoPlaybackStore] on pause, app exit (ON_PAUSE/ON_STOP),
 *   and dispose.
 * - Supports custom Compose controls (play/pause, LTR progress bar, ±10s buttons & double-tap,
 *   rotate, Fit/Fill, speed, touch lock) and single-axis gestures via [VideoGestureController].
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
    val viewConfig = LocalViewConfiguration.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()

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
    val audioManager = remember(context) {
        runCatching {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
    }
    val videoKey = remember(videoUri) { videoUri.toString() }
    val defaultTitle = stringResource(DsR.string.video_default_title)
    val initErrorMsg = stringResource(DsR.string.video_error_init_msg)
    val unsupportedErrorMsg = stringResource(DsR.string.video_error_unsupported_msg)

    // Dedicated flush scope that outlives composition so watch-time saves finish cleanly on exit.
    val flushScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val watchTimeTracker = remember(videoUri) { PlayTimeTracker { SystemClock.elapsedRealtime() } }

    var videoTitle by remember(videoUri) { mutableStateOf(defaultTitle) }
    var isPlaying by remember(videoUri) { mutableStateOf(false) }
    var isBuffering by remember(videoUri) { mutableStateOf(true) }
    var currentPosMs by remember(videoUri) { mutableLongStateOf(0L) }
    var durationMs by remember(videoUri) { mutableLongStateOf(0L) }
    var resumedFromMs by remember(videoUri) { mutableLongStateOf(0L) }
    var showResumeBadge by remember(videoUri) { mutableStateOf(false) }
    var playbackError by remember(videoUri) { mutableStateOf<String?>(null) }

    // Controls state
    var controlsVisible by remember(videoUri) { mutableStateOf(true) }
    var isLocked by remember(videoUri) { mutableStateOf(false) }
    var showLockedHint by remember { mutableStateOf(false) }
    var controlsInteractionToken by remember { mutableIntStateOf(0) }
    var isFillMode by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var doubleTapFeedback by remember { mutableStateOf(DoubleTapFeedback.NONE) }
    var doubleTapToken by remember { mutableIntStateOf(0) }

    // Single-axis gesture state (reuses VideoGestureController)
    val gestureController = remember(viewConfig) {
        VideoGestureController(touchSlopPx = viewConfig.touchSlop)
    }
    var activeGestureAxis by remember { mutableStateOf(VideoGestureAxis.NONE) }
    var hudVolumePercent by remember { mutableIntStateOf(0) }
    var hudBrightnessPercent by remember { mutableIntStateOf(0) }
    var hudSeekTargetMs by remember { mutableLongStateOf(0L) }
    var gestureStartVolume by remember { mutableFloatStateOf(0.5f) }
    var gestureStartBrightness by remember { mutableFloatStateOf(0.5f) }
    var gestureStartPositionMs by remember { mutableLongStateOf(0L) }

    val exoPlayer = remember(videoUri) {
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

    fun bumpControls() {
        controlsVisible = true
        controlsInteractionToken++
    }

    fun seekRelative(deltaMs: Long, feedback: DoubleTapFeedback) {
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
            doubleTapFeedback = feedback
            doubleTapToken++
            bumpControls()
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
        bumpControls()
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
            player.setMediaItem(MediaItem.fromUri(videoUri))
            if (resumePos > 0L) {
                player.seekTo(resumePos)
            }
            player.prepare()
            player.playWhenReady = true
        }.onFailure { t ->
            AppErrorLog.record("VideoPlayer", "retryVideo failed for uri=$videoUri", t)
            isBuffering = false
            playbackError = unsupportedErrorMsg
        }
        bumpControls()
    }

    BackHandler {
        if (isLocked) {
            showLockedHint = true
        } else {
            onDismiss()
        }
    }

    // Pause music without clearing queue, prepare standalone ExoPlayer, and clean up strictly on exit.
    DisposableEffect(videoUri, exoPlayer) {
        val originalBrightness = runCatching {
            activity?.window?.attributes?.screenBrightness
        }.getOrNull() ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        val originalOrientation = runCatching {
            activity?.requestedOrientation
        }.getOrNull() ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        // Enter immersive fullscreen mode safely
        val insetsController = runCatching {
            activity?.window?.let { win ->
                WindowCompat.getInsetsController(win, view).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
        }.getOrNull()

        // Pause active music cleanly WITHOUT clearing or modifying its queue.
        runCatching { musicPlayerController?.pauseForExternalVideo() }
            .onFailure { t -> AppErrorLog.warn("VideoPlayer", "pauseForExternalVideo failed", t) }

        val player = exoPlayer ?: return@DisposableEffect onDispose {
            runCatching {
                activity?.requestedOrientation = originalOrientation
                insetsController?.show(WindowInsetsCompat.Type.systemBars())
            }
        }

        var isDisposed = false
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
                    controlsVisible = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                AppErrorLog.record(
                    tag = "VideoPlayer.onPlayerError",
                    message = "code=${error.errorCodeName} (${error.errorCode}) uri=$videoUri",
                    throwable = error,
                )
                watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, false)
                flushWatchTime()
                isBuffering = false
                isPlaying = false
                playbackError = unsupportedErrorMsg
                controlsVisible = true
            }
        }
        player.addListener(listener)

        scope.launch {
            try {
                val meta = VideoScanner.resolveVideoMeta(context, videoUri, defaultTitle)
                if (isDisposed) return@launch
                videoTitle = meta.title
                if (meta.durationMs > 0L && durationMs == 0L) {
                    durationMs = meta.durationMs
                }

                val savedPos = videoStore.getPositionMs(videoKey, meta.durationMs)
                player.setMediaItem(MediaItem.fromUri(videoUri))
                if (savedPos > 0L) {
                    player.seekTo(savedPos)
                    currentPosMs = savedPos
                    resumedFromMs = savedPos
                    showResumeBadge = true
                }
                player.prepare()
                player.playWhenReady = true
            } catch (se: SecurityException) {
                AppErrorLog.record("VideoPlayer", "SecurityException opening uri=$videoUri", se)
                if (!isDisposed) {
                    isBuffering = false
                    playbackError = unsupportedErrorMsg
                    controlsVisible = true
                }
            } catch (t: Throwable) {
                AppErrorLog.record("VideoPlayer", "Failed preparing uri=$videoUri", t)
                if (!isDisposed) {
                    isBuffering = false
                    playbackError = unsupportedErrorMsg
                    controlsVisible = true
                }
            }
        }

        onDispose {
            isDisposed = true
            watchTimeTracker.onPlaybackStateChanged(MediaType.VIDEO, false)
            flushWatchTime()
            persistCurrentPosition()
            runCatching {
                player.removeListener(listener)
                player.playWhenReady = false
                player.release()
            }

            runCatching {
                activity?.window?.let { win ->
                    val attrs = win.attributes
                    attrs.screenBrightness = originalBrightness
                    win.attributes = attrs
                }
                activity?.requestedOrientation = originalOrientation
                insetsController?.show(WindowInsetsCompat.Type.systemBars())
            }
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
                if (activeGestureAxis != VideoGestureAxis.HORIZONTAL_SEEK) {
                    currentPosMs = player.currentPosition.coerceAtLeast(0L)
                }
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

    // Auto-hide controls while playing and no menu/gesture is active.
    LaunchedEffect(controlsVisible, controlsInteractionToken, isPlaying, showSpeedMenu, activeGestureAxis, playbackError, isLocked) {
        if (controlsVisible && isPlaying && !showSpeedMenu && activeGestureAxis == VideoGestureAxis.NONE && playbackError == null && !isLocked) {
            delay(AUTO_HIDE_CONTROLS_MS)
            controlsVisible = false
        }
    }

    LaunchedEffect(showResumeBadge) {
        if (showResumeBadge) {
            delay(2_600L)
            showResumeBadge = false
        }
    }

    LaunchedEffect(doubleTapToken) {
        if (doubleTapFeedback != DoubleTapFeedback.NONE) {
            delay(750L)
            doubleTapFeedback = DoubleTapFeedback.NONE
        }
    }

    LaunchedEffect(showLockedHint) {
        if (showLockedHint) {
            delay(1_800L)
            showLockedHint = false
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("video_player_root"),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val maxVolume = remember(audioManager) {
            runCatching {
                audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
            }.getOrDefault(15).coerceAtLeast(1)
        }

        // Video Surface (guarded against Surface/PlayerView creation failures)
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

        // Gesture layer (tap, double-tap ±10s, single-axis brightness/volume/seek drag)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(isLocked) {
                    detectTapGestures(
                        onTap = {
                            if (isLocked) {
                                showLockedHint = true
                            } else if (controlsVisible) {
                                controlsVisible = false
                            } else {
                                bumpControls()
                            }
                        },
                        onDoubleTap = { offset ->
                            if (isLocked) {
                                showLockedHint = true
                                return@detectTapGestures
                            }
                            if (playbackError != null) return@detectTapGestures
                            if (offset.x < widthPx / 2f) {
                                seekRelative(-SEEK_STEP_MS, DoubleTapFeedback.BACK_10)
                            } else {
                                seekRelative(SEEK_STEP_MS, DoubleTapFeedback.FORWARD_10)
                            }
                        },
                    )
                }
                .pointerInput(exoPlayer, isLocked, widthPx, heightPx, maxVolume, playbackError) {
                    val player = exoPlayer ?: return@pointerInput
                    if (isLocked || playbackError != null) return@pointerInput
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val currentVol = runCatching {
                                audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVolume / 2)
                            }.getOrDefault(maxVolume / 2)
                            gestureStartVolume = (currentVol.toFloat() / maxVolume.toFloat()).coerceIn(0f, 1f)
                            val winBrightness = runCatching {
                                activity?.window?.attributes?.screenBrightness ?: -1f
                            }.getOrDefault(-1f)
                            gestureStartBrightness = if (winBrightness in 0f..1f) winBrightness else 0.5f
                            gestureStartPositionMs = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
                            hudSeekTargetMs = gestureStartPositionMs
                            gestureController.beginDrag(
                                initialX = startOffset.x,
                                widthPx = widthPx,
                                heightPx = heightPx,
                            )
                            activeGestureAxis = VideoGestureAxis.NONE
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val axis = gestureController.onDragDelta(
                                deltaX = dragAmount.x,
                                deltaY = dragAmount.y,
                            )
                            activeGestureAxis = axis
                            when (axis) {
                                VideoGestureAxis.VERTICAL_VOLUME -> {
                                    val newVolFraction = gestureController.computeVerticalLevel(
                                        startLevel = gestureStartVolume,
                                        minLevel = 0f,
                                    )
                                    val newStreamVol = (newVolFraction * maxVolume)
                                        .roundToInt()
                                        .coerceIn(0, maxVolume)
                                    runCatching {
                                        audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, newStreamVol, 0)
                                    }
                                    hudVolumePercent = (newVolFraction * 100f).roundToInt()
                                }
                                VideoGestureAxis.VERTICAL_BRIGHTNESS -> {
                                    val newBrightness = gestureController.computeVerticalLevel(
                                        startLevel = gestureStartBrightness,
                                        minLevel = 0.02f,
                                    )
                                    runCatching {
                                        activity?.window?.let { win ->
                                            val attrs = win.attributes
                                            attrs.screenBrightness = newBrightness
                                            win.attributes = attrs
                                        }
                                    }
                                    hudBrightnessPercent = (newBrightness * 100f).roundToInt()
                                }
                                VideoGestureAxis.HORIZONTAL_SEEK -> {
                                    val effectiveDuration = runCatching {
                                        player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                                    }.getOrNull() ?: durationMs
                                    hudSeekTargetMs = gestureController.computeSeekTargetMs(
                                        startPositionMs = gestureStartPositionMs,
                                        durationMs = effectiveDuration,
                                    )
                                }
                                VideoGestureAxis.NONE -> Unit
                            }
                        },
                        onDragEnd = {
                            if (activeGestureAxis == VideoGestureAxis.HORIZONTAL_SEEK) {
                                watchTimeTracker.onSeekOrDiscontinuity(MediaType.VIDEO)
                                runCatching { player.seekTo(hudSeekTargetMs) }
                                currentPosMs = hudSeekTargetMs
                            }
                            activeGestureAxis = VideoGestureAxis.NONE
                            gestureController.endDrag()
                        },
                        onDragCancel = {
                            activeGestureAxis = VideoGestureAxis.NONE
                            gestureController.endDrag()
                        },
                    )
                },
        )

        // Buffering indicator
        if (isBuffering && playbackError == null && activeGestureAxis == VideoGestureAxis.NONE) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 2.5.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(40.dp)
                    .testTag("video_buffering_indicator"),
            )
        }

        // Double-tap ±10s visual feedback
        AnimatedVisibility(
            visible = doubleTapFeedback != DoubleTapFeedback.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(
                    if (doubleTapFeedback == DoubleTapFeedback.BACK_10) {
                        Alignment.CenterStart
                    } else {
                        Alignment.CenterEnd
                    },
                )
                .padding(horizontal = 36.dp),
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = CircleShape,
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
            ) {
                Text(
                    text = if (doubleTapFeedback == DoubleTapFeedback.BACK_10) {
                        stringResource(DsR.string.video_seek_back_10_badge)
                    } else {
                        stringResource(DsR.string.video_seek_forward_10_badge)
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
        }

        // Single-axis gesture HUD (volume / brightness / seek)
        when (activeGestureAxis) {
            VideoGestureAxis.VERTICAL_VOLUME -> VideoGestureHudCard(
                iconPainter = painterResource(VPlayerUiIcons.Volume),
                label = stringResource(DsR.string.video_gesture_volume),
                value = stringResource(DsR.string.video_gesture_percent_fmt, hudVolumePercent),
                progressFraction = hudVolumePercent / 100f,
                modifier = Modifier
                    .align(Alignment.Center)
                    .testTag("video_hud_volume"),
            )
            VideoGestureAxis.VERTICAL_BRIGHTNESS -> VideoGestureHudCard(
                iconPainter = painterResource(VPlayerUiIcons.Brightness),
                label = stringResource(DsR.string.video_gesture_brightness),
                value = stringResource(DsR.string.video_gesture_percent_fmt, hudBrightnessPercent),
                progressFraction = hudBrightnessPercent / 100f,
                modifier = Modifier
                    .align(Alignment.Center)
                    .testTag("video_hud_brightness"),
            )
            VideoGestureAxis.HORIZONTAL_SEEK -> {
                val safeDur = durationMs.coerceAtLeast(1L)
                VideoGestureHudCard(
                    iconPainter = null,
                    label = formatSeekDeltaLabel(hudSeekTargetMs - gestureStartPositionMs),
                    value = stringResource(
                        DsR.string.video_gesture_seek_fmt,
                        formatDurationMs(hudSeekTargetMs),
                        formatDurationMs(durationMs),
                    ),
                    progressFraction = (hudSeekTargetMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("video_hud_seek"),
                )
            }
            VideoGestureAxis.NONE -> Unit
        }

        // Resume badge
        AnimatedVisibility(
            visible = showResumeBadge && resumedFromMs > 0L && playbackError == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = 64.dp),
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.78f),
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)),
                modifier = Modifier.testTag("video_resume_badge"),
            ) {
                Text(
                    text = stringResource(DsR.string.video_resume_badge, formatDurationMs(resumedFromMs)),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }

        // Fullscreen unlocked controls overlay
        AnimatedVisibility(
            visible = controlsVisible && !isLocked && playbackError == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.72f),
                                Color.Black.copy(alpha = 0.16f),
                                Color.Black.copy(alpha = 0.16f),
                                Color.Black.copy(alpha = 0.78f),
                            ),
                        ),
                    ),
            ) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("video_back_button"),
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Back),
                            contentDescription = stringResource(DsR.string.video_cd_back),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    Text(
                        text = videoTitle.ifBlank { defaultTitle },
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp),
                    )

                    // Speed selector pill
                    Box {
                        Surface(
                            color = Color.White.copy(alpha = 0.14f),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable {
                                    showSpeedMenu = true
                                    bumpControls()
                                }
                                .testTag("video_speed_button"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) {
                                Text(
                                    text = formatSpeedLabel(playbackSpeed),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        textDirection = TextDirection.Ltr,
                                    ),
                                    color = Color.White,
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showSpeedMenu,
                            onDismissRequest = { showSpeedMenu = false },
                        ) {
                            PLAYBACK_SPEEDS.forEach { speed ->
                                val selected = abs(playbackSpeed - speed) < 0.01f
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = formatSpeedLabel(speed),
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                        )
                                    },
                                    onClick = {
                                        playbackSpeed = speed
                                        runCatching { exoPlayer?.setPlaybackSpeed(speed) }
                                        showSpeedMenu = false
                                        bumpControls()
                                    },
                                    modifier = Modifier.testTag("video_speed_option_${speed}"),
                                )
                            }
                        }
                    }

                    // Fit / Fill toggle
                    IconButton(
                        onClick = {
                            isFillMode = !isFillMode
                            bumpControls()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("video_fit_fill_button"),
                    ) {
                        Icon(
                            imageVector = if (isFillMode) {
                                VideoControlIcons.AspectFit
                            } else {
                                VideoControlIcons.AspectFill
                            },
                            contentDescription = stringResource(
                                if (isFillMode) DsR.string.video_mode_fit else DsR.string.video_mode_fill,
                            ),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    // Rotate toggle
                    IconButton(
                        onClick = { toggleOrientation() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("video_rotate_button"),
                    ) {
                        Icon(
                            imageVector = VideoControlIcons.RotateScreen,
                            contentDescription = stringResource(DsR.string.video_cd_rotate),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    // Touch Lock button
                    IconButton(
                        onClick = {
                            isLocked = true
                            controlsVisible = false
                            showLockedHint = true
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("video_lock_button"),
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Lock),
                            contentDescription = stringResource(DsR.string.video_cd_lock),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                // Center Transport (-10s, Play/Pause, +10s) — fixed LTR ordering
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.45f),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .size(56.dp)
                                .clickable { seekRelative(-SEEK_STEP_MS, DoubleTapFeedback.BACK_10) }
                                .testTag("video_seek_back_10_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = VideoControlIcons.Replay10,
                                    contentDescription = stringResource(DsR.string.video_cd_seek_back_10),
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp),
                                )
                                Text(
                                    text = "10",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    color = Color.White,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }

                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            shape = CircleShape,
                            modifier = Modifier
                                .size(68.dp)
                                .clickable {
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
                                    bumpControls()
                                }
                                .testTag("video_play_pause_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(
                                        if (isPlaying) VPlayerTransportIcons.Pause else VPlayerTransportIcons.Play,
                                    ),
                                    contentDescription = stringResource(
                                        if (isPlaying) DsR.string.player_cd_pause else DsR.string.player_cd_play,
                                    ),
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }

                        Surface(
                            color = Color.Black.copy(alpha = 0.45f),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .size(56.dp)
                                .clickable { seekRelative(SEEK_STEP_MS, DoubleTapFeedback.FORWARD_10) }
                                .testTag("video_seek_forward_10_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = VideoControlIcons.Forward10,
                                    contentDescription = stringResource(DsR.string.video_cd_seek_forward_10),
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp),
                                )
                                Text(
                                    text = "10",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    color = Color.White,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }

                // Bottom Bar — STRICTLY LTR Progress Bar
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val safeDuration = durationMs.coerceAtLeast(1L)
                    val displayPos = if (activeGestureAxis == VideoGestureAxis.HORIZONTAL_SEEK) {
                        hudSeekTargetMs
                    } else {
                        currentPosMs
                    }
                    val progress = (displayPos.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("video_progress_row"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = formatDurationMs(displayPos),
                                style = VPlayerThemeExtras.textStyles.duration.copy(textDirection = TextDirection.Ltr),
                                color = Color.White,
                            )
                            GlyphProgressBar(
                                progress = progress,
                                onSeek = { fraction ->
                                    val target = (fraction.coerceIn(0f, 1f) * safeDuration).toLong()
                                    watchTimeTracker.onSeekOrDiscontinuity(MediaType.VIDEO)
                                    runCatching { exoPlayer?.seekTo(target) }
                                    currentPosMs = target
                                    bumpControls()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("video_progress_bar"),
                                activeColor = MaterialTheme.colorScheme.primary,
                                inactiveColor = Color.White.copy(alpha = 0.28f),
                            )
                            Text(
                                text = formatDurationMs(durationMs),
                                style = VPlayerThemeExtras.textStyles.duration.copy(textDirection = TextDirection.Ltr),
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(DsR.string.video_hint_gestures),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (isFillMode) DsR.string.video_mode_fill else DsR.string.video_mode_fit,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }

        // Touch Locked Unlock Button (always accessible when locked)
        if (isLocked) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.78f),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .size(48.dp)
                        .clickable {
                            isLocked = false
                            showLockedHint = false
                            bumpControls()
                        }
                        .testTag("video_unlock_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = VideoControlIcons.LockOpen,
                            contentDescription = stringResource(DsR.string.video_cd_unlock),
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                AnimatedVisibility(visible = showLockedHint, enter = fadeIn(), exit = fadeOut()) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                    ) {
                        Text(
                            text = stringResource(DsR.string.video_locked_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        // Unsupported / corrupted video error overlay
        if (playbackError != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.90f))
                    .padding(24.dp)
                    .testTag("video_error_overlay"),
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
                            painter = painterResource(VPlayerUiIcons.Error),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = stringResource(DsR.string.video_error_unsupported_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = playbackError ?: stringResource(DsR.string.video_error_unsupported_msg),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (videoTitle.isNotBlank()) {
                            Text(
                                text = videoTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = CircleShape,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clickable { retryVideo() }
                                    .testTag("video_error_retry_button"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                ) {
                                    Text(
                                        text = stringResource(DsR.string.ui_retry),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.primary,
                                shape = CircleShape,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clickable(onClick = onDismiss)
                                    .testTag("video_error_close_button"),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 20.dp),
                                ) {
                                    Text(
                                        text = stringResource(DsR.string.ui_close),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimary,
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
private fun VideoGestureHudCard(
    iconPainter: Painter?,
    label: String,
    value: String,
    progressFraction: Float,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color.Black.copy(alpha = 0.80f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f)),
        modifier = modifier.width(210.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (iconPainter != null) {
                Icon(
                    painter = iconPainter,
                    contentDescription = label,
                    tint = Color.White,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.78f),
            )
            Text(
                text = value,
                style = VPlayerThemeExtras.textStyles.duration.copy(textDirection = TextDirection.Ltr),
                color = Color.White,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color.White.copy(alpha = 0.22f), CircleShape),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction.coerceIn(0f, 1f))
                        .height(4.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
    }
}

private fun formatSpeedLabel(speed: Float): String {
    val label = if (speed == speed.toInt().toFloat()) {
        "${speed.toInt()}"
    } else {
        speed.toString().trimEnd('0').trimEnd('.')
    }
    return "${label}x"
}

private fun formatSeekDeltaLabel(deltaMs: Long): String {
    val seconds = (abs(deltaMs) / 1000L).coerceAtLeast(0L)
    val prefix = if (deltaMs >= 0L) "+" else "-"
    return "$prefix${seconds}s"
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
