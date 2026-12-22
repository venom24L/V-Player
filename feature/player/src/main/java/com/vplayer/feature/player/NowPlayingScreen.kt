package com.vplayer.feature.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.components.CrossfadePlayPauseIcon
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.GlyphProgressBar
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingPillTab
import com.vplayer.core.designsystem.components.NothingPillTabActiveStyle
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.theme.DotMatrixFont
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.pressScale
import com.vplayer.core.player.model.EqualizerPreset
import com.vplayer.core.player.model.PlaybackErrorCode
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.model.RepeatModeState
import com.vplayer.core.player.model.SleepTimerOption

private enum class ActivePlayerSheet {
    LYRICS,
    EQUALIZER,
    SPEED,
    SLEEP_TIMER,
    QUEUE,
}

/**
 * Full-screen Nothing OS audio player (`NowPlayingScreen`) with:
 * - Dotted-frame album art & cached grayscale halftone toggle (computed once per cover)
 * - Dot-Matrix marquee title + artist + real file metadata (bitrate & format hidden when unavailable)
 * - Strictly LTR GlyphProgressBar and thumb-friendly transport controls row
 * - -15s / +15s quick skip controls for podcasts and stories
 * - 5 Bottom Sheets: Lyrics, Equalizer, Speed, Sleep Timer, and drag-reorderable Queue
 */
@Composable
fun NowPlayingScreen(
    uiState: PlayerScreenUiState,
    onDismiss: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekForward15s: () -> Unit,
    onSeekBackward15s: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onToggleHalftone: () -> Unit,
    onToggleFavorite: (MediaTrack) -> Unit,
    onShareTrack: (MediaTrack) -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqualizerPreset) -> Unit,
    onSetEqBandLevel: (Short, Short) -> Unit,
    onSetBassBoost: (Int) -> Unit,
    onStartSleepTimer: (SleepTimerOption) -> Unit,
    onCancelSleepTimer: () -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveQueueItem: (Int) -> Unit,
    onSetShuffleEnabled: (Boolean) -> Unit = {},
    onIncrementRepeatCount: () -> Unit = {},
    onDecrementRepeatCount: () -> Unit = {},
    onPickManualLrc: () -> Unit = {},
    onGrantLyricsFolder: () -> Unit = {},
    onSaveLyrics: (String) -> Unit = {},
    onDeleteLyrics: () -> Unit = {},
    onClearLyricsError: () -> Unit = {},
    onClearError: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val playerState = uiState.playerState
    val track = playerState.currentTrack
    val progress = if (playerState.durationMs > 0L) {
        (playerState.positionMs.toFloat() / playerState.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val remainingMs = (playerState.durationMs - playerState.positionMs).coerceAtLeast(0L)

    var showQuickMenu by remember { mutableStateOf(false) }
    var showFileInfoDialog by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf<ActivePlayerSheet?>(null) }

    // Load and cache both original and grayscale halftone cover ONCE per album art URI.
    var artworkPair by remember(track?.albumArtUri) { mutableStateOf<CachedArtworkPair?>(null) }
    LaunchedEffect(track?.albumArtUri) {
        artworkPair = HalftoneArtworkHelper.loadOrCreateArtwork(
            context = context,
            albumArtUri = track?.albumArtUri,
        )
    }
    val displayedArtwork: ImageBitmap? = if (uiState.isHalftoneEnabled) {
        artworkPair?.halftone
    } else {
        artworkPair?.original
    }

    val headerTitleText = stringResource(DsR.string.np_header_title)

    // Assemble metadata line strictly from real available audio specs (no source/folder labels).
    val metaSeparator = stringResource(DsR.string.np_meta_separator)
    val bitrateText = uiState.audioDetails.bitrateKbps?.let {
        stringResource(DsR.string.ui_unit_kbps, it)
    }
    val formatText = uiState.audioDetails.formatLabel
    val metadataLine = remember(bitrateText, formatText, metaSeparator) {
        buildList {
            if (bitrateText != null) add(bitrateText)
            if (formatText != null) add(formatText)
        }.joinToString(" $metaSeparator ")
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("now_playing_screen"),
    ) {
        NothingDotGridBackground(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .widthIn(max = 520.dp)
                .align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Top bar: back button, album/section label in Monospace, quick menu
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NothingIconButton(
                    icon = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(DsR.string.np_cd_close),
                    visualSize = 42.dp,
                    iconSize = 24.dp,
                    onClick = onDismiss,
                    testTag = "np_close_button",
                )

                Text(
                    text = headerTitleText,
                    style = VPlayerThemeExtras.textStyles.duration.copy(
                        fontWeight = FontWeight.Medium,
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .testTag("np_header_title"),
                )

                Box {
                    NothingIconButton(
                        icon = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(DsR.string.np_cd_quick_menu),
                        visualSize = 42.dp,
                        iconSize = 20.dp,
                        onClick = { showQuickMenu = true },
                        testTag = "np_quick_menu_button",
                    )

                    DropdownMenu(
                        expanded = showQuickMenu,
                        onDismissRequest = { showQuickMenu = false },
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(DsR.string.np_menu_halftone),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Grain,
                                    contentDescription = stringResource(DsR.string.np_menu_halftone),
                                    tint = if (uiState.isHalftoneEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            },
                            onClick = {
                                showQuickMenu = false
                                onToggleHalftone()
                            },
                        )

                        if (track != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(
                                            if (track.isFavorite) {
                                                DsR.string.np_menu_favorite_remove
                                            } else {
                                                DsR.string.np_menu_favorite_add
                                            },
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (track.isFavorite) {
                                            Icons.Rounded.Favorite
                                        } else {
                                            Icons.Rounded.FavoriteBorder
                                        },
                                        contentDescription = stringResource(DsR.string.np_menu_favorite_add),
                                        tint = if (track.isFavorite) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                },
                                onClick = {
                                    showQuickMenu = false
                                    onToggleFavorite(track)
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(DsR.string.action_share),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Share,
                                        contentDescription = stringResource(DsR.string.action_share),
                                    )
                                },
                                onClick = {
                                    showQuickMenu = false
                                    onShareTrack(track)
                                },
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
                                        imageVector = Icons.Rounded.Info,
                                        contentDescription = stringResource(DsR.string.action_file_info),
                                    )
                                },
                                onClick = {
                                    showQuickMenu = false
                                    showFileInfoDialog = true
                                },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.weight(0.6f))

            // 2. Center: dotted-frame album art + cached Halftone toggle
            DottedArtworkFrame(
                artwork = displayedArtwork,
                isPlaying = playerState.isPlaying,
                contentDescription = track?.title ?: stringResource(DsR.string.np_cd_album_art),
                modifier = Modifier
                    .fillMaxWidth(0.76f)
                    .aspectRatio(1f),
            )

            Spacer(modifier = Modifier.height(10.dp))

            NothingPillTab(
                label = stringResource(
                    if (uiState.isHalftoneEnabled) {
                        DsR.string.np_filter_halftone_on
                    } else {
                        DsR.string.np_filter_halftone_off
                    },
                ),
                isSelected = uiState.isHalftoneEnabled,
                activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                onClick = onToggleHalftone,
                testTag = "np_halftone_toggle",
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Track title in large Dot-Matrix font with smooth Marquee (disabled when ANIMATOR_DURATION_SCALE = 0)
            val displayTitle = track?.title ?: stringResource(DsR.string.np_no_track_title)
            Crossfade(
                targetState = track?.id to displayTitle,
                animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                label = "np_title_crossfade",
            ) { (_, titleText) ->
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontFamily = DotMatrixFont,
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (animationsEnabled) {
                                Modifier.basicMarquee(iterations = Int.MAX_VALUE)
                            } else {
                                Modifier
                            },
                        )
                        .testTag("np_track_title"),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            val displayArtist = track?.artist ?: stringResource(DsR.string.np_no_track_subtitle)
            Crossfade(
                targetState = track?.id to displayArtist,
                animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                label = "np_artist_crossfade",
            ) { (_, artistText) ->
                Text(
                    text = artistText,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (track != null && metadataLine.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = metadataLine,
                    style = VPlayerThemeExtras.textStyles.monoDetail.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = VPlayerThemeExtras.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("np_file_metadata"),
                )
            }

            if (playerState.errorCode != null || !playerState.errorMessage.isNullOrBlank()) {
                val errorText = when (playerState.errorCode) {
                    PlaybackErrorCode.FILE_NOT_FOUND ->
                        stringResource(DsR.string.player_error_file_not_found)
                    PlaybackErrorCode.UNSUPPORTED_OR_CORRUPTED ->
                        stringResource(DsR.string.player_error_corrupted)
                    PlaybackErrorCode.CONNECTION_FAILED ->
                        stringResource(DsR.string.player_error_connection)
                    PlaybackErrorCode.GENERIC ->
                        stringResource(DsR.string.player_error_generic)
                    null -> playerState.errorMessage ?: stringResource(DsR.string.player_error_generic)
                }
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("np_error_banner"),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = errorText,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onClearError) {
                            Text(
                                text = stringResource(DsR.string.player_error_dismiss),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.weight(0.7f))

            // 3. Progress row (STRICTLY LTR in Arabic & English)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    GlyphProgressBar(
                        progress = progress,
                        onSeek = { fraction ->
                            if (playerState.durationMs > 0L) {
                                onSeekTo((fraction * playerState.durationMs).toLong())
                            }
                        },
                        contentDescription = stringResource(DsR.string.np_progress_cd),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("np_progress_bar"),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = formatDurationMs(playerState.positionMs),
                            style = VPlayerThemeExtras.textStyles.duration,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = "-${formatDurationMs(remainingMs)}",
                            style = VPlayerThemeExtras.textStyles.duration,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 4. Transport controls (STRICTLY LTR in Arabic & English)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Compact dynamic -Ns / +Ns controls for stories & podcasts
                    val seekSeconds = playerState.seekIntervalSeconds.coerceIn(1, 600)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmallSeekPill(
                            label = stringResource(DsR.string.player_seek_back_label_fmt, seekSeconds),
                            contentDescription = stringResource(DsR.string.player_cd_seek_back_fmt, seekSeconds),
                            onClick = onSeekBackward15s,
                            testTag = "np_seek_back_15",
                        )
                        SmallSeekPill(
                            label = stringResource(DsR.string.player_seek_forward_label_fmt, seekSeconds),
                            contentDescription = stringResource(DsR.string.player_cd_seek_forward_fmt, seekSeconds),
                            onClick = onSeekForward15s,
                            testTag = "np_seek_forward_15",
                        )
                    }

                    // Primary single-row transport controls: monochrome white-on-dark, equal visual height
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val transportIconTint = MaterialTheme.colorScheme.onBackground
                        val repeatIconRes = VPlayerTransportIcons.repeatForCount(playerState.trackRepeatCount)
                        val isRepeatActive = playerState.trackRepeatCount != 1
                        NothingIconButton(
                            painter = painterResource(VPlayerTransportIcons.Shuffle),
                            contentDescription = stringResource(DsR.string.player_cd_shuffle),
                            isActive = playerState.isShuffleEnabled,
                            visualSize = 48.dp,
                            iconSize = 24.dp,
                            tintOverride = transportIconTint,
                            onClick = onToggleShuffle,
                            testTag = "np_shuffle_button",
                        )
                        NothingIconButton(
                            painter = painterResource(VPlayerTransportIcons.Previous),
                            contentDescription = stringResource(DsR.string.player_cd_previous),
                            visualSize = 48.dp,
                            iconSize = 24.dp,
                            tintOverride = transportIconTint,
                            onClick = onSkipPrevious,
                            testTag = "np_prev_button",
                        )

                        // Large circular outlined Play/Pause button with white border & equal visual icon height
                        NothingHeroPlayPauseButton(
                            isPlaying = playerState.isPlaying,
                            onClick = onTogglePlayPause,
                        )

                        NothingIconButton(
                            painter = painterResource(VPlayerTransportIcons.Next),
                            contentDescription = stringResource(DsR.string.player_cd_next),
                            visualSize = 48.dp,
                            iconSize = 24.dp,
                            tintOverride = transportIconTint,
                            onClick = onSkipNext,
                            testTag = "np_next_button",
                        )
                        NothingIconButton(
                            painter = painterResource(repeatIconRes),
                            contentDescription = stringResource(DsR.string.player_cd_repeat),
                            isActive = isRepeatActive,
                            visualSize = 48.dp,
                            iconSize = 24.dp,
                            tintOverride = transportIconTint,
                            onClick = onCycleRepeat,
                            testTag = "np_repeat_button",
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(0.5f))
            DottedDivider()
            Spacer(modifier = Modifier.height(6.dp))

            // 5. Bottom toolbar opening the 5 dedicated Bottom Sheets
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerToolButton(
                    icon = Icons.Rounded.Lyrics,
                    label = stringResource(DsR.string.np_tool_lyrics),
                    isActive = uiState.lyricsLines.isNotEmpty(),
                    onClick = { activeSheet = ActivePlayerSheet.LYRICS },
                    testTag = "np_tool_lyrics",
                )
                PlayerToolButton(
                    icon = Icons.Rounded.GraphicEq,
                    label = stringResource(DsR.string.np_tool_equalizer),
                    isActive = uiState.equalizerState.isEnabled,
                    onClick = { activeSheet = ActivePlayerSheet.EQUALIZER },
                    testTag = "np_tool_equalizer",
                )
                PlayerToolButton(
                    icon = Icons.Rounded.Speed,
                    label = stringResource(DsR.string.np_tool_speed),
                    isActive = playerState.playbackSpeed != 1.0f,
                    onClick = { activeSheet = ActivePlayerSheet.SPEED },
                    testTag = "np_tool_speed",
                )
                PlayerToolButton(
                    icon = Icons.Rounded.NightlightRound,
                    label = stringResource(DsR.string.np_tool_sleep),
                    isActive = uiState.sleepTimerState.isActive,
                    onClick = { activeSheet = ActivePlayerSheet.SLEEP_TIMER },
                    testTag = "np_tool_sleep",
                )
                PlayerToolButton(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    label = stringResource(DsR.string.np_tool_queue),
                    isActive = false,
                    onClick = { activeSheet = ActivePlayerSheet.QUEUE },
                    testTag = "np_tool_queue",
                )
            }
        }

        if (activeSheet == ActivePlayerSheet.QUEUE) {
            QueueScreen(
                queue = playerState.queue,
                currentTrack = track,
                isPlaying = playerState.isPlaying,
                isShuffleEnabled = playerState.isShuffleEnabled,
                shuffleOrder = playerState.shuffleOrder,
                trackRepeatCount = playerState.trackRepeatCount,
                onTogglePlayPause = onTogglePlayPause,
                onPlayIndex = onPlayQueueIndex,
                onMoveItem = onMoveQueueItem,
                onRemoveIndex = onRemoveQueueItem,
                onSetShuffleEnabled = onSetShuffleEnabled,
                onIncrementRepeatCount = onIncrementRepeatCount,
                onDecrementRepeatCount = onDecrementRepeatCount,
                onDismiss = { activeSheet = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    // Dedicated Bottom Sheets
    when (activeSheet) {
        ActivePlayerSheet.LYRICS -> LyricsSheet(
            lyrics = uiState.lyricsLines,
            rawLyricsText = uiState.rawLyricsText,
            isLoading = uiState.isLyricsLoading,
            currentPositionMs = playerState.positionMs,
            errorMessage = uiState.lyricsErrorMessage,
            onSeekTo = onSeekTo,
            onUploadFile = onPickManualLrc,
            onSaveLyrics = onSaveLyrics,
            onDeleteLyrics = onDeleteLyrics,
            onClearError = onClearLyricsError,
            onDismiss = { activeSheet = null },
        )

        ActivePlayerSheet.EQUALIZER -> EqualizerBottomSheet(
            equalizerState = uiState.equalizerState,
            onToggleEnabled = onToggleEqEnabled,
            onSelectPreset = onSelectEqPreset,
            onBandLevelChange = onSetEqBandLevel,
            onBassBoostChange = onSetBassBoost,
            onDismiss = { activeSheet = null },
        )

        ActivePlayerSheet.SPEED -> SpeedBottomSheet(
            currentSpeed = playerState.playbackSpeed,
            onSelectSpeed = onSelectSpeed,
            onDismiss = { activeSheet = null },
        )

        ActivePlayerSheet.SLEEP_TIMER -> SleepTimerBottomSheet(
            sleepTimerState = uiState.sleepTimerState,
            onStartTimer = onStartSleepTimer,
            onCancelTimer = onCancelSleepTimer,
            onDismiss = { activeSheet = null },
        )

        ActivePlayerSheet.QUEUE -> Unit

        null -> Unit
    }

    if (showFileInfoDialog && track != null) {
        PlayerFileInfoDialog(
            track = track,
            audioDetails = uiState.audioDetails,
            onDismiss = { showFileInfoDialog = false },
        )
    }
}

@Composable
private fun DottedArtworkFrame(
    artwork: ImageBitmap?,
    isPlaying: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val dotOutlineColor = if (isPlaying) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
    } else {
        MaterialTheme.colorScheme.outline
    }
    val innerShape = MaterialTheme.shapes.large

    Box(
        modifier = modifier
            .drawBehind {
                val stroke = Stroke(
                    width = 1.4.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()), 0f),
                )
                drawRoundRect(
                    color = dotOutlineColor,
                    cornerRadius = CornerRadius(24.dp.toPx(), 24.dp.toPx()),
                    style = stroke,
                )
            }
            .padding(10.dp)
            .clip(innerShape)
            .background(MaterialTheme.colorScheme.surface)
            .testTag("np_album_art"),
        contentAlignment = Alignment.Center,
    ) {
        val animationsEnabled = LocalAnimationsEnabled.current
        Crossfade(
            targetState = artwork,
            animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
            label = "np_artwork_crossfade",
            modifier = Modifier.fillMaxSize(),
        ) { currentArtwork ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (currentArtwork != null) {
                    Image(
                        bitmap = currentArtwork,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    DottedLargeMusicNote(
                        color = if (isPlaying) {
                            MaterialTheme.colorScheme.onBackground
                        } else {
                            VPlayerThemeExtras.colors.textMuted
                        },
                        dotAccent = MaterialTheme.colorScheme.primary,
                        showAccentDot = isPlaying,
                        modifier = Modifier.fillMaxSize(0.45f),
                    )
                }
            }
        }
    }
}

@Composable
private fun DottedLargeMusicNote(
    color: Color,
    dotAccent: Color,
    showAccentDot: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val pattern = arrayOf(
            intArrayOf(0, 0, 1, 1, 1),
            intArrayOf(0, 0, 1, 0, 1),
            intArrayOf(0, 0, 1, 0, 0),
            intArrayOf(0, 1, 1, 0, 0),
            intArrayOf(1, 1, 1, 0, 0),
        )
        val cellW = size.width / 5f
        val cellH = size.height / 5f
        val radius = minOf(cellW, cellH) * 0.30f

        for (r in pattern.indices) {
            for (c in pattern[r].indices) {
                if (pattern[r][c] == 1) {
                    val isTopRightDot = r == 0 && c == 4 && showAccentDot
                    drawCircle(
                        color = if (isTopRightDot) dotAccent else color,
                        radius = radius,
                        center = Offset(c * cellW + cellW / 2f, r * cellH + cellH / 2f),
                    )
                }
            }
        }
    }
}

@Composable
private fun NothingHeroPlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val label = stringResource(
        if (isPlaying) DsR.string.player_cd_pause else DsR.string.player_cd_play,
    )
    val accent = MaterialTheme.colorScheme.primary
    val borderColor = MaterialTheme.colorScheme.onBackground
    val animationsEnabled = LocalAnimationsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val activeDotState = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
        label = "hero_play_dot",
    )

    Box(
        modifier = Modifier
            .size(76.dp)
            .pressScale(interactionSource = interactionSource)
            .semantics { contentDescription = label }
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag("np_play_pause_button"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(76.dp),
            shape = CircleShape,
            color = Color.Transparent,
            border = BorderStroke(1.5.dp, borderColor),
        ) {
            Box(contentAlignment = Alignment.Center) {
                CrossfadePlayPauseIcon(
                    isPlaying = isPlaying,
                    contentDescription = null,
                    tint = borderColor,
                    iconSize = 24.dp,
                )
            }
        }

        // Signature Nothing red dot reveals smoothly via GPU alpha & scale (never popping abruptly)
        Canvas(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(10.dp)
                .graphicsLayer {
                    val p = activeDotState.value
                    alpha = p
                    val s = 0.5f + 0.5f * p
                    scaleX = s
                    scaleY = s
                },
        ) {
            drawCircle(color = accent)
        }
    }
}

@Composable
private fun SmallSeekPill(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    testTag: String,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .pressScale(interactionSource = interactionSource)
            .semantics { this.contentDescription = contentDescription }
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag(testTag),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = VPlayerThemeExtras.textStyles.duration,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
    }
}

@Composable
private fun PlayerToolButton(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .widthIn(min = 56.dp)
            .heightIn(min = 52.dp)
            .pressScale(interactionSource = interactionSource)
            .clip(MaterialTheme.shapes.small)
            .clickable(
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .padding(horizontal = 6.dp, vertical = 6.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(21.dp),
            )
            if (isActive) {
                NothingStatusDot(
                    isActive = true,
                    contentDescription = label,
                    size = 5.dp,
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isActive) {
                MaterialTheme.colorScheme.onBackground
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun PlayerFileInfoDialog(
    track: MediaTrack,
    audioDetails: TrackAudioDetails,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sizeText = remember(track.sizeBytes) {
        if (track.sizeBytes <= 0L) {
            context.getString(DsR.string.ui_unit_kb, 0.0)
        } else {
            val kb = track.sizeBytes / 1024.0
            val mb = kb / 1024.0
            if (mb >= 1.0) context.getString(DsR.string.ui_unit_mb, mb)
            else context.getString(DsR.string.ui_unit_kb, kb)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                text = stringResource(DsR.string.info_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlayerInfoRow(stringResource(DsR.string.info_field_title), track.title)
                PlayerInfoRow(stringResource(DsR.string.info_field_artist), track.artist)
                if (track.album.isNotBlank()) {
                    PlayerInfoRow(stringResource(DsR.string.info_field_album), track.album)
                }
                audioDetails.bitrateKbps?.let { kbps ->
                    PlayerInfoRow(
                        stringResource(DsR.string.info_field_bitrate),
                        stringResource(DsR.string.ui_unit_kbps, kbps),
                        monospace = true,
                    )
                }
                audioDetails.formatLabel?.let { fmt ->
                    PlayerInfoRow(
                        stringResource(DsR.string.info_field_format),
                        fmt,
                        monospace = true,
                    )
                }
                PlayerInfoRow(
                    stringResource(DsR.string.info_field_duration),
                    formatDurationMs(track.durationMs),
                    monospace = true,
                )
                PlayerInfoRow(
                    stringResource(DsR.string.info_field_size),
                    sizeText,
                    monospace = true,
                )
                PlayerInfoRow(
                    stringResource(DsR.string.info_field_path),
                    track.folderPath,
                    monospace = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(DsR.string.ui_close),
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        },
    )
}

@Composable
private fun PlayerInfoRow(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = if (monospace) VPlayerThemeExtras.textStyles.monoDetail else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Preview(name = "NowPlayingScreen - RTL", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun NowPlayingScreenRtlPreview() {
    val sampleTrack = MediaTrack(
        id = 1L,
        title = "صدى الليل الهادئ — جلسة صوتية طويلة",
        artist = "فنان تجريبي",
        album = "مختارات ليلية",
        folderName = "Music",
        folderPath = "Music",
        durationMs = 245_000L,
        sizeBytes = 6_400_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = 100L,
        contentUri = "",
        albumArtUri = null,
    )
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
        NowPlayingScreen(
            uiState = PlayerScreenUiState(
                playerState = PlayerUiState(
                    currentTrack = sampleTrack,
                    isPlaying = true,
                    positionMs = 95_000L,
                    durationMs = 245_000L,
                ),
                audioDetails = TrackAudioDetails(bitrateKbps = 320, formatLabel = "MP3"),
            ),
            onDismiss = {},
            onSeekTo = {},
            onSeekForward15s = {},
            onSeekBackward15s = {},
            onTogglePlayPause = {},
            onSkipNext = {},
            onSkipPrevious = {},
            onToggleShuffle = {},
            onCycleRepeat = {},
            onSelectSpeed = {},
            onToggleHalftone = {},
            onToggleFavorite = {},
            onShareTrack = {},
            onToggleEqEnabled = {},
            onSelectEqPreset = {},
            onSetEqBandLevel = { _, _ -> },
            onSetBassBoost = {},
            onStartSleepTimer = {},
            onCancelSleepTimer = {},
            onPlayQueueIndex = {},
            onMoveQueueItem = { _, _ -> },
            onRemoveQueueItem = {},
        )
    }
}
