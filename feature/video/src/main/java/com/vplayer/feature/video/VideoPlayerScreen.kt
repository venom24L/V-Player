package com.vplayer.feature.video

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.repository.MediaLibraryRepository
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.GlyphProgressBar
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.player.engine.PlaybackResumePolicy
import com.vplayer.core.player.engine.PlayerController
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lazy Hilt entry point resolved ONLY when [VideoPlayerRoute] enters composition.
 * Guarantees zero video resources or dependencies are instantiated during normal audio-only use.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface VideoPlayerEntryPoint {
    fun playerController(): PlayerController
    fun mediaLibraryRepository(): MediaLibraryRepository
}

/**
 * Truly lazy video player screen sharing the single Media3 `ExoPlayer` instance:
 * - Zero `PlayerView` or video codec surface exists until this screen opens.
 * - Immediately saves `lastPlayedPosition` to Room, detaches `playerView.player = null`,
 *   pauses video playback, and restores original window brightness upon exit.
 * - Strict single-axis gestures (axis locked on first movement past touchSlop):
 *   - Right vertical drag: media volume
 *   - Left vertical drag: screen brightness
 *   - Horizontal drag: fast seek preview + commit on release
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
    val viewConfig = LocalViewConfiguration.current
    val scope = rememberCoroutineScope()

    // Resolve dependencies lazily only when this screen is opened.
    val entryPoint = remember(context) {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            VideoPlayerEntryPoint::class.java,
        )
    }
    val playerController = entryPoint.playerController()
    val repository = entryPoint.mediaLibraryRepository()

    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    var attachedPlayer by remember { mutableStateOf<Player?>(null) }
    var activeTrack by remember(videoUri) { mutableStateOf<MediaTrack?>(null) }
    var videoTitle by remember(videoUri) { mutableStateOf("") }
    var resumedFromMs by remember(videoUri) { mutableLongStateOf(0L) }
    var showResumeBadge by remember(videoUri) { mutableStateOf(false) }

    // Exclusive gesture state
    val gestureController = remember(viewConfig) {
        VideoGestureController(touchSlopPx = viewConfig.touchSlop)
    }
    var activeGestureAxis by remember { mutableStateOf(VideoGestureAxis.NONE) }
    var hudVolumePercent by remember { mutableIntStateOf(0) }
    var hudBrightnessPercent by remember { mutableIntStateOf(0) }
    var hudSeekTargetMs by remember { mutableLongStateOf(0L) }
    var hudDurationMs by remember { mutableLongStateOf(0L) }
    var gestureStartVolume by remember { mutableFloatStateOf(0.5f) }
    var gestureStartBrightness by remember { mutableFloatStateOf(0.5f) }
    var gestureStartPositionMs by remember { mutableLongStateOf(0L) }

    val defaultTitle = stringResource(DsR.string.video_default_title)

    BackHandler(onBack = onDismiss)

    // Hide the resume badge cleanly after a short moment.
    LaunchedEffect(showResumeBadge) {
        if (showResumeBadge) {
            delay(2_400L)
            showResumeBadge = false
        }
    }

    // Lazily attach the shared ExoPlayer, load Room lastPlayedPosition, and strictly release on exit.
    DisposableEffect(videoUri) {
        val originalBrightness = activity?.window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE

        var currentVideoId: Long? = null
        var isDisposed = false

        val loadJob = scope.launch {
            val resolved = withContext(Dispatchers.IO) {
                buildVideoTrackFromUri(context, videoUri, defaultTitle)
            }
            if (isDisposed) return@launch
            videoTitle = resolved.title
            currentVideoId = resolved.id

            val savedPositionMs = repository.ensureVideoTrackAndGetLastPosition(resolved)
            val resumeTargetMs = PlaybackResumePolicy.resolveVideoStartPosition(
                durationMs = resolved.durationMs,
                lastPlayedPositionMs = savedPositionMs,
            )
            if (isDisposed) return@launch

            val trackToPlay = resolved.copy(lastPlayedPositionMs = resumeTargetMs)
            activeTrack = trackToPlay
            if (resumeTargetMs > 0L) {
                resumedFromMs = resumeTargetMs
                showResumeBadge = true
            }

            playerController.playTrack(
                track = trackToPlay,
                queue = listOf(trackToPlay),
                source = com.vplayer.core.data.model.PlaybackSource.LIBRARY,
            )
            playerController.attachVideoPlayerSink { player ->
                if (!isDisposed) {
                    attachedPlayer = player
                }
            }
        }

        onDispose {
            isDisposed = true
            loadJob.cancel()

            // Persist exact video position into Room immediately when leaving the screen.
            val player = attachedPlayer
            val videoId = currentVideoId ?: activeTrack?.id
            if (videoId != null && player != null) {
                val dur = player.duration.takeIf { it > 0L } ?: activeTrack?.durationMs ?: 0L
                val posToSave = PlaybackResumePolicy.resolvePositionToPersist(
                    durationMs = dur,
                    currentPositionMs = player.currentPosition,
                )
                player.pause()
                // Use a detached IO scope because rememberCoroutineScope is cancelled on disposal.
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { repository.updateLastPlayedPosition(videoId, posToSave) }
                }
            }

            // Release the attached video Surface sink reference immediately.
            attachedPlayer = null

            // Restore window screen brightness so audio screens remain unaffected.
            activity?.window?.let { window ->
                val attrs = window.attributes
                attrs.screenBrightness = originalBrightness
                window.attributes = attrs
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("video_player_screen"),
    ) {
        // PlayerView created strictly inside this screen and detached automatically onDispose.
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                }
            },
            update = { view ->
                if (view.player !== attachedPlayer) {
                    view.player = attachedPlayer
                }
            },
            onRelease = { view ->
                // Explicitly free MediaCodec / Surface attachment immediately when leaving composition.
                view.player = null
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Single-axis gesture interceptor (horizontal seek | right vertical volume | left vertical brightness)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 72.dp, bottom = 96.dp)
                .pointerInput(attachedPlayer) {
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val maxW = size.width.toFloat()
                            val maxH = size.height.toFloat()
                            gestureController.beginDrag(startOffset.x, maxW, maxH)

                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                .coerceAtLeast(1)
                            val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                            gestureStartVolume = curVol.toFloat() / maxVol.toFloat()

                            val winBright = activity?.window?.attributes?.screenBrightness ?: -1f
                            gestureStartBrightness = if (winBright in 0f..1f) winBright else 0.5f

                            val p = attachedPlayer
                            gestureStartPositionMs = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
                            hudDurationMs = p?.duration?.takeIf { it > 0L }
                                ?: activeTrack?.durationMs
                                ?: 0L
                        },
                        onDrag = { change, dragAmount ->
                            val axis = gestureController.onDragDelta(dragAmount.x, dragAmount.y)
                            if (axis != VideoGestureAxis.NONE) {
                                change.consume()
                                activeGestureAxis = axis
                            }

                            when (axis) {
                                VideoGestureAxis.VERTICAL_VOLUME -> {
                                    val level = gestureController.computeVerticalLevel(gestureStartVolume, 0f)
                                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                    val targetVol = (level * maxVol).roundToInt().coerceIn(0, maxVol)
                                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                    hudVolumePercent = (level * 100f).roundToInt().coerceIn(0, 100)
                                }

                                VideoGestureAxis.VERTICAL_BRIGHTNESS -> {
                                    val level = gestureController.computeVerticalLevel(gestureStartBrightness, 0.05f)
                                    activity?.window?.let { window ->
                                        val attrs = window.attributes
                                        attrs.screenBrightness = level
                                        window.attributes = attrs
                                    }
                                    hudBrightnessPercent = (level * 100f).roundToInt().coerceIn(5, 100)
                                }

                                VideoGestureAxis.HORIZONTAL_SEEK -> {
                                    hudSeekTargetMs = gestureController.computeSeekTargetMs(
                                        startPositionMs = gestureStartPositionMs,
                                        durationMs = hudDurationMs,
                                    )
                                }

                                VideoGestureAxis.NONE -> Unit
                            }
                        },
                        onDragEnd = {
                            if (activeGestureAxis == VideoGestureAxis.HORIZONTAL_SEEK && hudDurationMs > 0L) {
                                attachedPlayer?.seekTo(hudSeekTargetMs)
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
        ) {
            // Minimal Nothing OS gesture feedback badge
            when (activeGestureAxis) {
                VideoGestureAxis.VERTICAL_VOLUME -> GestureFeedbackBadge(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    label = stringResource(DsR.string.video_gesture_volume),
                    valueText = stringResource(DsR.string.video_gesture_percent_fmt, hudVolumePercent),
                    progress = hudVolumePercent / 100f,
                    modifier = Modifier.align(Alignment.Center),
                )

                VideoGestureAxis.VERTICAL_BRIGHTNESS -> GestureFeedbackBadge(
                    icon = Icons.Rounded.Brightness6,
                    label = stringResource(DsR.string.video_gesture_brightness),
                    valueText = stringResource(DsR.string.video_gesture_percent_fmt, hudBrightnessPercent),
                    progress = hudBrightnessPercent / 100f,
                    modifier = Modifier.align(Alignment.Center),
                )

                VideoGestureAxis.HORIZONTAL_SEEK -> GestureFeedbackBadge(
                    icon = Icons.Rounded.FastForward,
                    label = stringResource(
                        DsR.string.video_gesture_seek_fmt,
                        formatDurationMs(hudSeekTargetMs),
                        formatDurationMs(hudDurationMs),
                    ),
                    valueText = "",
                    progress = if (hudDurationMs > 0L) {
                        (hudSeekTargetMs.toFloat() / hudDurationMs.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    },
                    modifier = Modifier.align(Alignment.Center),
                )

                VideoGestureAxis.NONE -> Unit
            }
        }

        // Compact top bar with back button, title, and concise gesture hint
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NothingIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(DsR.string.video_cd_back),
                    visualSize = 42.dp,
                    iconSize = 22.dp,
                    onClick = onDismiss,
                    testTag = "video_back_button",
                )
                Text(
                    text = videoTitle.ifBlank { defaultTitle },
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }

            if (showResumeBadge && resumedFromMs > 0L) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Text(
                        text = stringResource(DsR.string.video_resume_badge, formatDurationMs(resumedFromMs)),
                        style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            } else {
                Text(
                    text = stringResource(DsR.string.video_hint_gestures),
                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.padding(start = 52.dp),
                )
            }
        }
    }
}

@Composable
private fun GestureFeedbackBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    valueText: String,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.width(210.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = if (valueText.isNotBlank()) "$label $valueText" else label,
                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                GlyphProgressBar(
                    progress = progress,
                    onSeek = {},
                    enabled = false,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun buildVideoTrackFromUri(
    context: Context,
    uri: Uri,
    fallbackTitle: String,
): MediaTrack {
    var displayName = fallbackTitle
    var sizeBytes = 0L
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                sizeBytes = cursor.getLong(1).coerceAtLeast(0L)
            }
        }
    }

    val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "video/*"
    // Namespace video IDs safely above MediaStore audio row IDs to prevent Room PK collisions.
    val stableId = 1_000_000_000_000L + abs(uri.toString().hashCode().toLong())

    return MediaTrack(
        id = stableId,
        title = displayName.substringBeforeLast('.').ifBlank { displayName },
        artist = "",
        album = "",
        folderName = "",
        folderPath = "",
        durationMs = 0L,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        dateAddedSec = System.currentTimeMillis() / 1_000L,
        contentUri = uri.toString(),
        albumArtUri = null,
        mediaType = MediaType.VIDEO,
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
