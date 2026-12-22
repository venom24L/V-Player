package com.vplayer.core.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.ThemeBackgroundCache
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras
import java.util.Locale

/**
 * Lightweight dot-matrix background texture inspired by Nothing OS.
 * When the user selects a custom wallpaper photo, renders the downscaled cached bitmap
 * behind a configurable dim scrim (0%–100%, ZERO live blur for smooth 4GB RAM performance).
 */
@Composable
fun NothingDotGridBackground(
    modifier: Modifier = Modifier,
    dotSpacing: Dp = 24.dp,
    dotRadius: Dp = 1.dp,
    dotColor: Color = VPlayerThemeExtras.colors.dotGrid,
    backgroundImagePath: String? = VPlayerThemeExtras.themeSpec.backgroundImagePath,
    dimPercent: Int = VPlayerThemeExtras.themeSpec.safeDimPercent,
    enableBackgroundPhoto: Boolean = true,
) {
    val backgroundColor = MaterialTheme.colorScheme.background
    val effectivePath = if (enableBackgroundPhoto) backgroundImagePath else null
    val backgroundBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = effectivePath) {
        value = ThemeBackgroundCache.load(effectivePath)
    }

    Box(modifier = modifier.background(backgroundColor)) {
        val bitmap = backgroundBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            val dimAlpha = (dimPercent.coerceIn(0, 100) / 100f)
            if (dimAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(backgroundColor.copy(alpha = dimAlpha)),
                )
            }
        }

        val resolvedDotColor = if (bitmap != null) {
            dotColor.copy(alpha = (dimPercent.coerceIn(0, 100) / 100f) * 0.55f)
        } else {
            dotColor
        }
        if (resolvedDotColor.alpha > 0.02f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val stepPx = dotSpacing.toPx()
                        val diameterPx = (dotRadius.toPx() * 2f).coerceAtLeast(1f)
                        val canvasWidth = size.width
                        val canvasHeight = size.height
                        val points = if (stepPx <= 0f) {
                            emptyList()
                        } else {
                            buildList {
                                var y = stepPx / 2f
                                while (y < canvasHeight) {
                                    var x = stepPx / 2f
                                    while (x < canvasWidth) {
                                        add(Offset(x, y))
                                        x += stepPx
                                    }
                                    y += stepPx
                                }
                            }
                        }
                        onDrawBehind {
                            if (points.isNotEmpty()) {
                                drawPoints(
                                    points = points,
                                    pointMode = PointMode.Points,
                                    color = resolvedDotColor,
                                    strokeWidth = diameterPx,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }
                    },
            )
        }
    }
}

/**
 * Minimalist circular status indicator dot used in Nothing OS headers and active rows.
 */
@Composable
fun NothingStatusDot(
    isActive: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val targetColor = if (isActive) {
        MaterialTheme.colorScheme.primary
    } else {
        VPlayerThemeExtras.colors.textMuted
    }
    val dotColorState = animateColorAsState(
        targetValue = targetColor,
        animationSpec = VPlayerMotion.stateColorSpec(animationsEnabled),
        label = "status_dot_color",
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .drawBehind {
                drawCircle(color = dotColorState.value)
            }
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            },
    )
}

/**
 * Flat OLED card with crisp 1.dp hairline border instead of expensive elevation shadows.
 */
@Composable
fun NothingSurfaceCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = MaterialTheme.colorScheme.outline,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        border = BorderStroke(width = 1.dp, color = borderColor),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(content = content)
    }
}

/**
 * Reusable audio track row strictly enforcing RTL direction for both Arabic and English titles.
 * Displays artist name right next to the formatted duration directly underneath the track title.
 */
@Composable
fun NothingTrackRow(
    title: String,
    artist: String,
    durationMs: Long,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    testTag: String = "track_row",
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) {
            leadingContent()
            Spacer(modifier = Modifier.width(12.dp))
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isPlaying) {
                    NothingStatusDot(
                        isActive = true,
                        contentDescription = null,
                        size = 6.dp,
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        textDirection = TextDirection.ContentOrRtl,
                    ),
                    color = if (isPlaying) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Artist name immediately beside duration directly beneath the track title
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = artist,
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
                    text = formatDurationMs(durationMs),
                    style = VPlayerThemeExtras.textStyles.duration,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }

        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailingContent()
        }
    }
}

/**
 * Formats millisecond durations into mm:ss (or hh:mm:ss for long audio files).
 */
fun formatDurationMs(durationMs: Long): String {
    if (durationMs <= 0L) return "00:00"
    val totalSeconds = durationMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

/**
 * Formats cumulative play time strictly as HH:MM:SS with Latin digits for tabular alignment.
 */
fun formatPlayTimeMs(durationMs: Long): String {
    if (durationMs <= 0L) return "00:00:00"
    val totalSeconds = durationMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
}

@Preview(name = "NothingTrackRow - RTL", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun NothingTrackRowRtlPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl) {
        NothingSurfaceCard(modifier = Modifier.padding(16.dp)) {
            NothingTrackRow(
                title = "Midnight Echo",
                artist = "فنان تجريبي",
                durationMs = 225_000L,
                isPlaying = true,
                onClick = {},
            )
            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
            NothingTrackRow(
                title = "أغنية المساء",
                artist = "Artist Name",
                durationMs = 198_000L,
                isPlaying = false,
                onClick = {},
            )
        }
    }
}

@Preview(name = "NothingTrackRow - LTR", showBackground = true, backgroundColor = 0xFF000000)
@Composable
private fun NothingTrackRowLtrPreview() {
    VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Ltr) {
        NothingSurfaceCard(modifier = Modifier.padding(16.dp)) {
            NothingTrackRow(
                title = "Midnight Echo",
                artist = "Sample Artist",
                durationMs = 225_000L,
                isPlaying = true,
                onClick = {},
            )
            DottedDivider(modifier = Modifier.padding(horizontal = 16.dp))
            NothingTrackRow(
                title = "Ambient Pulse",
                artist = "Studio Live",
                durationMs = 198_000L,
                isPlaying = false,
                onClick = {},
            )
        }
    }
}
