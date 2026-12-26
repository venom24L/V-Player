package com.vplayer.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import com.vplayer.core.player.engine.QueueOrderOperations
import com.vplayer.core.player.engine.TrackRepeatController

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
) {
    BackHandler(onBack = onDismiss)

    val density = LocalDensity.current
    val itemStepPx = remember(density) { with(density) { 64.dp.toPx() } }
    val normalizedRepeatCount = remember(trackRepeatCount) {
        TrackRepeatController.normalize(trackRepeatCount)
    }

    val animationsEnabled = LocalAnimationsEnabled.current
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var showRepeatCounter by remember { mutableStateOf(false) }

    val currentRealIndex = remember(queue, currentTrack?.id) {
        currentTrack?.id?.let { id -> queue.indexOfFirst { it.id == id } } ?: -1
    }

    val displayEntries = remember(queue, currentTrack?.id, isShuffleEnabled, shuffleOrder) {
        QueueOrderOperations.buildDisplayOrderFromCurrent(
            queue = queue,
            currentTrackId = currentTrack?.id,
            isShuffleEnabled = isShuffleEnabled,
            shuffleOrder = shuffleOrder,
        )
    }

    val activeDisplayIndex = remember(displayEntries, currentRealIndex) {
        if (currentRealIndex < 0) -1
        else displayEntries.indexOfFirst { it.index == currentRealIndex }
    }

    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = activeDisplayIndex.coerceAtLeast(0),
    )
    var lastFollowedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(currentRealIndex, activeDisplayIndex, currentTrack?.id) {
        val activeId = currentTrack?.id ?: return@LaunchedEffect
        if (activeDisplayIndex < 0) return@LaunchedEffect
        val followKey = "${activeId}#${currentRealIndex}"
        if (lastFollowedKey == followKey) return@LaunchedEffect
        if (!listState.isScrollInProgress && draggingIndex == null) {
            if (animationsEnabled && lastFollowedKey != null) {
                listState.animateScrollToItem(activeDisplayIndex)
            } else {
                listState.scrollToItem(activeDisplayIndex)
            }
        }
        lastFollowedKey = followKey
    }

    val latestQueueSize by rememberUpdatedState(displayEntries.size)
    val latestOnMoveItem by rememberUpdatedState(onMoveItem)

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
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("queue_lazy_column"),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    itemsIndexed(
                        items = displayEntries,
                        key = { _, entry -> "${entry.value.id}#${entry.index}" },
                        contentType = { _, _ -> "queue_item" },
                    ) { index, entry ->
                        val realIndex = entry.index
                        val track = entry.value
                        val entryKey = "${track.id}#$realIndex"
                        val isActive = currentRealIndex >= 0 && realIndex == currentRealIndex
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
                        val resolvedArtUri = remember(
                            track.id,
                            track.dateModifiedSec,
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
                                )
                            ) {
                                is ResolvedArtwork.CustomCover -> resolved.uri
                                is ResolvedArtwork.FileArtwork -> resolved.uri
                                else -> null
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    alpha = if (isDragging) 0.92f else 1f
                                }
                                .background(
                                    when {
                                        isDragging -> MaterialTheme.colorScheme.surface
                                        isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                        else -> Color.Transparent
                                    },
                                )
                                .heightIn(min = 58.dp)
                                .clickable { onPlayIndex(realIndex) }
                                .padding(vertical = 4.dp, horizontal = 4.dp)
                                .testTag("queue_item_$index"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (isActive) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(34.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .pointerInput(entryKey) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = {
                                                draggingIndex = latestIndex
                                                dragOffsetY = 0f
                                            },
                                            onDragEnd = {
                                                draggingIndex = null
                                                dragOffsetY = 0f
                                            },
                                            onDragCancel = {
                                                draggingIndex = null
                                                dragOffsetY = 0f
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                dragOffsetY += dragAmount.y
                                                val current = draggingIndex
                                                    ?: return@detectDragGesturesAfterLongPress
                                                val lastIdx = latestQueueSize - 1
                                                if (dragOffsetY > itemStepPx && current < lastIdx) {
                                                    latestOnMoveItem(current, current + 1)
                                                    draggingIndex = current + 1
                                                    dragOffsetY -= itemStepPx
                                                } else if (dragOffsetY < -itemStepPx && current > 0) {
                                                    latestOnMoveItem(current, current - 1)
                                                    draggingIndex = current - 1
                                                    dragOffsetY += itemStepPx
                                                }
                                            },
                                        )
                                    }
                                    .testTag("queue_drag_$index"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DragHandle,
                                    contentDescription = stringResource(DsR.string.queue_cd_drag, track.title),
                                    tint = if (isDragging) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            QueueTrackThumbnail(
                                artUri = resolvedArtUri,
                                contentDescription = null,
                                size = 48.dp,
                                modifier = Modifier.testTag("queue_art_$index"),
                            )

                            Spacer(modifier = Modifier.width(10.dp))

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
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
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            textDirection = TextDirection.ContentOrRtl,
                                        ),
                                        color = if (isActive) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onBackground
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${track.artist} · ${formatDurationMs(track.durationMs)}",
                                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                                        textDirection = TextDirection.ContentOrRtl,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            IconButton(
                                onClick = { onRemoveIndex(realIndex) },
                                modifier = Modifier.testTag("queue_remove_$index"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(DsR.string.queue_cd_remove, track.title),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        if (index < displayEntries.lastIndex) {
                            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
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
                    onClose = { showRepeatCounter = false },
                )
            }

            DottedDivider()

            // 4. Fixed bottom mode bar: strictly LTR -> Repeat | Sequential | Shuffle
            QueueBottomModeBar(
                isShuffleEnabled = isShuffleEnabled,
                repeatCount = normalizedRepeatCount,
                isRepeatPanelOpen = showRepeatCounter,
                onRepeatClick = { showRepeatCounter = !showRepeatCounter },
                onSequentialClick = { onSetShuffleEnabled(false) },
                onShuffleClick = onReshuffle,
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

        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(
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
private fun RepeatCounterPanel(
    repeatCount: Int,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    onClose: () -> Unit,
) {
    val isRepeatActive = repeatCount != TrackRepeatController.DEFAULT_COUNT
    val displayValue = TrackRepeatController.formatDisplay(repeatCount)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("queue_repeat_counter_panel"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isRepeatActive) {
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
                )
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("queue_repeat_counter_close"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(DsR.string.ui_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Strictly LTR: `-` on the left, number in center, `+` on the right
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 8.dp, top = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RepeatStepButton(
                        icon = Icons.Rounded.Remove,
                        contentDescription = stringResource(DsR.string.queue_repeat_cd_decrease),
                        onClick = onDecrement,
                        testTag = "queue_repeat_decrement",
                    )

                    Spacer(modifier = Modifier.width(28.dp))

                    Box(
                        modifier = Modifier
                            .width(72.dp)
                            .heightIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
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
                            modifier = Modifier.testTag("queue_repeat_count_value"),
                        )
                    }

                    Spacer(modifier = Modifier.width(28.dp))

                    RepeatStepButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = stringResource(DsR.string.queue_repeat_cd_increase),
                        onClick = onIncrement,
                        testTag = "queue_repeat_increment",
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

@Composable
private fun RepeatStepButton(
    icon: ImageVector,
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
                imageVector = icon,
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
                painter = null,
                icon = Icons.Rounded.FormatListNumbered,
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
