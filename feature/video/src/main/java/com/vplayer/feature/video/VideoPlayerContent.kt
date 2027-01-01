package com.vplayer.feature.video

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
import com.vplayer.core.data.video.VideoItem
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.GlyphProgressBar
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

internal const val VIDEO_SEEK_STEP_MS = 10_000L
private const val AUTO_HIDE_CONTROLS_MS = 3_500L
private val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

internal enum class DoubleTapFeedback {
    NONE,
    BACK_10,
    FORWARD_10,
}

/**
 * Pure Compose UI + gesture presentation layer for the standalone video player.
 * - Dragging down pulls the player body itself vertically and dismisses on full pull / downward fling.
 * - Dragging up opens the videos playlist modal bottom sheet.
 * - Horizontal dragging scrubs playback position (volume/brightness swipes intentionally omitted).
 * - Top bar overflow 3-dots menu provides Edit Info, File Info, and Delete (to Trash).
 */
@Composable
fun VideoPlayerContent(
    videoMeta: VideoItem,
    videoTitle: String,
    currentVideoKey: String,
    isPlaying: Boolean,
    isBuffering: Boolean,
    currentPosMs: Long,
    durationMs: Long,
    resumedFromMs: Long,
    showResumeBadge: Boolean,
    playbackError: String?,
    playlistVideos: List<VideoItem>,
    isSavingEdit: Boolean,
    editCloseNonce: Int,
    snackbarHostState: SnackbarHostState,
    currentPositionProvider: () -> Long,
    durationProvider: () -> Long,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekRelative: (Long) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onToggleOrientation: () -> Unit,
    onRetry: () -> Unit,
    onSelectPlaylistVideo: (VideoItem) -> Unit,
    onSaveEdit: (String) -> Unit,
    onDeleteVideo: () -> Unit,
    onPlaylistSheetOpened: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    videoSurfaceContent: @Composable (isFillMode: Boolean) -> Unit,
) {
    val viewConfig = LocalViewConfiguration.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val defaultTitle = stringResource(DsR.string.video_default_title)

    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var showLockedHint by remember { mutableStateOf(false) }
    var controlsInteractionToken by remember { mutableIntStateOf(0) }
    var isFillMode by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showVideoListSheet by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var pendingMenuDialog by remember { mutableIntStateOf(0) } // 1 = edit, 2 = info
    var doubleTapFeedback by remember { mutableStateOf(DoubleTapFeedback.NONE) }
    var doubleTapToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(pendingMenuDialog) {
        val target = pendingMenuDialog
        if (target != 0) {
            delay(100L)
            pendingMenuDialog = 0
            when (target) {
                1 -> showEditDialog = true
                2 -> showInfoDialog = true
            }
        }
    }

    LaunchedEffect(editCloseNonce) {
        if (editCloseNonce > 0) {
            showEditDialog = false
        }
    }

    LaunchedEffect(showVideoListSheet) {
        if (showVideoListSheet) {
            onPlaylistSheetOpened()
        }
    }

    val dismissOffsetY = remember { Animatable(0f) }
    val gestureController = remember(viewConfig) {
        VideoGestureController(touchSlopPx = viewConfig.touchSlop)
    }
    var activeGestureAxis by remember { mutableStateOf(VideoGestureAxis.NONE) }
    var hudSeekTargetMs by remember { mutableLongStateOf(0L) }
    var gestureStartPositionMs by remember { mutableLongStateOf(0L) }

    fun bumpControls() {
        controlsVisible = true
        controlsInteractionToken++
    }

    fun triggerSeekRelative(deltaMs: Long, feedback: DoubleTapFeedback) {
        onSeekRelative(deltaMs)
        doubleTapFeedback = feedback
        doubleTapToken++
        bumpControls()
    }

    BackHandler {
        when {
            isLocked -> showLockedHint = true
            showEditDialog -> showEditDialog = false
            showInfoDialog -> showInfoDialog = false
            showMoreMenu -> showMoreMenu = false
            showSpeedMenu -> showSpeedMenu = false
            showVideoListSheet -> showVideoListSheet = false
            else -> onDismiss()
        }
    }

    // Auto-hide controls while playing and no menu/dialog/sheet/gesture is active.
    LaunchedEffect(
        controlsVisible,
        controlsInteractionToken,
        isPlaying,
        showSpeedMenu,
        showMoreMenu,
        showVideoListSheet,
        showEditDialog,
        showInfoDialog,
        activeGestureAxis,
        playbackError,
        isLocked,
    ) {
        if (
            controlsVisible &&
            isPlaying &&
            !showSpeedMenu &&
            !showMoreMenu &&
            !showVideoListSheet &&
            !showEditDialog &&
            !showInfoDialog &&
            activeGestureAxis == VideoGestureAxis.NONE &&
            playbackError == null &&
            !isLocked
        ) {
            delay(AUTO_HIDE_CONTROLS_MS)
            controlsVisible = false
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
            .testTag("video_player_root"),
    ) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val dismissThresholdPx = remember(density, heightPx) {
            minOf(heightPx * 0.28f, with(density) { 180.dp.toPx() })
        }
        val swipeUpThresholdPx = remember(density, heightPx) {
            minOf(heightPx * 0.14f, with(density) { 72.dp.toPx() })
        }
        val dismissVelocityThreshold = remember(density) { with(density) { 850.dp.toPx() } }
        val flingUpVelocityThreshold = remember(density) { with(density) { 800.dp.toPx() } }
        val dragBackdropAlpha = (1f - (dismissOffsetY.value / heightPx) * 0.75f).coerceIn(0.18f, 1f)

        // Outer translucent backdrop so underlying library peeks beneath as video body pulls down
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = dragBackdropAlpha)),
        )

        // Movable player body container (tracks vertical pull-down drag with the finger)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer {
                    translationY = dismissOffsetY.value.coerceAtLeast(0f)
                }
                .background(Color.Black)
                .testTag("video_player_body"),
        ) {
            // Video Surface
            videoSurfaceContent(isFillMode)

            // Gesture layer:
            // - Tap: toggle controls
            // - Double-tap left/right: -10s / +10s
            // - Horizontal drag: seek forward/backward
            // - Vertical drag down: drag video body itself & dismiss when pulled to threshold/end
            // - Vertical drag up: open videos playlist sheet
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(isLocked, playbackError, widthPx) {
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
                                    triggerSeekRelative(-VIDEO_SEEK_STEP_MS, DoubleTapFeedback.BACK_10)
                                } else {
                                    triggerSeekRelative(VIDEO_SEEK_STEP_MS, DoubleTapFeedback.FORWARD_10)
                                }
                            },
                        )
                    }
                    .pointerInput(isLocked, widthPx, heightPx, playbackError) {
                        if (isLocked || playbackError != null) return@pointerInput
                        var velocityTracker = VelocityTracker()
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                velocityTracker = VelocityTracker()
                                gestureStartPositionMs = currentPositionProvider().coerceAtLeast(0L)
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
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val axis = gestureController.onDragDelta(
                                    deltaX = dragAmount.x,
                                    deltaY = dragAmount.y,
                                )
                                activeGestureAxis = axis
                                when (axis) {
                                    VideoGestureAxis.HORIZONTAL_SEEK -> {
                                        val effectiveDuration = durationProvider().coerceAtLeast(durationMs)
                                        hudSeekTargetMs = gestureController.computeSeekTargetMs(
                                            startPositionMs = gestureStartPositionMs,
                                            durationMs = effectiveDuration,
                                        )
                                    }
                                    VideoGestureAxis.VERTICAL_DRAG -> {
                                        val nextOffset = gestureController.deltaY.coerceAtLeast(0f)
                                        scope.launch {
                                            dismissOffsetY.snapTo(nextOffset)
                                        }
                                    }
                                    VideoGestureAxis.NONE -> Unit
                                }
                            },
                            onDragEnd = {
                                val velocityY = runCatching { velocityTracker.calculateVelocity().y }.getOrDefault(0f)
                                when (activeGestureAxis) {
                                    VideoGestureAxis.HORIZONTAL_SEEK -> {
                                        onSeekTo(hudSeekTargetMs)
                                    }
                                    VideoGestureAxis.VERTICAL_DRAG -> {
                                        val draggedDown = gestureController.deltaY.coerceAtLeast(0f)
                                        val draggedUp = -gestureController.deltaY
                                        val shouldDismiss = draggedDown >= dismissThresholdPx ||
                                            (velocityY >= dismissVelocityThreshold && draggedDown >= 48f)
                                        val shouldOpenPlaylist = draggedDown <= 12f && (
                                            draggedUp >= swipeUpThresholdPx ||
                                                (velocityY <= -flingUpVelocityThreshold && draggedUp >= 24f)
                                            )
                                        if (shouldDismiss) {
                                            scope.launch {
                                                dismissOffsetY.animateTo(
                                                    targetValue = heightPx,
                                                    animationSpec = tween(durationMillis = 160),
                                                )
                                                onDismiss()
                                            }
                                        } else {
                                            scope.launch {
                                                dismissOffsetY.animateTo(0f, animationSpec = tween(durationMillis = 180))
                                            }
                                            if (shouldOpenPlaylist) {
                                                showVideoListSheet = true
                                                bumpControls()
                                            }
                                        }
                                    }
                                    VideoGestureAxis.NONE -> Unit
                                }
                                activeGestureAxis = VideoGestureAxis.NONE
                                gestureController.endDrag()
                            },
                            onDragCancel = {
                                scope.launch {
                                    dismissOffsetY.animateTo(0f, animationSpec = tween(durationMillis = 180))
                                }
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

            // Horizontal seek HUD (no volume/brightness swipes)
            if (activeGestureAxis == VideoGestureAxis.HORIZONTAL_SEEK) {
                val safeDur = durationMs.coerceAtLeast(1L)
                VideoSeekHudCard(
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
                    // Top Bar (Back, Title, Speed, Fit/Fill, Rotate, Lock, 3-dots Menu)
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(horizontal = 2.dp, vertical = 6.dp),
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
                                .padding(horizontal = 4.dp),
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
                                    modifier = Modifier.padding(horizontal = 8.dp),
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
                                            onSelectSpeed(speed)
                                            showSpeedMenu = false
                                            bumpControls()
                                        },
                                        modifier = Modifier.testTag("video_speed_option_$speed"),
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
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        // Rotate toggle
                        IconButton(
                            onClick = {
                                onToggleOrientation()
                                bumpControls()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("video_rotate_button"),
                        ) {
                            Icon(
                                imageVector = VideoControlIcons.RotateScreen,
                                contentDescription = stringResource(DsR.string.video_cd_rotate),
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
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
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        // Top Bar 3-dots Overflow Menu (Edit Info, File Info, Delete — matching Audio)
                        Box {
                            IconButton(
                                onClick = {
                                    showMoreMenu = true
                                    bumpControls()
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("video_more_menu_button"),
                            ) {
                                Icon(
                                    painter = painterResource(VPlayerUiIcons.More),
                                    contentDescription = stringResource(DsR.string.video_cd_more),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            DropdownMenu(
                                expanded = showMoreMenu,
                                onDismissRequest = { showMoreMenu = false },
                                containerColor = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.testTag("video_more_dropdown_menu"),
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(DsR.string.action_edit_info),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            painter = painterResource(VPlayerUiIcons.Edit),
                                            contentDescription = stringResource(DsR.string.action_edit_info),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    onClick = {
                                        showMoreMenu = false
                                        pendingMenuDialog = 1
                                    },
                                    modifier = Modifier.testTag("video_menu_edit_item"),
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(DsR.string.action_file_info),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            painter = painterResource(VPlayerUiIcons.Info),
                                            contentDescription = stringResource(DsR.string.action_file_info),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    onClick = {
                                        showMoreMenu = false
                                        pendingMenuDialog = 2
                                    },
                                    modifier = Modifier.testTag("video_menu_info_item"),
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(DsR.string.video_action_delete),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = VPlayerThemeExtras.colors.accentRed,
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            painter = painterResource(VPlayerUiIcons.Trash),
                                            contentDescription = stringResource(DsR.string.video_action_delete),
                                            tint = VPlayerThemeExtras.colors.accentRed,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    },
                                    onClick = {
                                        showMoreMenu = false
                                        onDeleteVideo()
                                    },
                                    modifier = Modifier.testTag("video_menu_delete_item"),
                                )
                            }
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
                                    .clickable { triggerSeekRelative(-VIDEO_SEEK_STEP_MS, DoubleTapFeedback.BACK_10) }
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
                                        onTogglePlayPause()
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
                                    .clickable { triggerSeekRelative(VIDEO_SEEK_STEP_MS, DoubleTapFeedback.FORWARD_10) }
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
                                        onSeekTo(target)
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
                            shape = MaterialTheme.shapes.small,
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
                                text = playbackError,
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
                                        .clickable(onClick = onRetry)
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

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(bottom = 68.dp),
            )
        }
    }

    if (showVideoListSheet) {
        VideoPlayerPlaylistSheet(
            videos = playlistVideos,
            currentVideoKey = currentVideoKey,
            onSelectVideo = { picked ->
                showVideoListSheet = false
                onSelectPlaylistVideo(picked)
            },
            onDismiss = { showVideoListSheet = false },
        )
    }

    if (showEditDialog) {
        VideoEditInfoDialog(
            initialTitle = videoMeta.title,
            isMp4 = videoMeta.isMp4,
            isSaving = isSavingEdit,
            onSave = onSaveEdit,
            onDismiss = { showEditDialog = false },
        )
    }

    if (showInfoDialog) {
        VideoFileInfoDialog(
            video = videoMeta,
            fallbackDurationMs = durationMs,
            onDismiss = { showInfoDialog = false },
        )
    }
}

@Composable
private fun VideoSeekHudCard(
    label: String,
    value: String,
    progressFraction: Float,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color.Black.copy(alpha = 0.80f),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f)),
        modifier = modifier.width(210.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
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
