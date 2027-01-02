package com.vplayer.feature.library

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import com.vplayer.core.designsystem.components.VPlayerTransportIcons
import com.vplayer.core.designsystem.components.VPlayerUiIcons
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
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
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.vplayer.core.data.local.mediastore.ArtworkResolver
import com.vplayer.core.data.local.mediastore.DefaultArtworkConfig
import com.vplayer.core.data.local.mediastore.ResolvedArtwork
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vplayer.core.designsystem.components.CrossfadePlayPauseIcon
import com.vplayer.core.designsystem.components.NothingIconButton
import com.vplayer.core.designsystem.components.ThemeOrnamentGlyph
import com.vplayer.core.designsystem.components.VinylArtworkPlaceholder
import com.vplayer.core.designsystem.components.buildNormalizedHeartPath
import com.vplayer.core.designsystem.components.drawThemeOrnament
import com.vplayer.core.designsystem.components.formatDurationMs
import com.vplayer.core.designsystem.components.rememberCalmHeartPulseScale
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.LocalDefaultArtwork
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.VPlayerThemeStyle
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
    barTestTag: String = "library_search_bar",
    inputTestTag: String = "library_search_input",
    clearTestTag: String = "library_search_clear",
    clearContentDescription: String = stringResource(DsR.string.lib_cd_clear_search),
) {
    val outlineColor = MaterialTheme.colorScheme.outline
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isHearts = VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS
    val shape = if (isHearts) MaterialTheme.shapes.large else CircleShape

    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(surfaceColor)
            .then(
                if (isHearts) {
                    Modifier.border(width = 1.dp, color = outlineColor, shape = shape)
                } else {
                    Modifier.drawWithCache {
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
                },
            )
            .padding(start = 14.dp, end = 4.dp)
            .testTag(barTestTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(VPlayerUiIcons.Search),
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                    .testTag(inputTestTag),
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = { onQueryChange("") },
                modifier = Modifier.testTag(clearTestTag),
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Close),
                    contentDescription = clearContentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Downsampled album art thumbnail sized explicitly to the row slot (never decoding full-size art).
 * Resolves artwork via [ArtworkResolver] in strict priority:
 * custom cover -> file art -> user-selected default cover (`default_artwork_uri`) -> V-Player logo.
 */
@Composable
fun AlbumArtThumbnail(
    albumArtUri: String?,
    contentDescription: String,
    size: Dp,
    modifier: Modifier = Modifier,
    cornerRadius: Dp? = null,
    customCoverPath: String? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val defaultArtworkUi = LocalDefaultArtwork.current
    val defaultConfig = remember(defaultArtworkUi.uri, defaultArtworkUi.version) {
        DefaultArtworkConfig(uri = defaultArtworkUi.uri, version = defaultArtworkUi.version)
    }
    val resolvedPrimary = remember(customCoverPath, albumArtUri) {
        ArtworkResolver.resolve(
            customCoverPath = customCoverPath,
            fileArtworkUri = albumArtUri,
            defaultArtwork = DefaultArtworkConfig(),
        )
    }
    val primaryUri = when (resolvedPrimary) {
        is ResolvedArtwork.CustomCover -> resolvedPrimary.uri
        is ResolvedArtwork.FileArtwork -> resolvedPrimary.uri
        else -> null
    }
    val primaryCacheKey = when (resolvedPrimary) {
        is ResolvedArtwork.CustomCover -> resolvedPrimary.cacheKey
        is ResolvedArtwork.FileArtwork -> resolvedPrimary.cacheKey
        else -> null
    }
    val fallback = remember(defaultConfig) {
        ArtworkResolver.resolveFallback(defaultConfig)
    }
    val targetPx = remember(size, density) { with(density) { size.roundToPx().coerceAtLeast(32) } }
    val shape = cornerRadius?.let { RoundedCornerShape(it) } ?: MaterialTheme.shapes.small
    val borderColor = MaterialTheme.colorScheme.outline
    var primaryLoaded by remember(primaryUri) { mutableStateOf(false) }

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
        if (primaryUri == null || !primaryLoaded) {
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
                    VinylArtworkPlaceholder(
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        if (primaryUri != null) {
            val request = remember(primaryUri, primaryCacheKey, targetPx) {
                ImageRequest.Builder(context)
                    .data(primaryUri)
                    .apply {
                        if (primaryCacheKey != null && !primaryUri.startsWith("vplayer-art://")) {
                            memoryCacheKey(primaryCacheKey)
                            diskCacheKey(primaryCacheKey)
                        }
                    }
                    .size(targetPx, targetPx)
                    .precision(Precision.INEXACT)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .crossfade(false) // Zero heavy fade animation on scrolling lists
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onSuccess = { primaryLoaded = true },
                onError = { primaryLoaded = false },
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape),
            )
        }
    }
}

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

    val isVelvet = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
    if (isVelvet) {
        // Strict heart rule: no adjacent hearts — render 3 soft rounded rose equalizer bars instead.
        Canvas(modifier = modifier.size(width = 16.dp, height = 14.dp)) {
            val barWidth = 3.dp.toPx()
            val gap = (size.width - barWidth * 3f) / 2f
            val currentPhase = phase.value
            val twoPi = (2.0 * PI).toFloat()

            for (i in 0..2) {
                val fraction = when {
                    shouldAnimate -> {
                        val angle = currentPhase * twoPi + i * 1.45f
                        0.32f + 0.68f * ((sin(angle) + 1f) * 0.5f)
                    }

                    isPlaying -> when (i) {
                        0 -> 0.52f
                        1 -> 1.0f
                        else -> 0.70f
                    }

                    else -> 0.30f
                }
                val h = (size.height * fraction).coerceAtLeast(barWidth)
                val x = i * (barWidth + gap)
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(x, (size.height - h) / 2f),
                    size = androidx.compose.ui.geometry.Size(barWidth, h),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                )
            }
        }
    } else {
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
    onRemoveAction: (() -> Unit)? = null,
    removeContentDescription: String? = null,
    removeTestTag: String? = null,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val isVelvet = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
    if (isVelvet) {
        VelvetTrackCard(
            track = track,
            isActive = isActive,
            isPlaying = isPlaying,
            onClick = onClick,
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            },
            isSelected = isSelected,
            selectionMode = selectionMode,
            onRemoveAction = onRemoveAction,
            removeContentDescription = removeContentDescription,
            removeTestTag = removeTestTag,
            modifier = modifier,
        )
        return
    }
    val activeFrameColor = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    }
    val activeFrameShape = MaterialTheme.shapes.medium
    val selectedRowColor = lerp(
        MaterialTheme.colorScheme.surface,
        MaterialTheme.colorScheme.primary,
        0.14f,
    )
    val frameModifier = when {
        isSelected -> Modifier
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .clip(activeFrameShape)
            .background(selectedRowColor)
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
            .heightIn(min = 68.dp)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("track_row_${track.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtThumbnail(
            albumArtUri = track.albumArtUri,
            customCoverPath = track.coverPath,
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
                        fontFamily = resolveTrackTitleFontFamily(
                            track.fontKey,
                            MaterialTheme.typography.titleMedium.fontFamily ?: VPlayerThemeExtras.fonts.body,
                        ),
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
            SelectableCheckBadge(
                isSelected = isSelected,
                contentDescription = null,
                modifier = Modifier.testTag("track_select_badge_${track.id}"),
            )
        } else if (onRemoveAction != null) {
            IconButton(
                onClick = onRemoveAction,
                modifier = if (removeTestTag != null) Modifier.testTag(removeTestTag) else Modifier,
            ) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Close),
                    contentDescription = removeContentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Distinct VelvetDusk song card:
 * Separate elevated rounded card (24.dp corners), generous 64.dp cover art, spacious padding,
 * smooth pill equalizer when active, and a single subtle heart badge strictly for favorites.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VelvetTrackCard(
    track: MediaTrack,
    isActive: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    isSelected: Boolean,
    selectionMode: Boolean,
    onRemoveAction: (() -> Unit)?,
    removeContentDescription: String?,
    removeTestTag: String?,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(24.dp)
    // Single solid opaque surface with zero tonal/shadow elevation bleed so no inner rectangle appears.
    val containerColor = when {
        isSelected -> lerp(colorScheme.surface, colorScheme.primary, 0.16f)
        isActive -> colorScheme.primaryContainer
        else -> colorScheme.surface
    }
    val borderColor = when {
        isSelected || isActive -> colorScheme.primary
        else -> colorScheme.outline
    }
    val borderWidth = if (isActive || isSelected) 1.4.dp else 1.dp
    val titleColor = when {
        isSelected || isActive -> colorScheme.primary
        else -> colorScheme.onSurface
    }
    val secondaryColor = colorScheme.onSurfaceVariant

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .testTag("track_row_${track.id}"),
        shape = cardShape,
        color = containerColor,
        contentColor = colorScheme.onSurface,
        border = BorderStroke(borderWidth, borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 88.dp)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AlbumArtThumbnail(
                albumArtUri = track.albumArtUri,
                customCoverPath = track.coverPath,
                contentDescription = track.title,
                size = 64.dp,
                cornerRadius = 18.dp,
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isActive) {
                        RedWaveIndicator(isPlaying = isPlaying)
                    }
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = resolveTrackTitleFontFamily(
                                track.fontKey,
                                MaterialTheme.typography.titleMedium.fontFamily ?: VPlayerThemeExtras.fonts.body,
                            ),
                            textDirection = TextDirection.ContentOrRtl,
                        ),
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text(
                    text = track.artist,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = secondaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Text(
                    text = formatDurationMs(track.durationMs),
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = secondaryColor,
                    maxLines = 1,
                )
            }

            if (selectionMode || isSelected) {
                Spacer(modifier = Modifier.width(8.dp))
                SelectableCheckBadge(
                    isSelected = isSelected,
                    contentDescription = null,
                    modifier = Modifier.testTag("track_select_badge_${track.id}"),
                )
            } else if (onRemoveAction != null) {
                IconButton(
                    onClick = onRemoveAction,
                    modifier = if (removeTestTag != null) Modifier.testTag(removeTestTag) else Modifier,
                ) {
                    Icon(
                        painter = painterResource(VPlayerUiIcons.Close),
                        contentDescription = removeContentDescription,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else if (track.isFavorite) {
                // Allowed heart placement: single delicate heart badge exclusively for favorites.
                Spacer(modifier = Modifier.width(8.dp))
                ThemeOrnamentGlyph(
                    color = MaterialTheme.colorScheme.primary,
                    size = 11.dp,
                    style = VPlayerOrnamentStyle.HEARTS,
                    pulseWhenActive = false,
                    contentDescription = stringResource(DsR.string.favorites_playlist_title),
                )
            }
        }
    }
}

@Composable
internal fun SelectableCheckBadge(
    isSelected: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
) {
    Surface(
        shape = CircleShape,
        color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
        border = BorderStroke(
            width = 1.5.dp,
            color = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            },
        ),
        modifier = modifier
            .size(size)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isSelected) {
                Icon(
                    painter = painterResource(VPlayerUiIcons.Check),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(size * 0.64f),
                )
            }
        }
    }
}

/**
 * Floating rounded Mini Player card docked above the system navigation bar.
 * Displays larger vinyl/cover art, track title & artist, clickable time (remaining `-MM:SS` vs total `MM:SS`),
 * clean Play/Pause + Next transport buttons (strictly LTR), and a thin LTR theme-colored progress bar.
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
    val progress = if (totalDurationMs > 0L) {
        (playerState.positionMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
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
    val isVelvet = VPlayerThemeExtras.themeStyle == VPlayerThemeStyle.VELVET_DUSK
    if (isVelvet) {
        VelvetFloatingMiniPlayer(
            track = track,
            isPlaying = playerState.isPlaying,
            progress = progress,
            timeText = timeText,
            toggleTimeCd = toggleTimeCd,
            playPauseCd = playPauseCd,
            onToggleTimeDisplay = onToggleTimeDisplay,
            onTogglePlayPause = onTogglePlayPause,
            onSkipNext = onSkipNext,
            onOpenFullPlayer = onOpenFullPlayer,
            modifier = modifier,
        )
        return
    }
    val playButtonInteraction = remember { MutableInteractionSource() }
    val playBorderColor by animateColorAsState(
        targetValue = if (playerState.isPlaying) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outline
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "mini_play_border",
    )
    val playFillColor by animateColorAsState(
        targetValue = if (playerState.isPlaying) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
        } else {
            Color.Transparent
        },
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "mini_play_fill",
    )
    val spacing = VPlayerThemeExtras.spacing
    val cardShape = MaterialTheme.shapes.large
    val cardBorderColor = MaterialTheme.colorScheme.outline
    val progressTrackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.72f)
    val progressFillColor = MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(
                horizontal = spacing.miniPlayerHorizontalPadding,
                vertical = spacing.miniPlayerVerticalPadding,
            ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("mini_player_bar"),
            shape = cardShape,
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, cardBorderColor),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .clickable(onClick = onOpenFullPlayer)
                        .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Crossfade(
                        targetState = Triple(track.id, track.coverPath, track.albumArtUri),
                        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                        label = "mini_cover_crossfade",
                    ) { (_, coverPath, artUri) ->
                        AlbumArtThumbnail(
                            albumArtUri = artUri,
                            customCoverPath = coverPath,
                            contentDescription = track.title,
                            size = 52.dp,
                            cornerRadius = 12.dp,
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Crossfade(
                            targetState = Triple(track.id, track.title, track.fontKey),
                            animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                            label = "mini_title_crossfade",
                        ) { (_, title, fontKey) ->
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = resolveTrackTitleFontFamily(
                                        fontKey,
                                        MaterialTheme.typography.titleMedium.fontFamily ?: VPlayerThemeExtras.fonts.body,
                                    ),
                                    textDirection = TextDirection.ContentOrRtl,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.bodySmall.copy(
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
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .semantics { contentDescription = toggleTimeCd }
                                    .clickable(
                                        role = Role.Button,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = ripple(bounded = true),
                                        onClick = onToggleTimeDisplay,
                                    )
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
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
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    // Transport buttons stay strictly LTR regardless of UI layout direction.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("mini_player_transport"),
                        ) {
                            // Clean circular Play/Pause button (no corner dot) with 48dp touch target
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
                                        .background(playFillColor)
                                        .border(
                                            width = 1.25.dp,
                                            color = playBorderColor,
                                            shape = CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CrossfadePlayPauseIcon(
                                        isPlaying = playerState.isPlaying,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        iconSize = 20.dp,
                                    )
                                }
                            }

                            NothingIconButton(
                                painter = painterResource(VPlayerTransportIcons.Next),
                                contentDescription = stringResource(DsR.string.player_cd_next),
                                visualSize = 42.dp,
                                iconSize = 20.dp,
                                tintOverride = MaterialTheme.colorScheme.onSurface,
                                onClick = onSkipNext,
                                testTag = "mini_player_next",
                            )
                        }
                    }
                }

                // Thin theme-colored progress bar along bottom edge (strictly LTR)
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .drawWithCache {
                                onDrawBehind {
                                    drawRect(color = progressTrackColor)
                                    if (progress > 0f) {
                                        drawRect(
                                            color = progressFillColor,
                                            size = androidx.compose.ui.geometry.Size(
                                                width = size.width * progress,
                                                height = size.height,
                                            ),
                                        )
                                    }
                                }
                            }
                            .testTag("mini_player_progress"),
                    )
                }
            }
        }
    }
}

/**
 * Distinct VelvetDusk floating capsule mini player:
 * Full pill silhouette (CircleShape), soft berry elevation, circular album cover,
 * filled circular rose play button, and a smooth progress line with ONE tiny single heart thumb.
 */
@Composable
private fun VelvetFloatingMiniPlayer(
    track: MediaTrack,
    isPlaying: Boolean,
    progress: Float,
    timeText: String,
    toggleTimeCd: String,
    playPauseCd: String,
    onToggleTimeDisplay: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onOpenFullPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val playButtonInteraction = remember { MutableInteractionSource() }
    val primaryColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.48f)
    val thumbPulse = rememberCalmHeartPulseScale(active = isPlaying, peakScale = 1.16f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("mini_player_bar"),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.2.dp, if (isPlaying) primaryColor else MaterialTheme.colorScheme.outline),
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 68.dp)
                        .clickable(onClick = onOpenFullPlayer)
                        .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Crossfade(
                        targetState = Triple(track.id, track.coverPath, track.albumArtUri),
                        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                        label = "velvet_mini_cover_crossfade",
                    ) { (_, coverPath, artUri) ->
                        AlbumArtThumbnail(
                            albumArtUri = artUri,
                            customCoverPath = coverPath,
                            contentDescription = track.title,
                            size = 48.dp,
                            cornerRadius = 24.dp,
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Crossfade(
                            targetState = Triple(track.id, track.title, track.fontKey),
                            animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
                            label = "velvet_mini_title_crossfade",
                        ) { (_, title, fontKey) ->
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = resolveTrackTitleFontFamily(
                                        fontKey,
                                        MaterialTheme.typography.titleMedium.fontFamily ?: VPlayerThemeExtras.fonts.body,
                                    ),
                                    textDirection = TextDirection.ContentOrRtl,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.bodySmall.copy(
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
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .semantics { contentDescription = toggleTimeCd }
                                    .clickable(
                                        role = Role.Button,
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = ripple(bounded = true),
                                        onClick = onToggleTimeDisplay,
                                    )
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                                    .testTag("mini_player_time"),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    text = timeText,
                                    style = VPlayerThemeExtras.textStyles.duration,
                                    color = if (isPlaying) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("mini_player_transport"),
                        ) {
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
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(primaryColor),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CrossfadePlayPauseIcon(
                                        isPlaying = isPlaying,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        iconSize = 20.dp,
                                    )
                                }
                            }

                            NothingIconButton(
                                painter = painterResource(VPlayerTransportIcons.Next),
                                contentDescription = stringResource(DsR.string.player_cd_next),
                                visualSize = 40.dp,
                                iconSize = 18.dp,
                                tintOverride = MaterialTheme.colorScheme.onSurface,
                                onClick = onSkipNext,
                                testTag = "mini_player_next",
                            )
                        }
                    }
                }

                // Smooth thin progress line with single heart thumb indicator
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .padding(horizontal = 24.dp)
                            .drawWithCache {
                                val heartPath = buildNormalizedHeartPath()
                                val strokePx = 2.5.dp.toPx()
                                val baseHeartDia = 8.dp.toPx()
                                onDrawBehind {
                                    val centerY = size.height / 2f
                                    val startX = baseHeartDia / 2f
                                    val endX = (size.width - baseHeartDia / 2f).coerceAtLeast(startX)
                                    val thumbX = startX + progress.coerceIn(0f, 1f) * (endX - startX)
                                    drawLine(
                                        color = trackColor,
                                        start = Offset(startX, centerY),
                                        end = Offset(endX, centerY),
                                        strokeWidth = strokePx,
                                        cap = StrokeCap.Round,
                                    )
                                    if (thumbX > startX) {
                                        drawLine(
                                            color = primaryColor,
                                            start = Offset(startX, centerY),
                                            end = Offset(thumbX, centerY),
                                            strokeWidth = strokePx,
                                            cap = StrokeCap.Round,
                                        )
                                    }
                                    drawThemeOrnament(
                                        style = VPlayerOrnamentStyle.HEARTS,
                                        color = primaryColor,
                                        center = Offset(thumbX, centerY),
                                        diameterPx = baseHeartDia * thumbPulse.value,
                                        heartPath = heartPath,
                                    )
                                }
                            }
                            .testTag("mini_player_progress"),
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }
}
