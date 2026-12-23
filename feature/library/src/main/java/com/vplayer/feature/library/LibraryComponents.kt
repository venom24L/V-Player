package com.vplayer.feature.library

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vplayer.core.designsystem.components.CrossfadePlayPauseIcon
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.pressScale
import com.vplayer.core.player.model.PlayerUiState
import kotlin.math.PI
import kotlin.math.sin

/**
 * Compact dotted-bordered search bar in Nothing OS style.
 */
@Composable
fun DottedSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(DsR.string.lib_search_placeholder),
) {
    val outlineColor = MaterialTheme.colorScheme.outline
    val surfaceColor = MaterialTheme.colorScheme.surface
    val shape = CircleShape

    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(surfaceColor)
            .drawWithCache {
                val stroke = Stroke(
                    width = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()), 0f),
                )
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                onDrawBehind {
                    drawRoundRect(
                        color = outlineColor,
                        cornerRadius = radius,
                        style = stroke,
                    )
                }
            }
            .padding(start = 14.dp, end = 4.dp)
            .testTag("library_search_bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = stringResource(DsR.string.lib_cd_search),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = VPlayerThemeExtras.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                    textDirection = TextDirection.ContentOrRtl,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("library_search_input"),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = { onQueryChange("") },
                modifier = Modifier.testTag("library_search_clear"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(DsR.string.lib_cd_clear_search),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Downsampled album art thumbnail sized explicitly to the row slot (never decoding full-size art).
 * Displays a crisp dotted music-note placeholder when artwork is unavailable.
 */
@Composable
fun AlbumArtThumbnail(
    albumArtUri: String?,
    contentDescription: String,
    size: Dp,
    modifier: Modifier = Modifier,
    cornerRadius: Dp? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val targetPx = remember(size, density) { with(density) { size.roundToPx().coerceAtLeast(32) } }
    val shape = cornerRadius?.let { RoundedCornerShape(it) } ?: MaterialTheme.shapes.small
    val borderColor = MaterialTheme.colorScheme.outline
    var imageLoaded by remember(albumArtUri) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .drawWithCache {
                val radiusPx = (cornerRadius?.toPx())
                    ?: shape.topStart.toPx(this.size, this)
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
        if (albumArtUri.isNullOrBlank() || !imageLoaded) {
            DottedMusicNoteIcon(
                color = VPlayerThemeExtras.colors.textMuted,
                modifier = Modifier.size(size * 0.56f),
            )
        }
        if (!albumArtUri.isNullOrBlank()) {
            val request = remember(albumArtUri, targetPx) {
                ImageRequest.Builder(context)
                    .data(albumArtUri)
                    .size(targetPx, targetPx)
                    .precision(Precision.INEXACT)
                    .crossfade(false) // Zero heavy fade animation on scrolling lists
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onSuccess = { imageLoaded = true },
                onError = { imageLoaded = false },
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape),
            )
        }
    }
}

/**
 * Lightweight dotted music note icon rendered in a single Canvas draw pass.
 */
@Composable
private fun DottedMusicNoteIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.drawWithCache {
            val cols = 5
            val rows = 5
            val pattern = NOTE_DOT_PATTERN
            val cellW = size.width / cols
            val cellH = size.height / rows
            val diameter = (minOf(cellW, cellH) * 0.60f).coerceAtLeast(2.4f)
            val points = buildList(10) {
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        if (pattern[r][c] == 1) {
                            add(Offset(x = c * cellW + cellW / 2f, y = r * cellH + cellH / 2f))
                        }
                    }
                }
            }
            onDrawBehind {
                drawPoints(
                    points = points,
                    pointMode = PointMode.Points,
                    color = color,
                    strokeWidth = diameter,
                    cap = StrokeCap.Round,
                )
            }
        },
    )
}

private val NOTE_DOT_PATTERN = arrayOf(
    intArrayOf(0, 0, 1, 1, 1),
    intArrayOf(0, 0, 1, 0, 1),
    intArrayOf(0, 0, 1, 0, 0),
    intArrayOf(0, 1, 1, 0, 0),
    intArrayOf(1, 1, 1, 0, 0),
)

@Composable
private fun rememberIsAppResumed(): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return isResumed
}

/**
 * Lightweight 3-bar red waveform indicator rendered on a single Canvas pass.
 * Animates ONLY when: playing AND visible in viewport AND app is in foreground AND system
 * `ANIMATOR_DURATION_SCALE > 0`. Reads animated phase strictly inside `Canvas {}`
 * (zero recompositions per frame).
 */
@Composable
fun RedWaveIndicator(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val barColor = MaterialTheme.colorScheme.primary
    val animationsEnabled = LocalAnimationsEnabled.current
    val isAppResumed = rememberIsAppResumed()
    val shouldAnimate = isPlaying && isAppResumed && animationsEnabled

    val phase = remember { Animatable(0f) }
    LaunchedEffect(shouldAnimate) {
        if (shouldAnimate) {
            phase.animateTo(
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = VPlayerMotion.WAVE_CYCLE_MS,
                        easing = LinearEasing,
                    ),
                    repeatMode = RepeatMode.Restart,
                ),
            )
        } else {
            phase.snapTo(0f)
        }
    }

    Canvas(modifier = modifier.size(width = 14.dp, height = 12.dp)) {
        val barWidth = 2.dp.toPx()
        val gap = (size.width - barWidth * 3f) / 2f
        val currentPhase = phase.value
        val twoPi = (2.0 * PI).toFloat()

        for (i in 0..2) {
            val fraction = when {
                shouldAnimate -> {
                    val angle = currentPhase * twoPi + i * 1.45f
                    0.35f + 0.65f * ((sin(angle) + 1f) * 0.5f)
                }

                isPlaying -> when (i) {
                    0 -> 0.55f
                    1 -> 1.0f
                    else -> 0.72f
                }

                else -> 0.32f
            }
            val h = size.height * fraction
            val x = i * (barWidth + gap)
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, (size.height - h) / 2f),
                size = androidx.compose.ui.geometry.Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

/**
 * Compact track list row matching Nothing OS aesthetic:
 * - Rounded square album art (downsampled via Coil 3)
 * - Single-line title with proper RTL/LTR handling
 * - Artist + tabular monospace duration below title
 * - Dotted frame + red wave indicator for active track
 * - Long-press selects & opens the actions menu (no trailing 3-dot button)
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryTrackItemRow(
    track: MediaTrack,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    isSelected: Boolean = false,
    selectionMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val activeFrameColor = MaterialTheme.colorScheme.primary.copy(alpha = if (isSelected) 0.9f else 0.55f)
    val activeFrameShape = MaterialTheme.shapes.medium
    val frameModifier = when {
        isSelected -> Modifier
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(activeFrameShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
            .border(width = 1.dp, color = activeFrameColor, shape = activeFrameShape)

        isActive -> Modifier
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(activeFrameShape)
            .background(MaterialTheme.colorScheme.surface)
            .drawWithCache {
                val radiusPx = activeFrameShape.topStart.toPx(this.size, this)
                val radius = CornerRadius(radiusPx, radiusPx)
                val stroke = Stroke(
                    width = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()), 0f),
                )
                onDrawBehind {
                    drawRoundRect(
                        color = activeFrameColor,
                        cornerRadius = radius,
                        style = stroke,
                    )
                }
            }

        else -> Modifier.padding(horizontal = 4.dp)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(frameModifier)
            .heightIn(min = 64.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("track_row_${track.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtThumbnail(
            albumArtUri = track.albumArtUri,
            contentDescription = track.title,
            size = 48.dp,
            cornerRadius = 10.dp,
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
                    RedWaveIndicator(isPlaying = isPlaying)
                }
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = if (isActive || isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onBackground
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = "·",
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = VPlayerThemeExtras.colors.textMuted,
                )
                Text(
                    text = formatDurationMs(track.durationMs),
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }

        if (selectionMode || isSelected) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = if (isSelected) {
                    Icons.Rounded.CheckCircle
                } else {
                    Icons.Rounded.RadioButtonUnchecked
                },
                contentDescription = null,
                tint = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .size(22.dp)
                    .testTag("track_select_badge_${track.id}"),
            )
        }
    }
}

/**
 * Persistent Mini Player docked cleanly above the system navigation bar.
 * Displays mini cover, title, live clickable time (remaining `-MM:SS` vs total `MM:SS`),
 * and thin-bordered Play/Pause + Next buttons.
 */
@Composable
fun MiniPlayerBar(
    playerState: PlayerUiState,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onOpenFullPlayer: () -> Unit,
    showTotalDuration: Boolean = false,
    onToggleTimeDisplay: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val track = playerState.currentTrack ?: return
    val totalDurationMs = if (playerState.durationMs > 0L) playerState.durationMs else track.durationMs
    val remainingMs = (totalDurationMs - playerState.positionMs).coerceAtLeast(0L)
    val timeText = if (showTotalDuration) {
        formatDurationMs(totalDurationMs)
    } else {
        "-${formatDurationMs(remainingMs)}"
    }
    val toggleTimeCd = stringResource(DsR.string.mini_player_cd_toggle_time)
    val animationsEnabled = LocalAnimationsEnabled.current
    val playPauseCd = stringResource(
        if (playerState.isPlaying) DsR.string.player_cd_pause else DsR.string.player_cd_play,
    )
    val playButtonInteraction = remember { MutableInteractionSource() }
    val activeDotState = animateFloatAsState(
        targetValue = if (playerState.isPlaying) 1f else 0f,
        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
        label = "mini_play_dot",
    )

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("mini_player_bar"),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
            // Hairline dotted accent top edge showing active state subtly
            DottedDivider(
                color = if (playerState.isPlaying) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                dotDiameter = 2.dp,
                dotSpacing = 6.dp,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 66.dp)
                    .clickable(onClick = onOpenFullPlayer)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Crossfade(
                    targetState = track.id to track.albumArtUri,
                    animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                    label = "mini_cover_crossfade",
                ) { (_, artUri) ->
                    AlbumArtThumbnail(
                        albumArtUri = artUri,
                        contentDescription = track.title,
                        size = 44.dp,
                        cornerRadius = 8.dp,
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Crossfade(
                        targetState = track.id to track.title,
                        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                        label = "mini_title_crossfade",
                    ) { (_, title) ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(
                                textDirection = TextDirection.ContentOrRtl,
                            ),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .semantics { contentDescription = toggleTimeCd }
                            .clickable(
                                role = Role.Button,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true),
                                onClick = onToggleTimeDisplay,
                            )
                            .padding(vertical = 2.dp, horizontal = 2.dp)
                            .testTag("mini_player_time"),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = timeText,
                            style = VPlayerThemeExtras.textStyles.duration,
                            color = if (playerState.isPlaying) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                        )
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                // Transport buttons stay strictly LTR regardless of UI layout direction.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.testTag("mini_player_transport"),
                    ) {
                        // Crossfade Play/Pause button with subtle red dot reveal & 0.94 press scale
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .pressScale(interactionSource = playButtonInteraction)
                                .clip(CircleShape)
                                .semantics { contentDescription = playPauseCd }
                                .clickable(
                                    role = Role.Button,
                                    interactionSource = playButtonInteraction,
                                    indication = ripple(bounded = true),
                                    onClick = onTogglePlayPause,
                                )
                                .testTag("mini_player_play_pause"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .border(
                                        width = 1.dp,
                                        color = if (playerState.isPlaying) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        },
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                CrossfadePlayPauseIcon(
                                    isPlaying = playerState.isPlaying,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    iconSize = 20.dp,
                                )
                            }
                            val dotColor = MaterialTheme.colorScheme.primary
                            Canvas(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(5.dp)
                                    .size(6.dp)
                                    .graphicsLayer {
                                        val p = activeDotState.value
                                        alpha = p
                                        val s = 0.5f + 0.5f * p
                                        scaleX = s
                                        scaleY = s
                                    },
                            ) {
                                drawCircle(color = dotColor)
                            }
                        }

                        NothingIconButton(
                            painter = painterResource(VPlayerTransportIcons.Next),
                            contentDescription = stringResource(DsR.string.player_cd_next),
                            visualSize = 42.dp,
                            iconSize = 20.dp,
                            tintOverride = MaterialTheme.colorScheme.onBackground,
                            onClick = onSkipNext,
                            testTag = "mini_player_next",
                        )
                    }
                }
            }
        }
    }
}
