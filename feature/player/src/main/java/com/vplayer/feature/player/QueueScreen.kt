package com.vplayer.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import com.vplayer.core.designsystem.components.VPlayerFastScroller
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntOffset
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.vplayer.core.data.local.mediastore.ArtworkResolver
import com.vplayer.core.data.local.mediastore.DefaultArtworkConfig
import com.vplayer.core.data.local.mediastore.ResolvedArtwork
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.CrossfadePlayPauseIcon
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.VinylArtworkPlaceholder
import com.vplayer.core.designsystem.components.formatDurationMs
import androidx.compose.ui.res.pluralStringResource
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.LocalDefaultArtwork
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.pressScale
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import com.vplayer.core.player.engine.QueueOrderOperations
import com.vplayer.core.player.engine.TrackRepeatController
import kotlinx.coroutines.delay

private data class QueueUndoEntry(
    val track: MediaTrack,
    val rawIndex: Int,
    val shuffleDisplayPos: Int,
)

private const val QUEUE_UNDO_TIMEOUT_MS = 5_000L

/**
 * Full-screen queue view replacing the old half-screen bottom sheet:
 * - Top: compact single-row currently playing header (thumbnail, title, play/pause); tap returns to player.
 * - Middle: scrollable, drag-reorderable queue list filling all remaining height.
 * - Bottom (fixed, strictly LTR): Repeat | Sequential | Shuffle.
 *   Tapping Repeat toggles a compact LTR counter (`- | count | +`) where `< 1` displays `∞`.
 */
@Composable
fun QueueScreen(
    queue: List<MediaTrack>,
    currentTrack: MediaTrack?,
    isPlaying: Boolean,
    isShuffleEnabled: Boolean,
    trackRepeatCount: Int,
    onTogglePlayPause: () -> Unit,
    onPlayIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onSetShuffleEnabled: (Boolean) -> Unit,
    onIncrementRepeatCount: () -> Unit,
    onDecrementRepeatCount: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    shuffleOrder: List<Int> = emptyList(),
    onReshuffle: () -> Unit = { onSetShuffleEnabled(true) },
    onRestoreItem: ((track: MediaTrack, rawIndex: Int, shuffleDisplayPos: Int) -> Unit)? = null,
    onSetRepeatCount: (Int) -> Unit = {},
) {
    BackHandler(onBack = onDismiss)

    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val itemStepPx = remember(density) { with(density) { 80.dp.toPx() } }
    val autoScrollEdgeZonePx = remember(density) { with(density) { 72.dp.toPx() } }
    val autoScrollMaxStepPx = remember(density) { with(density) { 14.dp.toPx() } }
    val normalizedRepeatCount = remember(trackRepeatCount) {
        TrackRepeatController.normalize(trackRepeatCount)
    }

    val animationsEnabled = LocalAnimationsEnabled.current
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var dragPointerRootY by remember { mutableFloatStateOf(0f) }
    var listViewportTopRootY by remember { mutableFloatStateOf(0f) }
    var listViewportBottomRootY by remember { mutableFloatStateOf(0f) }
    var showRepeatCounter by remember { mutableStateOf(false) }
    var pendingUndo by remember { mutableStateOf<QueueUndoEntry?>(null) }
    var restoredTrackEpochs by remember { mutableStateOf<Map<Long, Int>>(emptyMap()) }
    var recenterRequestVersion by remember { mutableStateOf(0) }
    var pendingRecenterTrackId by remember { mutableStateOf<Long?>(null) }
    var isProgrammaticCenteringScroll by remember { mutableStateOf(false) }
    var suppressAutoScrollAfterRemoval by remember { mutableStateOf(false) }
    LaunchedEffect(pendingUndo) {
        if (pendingUndo != null) {
            delay(QUEUE_UNDO_TIMEOUT_MS)
            pendingUndo = null
        }
    }

    val currentRealIndex = remember(queue, currentTrack?.id) {
        currentTrack?.id?.let { id -> queue.indexOfFirst { it.id == id } } ?: -1
    }

    val displayEntries = remember(queue, currentTrack?.id, isShuffleEnabled, shuffleOrder) {
        QueueOrderOperations.buildDisplayOrderWithHistory(
            queue = queue,
            currentTrackId = currentTrack?.id,
            isShuffleEnabled = isShuffleEnabled,
            shuffleOrder = shuffleOrder,
        )
    }
    val stableDragKeys = remember(displayEntries) {
        QueueOrderOperations.buildStableDragKeys(displayEntries.map { it.value })
    }

    val activeDisplayIndex = remember(displayEntries, currentRealIndex) {
        if (currentRealIndex < 0) -1
        else displayEntries.indexOfFirst { it.index == currentRealIndex }
    }

    val playedCount = activeDisplayIndex.coerceAtLeast(0)
    val upcomingCount = if (activeDisplayIndex >= 0) {
        (displayEntries.size - activeDisplayIndex - 1).coerceAtLeast(0)
    } else {
        displayEntries.size
    }
    val rowHeightEstimatePx = remember(density) { with(density) { 81.dp.toPx().toInt() } }
    val playedHeaderHeightPx = remember(density) { with(density) { 28.dp.toPx().toInt() } }
    val playedStateLabel = stringResource(DsR.string.queue_state_played)
    val nowPlayingStateLabel = stringResource(DsR.string.queue_state_now_playing)

    val latestQueueSize by rememberUpdatedState(displayEntries.size)
    val latestOnMoveItem by rememberUpdatedState(onMoveItem)
    val latestOnRemoveIndex by rememberUpdatedState(onRemoveIndex)
    val latestIsShuffleEnabled by rememberUpdatedState(isShuffleEnabled)
    val latestOnRestoreItem by rememberUpdatedState(onRestoreItem)
    val swipeRemoveLabel = stringResource(DsR.string.queue_swipe_remove_label)
    val latestCurrentTrackId by rememberUpdatedState(currentTrack?.id)
    val triggerRemove: (MediaTrack, Int, Int) -> Unit = { track, realIndex, displayIndex ->
        pendingRecenterTrackId = null
        if (track.id == latestCurrentTrackId) {
            suppressAutoScrollAfterRemoval = true
        }
        if (latestOnRestoreItem != null) {
            pendingUndo = QueueUndoEntry(
                track = track,
                rawIndex = realIndex,
                shuffleDisplayPos = if (latestIsShuffleEnabled) displayIndex else -1,
            )
        }
        latestOnRemoveIndex(realIndex)
    }
    val latestTriggerRemove by rememberUpdatedState(triggerRemove)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("queue_screen"),
    ) {
        NothingDotGridBackground(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            // 1. Compact single-row currently playing bar (tap returns to player)
            QueueNowPlayingBar(
                currentTrack = currentTrack,
                isPlaying = isPlaying,
                onTogglePlayPause = onTogglePlayPause,
                onReturnToPlayer = onDismiss,
            )

            DottedDivider()

            // Slim count strip keeping maximum vertical space for the queue list
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(DsR.string.queue_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = pluralStringResource(DsR.plurals.tracks_count, displayEntries.size, displayEntries.size),
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 2. Full-height scrollable queue list
            if (displayEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(DsR.string.queue_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    val viewportHeightPx = with(density) { maxHeight.toPx().toInt() }
                    val initialCenter = remember(viewportHeightPx) {
                        QueueOrderOperations.computeCenteredScrollPosition(
                            activeDisplayIndex = activeDisplayIndex,
                            viewportHeightPx = viewportHeightPx,
                            itemHeightPx = rowHeightEstimatePx,
                            extraHeightBeforeActivePx = if (playedCount > 0) playedHeaderHeightPx else 0,
                        )
                    }
                    val listState = rememberLazyListState(
                        initialFirstVisibleItemIndex = initialCenter.first,
                        initialFirstVisibleItemScrollOffset = initialCenter.second,
                    )
                    var lastFollowedTrackId by remember { mutableStateOf<Long?>(null) }
                    var lastFollowedShuffleEnabled by remember { mutableStateOf<Boolean?>(null) }
                    var lastHandledRecenterVersion by remember { mutableStateOf(0) }
                    var lastCenteredDisplayIndex by remember { mutableStateOf(-1) }
                    LaunchedEffect(listState.isScrollInProgress) {
                        if (listState.isScrollInProgress && !isProgrammaticCenteringScroll) {
                            pendingRecenterTrackId = null
                        }
                    }
                    LaunchedEffect(
                        currentTrack?.id,
                        isShuffleEnabled,
                        recenterRequestVersion,
                        activeDisplayIndex,
                    ) {
                        val activeId = currentTrack?.id ?: return@LaunchedEffect
                        if (activeDisplayIndex < 0) return@LaunchedEffect
                        val explicitRecenter = recenterRequestVersion != lastHandledRecenterVersion
                        val modeChanged = lastFollowedShuffleEnabled != null &&
                            lastFollowedShuffleEnabled != isShuffleEnabled
                        val trackChanged = lastFollowedTrackId != activeId
                        val isInitialFollow = lastFollowedTrackId == null
                        val followPendingRecenter = pendingRecenterTrackId == activeId &&
                            activeDisplayIndex != lastCenteredDisplayIndex

                        lastHandledRecenterVersion = recenterRequestVersion
                        lastFollowedShuffleEnabled = isShuffleEnabled
                        lastFollowedTrackId = activeId

                        if (modeChanged) {
                            pendingRecenterTrackId = activeId
                        } else if (trackChanged) {
                            pendingRecenterTrackId = null
                        }

                        if (suppressAutoScrollAfterRemoval && !explicitRecenter && !modeChanged) {
                            suppressAutoScrollAfterRemoval = false
                            return@LaunchedEffect
                        }
                        suppressAutoScrollAfterRemoval = false

                        if (!explicitRecenter && !modeChanged && !trackChanged && !followPendingRecenter) {
                            return@LaunchedEffect
                        }

                        val target = QueueOrderOperations.computeCenteredScrollPosition(
                            activeDisplayIndex = activeDisplayIndex,
                            viewportHeightPx = viewportHeightPx,
                            itemHeightPx = rowHeightEstimatePx,
                            extraHeightBeforeActivePx = if (playedCount > 0) playedHeaderHeightPx else 0,
                        )
                        if (draggingIndex == null && (explicitRecenter || modeChanged || followPendingRecenter || !listState.isScrollInProgress)) {
                            lastCenteredDisplayIndex = activeDisplayIndex
                            isProgrammaticCenteringScroll = true
                            try {
                                // Jump straight to the playing song on initial open, Sequential/Shuffle switch,
                                // or explicit mode button tap so the list focuses immediately instead of scrolling
                                // from the top across long queues.
                                if (animationsEnabled && trackChanged && !isInitialFollow && !modeChanged && !explicitRecenter && !followPendingRecenter) {
                                    listState.animateScrollToItem(target.first, target.second)
                                } else {
                                    listState.scrollToItem(target.first, target.second)
                                }
                            } finally {
                                isProgrammaticCenteringScroll = false
                            }
                        }
                    }

                    val applyDragSwapIfNeeded: () -> Unit = {
                        var current = draggingIndex
                        val lastIdx = latestQueueSize - 1
                        while (current != null && dragOffsetY > itemStepPx && current < lastIdx) {
                            pendingUndo = null
                            latestOnMoveItem(current, current + 1)
                            current += 1
                            draggingIndex = current
                            dragOffsetY -= itemStepPx
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        while (current != null && dragOffsetY < -itemStepPx && current > 0) {
                            pendingUndo = null
                            latestOnMoveItem(current, current - 1)
                            current -= 1
                            draggingIndex = current
                            dragOffsetY += itemStepPx
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }

                    val isDraggingActive = draggingIndex != null
                    LaunchedEffect(isDraggingActive) {
                        if (!isDraggingActive) return@LaunchedEffect
                        while (draggingIndex != null) {
                            withFrameNanos { }
                            val delta = QueueOrderOperations.computeDragAutoScrollDelta(
                                pointerY = dragPointerRootY,
                                viewportTopY = listViewportTopRootY,
                                viewportBottomY = listViewportBottomRootY,
                                edgeZonePx = autoScrollEdgeZonePx,
                                maxStepPx = autoScrollMaxStepPx,
                                canScrollBackward = listState.canScrollBackward,
                                canScrollForward = listState.canScrollForward,
                            )
                            if (delta != 0f) {
                                val scrolled = listState.scrollBy(delta)
                                if (scrolled != 0f) {
                                    dragOffsetY += scrolled
                                    applyDragSwapIfNeeded()
                                }
                            }
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .onGloballyPositioned { coords ->
                                val bounds = coords.boundsInRoot()
                                listViewportTopRootY = bounds.top
                                listViewportBottomRootY = bounds.bottom
                            }
                            .testTag("queue_lazy_column"),
                        contentPadding = PaddingValues(bottom = 8.dp),
                    ) {
                        itemsIndexed(
                            items = displayEntries,
                            key = { index, entry ->
                                val baseKey = stableDragKeys.getOrNull(index) ?: "${entry.value.id}#${entry.index}"
                                val trackEpoch = restoredTrackEpochs[entry.value.id] ?: 0
                                if (trackEpoch == 0) baseKey else "$baseKey@u$trackEpoch"
                            },
                            contentType = { _, _ -> "queue_item" },
                        ) { index, entry ->
                            val realIndex = entry.index
                            val track = entry.value
                            val baseKey = stableDragKeys.getOrNull(index) ?: "${track.id}#$realIndex"
                            val trackEpoch = restoredTrackEpochs[track.id] ?: 0
                            val entryKey = if (trackEpoch == 0) baseKey else "$baseKey@u$trackEpoch"
                            val isActive = currentRealIndex >= 0 && realIndex == currentRealIndex
                            val isPlayed = activeDisplayIndex > 0 && index < activeDisplayIndex
                            val showPlayedHeader = playedCount > 0 && index == 0
                            val showUpNextHeader = activeDisplayIndex >= 0 && upcomingCount > 0 && index == activeDisplayIndex + 1
                            val isDragging = draggingIndex == index
                            val latestIndex by rememberUpdatedState(index)
                            val effectiveArtUri = if (isActive && currentTrack != null) {
                                currentTrack.albumArtUri
                            } else {
                                track.albumArtUri
                            }
                            val effectiveCoverPath = if (isActive && currentTrack != null) {
                                currentTrack.coverPath
                            } else {
                                track.coverPath
                            }
                            val effectiveSizeBytes = if (isActive && currentTrack != null) {
                                currentTrack.sizeBytes
                            } else {
                                track.sizeBytes
                            }
                            val resolvedArtUri = remember(
                                track.id,
                                track.dateModifiedSec,
                                effectiveSizeBytes,
                                track.contentUri,
                                effectiveArtUri,
                                effectiveCoverPath,
                                track.mediaType,
                            ) {
                                when (
                                    val resolved = ArtworkResolver.resolveForFields(
                                        trackId = track.id,
                                        dateModifiedSec = track.dateModifiedSec,
                                        contentUri = track.contentUri,
                                        albumArtUri = effectiveArtUri,
                                        coverPath = effectiveCoverPath,
                                        isAudio = track.mediaType == MediaType.AUDIO,
                                        sizeBytes = effectiveSizeBytes,
                                    )
                                ) {
                                    is ResolvedArtwork.CustomCover -> resolved.uri
                                    is ResolvedArtwork.FileArtwork -> resolved.uri
                                    else -> null
                                }
                            }
                            val itemTitleColor = when {
                                isActive -> MaterialTheme.colorScheme.primary
                                isPlayed -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
                                else -> MaterialTheme.colorScheme.onBackground
                            }
                            val itemSubtitleColor = if (isPlayed) {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            val itemIconTint = when {
                                isDragging -> MaterialTheme.colorScheme.primary
                                isPlayed -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (showPlayedHeader) {
                                    QueueSectionHeader(
                                        title = stringResource(DsR.string.queue_section_played),
                                        count = playedCount,
                                        testTag = "queue_played_header",
                                    )
                                }
                                if (showUpNextHeader) {
                                    QueueSectionHeader(
                                        title = stringResource(DsR.string.queue_section_up_next),
                                        count = upcomingCount,
                                        testTag = "queue_up_next_header",
                                    )
                                }

                                val latestTrack by rememberUpdatedState(track)
                                val latestRealIndex by rememberUpdatedState(realIndex)
                                val latestDragging by rememberUpdatedState(draggingIndex != null)
                                var rowWidthPx by remember(entryKey) { mutableFloatStateOf(0f) }
                                val latestRowWidthPx by rememberUpdatedState(rowWidthPx)
                                var swipeRemoveDispatched by remember(entryKey) { mutableStateOf(false) }
                                val swipeOffsetX = remember(entryKey) { Animatable(0f) }
                                val swipeScope = rememberCoroutineScope()
                                val currentOffsetPx = swipeOffsetX.value
                                val isRowSwiping = abs(currentOffsetPx) > 1f
                                val revealingLeftSide = currentOffsetPx > 0f

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onSizeChanged { rowWidthPx = it.width.toFloat() }
                                        .zIndex(if (isDragging) 1f else 0f)
                                        .pointerInput(entryKey) {
                                            var dragOffsetPx = 0f
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    if (!latestDragging && !swipeRemoveDispatched) {
                                                        dragOffsetPx = swipeOffsetX.value
                                                        swipeScope.launch { swipeOffsetX.stop() }
                                                    }
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    if (latestDragging || swipeRemoveDispatched) return@detectHorizontalDragGestures
                                                    val maxOffset = latestRowWidthPx.takeIf { it > 0f } ?: return@detectHorizontalDragGestures
                                                    change.consume()
                                                    dragOffsetPx = (dragOffsetPx + dragAmount).coerceIn(-maxOffset, maxOffset)
                                                    val target = dragOffsetPx
                                                    swipeScope.launch { swipeOffsetX.snapTo(target) }
                                                },
                                                onDragEnd = {
                                                    if (latestDragging || swipeRemoveDispatched) {
                                                        swipeScope.launch { swipeOffsetX.animateTo(0f, spring()) }
                                                        return@detectHorizontalDragGestures
                                                    }
                                                    val width = latestRowWidthPx
                                                    val finalOffsetAbs = abs(dragOffsetPx)
                                                    // Only delete when released at >= 50% of the row width.
                                                    // Swiping to the end and dragging back before releasing NEVER deletes.
                                                    if (width > 0f && finalOffsetAbs >= width * 0.50f) {
                                                        swipeRemoveDispatched = true
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        latestTriggerRemove(latestTrack, latestRealIndex, latestIndex)
                                                    } else {
                                                        swipeScope.launch { swipeOffsetX.animateTo(0f, spring()) }
                                                    }
                                                },
                                                onDragCancel = {
                                                    dragOffsetPx = 0f
                                                    swipeScope.launch { swipeOffsetX.animateTo(0f, spring()) }
                                                },
                                            )
                                        }
                                        .testTag("queue_swipe_$index"),
                                ) {
                                    // Swipe-to-remove background revealed behind the dragged row.
                                    val bgColor by animateColorAsState(
                                        targetValue = if (isRowSwiping) {
                                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f)
                                        } else {
                                            Color.Transparent
                                        },
                                        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
                                        label = "queue_swipe_bg",
                                    )
                                    Box(
                                        modifier = Modifier
                                            .matchParentSize()
                                            .background(bgColor)
                                            .padding(horizontal = 20.dp),
                                        contentAlignment = if (revealingLeftSide) {
                                            AbsoluteAlignment.CenterLeft
                                        } else {
                                            AbsoluteAlignment.CenterRight
                                        },
                                    ) {
                                        if (isRowSwiping) {
                                            Row(
                                                modifier = Modifier.testTag("queue_swipe_bg_$index"),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Icon(
                                                    painter = painterResource(VPlayerUiIcons.RemoveCircle),
                                                    contentDescription = swipeRemoveLabel,
                                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                                Text(
                                                    text = swipeRemoveLabel,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                                )
                                            }
                                        }
                                    }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .absoluteOffset { IntOffset(swipeOffsetX.value.roundToInt(), 0) }
                                        .graphicsLayer {
                                            translationY = if (isDragging) dragOffsetY else 0f
                                            alpha = if (isDragging) 0.92f else 1f
                                        }
                                        .background(
                                            when {
                                                isDragging -> MaterialTheme.colorScheme.surface
                                                isRowSwiping -> MaterialTheme.colorScheme.background
                                                else -> Color.Transparent
                                            },
                                        )
                                        .background(
                                            if (isActive && !isDragging) {
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                            } else {
                                                Color.Transparent
                                            },
                                        )
                                        .heightIn(min = 80.dp)
                                        .clickable { onPlayIndex(realIndex) }
                                        .semantics {
                                            if (isActive) {
                                                stateDescription = nowPlayingStateLabel
                                            } else if (isPlayed) {
                                                stateDescription = playedStateLabel
                                            }
                                        }
                                        .padding(
                                            start = if (isActive) 4.dp else 12.dp,
                                            end = 4.dp,
                                            top = 8.dp,
                                            bottom = 8.dp,
                                        )
                                        .testTag("queue_item_$index"),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (isActive) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.dp)
                                                .height(44.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary),
                                        )
                                        Spacer(modifier = Modifier.width(5.dp))
                                    }

                                    QueueTrackThumbnail(
                                        artUri = resolvedArtUri,
                                        contentDescription = null,
                                        size = 56.dp,
                                        modifier = Modifier
                                            .graphicsLayer { alpha = if (isPlayed) 0.52f else 1f }
                                            .testTag("queue_art_$index"),
                                    )

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (isActive) {
                                                NothingStatusDot(
                                                    isActive = true,
                                                    contentDescription = track.title,
                                                    size = 7.dp,
                                                )
                                            }
                                            val defaultRowFont = MaterialTheme.typography.titleMedium.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                                            Text(
                                                text = track.title,
                                                style = MaterialTheme.typography.titleMedium.copy(
                                                    fontSize = 17.sp,
                                                    lineHeight = 23.sp,
                                                    fontFamily = resolveTrackTitleFontFamily(track.fontKey, defaultRowFont),
                                                    textDirection = TextDirection.ContentOrRtl,
                                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                                ),
                                                color = itemTitleColor,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = "${track.artist} · ${formatDurationMs(track.durationMs)}",
                                            style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp,
                                                textDirection = TextDirection.ContentOrRtl,
                                            ),
                                            color = itemSubtitleColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(4.dp))

                                    var handleRootTopY by remember { mutableFloatStateOf(0f) }
                                    val latestHandleRootTopY by rememberUpdatedState(handleRootTopY)
                                    val dragHandleCd = stringResource(DsR.string.queue_cd_drag, track.title)
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .onGloballyPositioned { coords ->
                                                handleRootTopY = coords.boundsInRoot().top
                                            }
                                            .pointerInput(entryKey) {
                                                detectVerticalDragGestures(
                                                    onDragStart = { startOffset ->
                                                        draggingIndex = latestIndex
                                                        dragOffsetY = 0f
                                                        dragPointerRootY = latestHandleRootTopY + startOffset.y
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    },
                                                    onDragEnd = {
                                                        draggingIndex = null
                                                        dragOffsetY = 0f
                                                    },
                                                    onDragCancel = {
                                                        draggingIndex = null
                                                        dragOffsetY = 0f
                                                    },
                                                    onVerticalDrag = { change, dragAmount ->
                                                        change.consume()
                                                        dragOffsetY += dragAmount
                                                        dragPointerRootY += dragAmount
                                                        applyDragSwapIfNeeded()
                                                    },
                                                )
                                            }
                                            .semantics { contentDescription = dragHandleCd }
                                            .testTag("queue_drag_$index"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        TwoLineDragHandle(
                                            tint = itemIconTint,
                                            modifier = Modifier.size(width = 20.dp, height = 14.dp),
                                        )
                                    }
                                }
                                }

                                if (index < displayEntries.lastIndex && index != activeDisplayIndex) {
                                    DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                }
                            }
                        }
                    }
                    VPlayerFastScroller(
                        listState = listState,
                        itemCount = displayEntries.size,
                        enabled = !isDraggingActive,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }

            // 3. Inline compact repeat counter panel (only visible after tapping Repeat)
            AnimatedVisibility(
                visible = showRepeatCounter,
                enter = fadeIn(VPlayerMotion.stateFloatSpec(animationsEnabled)) +
                    expandVertically(
                        animationSpec = if (animationsEnabled) {
                            tween(durationMillis = VPlayerMotion.STATE_DURATION_MS)
                        } else {
                            snap()
                        },
                    ),
                exit = fadeOut(VPlayerMotion.stateFloatSpec(animationsEnabled)) +
                    shrinkVertically(
                        animationSpec = if (animationsEnabled) {
                            tween(durationMillis = VPlayerMotion.STATE_DURATION_MS)
                        } else {
                            snap()
                        },
                    ),
            ) {
                RepeatCounterPanel(
                    repeatCount = normalizedRepeatCount,
                    onDecrement = onDecrementRepeatCount,
                    onIncrement = onIncrementRepeatCount,
                    onSetCount = onSetRepeatCount,
                    onClose = { showRepeatCounter = false },
                )
            }

            // 3b. Compact Undo banner after removing a track from the queue
            AnimatedVisibility(
                visible = pendingUndo != null && onRestoreItem != null,
                enter = fadeIn(VPlayerMotion.stateFloatSpec(animationsEnabled)) +
                    expandVertically(
                        animationSpec = if (animationsEnabled) {
                            tween(durationMillis = VPlayerMotion.STATE_DURATION_MS)
                        } else {
                            snap()
                        },
                    ),
                exit = fadeOut(VPlayerMotion.stateFloatSpec(animationsEnabled)) +
                    shrinkVertically(
                        animationSpec = if (animationsEnabled) {
                            tween(durationMillis = VPlayerMotion.STATE_DURATION_MS)
                        } else {
                            snap()
                        },
                    ),
            ) {
                val entry = pendingUndo
                if (entry != null && onRestoreItem != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("queue_undo_banner"),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(DsR.string.queue_removed_message, entry.track.title),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    textDirection = TextDirection.ContentOrRtl,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    restoredTrackEpochs = restoredTrackEpochs.toMutableMap().apply {
                                        put(entry.track.id, (this[entry.track.id] ?: 0) + 1)
                                    }
                                    onRestoreItem.invoke(
                                        entry.track,
                                        entry.rawIndex,
                                        entry.shuffleDisplayPos,
                                    )
                                    pendingUndo = null
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("queue_undo_button"),
                            ) {
                                Text(
                                    text = stringResource(DsR.string.queue_undo_action),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }

            DottedDivider()

            // 4. Fixed bottom mode bar: strictly LTR -> Repeat | Sequential | Shuffle
            QueueBottomModeBar(
                isShuffleEnabled = isShuffleEnabled,
                repeatCount = normalizedRepeatCount,
                isRepeatPanelOpen = showRepeatCounter,
                onRepeatClick = { showRepeatCounter = !showRepeatCounter },
                onSequentialClick = {
                    pendingUndo = null
                    suppressAutoScrollAfterRemoval = false
                    pendingRecenterTrackId = currentTrack?.id
                    recenterRequestVersion += 1
                    onSetShuffleEnabled(false)
                },
                onShuffleClick = {
                    pendingUndo = null
                    suppressAutoScrollAfterRemoval = false
                    pendingRecenterTrackId = currentTrack?.id
                    recenterRequestVersion += 1
                    onReshuffle()
                },
            )
        }
    }
}

@Composable
private fun QueueNowPlayingBar(
    currentTrack: MediaTrack?,
    isPlaying: Boolean,
    onTogglePlayPause: () -> Unit,
    onReturnToPlayer: () -> Unit,
) {
    val returnCd = stringResource(DsR.string.queue_cd_return_to_player)
    val playPauseCd = stringResource(
        if (isPlaying) DsR.string.player_cd_pause else DsR.string.player_cd_play,
    )
    val title = currentTrack?.title ?: stringResource(DsR.string.np_no_track_title)
    val resolvedArtUri = remember(
        currentTrack?.id,
        currentTrack?.dateModifiedSec,
        currentTrack?.sizeBytes,
        currentTrack?.contentUri,
        currentTrack?.albumArtUri,
        currentTrack?.coverPath,
        currentTrack?.mediaType,
    ) {
        currentTrack?.let { track ->
            when (
                val resolved = ArtworkResolver.resolveForFields(
                    trackId = track.id,
                    dateModifiedSec = track.dateModifiedSec,
                    contentUri = track.contentUri,
                    albumArtUri = track.albumArtUri,
                    coverPath = track.coverPath,
                    isAudio = track.mediaType == MediaType.AUDIO,
                    sizeBytes = track.sizeBytes,
                )
            ) {
                is ResolvedArtwork.CustomCover -> resolved.uri
                is ResolvedArtwork.FileArtwork -> resolved.uri
                else -> null
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .background(MaterialTheme.colorScheme.surface)
            .clickable(
                role = Role.Button,
                onClickLabel = returnCd,
                onClick = onReturnToPlayer,
            )
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
            .semantics { contentDescription = returnCd }
            .testTag("queue_now_playing_bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        QueueTrackThumbnail(
            artUri = resolvedArtUri,
            contentDescription = currentTrack?.title,
            size = 40.dp,
            modifier = Modifier.testTag("queue_now_playing_art"),
        )

        val defaultBarFont = MaterialTheme.typography.titleMedium.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = resolveTrackTitleFontFamily(currentTrack?.fontKey, defaultBarFont),
                textDirection = TextDirection.ContentOrRtl,
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .testTag("queue_now_playing_title"),
        )

        IconButton(
            onClick = onTogglePlayPause,
            modifier = Modifier.testTag("queue_play_pause_button"),
        ) {
            CrossfadePlayPauseIcon(
                isPlaying = isPlaying,
                contentDescription = playPauseCd,
                tint = MaterialTheme.colorScheme.onBackground,
                iconSize = 24.dp,
            )
        }
    }
}

/**
 * Downsampled queue artwork thumbnail sized explicitly to its layout slot (`48.dp` matches
 * `LibraryTrackItemRow` so Coil's memory cache entries are shared with zero extra decode/RAM).
 * Guards `onSuccess`/`onError` against stale callbacks during fast scrolling in long queues.
 */
@Composable
internal fun QueueTrackThumbnail(
    artUri: String?,
    contentDescription: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val defaultArtworkUi = LocalDefaultArtwork.current
    val fallback = remember(defaultArtworkUi.uri, defaultArtworkUi.version) {
        ArtworkResolver.resolveFallback(
            DefaultArtworkConfig(uri = defaultArtworkUi.uri, version = defaultArtworkUi.version),
        )
    }
    val targetPx = remember(size, density) {
        with(density) { size.roundToPx().coerceAtLeast(32) }
    }
    val shape = MaterialTheme.shapes.small
    val borderColor = MaterialTheme.colorScheme.outline
    var imageLoaded by remember(artUri) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .drawWithCache {
                val radiusPx = shape.topStart.toPx(this.size, this)
                val radius = CornerRadius(radiusPx, radiusPx)
                val stroke = Stroke(width = 1.dp.toPx())
                onDrawBehind {
                    drawRoundRect(
                        color = borderColor,
                        cornerRadius = radius,
                        style = stroke,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (artUri.isNullOrBlank() || !imageLoaded) {
            when (fallback) {
                is ResolvedArtwork.DefaultCover -> {
                    var defaultLoaded by remember(fallback.cacheKey) { mutableStateOf(false) }
                    if (!defaultLoaded) {
                        VinylArtworkPlaceholder(modifier = Modifier.fillMaxSize())
                    }
                    val defaultRequest = remember(fallback.uri, fallback.cacheKey, targetPx) {
                        ImageRequest.Builder(context)
                            .data(fallback.uri)
                            .memoryCacheKey(fallback.cacheKey)
                            .diskCacheKey(fallback.cacheKey)
                            .size(targetPx, targetPx)
                            .precision(Precision.INEXACT)
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = defaultRequest,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Crop,
                        onSuccess = { defaultLoaded = true },
                        onError = { defaultLoaded = false },
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(shape)
                            .testTag("default_cover_image"),
                    )
                }
                else -> {
                    VinylArtworkPlaceholder(modifier = Modifier.fillMaxSize())
                }
            }
        }
        if (!artUri.isNullOrBlank()) {
            val request = remember(artUri, targetPx) {
                ImageRequest.Builder(context)
                    .data(artUri)
                    .size(targetPx, targetPx)
                    .precision(Precision.INEXACT)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onLoading = { imageLoaded = false },
                onSuccess = { state ->
                    if (state.result.request.data == artUri) {
                        imageLoaded = true
                    }
                },
                onError = { state ->
                    if (state.result.request.data == artUri) {
                        imageLoaded = false
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape),
            )
        }
    }
}

@Composable
internal fun RepeatCounterPanel(
    repeatCount: Int,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    onClose: () -> Unit,
    onSetCount: (Int) -> Unit = {},
    tagPrefix: String = "queue_repeat",
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
    modifier: Modifier = Modifier,
) {
    val isRepeatActive = repeatCount != TrackRepeatController.DEFAULT_COUNT
    val displayValue = TrackRepeatController.formatDisplay(repeatCount)
    var isEditingNumber by remember { mutableStateOf(false) }
    var draftValue by remember { mutableStateOf(TextFieldValue("")) }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val editCountCd = stringResource(DsR.string.queue_repeat_cd_edit_count)

    val commitEdit: () -> Unit = {
        val raw = normalizeAsciiDigits(draftValue.text)
        val parsed = raw.toIntOrNull()
        if (parsed != null) {
            onSetCount(TrackRepeatController.normalize(parsed))
        }
        keyboardController?.hide()
        isEditingNumber = false
    }

    LaunchedEffect(isEditingNumber) {
        if (isEditingNumber) {
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 8.dp)
            .testTag("${tagPrefix}_counter_panel"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isRepeatActive || isEditingNumber) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
            } else {
                MaterialTheme.colorScheme.outline
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(DsR.string.queue_repeat_counter_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                if (isEditingNumber) {
                    IconButton(
                        onClick = commitEdit,
                        modifier = Modifier.testTag("${tagPrefix}_count_confirm"),
                    ) {
                        Icon(
                            painter = painterResource(VPlayerUiIcons.Check),
                            contentDescription = stringResource(DsR.string.queue_repeat_cd_confirm_count),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                IconButton(
                    onClick = {
                        keyboardController?.hide()
                        isEditingNumber = false
                        onClose()
                    },
                    modifier = Modifier.testTag("${tagPrefix}_counter_close"),
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Close),
                        contentDescription = stringResource(DsR.string.ui_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Strictly LTR: `-` on the left, tappable/editable number in center, `+` on the right
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 8.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RepeatStepButton(
                        painter = painterResource(VPlayerUiIcons.Minus),
                        contentDescription = stringResource(DsR.string.queue_repeat_cd_decrease),
                        onClick = {
                            if (isEditingNumber) {
                                keyboardController?.hide()
                                isEditingNumber = false
                            }
                            onDecrement()
                        },
                        testTag = "${tagPrefix}_decrement",
                    )

                    Spacer(modifier = Modifier.width(24.dp))

                    if (isEditingNumber) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.background,
                            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .width(84.dp)
                                .heightIn(min = 48.dp),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            ) {
                                BasicTextField(
                                    value = draftValue,
                                    onValueChange = { incoming ->
                                        val cleaned = normalizeAsciiDigits(incoming.text)
                                            .filter { it.isDigit() }
                                            .take(3)
                                        draftValue = incoming.copy(
                                            text = cleaned,
                                            selection = TextRange(cleaned.length),
                                        )
                                    },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.headlineSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        textAlign = TextAlign.Center,
                                        textDirection = TextDirection.Ltr,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Number,
                                        imeAction = ImeAction.Done,
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = { commitEdit() },
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(focusRequester)
                                        .testTag("${tagPrefix}_count_input"),
                                )
                            }
                        }
                    } else {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.background.copy(alpha = 0.5f),
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isRepeatActive) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                                },
                            ),
                            onClick = {
                                val initial = if (repeatCount == TrackRepeatController.INFINITE_COUNT) {
                                    "0"
                                } else {
                                    repeatCount.toString()
                                }
                                draftValue = TextFieldValue(
                                    text = initial,
                                    selection = TextRange(0, initial.length),
                                )
                                isEditingNumber = true
                            },
                            modifier = Modifier
                                .width(84.dp)
                                .heightIn(min = 48.dp)
                                .semantics { this.contentDescription = editCountCd }
                                .testTag("${tagPrefix}_count_value_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = displayValue,
                                    style = (if (repeatCount == TrackRepeatController.INFINITE_COUNT) {
                                        MaterialTheme.typography.headlineMedium
                                    } else {
                                        MaterialTheme.typography.headlineSmall
                                    }).copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                    color = if (isRepeatActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onBackground
                                    },
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.testTag("${tagPrefix}_count_value"),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(24.dp))

                    RepeatStepButton(
                        painter = painterResource(VPlayerUiIcons.Add),
                        contentDescription = stringResource(DsR.string.queue_repeat_cd_increase),
                        onClick = {
                            if (isEditingNumber) {
                                keyboardController?.hide()
                                isEditingNumber = false
                            }
                            onIncrement()
                        },
                        testTag = "${tagPrefix}_increment",
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(DsR.string.queue_repeat_infinite_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
    }
}

private fun normalizeAsciiDigits(input: String): String =
    buildString(input.length) {
        input.forEach { ch ->
            when (ch) {
                in '٠'..'٩' -> append('0' + (ch - '٠'))
                in '۰'..'۹' -> append('0' + (ch - '۰'))
                else -> append(ch)
            }
        }
    }

@Composable
private fun RepeatStepButton(
    painter: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    testTag: String,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .size(48.dp)
            .pressScale(interactionSource = interactionSource)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription }
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painter,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun QueueBottomModeBar(
    isShuffleEnabled: Boolean,
    repeatCount: Int,
    isRepeatPanelOpen: Boolean,
    onRepeatClick: () -> Unit,
    onSequentialClick: () -> Unit,
    onShuffleClick: () -> Unit,
) {
    val isRepeatActive = repeatCount != TrackRepeatController.DEFAULT_COUNT
    val repeatBadge = if (isRepeatActive) {
        TrackRepeatController.formatDisplay(repeatCount)
    } else {
        null
    }

    // Strictly LTR ordering: Repeat | Sequential | Shuffle
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("queue_bottom_mode_bar"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QueueModeSegment(
                painter = painterResource(VPlayerTransportIcons.repeatForCount(repeatCount)),
                icon = null,
                label = stringResource(DsR.string.queue_mode_repeat),
                badgeText = if (repeatCount > 3) repeatBadge else null,
                isActive = isRepeatActive,
                isExpanded = isRepeatPanelOpen,
                onClick = onRepeatClick,
                testTag = "queue_mode_repeat",
                modifier = Modifier.weight(1f),
            )
            QueueModeSegment(
                painter = painterResource(VPlayerUiIcons.QueueOrder),
                icon = null,
                label = stringResource(DsR.string.queue_mode_sequential),
                badgeText = null,
                isActive = !isShuffleEnabled,
                isExpanded = false,
                onClick = onSequentialClick,
                testTag = "queue_mode_sequential",
                modifier = Modifier.weight(1f),
            )
            QueueModeSegment(
                painter = painterResource(VPlayerTransportIcons.Shuffle),
                icon = null,
                label = stringResource(DsR.string.queue_mode_shuffle),
                badgeText = null,
                isActive = isShuffleEnabled,
                isExpanded = false,
                onClick = onShuffleClick,
                testTag = "queue_mode_shuffle",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun QueueModeSegment(
    painter: Painter?,
    icon: ImageVector?,
    label: String,
    badgeText: String?,
    isActive: Boolean,
    isExpanded: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val activeColor = MaterialTheme.colorScheme.primary
    val borderColor by animateColorAsState(
        targetValue = when {
            isActive -> activeColor
            isExpanded -> MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f)
            else -> MaterialTheme.colorScheme.outline
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "queue_mode_border",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isActive) {
            activeColor.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.background
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "queue_mode_container",
    )
    val contentColor = MaterialTheme.colorScheme.onBackground

    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        border = BorderStroke(width = if (isActive || isExpanded) 1.5.dp else 1.dp, color = borderColor),
        modifier = modifier
            .heightIn(min = 56.dp)
            .pressScale(interactionSource = interactionSource)
            .clip(MaterialTheme.shapes.small)
            .clickable(
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (painter != null) {
                    Icon(
                        painter = painter,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(22.dp),
                    )
                } else if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(22.dp),
                    )
                }
                if (badgeText != null) {
                    Text(
                        text = badgeText,
                        style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = activeColor,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun QueueSectionHeader(
    title: String,
    count: Int,
    testTag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 28.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = count.toString(),
            style = VPlayerThemeExtras.textStyles.monoDetail,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            maxLines = 1,
        )
    }
}

@Composable
private fun TwoLineDragHandle(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val strokePx = 2.dp.toPx()
        val halfStroke = strokePx / 2f
        val topY = (size.height * 0.30f).coerceAtLeast(halfStroke)
        val bottomY = (size.height * 0.70f).coerceAtMost(size.height - halfStroke)
        drawLine(
            color = tint,
            start = Offset(halfStroke, topY),
            end = Offset(size.width - halfStroke, topY),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(halfStroke, bottomY),
            end = Offset(size.width - halfStroke, bottomY),
            strokeWidth = strokePx,
            cap = StrokeCap.Round,
        )
    }
}
