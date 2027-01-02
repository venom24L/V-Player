package com.vplayer.core.designsystem.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.R
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import com.vplayer.core.designsystem.theme.pressScale
import kotlin.math.roundToInt

/**
 * Horizontal divider drawn with evenly spaced dots on a single lightweight Canvas pass.
 */
@Composable
fun DottedDivider(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.outline,
    dotDiameter: Dp = 2.2.dp,
    dotSpacing: Dp = 6.dp,
    ornamentStyle: VPlayerOrnamentStyle = VPlayerThemeExtras.ornamentStyle,
) {
    val isHearts = ornamentStyle == VPlayerOrnamentStyle.HEARTS
    if (isHearts) {
        val heartSize = 10.dp
        val lineGap = 12.dp
        val lineStroke = 1.dp
        Spacer(
            modifier = modifier
                .fillMaxWidth()
                .height(heartSize + 2.dp)
                .drawWithCache {
                    val heartPath = buildNormalizedHeartPath()
                    val heartDiaPx = heartSize.toPx()
                    val gapPx = lineGap.toPx()
                    val strokePx = lineStroke.toPx()
                    val centerX = size.width / 2f
                    val centerY = size.height / 2f
                    val leftEnd = (centerX - heartDiaPx / 2f - gapPx).coerceAtLeast(0f)
                    val rightStart = (centerX + heartDiaPx / 2f + gapPx).coerceAtMost(size.width)
                    val lineColor = color.copy(alpha = (color.alpha * 0.65f).coerceIn(0.18f, 0.72f))
                    val heartColor = color.copy(alpha = (color.alpha * 0.9f).coerceIn(0.35f, 0.95f))
                    onDrawBehind {
                        if (leftEnd > 0f) {
                            drawLine(
                                color = lineColor,
                                start = Offset(0f, centerY),
                                end = Offset(leftEnd, centerY),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round,
                            )
                        }
                        drawThemeOrnament(
                            style = VPlayerOrnamentStyle.HEARTS,
                            color = heartColor,
                            center = Offset(centerX, centerY),
                            diameterPx = heartDiaPx,
                            heartPath = heartPath,
                        )
                        if (rightStart < size.width) {
                            drawLine(
                                color = lineColor,
                                start = Offset(rightStart, centerY),
                                end = Offset(size.width, centerY),
                                strokeWidth = strokePx,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
                .testTag("dotted_divider"),
        )
    } else {
        Spacer(
            modifier = modifier
                .fillMaxWidth()
                .height(dotDiameter.coerceAtLeast(2.dp))
                .drawWithCache {
                    val diameterPx = dotDiameter.toPx()
                    val radiusPx = diameterPx / 2f
                    val stepPx = diameterPx + dotSpacing.toPx()
                    val widthPx = size.width
                    val heightPx = size.height
                    val points = if (stepPx <= 0f || widthPx <= 0f) {
                        emptyList()
                    } else {
                        val centerY = heightPx / 2f
                        buildList {
                            var x = radiusPx
                            while (x <= widthPx - radiusPx) {
                                add(Offset(x = x, y = centerY))
                                x += stepPx
                            }
                        }
                    }
                    onDrawBehind {
                        if (points.isNotEmpty()) {
                            drawPoints(
                                points = points,
                                pointMode = PointMode.Points,
                                color = color,
                                strokeWidth = diameterPx,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
                .testTag("dotted_divider"),
        )
    }
}

/**
 * Active visual variant for [NothingPillTab].
 */
enum class NothingPillTabActiveStyle {
    /** Solid white background with pure black text. */
    FILLED_WHITE,

    /** OLED surface with a thin 1.dp Nothing red border. */
    RED_OUTLINE,
}

/**
 * Pill-shaped top navigation tab keeping a strict 48.dp minimum touch target.
 * No heavy animations or gradients — crisp state swaps tailored for low-RAM devices.
 */
@Composable
fun NothingPillTab(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes leadingIconRes: Int? = null,
    activeStyle: NothingPillTabActiveStyle = NothingPillTabActiveStyle.FILLED_WHITE,
    useExternalIndicator: Boolean = false,
    testTag: String = "nothing_pill_tab",
) {
    val containerColor: Color
    val contentColor: Color
    val borderStroke: BorderStroke?

    when {
        useExternalIndicator && isSelected -> {
            containerColor = Color.Transparent
            contentColor = MaterialTheme.colorScheme.background
            borderStroke = null
        }

        useExternalIndicator -> {
            containerColor = Color.Transparent
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            borderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        }

        isSelected && activeStyle == NothingPillTabActiveStyle.FILLED_WHITE -> {
            containerColor = MaterialTheme.colorScheme.onBackground
            contentColor = MaterialTheme.colorScheme.background
            borderStroke = null
        }

        isSelected && activeStyle == NothingPillTabActiveStyle.RED_OUTLINE -> {
            containerColor = MaterialTheme.colorScheme.surface
            contentColor = MaterialTheme.colorScheme.onBackground
            borderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        }

        else -> {
            containerColor = MaterialTheme.colorScheme.surface
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            borderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        }
    }

    val animationsEnabled = LocalAnimationsEnabled.current
    val animatedContainerColor by animateColorAsState(
        targetValue = containerColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "pill_tab_container",
    )
    val animatedContentColor by animateColorAsState(
        targetValue = contentColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "pill_tab_content",
    )
    val interactionSource = remember { MutableInteractionSource() }

    // Touch area is guaranteed >= 48.dp while visual pill sits centered cleanly inside.
    Box(
        modifier = modifier
            .height(48.dp)
            .widthIn(min = 48.dp)
            .pressScale(interactionSource = interactionSource)
            .clip(CircleShape)
            .semantics {
                this.selected = isSelected
                this.role = Role.Tab
            }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = animatedContainerColor,
            contentColor = animatedContentColor,
            border = borderStroke,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(
                    horizontal = if (leadingIconRes != null) 14.dp else 16.dp,
                    vertical = 8.dp,
                ),
            ) {
                if (leadingIconRes != null) {
                    Icon(
                        painter = painterResource(leadingIconRes),
                        contentDescription = null,
                        tint = animatedContentColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = animatedContentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Dotted audio progress bar supporting tap and horizontal drag seeking.
 * Always progresses Left-to-Right regardless of Arabic RTL layout direction.
 */
@Composable
fun GlyphProgressBar(
    progress: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String = stringResource(R.string.np_progress_cd),
    activeColor: Color = MaterialTheme.colorScheme.onBackground,
    indicatorColor: Color = MaterialTheme.colorScheme.primary,
    inactiveColor: Color = MaterialTheme.colorScheme.outline.copy(alpha = 0.92f),
    dotSpacing: Dp = 6.dp,
    dotRadius: Dp = 2.4.dp,
    indicatorRadius: Dp = 5.dp,
    onSeekFinished: (() -> Unit)? = null,
    testTag: String = "glyph_progress_bar",
    ornamentStyle: VPlayerOrnamentStyle = VPlayerThemeExtras.ornamentStyle,
    isPlaying: Boolean = false,
) {
    val currentOnSeek by rememberUpdatedState(onSeek)
    val currentOnSeekFinished by rememberUpdatedState(onSeekFinished)
    val currentEnabled by rememberUpdatedState(enabled)

    var isDragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(progress.coerceIn(0f, 1f)) }
    val displayProgress = if (isDragging) dragProgress else progress.coerceIn(0f, 1f)
    val isHearts = ornamentStyle == VPlayerOrnamentStyle.HEARTS
    val pulseScale = rememberCalmHeartPulseScale(
        active = isHearts && isPlaying && !isDragging,
        peakScale = 1.12f,
    )
    val effectiveIndicatorRadius = if (isHearts) 9.dp else indicatorRadius

    // Strictly enforce LTR coordinate and layout semantics even in Arabic RTL UI.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(48.dp)
                .semantics {
                    this.contentDescription = contentDescription
                    this.progressBarRangeInfo = ProgressBarRangeInfo(
                        current = displayProgress,
                        range = 0f..1f,
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (!currentEnabled || size.width <= 0) return@detectTapGestures
                        val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        currentOnSeek(fraction)
                        currentOnSeekFinished?.invoke()
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (!currentEnabled || size.width <= 0) return@detectHorizontalDragGestures
                            isDragging = true
                            val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            dragProgress = fraction
                            currentOnSeek(fraction)
                        },
                        onDragEnd = {
                            if (isDragging) {
                                isDragging = false
                                currentOnSeekFinished?.invoke()
                            }
                        },
                        onDragCancel = {
                            isDragging = false
                        },
                        onHorizontalDrag = { change, _ ->
                            if (!currentEnabled || size.width <= 0) return@detectHorizontalDragGestures
                            change.consume()
                            val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            dragProgress = fraction
                            currentOnSeek(fraction)
                        },
                    )
                }
                .testTag(testTag),
            contentAlignment = Alignment.Center,
        ) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(effectiveIndicatorRadius * 2 + 6.dp)
                    .drawWithCache {
                        val heartPath = if (isHearts) buildNormalizedHeartPath() else null
                        val baseRadiusPx = dotRadius.toPx()
                        val headRadiusPx = effectiveIndicatorRadius.toPx()
                        val trackStrokePx = 4.dp.toPx()
                        val stepPx = baseRadiusPx * 2f + dotSpacing.toPx()
                        val usableWidth = size.width - headRadiusPx * 2f
                        val centerY = size.height / 2f

                        onDrawBehind {
                            if (usableWidth <= 0f) return@onDrawBehind

                            if (isHearts && heartPath != null) {
                                val startX = headRadiusPx
                                val endX = size.width - headRadiusPx
                                val thumbX = startX + displayProgress * (endX - startX)
                                val activeHeadScale = pulseScale.value
                                val heartDiameter = headRadiusPx * 2f * activeHeadScale

                                // Smooth rounded track line
                                drawLine(
                                    color = inactiveColor.copy(alpha = 0.45f),
                                    start = Offset(startX, centerY),
                                    end = Offset(endX, centerY),
                                    strokeWidth = trackStrokePx,
                                    cap = StrokeCap.Round,
                                )
                                // Filled portion left-to-right
                                if (thumbX > startX) {
                                    drawLine(
                                        color = activeColor,
                                        start = Offset(startX, centerY),
                                        end = Offset(thumbX, centerY),
                                        strokeWidth = trackStrokePx,
                                        cap = StrokeCap.Round,
                                    )
                                }
                                // Soft glow behind the single heart thumb
                                drawCircle(
                                    color = indicatorColor.copy(alpha = if (isDragging) 0.34f else 0.22f),
                                    radius = heartDiameter * 0.78f,
                                    center = Offset(thumbX, centerY),
                                )
                                // Single heart thumb indicator
                                drawThemeOrnament(
                                    style = VPlayerOrnamentStyle.HEARTS,
                                    color = indicatorColor,
                                    center = Offset(thumbX, centerY),
                                    diameterPx = heartDiameter,
                                    heartPath = heartPath,
                                )
                            } else {
                                if (stepPx <= 0f) return@onDrawBehind
                                val dotCount = ((usableWidth / stepPx).toInt() + 1).coerceAtLeast(2)
                                val exactStep = usableWidth / (dotCount - 1).toFloat()
                                val headIndex = (displayProgress * (dotCount - 1)).roundToInt().coerceIn(0, dotCount - 1)
                                for (i in 0 until dotCount) {
                                    val x = headRadiusPx + i * exactStep
                                    when {
                                        i < headIndex -> drawCircle(
                                            color = activeColor,
                                            radius = baseRadiusPx,
                                            center = Offset(x, centerY),
                                        )

                                        i == headIndex -> drawCircle(
                                            color = indicatorColor,
                                            radius = headRadiusPx,
                                            center = Offset(x, centerY),
                                        )

                                        else -> drawCircle(
                                            color = inactiveColor,
                                            radius = baseRadiusPx,
                                            center = Offset(x, centerY),
                                        )
                                    }
                                }
                            }
                        }
                    },
            )
        }
    }
}

/**
 * Hollow circular icon button with a hairline 1.dp border for comfortable one-handed control.
 * Touch target is strictly >= 48.dp even when a smaller visual ring is requested.
 */
@Composable
fun NothingIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    enabled: Boolean = true,
    visualSize: Dp = 48.dp,
    iconSize: Dp = 22.dp,
    tintOverride: Color? = null,
    testTag: String = "nothing_icon_button",
) {
    val touchSize = visualSize.coerceAtLeast(48.dp)
    val borderColor = when {
        !enabled -> MaterialTheme.colorScheme.outline
        isActive -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    val iconTint = tintOverride ?: when {
        !enabled -> VPlayerThemeExtras.colors.textMuted
        isActive -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onBackground
    }
    val isHearts = VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS
    val containerColor = when {
        enabled && isActive -> MaterialTheme.colorScheme.primary.copy(alpha = if (isHearts) 0.18f else 0.11f)
        enabled && isHearts -> MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)
        else -> Color.Transparent
    }
    val animationsEnabled = LocalAnimationsEnabled.current
    val animatedBorderColor by animateColorAsState(
        targetValue = borderColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "icon_button_border",
    )
    val animatedContainerColor by animateColorAsState(
        targetValue = containerColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "icon_button_container",
    )
    val animatedIconTint by animateColorAsState(
        targetValue = iconTint,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "icon_button_tint",
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .size(touchSize)
            .pressScale(interactionSource = interactionSource, enabled = enabled)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(visualSize)
                .clip(CircleShape)
                .border(
                    width = if (enabled && isActive) 1.25.dp else 1.dp,
                    color = animatedBorderColor,
                    shape = CircleShape,
                )
                .background(animatedContainerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = animatedIconTint,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/**
 * Overload of [NothingIconButton] accepting a unified vector [Painter] resource.
 */
@Composable
fun NothingIconButton(
    painter: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    enabled: Boolean = true,
    visualSize: Dp = 48.dp,
    iconSize: Dp = 24.dp,
    tintOverride: Color? = null,
    testTag: String = "nothing_icon_button",
) {
    val touchSize = visualSize.coerceAtLeast(48.dp)
    val borderColor = when {
        !enabled -> MaterialTheme.colorScheme.outline
        isActive -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    val iconTint = tintOverride ?: when {
        !enabled -> VPlayerThemeExtras.colors.textMuted
        isActive -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onBackground
    }
    val isHearts = VPlayerThemeExtras.ornamentStyle == VPlayerOrnamentStyle.HEARTS
    val containerColor = when {
        enabled && isActive -> MaterialTheme.colorScheme.primary.copy(alpha = if (isHearts) 0.18f else 0.11f)
        enabled && isHearts -> MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)
        else -> Color.Transparent
    }
    val animationsEnabled = LocalAnimationsEnabled.current
    val animatedBorderColor by animateColorAsState(
        targetValue = borderColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "painter_button_border",
    )
    val animatedContainerColor by animateColorAsState(
        targetValue = containerColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "painter_button_container",
    )
    val animatedIconTint by animateColorAsState(
        targetValue = iconTint,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "painter_button_tint",
    )
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .size(touchSize)
            .pressScale(interactionSource = interactionSource, enabled = enabled)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(visualSize)
                .clip(CircleShape)
                .border(
                    width = if (enabled && isActive) 1.25.dp else 1.dp,
                    color = animatedBorderColor,
                    shape = CircleShape,
                )
                .background(animatedContainerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painter,
                contentDescription = contentDescription,
                tint = animatedIconTint,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/**
 * Lightweight GPU-only crossfade between unified Play and Pause vector icons.
 * Both icons stay composed so no composition churn occurs; animated alpha & scale
 * are read strictly inside `graphicsLayer {}`.
 */
@Composable
fun CrossfadePlayPauseIcon(
    isPlaying: Boolean,
    contentDescription: String?,
    tint: Color,
    iconSize: Dp,
    modifier: Modifier = Modifier,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val playingProgressState = animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = VPlayerMotion.stateFloatSpec(animationsEnabled),
        label = "play_pause_crossfade",
    )

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Icon(
            painter = painterResource(VPlayerTransportIcons.Play),
            contentDescription = if (!isPlaying) contentDescription else null,
            tint = tint,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer {
                    val p = 1f - playingProgressState.value
                    alpha = p
                    val s = 0.85f + 0.15f * p
                    scaleX = s
                    scaleY = s
                },
        )
        Icon(
            painter = painterResource(VPlayerTransportIcons.Pause),
            contentDescription = if (isPlaying) contentDescription else null,
            tint = tint,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer {
                    val p = playingProgressState.value
                    alpha = p
                    val s = 0.85f + 0.15f * p
                    scaleX = s
                    scaleY = s
                },
        )
    }
}

/**
 * Unified Nothing OS in-app confirmation dialog shown prior to any destructive delete/clear action.
 * Always displays explicit Cancel and Delete actions, supporting both RTL Arabic and LTR English.
 */
@Composable
fun ConfirmDeleteDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String = stringResource(R.string.ui_delete),
    cancelLabel: String = stringResource(R.string.ui_cancel),
    dialogTestTag: String = "confirm_delete_dialog",
    confirmTestTag: String = "confirm_delete_confirm_button",
    cancelTestTag: String = "confirm_delete_cancel_button",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag(dialogTestTag),
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = MaterialTheme.colorScheme.onBackground,
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(
                    textDirection = TextDirection.ContentOrRtl,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(cancelTestTag),
            ) {
                Text(
                    text = cancelLabel,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(confirmTestTag),
            ) {
                Text(
                    text = confirmLabel,
                    color = VPlayerThemeExtras.colors.accentRed,
                )
            }
        },
    )
}

// -----------------------------------------------------------------------------
// Previews: RTL and LTR for every reusable component in core:designsystem
// -----------------------------------------------------------------------------

@Composable
private fun PreviewCanvasBox(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
    }
}

@Preview(name = "DottedDivider - RTL", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun DottedDividerRtlPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
        PreviewCanvasBox {
            Text(
                text = "فاصل نقطي (RTL)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DottedDivider()
            DottedDivider(color = MaterialTheme.colorScheme.primary, dotDiameter = 3.dp, dotSpacing = 8.dp)
        }
    }
}

@Preview(name = "DottedDivider - LTR", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun DottedDividerLtrPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr) {
        PreviewCanvasBox {
            Text(
                text = "DottedDivider (LTR)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DottedDivider()
            DottedDivider(color = MaterialTheme.colorScheme.primary, dotDiameter = 3.dp, dotSpacing = 8.dp)
        }
    }
}

@Preview(name = "NothingPillTab - RTL", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun NothingPillTabRtlPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
        PreviewCanvasBox {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NothingPillTab(
                    label = "الأغاني",
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.FILLED_WHITE,
                    onClick = {},
                )
                NothingPillTab(
                    label = "المجلدات",
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                    onClick = {},
                )
                NothingPillTab(
                    label = "القوائم",
                    isSelected = false,
                    onClick = {},
                )
            }
        }
    }
}

@Preview(name = "NothingPillTab - LTR", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun NothingPillTabLtrPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr) {
        PreviewCanvasBox {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NothingPillTab(
                    label = "Tracks",
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.FILLED_WHITE,
                    onClick = {},
                )
                NothingPillTab(
                    label = "Folders",
                    isSelected = true,
                    activeStyle = NothingPillTabActiveStyle.RED_OUTLINE,
                    onClick = {},
                )
                NothingPillTab(
                    label = "Playlists",
                    isSelected = false,
                    onClick = {},
                )
            }
        }
    }
}

@Preview(name = "GlyphProgressBar - RTL (Always LTR)", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun GlyphProgressBarRtlPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
        PreviewCanvasBox {
            Text(
                text = "شريط التقدم (يبقى من اليسار لليمين)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            GlyphProgressBar(progress = 0.42f, onSeek = {})
        }
    }
}

@Preview(name = "GlyphProgressBar - LTR", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun GlyphProgressBarLtrPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr) {
        PreviewCanvasBox {
            Text(
                text = "GlyphProgressBar (0.42)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            GlyphProgressBar(progress = 0.42f, onSeek = {})
        }
    }
}

@Preview(name = "NothingIconButton - RTL", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun NothingIconButtonRtlPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
        PreviewCanvasBox {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NothingIconButton(
                    painter = painterResource(VPlayerTransportIcons.Previous),
                    contentDescription = "السابق",
                    onClick = {},
                )
                NothingIconButton(
                    painter = painterResource(VPlayerTransportIcons.Pause),
                    contentDescription = "إيقاف مؤقت",
                    isActive = true,
                    visualSize = 56.dp,
                    iconSize = 24.dp,
                    onClick = {},
                )
                NothingIconButton(
                    painter = painterResource(VPlayerTransportIcons.Next),
                    contentDescription = "التالي",
                    onClick = {},
                )
                NothingIconButton(
                    painter = painterResource(VPlayerUiIcons.Equalizer),
                    contentDescription = "معادل الصوت",
                    enabled = false,
                    onClick = {},
                )
            }
        }
    }
}

@Preview(name = "NothingIconButton - LTR", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun NothingIconButtonLtrPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr) {
        PreviewCanvasBox {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NothingIconButton(
                    painter = painterResource(VPlayerTransportIcons.Previous),
                    contentDescription = "Previous",
                    onClick = {},
                )
                NothingIconButton(
                    painter = painterResource(VPlayerTransportIcons.Play),
                    contentDescription = "Play",
                    isActive = true,
                    visualSize = 56.dp,
                    iconSize = 24.dp,
                    onClick = {},
                )
                NothingIconButton(
                    painter = painterResource(VPlayerTransportIcons.Next),
                    contentDescription = "Next",
                    onClick = {},
                )
                NothingIconButton(
                    painter = painterResource(VPlayerUiIcons.Equalizer),
                    contentDescription = "Equalizer",
                    enabled = false,
                    onClick = {},
                )
            }
        }
    }
}
