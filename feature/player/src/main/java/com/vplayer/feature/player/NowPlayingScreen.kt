package com.vplayer.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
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
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.vplayer.core.data.local.mediastore.ArtworkResolver
import com.vplayer.core.data.local.mediastore.DefaultArtworkConfig
import com.vplayer.core.data.local.mediastore.ResolvedArtwork
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.designsystem.theme.LocalDefaultArtwork
import com.vplayer.core.designsystem.components.CrossfadePlayPauseIcon
import com.vplayer.core.designsystem.components.DottedDivider
import com.vplayer.core.designsystem.components.EditTrackInfoDialog
import com.vplayer.core.designsystem.components.GlyphProgressBar
import com.vplayer.core.designsystem.components.HeartShape
import com.vplayer.core.designsystem.components.NothingDotGridBackground
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.NothingStatusDot
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import com.vplayer.core.designsystem.components.buildNormalizedHeartPath
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.components.rememberCalmHeartPulseScale
import com.vplayer.core.designsystem.components.softEdgeMask
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.VPlayerThemeStyle
import com.vplayer.core.designsystem.theme.pressScale
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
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
    onToggleBookmark: () -> Unit = {},
    onSaveTrackInfo: (MediaTrack, String?, String?, Boolean) -> Unit = { _, _, _, _ -> },
    onSaveTrackAppearance: ((
        track: MediaTrack,
        customTitle: String?,
        fontKey: String?,
        applyToFile: Boolean,
        pickedCoverUri: String?,
        removeCover: Boolean,
        edgeSoftness: Float?,
        renameFile: Boolean,
    ) -> Unit)? = null,
    onResetTrackInfo: (MediaTrack) -> Unit = {},
    fileEditMessageResId: Int? = null,
    onClearFileEditMessage: () -> Unit = {},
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
    onRestoreQueueItem: (MediaTrack, Int, Int) -> Unit = { _, _, _ -> },
    onSetShuffleEnabled: (Boolean) -> Unit = {},
    onIncrementRepeatCount: () -> Unit = {},
    onDecrementRepeatCount: () -> Unit = {},
    onSetRepeatCount: (Int) -> Unit = {},
    onPickManualLrc: () -> Unit = {},
    onGrantLyricsFolder: () -> Unit = {},
    onSaveLyrics: (String) -> Unit = {},
    onDeleteLyrics: () -> Unit = {},
    onClearLyricsError: () -> Unit = {},
    onClearError: () -> Unit = {},
    onReshuffle: () -> Unit = onToggleShuffle,
    resetGestureKey: Int = 0,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val playerState = uiState.playerState
    val track = playerState.currentTrack
    val totalDurationMs = if (playerState.durationMs > 0L) playerState.durationMs else (track?.durationMs ?: 0L)
    val progress = if (totalDurationMs > 0L) {
        (playerState.positionMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val remainingMs = (totalDurationMs - playerState.positionMs).coerceAtLeast(0L)

    var showQuickMenu by remember { mutableStateOf(false) }
    var showFileInfoDialog by remember { mutableStateOf(false) }
    var showEditInfoDialog by remember { mutableStateOf(false) }
    var activeSheet by remember { mutableStateOf<ActivePlayerSheet?>(null) }
    var showTotalDuration by rememberSaveable { mutableStateOf(false) }
    var showRepeatCounter by remember { mutableStateOf(false) }
    val outerLayoutDirection = LocalLayoutDirection.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(fileEditMessageResId) {
        val resId = fileEditMessageResId ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(context.getString(resId))
        onClearFileEditMessage()
    }

    // Load and cache embedded or custom cover ONCE off main thread; always display original colors.
    var artworkPair by remember(track?.id, track?.dateModifiedSec, track?.sizeBytes, track?.coverPath) {
        mutableStateOf<CachedArtworkPair?>(null)
    }
    LaunchedEffect(track?.id, track?.dateModifiedSec, track?.sizeBytes, track?.contentUri, track?.coverPath) {
        artworkPair = HalftoneArtworkHelper.loadOrCreateArtwork(
            context = context,
            trackId = track?.id,
            dateModifiedSec = track?.dateModifiedSec ?: 0L,
            contentUri = track?.contentUri,
            coverPath = track?.coverPath,
            includeHalftone = false,
            sizeBytes = track?.sizeBytes ?: 0L,
        )
    }
    val displayedArtwork: ImageBitmap? = artworkPair?.original

    val headerTitleText = stringResource(DsR.string.np_header_title)
    val density = LocalDensity.current
    val dismissScope = rememberCoroutineScope()
    val dismissOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = remember(density) { with(density) { 120.dp.toPx() } }
    val dismissVelocityThreshold = remember(density) { with(density) { 900.dp.toPx() } }
    val dismissTravelPx = remember(density) { with(density) { 720.dp.toPx() } }

    // Guarantee drag offset starts at zero on every open, including rapid close/reopen or notification launch.
    LaunchedEffect(resetGestureKey) {
        dismissOffsetY.snapTo(0f)
    }

    val topDragGestureModifier = Modifier.pointerInput(animationsEnabled, dismissThresholdPx) {
        var velocityTracker = VelocityTracker()
        detectVerticalDragGestures(
            onDragStart = {
                velocityTracker = VelocityTracker()
            },
            onVerticalDrag = { change, dragAmount ->
                val next = (dismissOffsetY.value + dragAmount).coerceAtLeast(0f)
                if (next > 0f || dragAmount > 0f) {
                    change.consume()
                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                    dismissScope.launch {
                        dismissOffsetY.snapTo(next)
                    }
                }
            },
            onDragCancel = {
                dismissScope.launch {
                    if (animationsEnabled) {
                        dismissOffsetY.animateTo(0f, VPlayerMotion.stateFloatSpec(true))
                    } else {
                        dismissOffsetY.snapTo(0f)
                    }
                }
            },
            onDragEnd = {
                val velocityY = runCatching { velocityTracker.calculateVelocity().y }.getOrDefault(0f)
                val shouldDismiss = dismissOffsetY.value >= dismissThresholdPx ||
                    (velocityY >= dismissVelocityThreshold && dismissOffsetY.value >= dismissThresholdPx * 0.35f)
                if (shouldDismiss) {
                    dismissScope.launch {
                        if (animationsEnabled) {
                            dismissOffsetY.animateTo(
                                targetValue = dismissTravelPx,
                                animationSpec = tween(durationMillis = 160),
                            )
                        }
                        onDismiss()
                    }
                } else {
                    dismissScope.launch {
                        if (animationsEnabled) {
                            dismissOffsetY.animateTo(0f, VPlayerMotion.stateFloatSpec(true))
                        } else {
                            dismissOffsetY.snapTo(0f)
                        }
                    }
                }
            },
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .graphicsLayer {
                translationY = dismissOffsetY.value.coerceAtLeast(0f)
            }
            .background(MaterialTheme.colorScheme.background)
            // Block unconsumed taps/gestures from falling through to LibraryRoute underneath.
            .pointerInput(Unit) { detectTapGestures {} }
            .testTag("now_playing_screen"),
    ) {
        NothingDotGridBackground(modifier = Modifier.fillMaxSize())

        if (VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK) {
            // Soft berry radial glow centered behind the heart-shaped cover
            val primaryGlow = MaterialTheme.colorScheme.primary
            val secondaryGlow = MaterialTheme.colorScheme.secondary
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        drawRect(
                            brush = Brush.radialGradient(
                                colorStops = arrayOf(
                                    0.0f to primaryGlow.copy(alpha = 0.24f),
                                    0.38f to secondaryGlow.copy(alpha = 0.16f),
                                    0.75f to Color.Transparent,
                                ),
                                center = Offset(size.width * 0.5f, size.height * 0.36f),
                                radius = size.maxDimension * 0.62f,
                            ),
                        )
                    },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .widthIn(max = 520.dp)
                .align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Minimal top pull-down header (arrow & menu removed; swipe down or system Back closes)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(topDragGestureModifier)
                    .padding(top = 2.dp, bottom = 4.dp)
                    .testTag("np_pull_down_header"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 3.5.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.40f)),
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
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .testTag("np_header_title"),
                )
            }

            // 2. Center: bounded square dotted-frame album art (~85% of screen width, auto-shrinks if space is tight)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .clipToBounds()
                    .then(topDragGestureModifier)
                    .testTag("np_pull_down_area"),
                contentAlignment = Alignment.Center,
            ) {
                val targetWidth = (maxWidth + 40.dp) * 0.85f
                val artSide = minOf(targetWidth, maxWidth, maxHeight).coerceAtLeast(0.dp)
                val activeEdgeSoftness = if (!track?.coverPath.isNullOrBlank()) {
                    (track?.edgeSoftness ?: 0f).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val defaultArtworkUi = LocalDefaultArtwork.current
                val defaultFallback = remember(defaultArtworkUi.uri, defaultArtworkUi.version) {
                    ArtworkResolver.resolveFallback(
                        DefaultArtworkConfig(
                            uri = defaultArtworkUi.uri,
                            version = defaultArtworkUi.version,
                        ),
                    )
                }
                DottedArtworkFrame(
                    artwork = displayedArtwork,
                    defaultFallback = defaultFallback,
                    isPlaying = playerState.isPlaying,
                    edgeSoftness = activeEdgeSoftness,
                    contentDescription = track?.title ?: stringResource(DsR.string.np_cd_album_art),
                    modifier = Modifier.size(artSide),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 3. Single row below cover with FIXED screen sides in Arabic & English:
            //    LEFT: 3-dots menu + Favorite heart
            //    RIGHT: Track title (max 2 lines, ellipsis, no marquee) + Artist name, right-aligned
            val displayTitle = track?.title ?: stringResource(DsR.string.np_no_track_title)
            val isVelvetTheme = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
            val baseTitleStyle = if (isVelvetTheme) {
                MaterialTheme.typography.headlineMedium
            } else {
                MaterialTheme.typography.headlineSmall
            }
            val resolvedTitleFont = resolveTrackTitleFontFamily(
                track?.fontKey,
                baseTitleStyle.fontFamily ?: VPlayerThemeExtras.fonts.display,
            )
            val displayArtist = track?.artist ?: stringResource(DsR.string.np_no_track_subtitle)
            val isFavorite = track?.isFavorite == true
            val isHeartsTheme = VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS
            val favoritePulseScale = rememberCalmHeartPulseScale(
                active = isFavorite && playerState.isPlaying && isHeartsTheme,
                peakScale = 1.14f,
            )

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(topDragGestureModifier),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Physically LEFT: 3-dots menu + Heart favorite button
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            NothingIconButton(
                                painter = painterResource(VPlayerUiIcons.More),
                                contentDescription = stringResource(DsR.string.np_cd_quick_menu),
                                visualSize = 40.dp,
                                iconSize = 20.dp,
                                onClick = { showQuickMenu = true },
                                testTag = "np_quick_menu_button",
                            )

                            CompositionLocalProvider(LocalLayoutDirection provides outerLayoutDirection) {
                                DropdownMenu(
                                    expanded = showQuickMenu,
                                    onDismissRequest = { showQuickMenu = false },
                                    containerColor = MaterialTheme.colorScheme.surface,
                                ) {
                                    if (track != null) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = stringResource(DsR.string.action_share),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    painter = painterResource(VPlayerUiIcons.Share),
                                                    contentDescription = stringResource(DsR.string.action_share),
                                                    modifier = Modifier.size(20.dp),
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
                                                showQuickMenu = false
                                                showEditInfoDialog = true
                                            },
                                            modifier = Modifier.testTag("np_menu_edit_info_item"),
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
                                                showQuickMenu = false
                                                showFileInfoDialog = true
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        NothingIconButton(
                            painter = painterResource(
                                if (isFavorite) {
                                    VPlayerUiIcons.HeartFilled
                                } else {
                                    VPlayerUiIcons.HeartOutline
                                },
                            ),
                            contentDescription = stringResource(
                                if (isFavorite) {
                                    DsR.string.np_menu_favorite_remove
                                } else {
                                    DsR.string.np_menu_favorite_add
                                },
                            ),
                            isActive = isFavorite,
                            enabled = track != null,
                            visualSize = 40.dp,
                            iconSize = 20.dp,
                            onClick = {
                                val current = track ?: return@NothingIconButton
                                val willBeFavorite = !current.isFavorite
                                onToggleFavorite(current)
                                val feedbackMsg = context.getString(
                                    if (willBeFavorite) {
                                        DsR.string.favorites_msg_added_one
                                    } else {
                                        DsR.string.favorites_msg_removed_one
                                    },
                                )
                                dismissScope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(feedbackMsg)
                                }
                            },
                            testTag = "np_favorite_button",
                            modifier = Modifier.graphicsLayer {
                                if (isFavorite && playerState.isPlaying && isHeartsTheme) {
                                    val s = favoritePulseScale.value
                                    scaleX = s
                                    scaleY = s
                                }
                            },
                        )
                    }

                    // Physically RIGHT: Title (max 2 lines, ellipsis, no marquee) + Artist, right-aligned
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.End,
                    ) {
                        Crossfade(
                            targetState = Triple(track?.id, displayTitle, track?.fontKey),
                            animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                            label = "np_title_crossfade",
                        ) { (_, titleText, fontKey) ->
                            Text(
                                text = titleText,
                                style = baseTitleStyle.copy(
                                    fontFamily = resolveTrackTitleFontFamily(fontKey, resolvedTitleFont),
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = if (isVelvetTheme) 34.sp else 28.sp,
                                    textDirection = TextDirection.ContentOrRtl,
                                ),
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Right,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("np_track_title"),
                            )
                        }

                        Spacer(modifier = Modifier.height(2.dp))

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
                                textAlign = TextAlign.Right,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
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
                            painter = painterResource(VPlayerUiIcons.Error),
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

            Spacer(modifier = Modifier.height(14.dp))

            // 3. Progress row (STRICTLY LTR in Arabic & English)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    GlyphProgressBar(
                        progress = progress,
                        isPlaying = playerState.isPlaying,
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

                    Spacer(modifier = Modifier.height(4.dp))

                    // Absorb taps on the time labels row so they can never hit GlyphProgressBar or change track.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(Unit) { detectTapGestures {} }
                            .padding(horizontal = 4.dp)
                            .testTag("np_time_labels_row"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatDurationMs(playerState.positionMs),
                            style = VPlayerThemeExtras.textStyles.duration,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        val rightTimeText = if (showTotalDuration) {
                            formatDurationMs(totalDurationMs)
                        } else {
                            "-${formatDurationMs(remainingMs)}"
                        }
                        val toggleTimeCd = stringResource(DsR.string.np_cd_toggle_time)
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(MaterialTheme.shapes.extraSmall)
                                .semantics { contentDescription = toggleTimeCd }
                                .clickable(
                                    role = Role.Button,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = true),
                                    onClick = { showTotalDuration = !showTotalDuration },
                                )
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .testTag("np_remaining_time_toggle"),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            Text(
                                text = rightTimeText,
                                style = VPlayerThemeExtras.textStyles.duration,
                                color = if (showTotalDuration) {
                                    MaterialTheme.colorScheme.onBackground
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 4. Transport controls (STRICTLY LTR in Arabic & English)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Compact dynamic -Ns / Bookmark / +Ns controls for stories & podcasts
                    val seekSeconds = playerState.seekIntervalSeconds.coerceIn(1, 600)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmallSeekPill(
                            label = stringResource(DsR.string.player_seek_back_label_fmt, seekSeconds),
                            contentDescription = stringResource(DsR.string.player_cd_seek_back_fmt, seekSeconds),
                            onClick = onSeekBackward15s,
                            testTag = "np_seek_back_15",
                        )
                        ManualBookmarkPill(
                            savedPositionMs = uiState.savedBookmarkPositionMs,
                            enabled = track != null,
                            onClick = {
                                if (track == null) return@ManualBookmarkPill
                                val wasSaved = uiState.savedBookmarkPositionMs != null
                                val posToAnnounce = playerState.positionMs.coerceAtLeast(0L)
                                onToggleBookmark()
                                val feedbackMsg = if (wasSaved) {
                                    context.getString(DsR.string.np_bookmark_cleared)
                                } else {
                                    context.getString(
                                        DsR.string.np_bookmark_saved_fmt,
                                        formatDurationMs(posToAnnounce),
                                    )
                                }
                                dismissScope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    snackbarHostState.showSnackbar(feedbackMsg)
                                }
                            },
                        )
                        SmallSeekPill(
                            label = stringResource(DsR.string.player_seek_forward_label_fmt, seekSeconds),
                            contentDescription = stringResource(DsR.string.player_cd_seek_forward_fmt, seekSeconds),
                            onClick = onSeekForward15s,
                            testTag = "np_seek_forward_15",
                        )
                    }

                    // Inline Repeat counter bar (same component as Queue screen) right above Repeat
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
                        CompositionLocalProvider(LocalLayoutDirection provides outerLayoutDirection) {
                            RepeatCounterPanel(
                                repeatCount = playerState.trackRepeatCount,
                                onDecrement = onDecrementRepeatCount,
                                onIncrement = onIncrementRepeatCount,
                                onSetCount = onSetRepeatCount,
                                onClose = { showRepeatCounter = false },
                                tagPrefix = "np_repeat",
                                horizontalPadding = 0.dp,
                            )
                        }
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
                            painter = painterResource(repeatIconRes),
                            contentDescription = stringResource(DsR.string.player_cd_repeat),
                            isActive = isRepeatActive || showRepeatCounter,
                            visualSize = 48.dp,
                            iconSize = 24.dp,
                            tintOverride = transportIconTint,
                            onClick = { showRepeatCounter = !showRepeatCounter },
                            testTag = "np_repeat_button",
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

                        // Large circular Play/Pause button with full circular progress ring
                        NothingHeroPlayPauseButton(
                            isPlaying = playerState.isPlaying,
                            progress = progress,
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
                            painter = painterResource(VPlayerTransportIcons.Shuffle),
                            contentDescription = stringResource(DsR.string.player_cd_shuffle),
                            isActive = playerState.isShuffleEnabled,
                            visualSize = 48.dp,
                            iconSize = 24.dp,
                            tintOverride = transportIconTint,
                            onClick = onReshuffle,
                            testTag = "np_shuffle_button",
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            DottedDivider()
            Spacer(modifier = Modifier.height(8.dp))

            // 5. Bottom toolbar opening the 5 dedicated Bottom Sheets
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerToolButton(
                    painter = painterResource(VPlayerUiIcons.Lyrics),
                    label = stringResource(DsR.string.np_tool_lyrics),
                    isActive = uiState.lyricsLines.isNotEmpty(),
                    onClick = { activeSheet = ActivePlayerSheet.LYRICS },
                    testTag = "np_tool_lyrics",
                )
                PlayerToolButton(
                    painter = painterResource(VPlayerUiIcons.Equalizer),
                    label = stringResource(DsR.string.np_tool_equalizer),
                    isActive = uiState.equalizerState.isEnabled,
                    onClick = { activeSheet = ActivePlayerSheet.EQUALIZER },
                    testTag = "np_tool_equalizer",
                )
                PlayerToolButton(
                    painter = painterResource(VPlayerUiIcons.Speed),
                    label = stringResource(DsR.string.np_tool_speed),
                    isActive = playerState.playbackSpeed != 1.0f,
                    onClick = { activeSheet = ActivePlayerSheet.SPEED },
                    testTag = "np_tool_speed",
                )
                PlayerToolButton(
                    painter = painterResource(VPlayerUiIcons.Sleep),
                    label = stringResource(DsR.string.np_tool_sleep),
                    isActive = uiState.sleepTimerState.isActive,
                    onClick = { activeSheet = ActivePlayerSheet.SLEEP_TIMER },
                    testTag = "np_tool_sleep",
                )
                PlayerToolButton(
                    painter = painterResource(VPlayerUiIcons.Queue),
                    label = stringResource(DsR.string.np_tool_queue),
                    isActive = false,
                    onClick = { activeSheet = ActivePlayerSheet.QUEUE },
                    testTag = "np_tool_queue",
                )
            }
        }

        AnimatedVisibility(
            visible = activeSheet == ActivePlayerSheet.QUEUE,
            enter = fadeIn(animationSpec = VPlayerMotion.screenEnterFloatSpec(animationsEnabled)) +
                slideInVertically(animationSpec = VPlayerMotion.screenEnterOffsetSpec(animationsEnabled)) { it / 10 },
            exit = fadeOut(animationSpec = VPlayerMotion.screenExitFloatSpec(animationsEnabled)) +
                slideOutVertically(animationSpec = VPlayerMotion.screenExitOffsetSpec(animationsEnabled)) { it / 10 },
        ) {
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
                onRestoreItem = onRestoreQueueItem,
                onSetShuffleEnabled = onSetShuffleEnabled,
                onReshuffle = onReshuffle,
                onIncrementRepeatCount = onIncrementRepeatCount,
                onDecrementRepeatCount = onDecrementRepeatCount,
                onSetRepeatCount = onSetRepeatCount,
                onDismiss = { activeSheet = null },
                modifier = Modifier.fillMaxSize(),
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("np_snackbar_host"),
        )
    }

    // Dedicated Bottom Sheets
    when (activeSheet) {
        ActivePlayerSheet.LYRICS -> LyricsSheet(
            lyrics = uiState.lyricsLines,
            rawLyricsText = uiState.rawLyricsText,
            isLoading = uiState.isLyricsLoading,
            currentPositionMs = playerState.positionMs,
            errorMessage = uiState.lyricsErrorMessage,
            trackTitle = track?.title,
            onSeekTo = onSeekTo,
            onUploadFile = onPickManualLrc,
            onSaveLyrics = onSaveLyrics,
            onDeleteLyrics = onDeleteLyrics,
            onClearError = onClearLyricsError,
            onDismiss = { activeSheet = null },
            isPlaying = playerState.isPlaying,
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

    if (showEditInfoDialog && track != null) {
        EditTrackInfoDialog(
            currentDisplayTitle = track.title,
            originalTitle = track.originalTitle.ifBlank { track.title },
            currentFontKey = track.fontKey,
            currentCoverPath = track.coverPath,
            currentEdgeSoftness = track.edgeSoftness,
            currentEmbeddedContentUri = track.contentUri.takeIf { track.mediaType == com.vplayer.core.data.model.MediaType.AUDIO },
            onSaveWithOptions = { customTitle, fontKey, applyToFile, renameFile, pickedCoverUri, removeCover, edgeSoftness ->
                val handler = onSaveTrackAppearance
                if (handler != null) {
                    handler(
                        track,
                        customTitle,
                        fontKey,
                        applyToFile,
                        pickedCoverUri,
                        removeCover,
                        edgeSoftness,
                        renameFile,
                    )
                } else {
                    onSaveTrackInfo(track, customTitle, fontKey, applyToFile)
                }
                val trimmed = customTitle?.trim().orEmpty()
                val orig = track.originalTitle.ifBlank { track.title }.trim()
                val titleChanged = trimmed.isNotEmpty() && trimmed != orig
                val coverChanged = removeCover || !pickedCoverUri.isNullOrBlank()
                if (!titleChanged && !coverChanged && !renameFile) {
                    val msg = context.getString(DsR.string.edit_info_saved)
                    dismissScope.launch { snackbarHostState.showSnackbar(msg) }
                }
            },
            onReset = {
                onResetTrackInfo(track)
                val msg = context.getString(DsR.string.edit_info_reset_done)
                dismissScope.launch { snackbarHostState.showSnackbar(msg) }
            },
            onDismiss = { showEditInfoDialog = false },
        )
    }
}

@Composable
private fun DottedArtworkFrame(
    artwork: ImageBitmap?,
    defaultFallback: ResolvedArtwork = ResolvedArtwork.LogoFallback,
    isPlaying: Boolean,
    edgeSoftness: Float = 0f,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val targetDotOutlineColor = if (isPlaying) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.72f)
    } else {
        MaterialTheme.colorScheme.outline
    }
    val dotOutlineColor by animateColorAsState(
        targetValue = targetDotOutlineColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "artwork_frame_border",
    )
    val isVelvet = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
    if (isVelvet) {
        VelvetHeartArtworkFrame(
            artwork = artwork,
            defaultFallback = defaultFallback,
            isPlaying = isPlaying,
            edgeSoftness = edgeSoftness,
            useHeartShape = VPlayerThemeExtras.themeSpec.showMiniPlayerHeart,
            contentDescription = contentDescription,
            modifier = modifier,
        )
        return
    }
    val innerShape = MaterialTheme.shapes.large
    val clampedSoftness = edgeSoftness.coerceIn(0f, 1f)
    val frameAlpha = (1f - clampedSoftness * 1.4f).coerceIn(0f, 1f)

    Box(
        modifier = modifier.testTag("np_album_art"),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = artwork to defaultFallback,
            animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
            label = "np_artwork_crossfade",
            modifier = Modifier.fillMaxSize(),
        ) { (currentArtwork, fallback) ->
            when {
                currentArtwork != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                if (frameAlpha > 0.01f) {
                                    val stroke = Stroke(
                                        width = 1.4.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()), 0f),
                                    )
                                    val radiusPx = 24.dp.toPx()
                                    drawRoundRect(
                                        color = dotOutlineColor.copy(alpha = dotOutlineColor.alpha * frameAlpha),
                                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                                        style = stroke,
                                    )
                                }
                            }
                            .padding(10.dp * frameAlpha)
                            .then(
                                if (clampedSoftness <= 0.01f) {
                                    Modifier
                                        .clip(innerShape)
                                        .background(MaterialTheme.colorScheme.surface)
                                } else {
                                    Modifier
                                },
                            )
                            .testTag("np_dotted_artwork_frame"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = currentArtwork,
                            contentDescription = contentDescription,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .softEdgeMask(clampedSoftness),
                        )
                    }
                }
                fallback is ResolvedArtwork.DefaultCover -> {
                    var defaultLoaded by remember(fallback.cacheKey) { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                if (defaultLoaded) {
                                    val stroke = Stroke(
                                        width = 1.4.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()), 0f),
                                    )
                                    val radiusPx = 24.dp.toPx()
                                    drawRoundRect(
                                        color = dotOutlineColor,
                                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                                        style = stroke,
                                    )
                                }
                            }
                            .then(if (defaultLoaded) Modifier.padding(10.dp) else Modifier)
                            .clip(innerShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!defaultLoaded) {
                            BlendedDefaultNowPlayingArtwork(
                                contentDescription = contentDescription,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("np_default_artwork"),
                            )
                        }
                        val defaultRequest = remember(fallback.uri, fallback.cacheKey) {
                            ImageRequest.Builder(context)
                                .data(fallback.uri)
                                .memoryCacheKey(fallback.cacheKey)
                                .diskCacheKey(fallback.cacheKey)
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
                                .clip(innerShape)
                                .testTag("np_default_artwork_image"),
                        )
                    }
                }
                else -> {
                    BlendedDefaultNowPlayingArtwork(
                        contentDescription = contentDescription,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("np_default_artwork"),
                    )
                }
            }
        }
    }
}

/**
 * Distinct VelvetDusk album cover frame.
 * When [useHeartShape] is true, clips the artwork smoothly into [HeartShape] surrounded by a soft
 * dusty-rose glow and delicate outline; when false, uses a soft rounded Velvet frame so the full
 * artwork stays visible without clipping.
 */
@Composable
private fun VelvetHeartArtworkFrame(
    artwork: ImageBitmap?,
    defaultFallback: ResolvedArtwork,
    isPlaying: Boolean,
    edgeSoftness: Float,
    useHeartShape: Boolean = true,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val outlineColor by animateColorAsState(
        targetValue = if (isPlaying) primaryColor.copy(alpha = 0.78f) else primaryColor.copy(alpha = 0.42f),
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "velvet_heart_outline",
    )
    val calmPulse = rememberCalmHeartPulseScale(active = isPlaying && useHeartShape, peakScale = 1.025f, cycleDurationMs = 1800)
    val clampedSoftness = edgeSoftness.coerceIn(0f, 1f)
    val fallbackShape = MaterialTheme.shapes.large
    val clipShape = if (useHeartShape) HeartShape else fallbackShape

    Box(
        modifier = modifier
            .testTag("np_album_art")
            .drawBehind {
                val radius = size.minDimension * 0.56f
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to primaryColor.copy(alpha = if (isPlaying) 0.28f else 0.16f),
                        0.55f to primaryColor.copy(alpha = if (isPlaying) 0.10f else 0.05f),
                        1.0f to Color.Transparent,
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize(0.92f)
                .graphicsLayer {
                    if (isPlaying && useHeartShape) {
                        val s = calmPulse.value
                        scaleX = s
                        scaleY = s
                    }
                }
                .drawBehind {
                    if (useHeartShape) {
                        val heartPath = buildNormalizedHeartPath()
                        val matrix = androidx.compose.ui.graphics.Matrix().apply {
                            translate(size.width / 2f, size.height / 2f + size.height * 0.02f)
                            scale(size.width * 1.01f, size.height * 1.01f)
                        }
                        heartPath.transform(matrix)
                        drawPath(
                            path = heartPath,
                            color = outlineColor,
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                        )
                    } else {
                        val radiusPx = 28.dp.toPx()
                        drawRoundRect(
                            color = outlineColor,
                            cornerRadius = CornerRadius(radiusPx, radiusPx),
                            style = Stroke(width = 1.6.dp.toPx()),
                        )
                    }
                }
                .clip(clipShape)
                .background(MaterialTheme.colorScheme.surface)
                .testTag(if (useHeartShape) "np_heart_artwork_frame" else "np_rounded_artwork_frame"),
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(
                targetState = artwork to defaultFallback,
                animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                label = "velvet_artwork_crossfade",
                modifier = Modifier.fillMaxSize(),
            ) { (currentArtwork, fallback) ->
                when {
                    currentArtwork != null -> {
                        Image(
                            bitmap = currentArtwork,
                            contentDescription = contentDescription,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .softEdgeMask(clampedSoftness),
                        )
                    }
                    fallback is ResolvedArtwork.DefaultCover -> {
                        var defaultLoaded by remember(fallback.cacheKey) { mutableStateOf(false) }
                        if (!defaultLoaded) {
                            BlendedDefaultNowPlayingArtwork(
                                contentDescription = contentDescription,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("np_default_artwork"),
                            )
                        }
                        val defaultRequest = remember(fallback.uri, fallback.cacheKey) {
                            ImageRequest.Builder(context)
                                .data(fallback.uri)
                                .memoryCacheKey(fallback.cacheKey)
                                .diskCacheKey(fallback.cacheKey)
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
                                .testTag("np_default_artwork_image"),
                        )
                    }
                    else -> {
                        BlendedDefaultNowPlayingArtwork(
                            contentDescription = contentDescription,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("np_default_artwork"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BlendedDefaultNowPlayingArtwork(
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val emblemTint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.90f)
    val glowPrimary = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val glowSecondary = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.05f)

    Box(
        modifier = modifier.drawBehind {
            if (size.minDimension > 0f) {
                val haloRadius = (size.minDimension * 0.485f).coerceAtLeast(1f)
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to glowPrimary,
                        0.45f to glowSecondary,
                        1.0f to Color.Transparent,
                        center = center,
                        radius = haloRadius,
                    ),
                    radius = haloRadius,
                    center = center,
                )
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(id = DsR.drawable.ic_default_cover_emblem),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(emblemTint),
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
        )
    }
}

@Composable
private fun NothingHeroPlayPauseButton(
    isPlaying: Boolean,
    progress: Float,
    onClick: () -> Unit,
) {
    val label = stringResource(
        if (isPlaying) DsR.string.player_cd_pause else DsR.string.player_cd_play,
    )
    val animationsEnabled = LocalAnimationsEnabled.current
    val accent = MaterialTheme.colorScheme.primary
    val borderColor = MaterialTheme.colorScheme.onBackground
    val trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.85f)
    val innerBorderColor by animateColorAsState(
        targetValue = if (isPlaying) {
            accent.copy(alpha = 0.28f)
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "hero_play_inner_border",
    )
    val innerFillColor by animateColorAsState(
        targetValue = if (isPlaying) {
            accent.copy(alpha = 0.11f)
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "hero_play_fill",
    )
    val isHearts = VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS
    val interactionSource = remember { MutableInteractionSource() }
    val clampedProgress = progress.coerceIn(0f, 1f)
    val calmPulse = rememberCalmHeartPulseScale(active = isHearts && isPlaying, peakScale = 1.045f)
    val buttonSize = if (isHearts) 84.dp else 76.dp

    Box(
        modifier = Modifier
            .size(buttonSize)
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
        // Full circular progress ring replacing the old corner dot
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = if (isHearts) 3.5.dp.toPx() else 3.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = androidx.compose.ui.geometry.Size(
                width = size.width - strokePx,
                height = size.height - strokePx,
            )
            drawCircle(
                color = if (isHearts) trackColor.copy(alpha = 0.42f) else trackColor,
                radius = (size.minDimension - strokePx) / 2f,
                style = Stroke(width = strokePx),
            )
            if (clampedProgress > 0f) {
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = clampedProgress * 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }

        if (isHearts) {
            Surface(
                modifier = Modifier
                    .size(70.dp)
                    .graphicsLayer {
                        val s = calmPulse.value
                        scaleX = s
                        scaleY = s
                    },
                shape = CircleShape,
                color = accent,
                shadowElevation = if (isPlaying) 12.dp else 6.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    CrossfadePlayPauseIcon(
                        isPlaying = isPlaying,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        iconSize = 32.dp,
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .size(66.dp)
                    .clip(CircleShape)
                    .border(width = 1.dp, color = innerBorderColor, shape = CircleShape)
                    .background(innerFillColor),
                contentAlignment = Alignment.Center,
            ) {
                CrossfadePlayPauseIcon(
                    isPlaying = isPlaying,
                    contentDescription = null,
                    tint = borderColor,
                    iconSize = 26.dp,
                )
            }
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
    val animationsEnabled = LocalAnimationsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val borderColor by animateColorAsState(
        targetValue = if (isPressed) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
        } else {
            MaterialTheme.colorScheme.outline
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "seek_pill_border",
    )
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 60.dp)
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
private fun ManualBookmarkPill(
    savedPositionMs: Long?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val isSaved = savedPositionMs != null
    val formattedSaved = savedPositionMs?.let(::formatDurationMs).orEmpty()
    val cdText = if (isSaved) {
        stringResource(DsR.string.np_cd_bookmark_clear, formattedSaved)
    } else {
        stringResource(DsR.string.np_cd_bookmark_save)
    }
    val animationsEnabled = LocalAnimationsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val containerColor by animateColorAsState(
        targetValue = if (isSaved) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "bookmark_container",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isSaved) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outline
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "bookmark_border",
    )
    val contentTint by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            isSaved -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onBackground
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "bookmark_tint",
    )

    Surface(
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .pressScale(interactionSource = interactionSource)
            .semantics { this.contentDescription = cdText }
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag("np_bookmark_button"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = if (isSaved) 14.dp else 12.dp, vertical = 10.dp),
        ) {
            Icon(
                painter = painterResource(
                    if (isSaved) VPlayerUiIcons.BookmarkFilled else VPlayerUiIcons.BookmarkOutline,
                ),
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(18.dp),
            )
            if (isSaved) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        text = formattedSaved,
                        style = VPlayerThemeExtras.textStyles.duration,
                        color = contentTint,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerToolButton(
    painter: Painter,
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val interactionSource = remember { MutableInteractionSource() }
    val containerColor by animateColorAsState(
        targetValue = if (isActive) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
        } else {
            Color.Transparent
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "tool_button_container",
    )
    val iconTint by animateColorAsState(
        targetValue = if (isActive) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "tool_button_icon_tint",
    )
    val labelColor by animateColorAsState(
        targetValue = if (isActive) {
            MaterialTheme.colorScheme.onBackground
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "tool_button_label_color",
    )
    Column(
        modifier = Modifier
            .widthIn(min = 56.dp)
            .heightIn(min = 52.dp)
            .pressScale(interactionSource = interactionSource)
            .clip(MaterialTheme.shapes.small)
            .background(containerColor)
            .clickable(
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(contentAlignment = Alignment.TopEnd) {
            Icon(
                painter = painter,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(21.dp),
            )
            if (isActive) {
                NothingStatusDot(
                    isActive = true,
                    contentDescription = label,
                    size = 5.dp,
                    modifier = Modifier.offset(x = 3.dp, y = (-2).dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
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
                val defaultInfoFont = MaterialTheme.typography.bodyMedium.fontFamily ?: androidx.compose.ui.text.font.FontFamily.Default
                PlayerInfoRow(
                    label = stringResource(DsR.string.info_field_title),
                    value = track.title,
                    fontFamily = resolveTrackTitleFontFamily(track.fontKey, defaultInfoFont),
                )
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
    fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = (if (monospace) VPlayerThemeExtras.textStyles.monoDetail else MaterialTheme.typography.bodyMedium).let { base ->
                if (fontFamily != null) base.copy(fontFamily = fontFamily) else base
            },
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
