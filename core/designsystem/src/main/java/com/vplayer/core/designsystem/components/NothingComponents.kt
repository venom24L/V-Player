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
import android.graphics.Bitmap
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.ThemeBackgroundCache
import com.vplayer.core.designsystem.theme.VPlayerColors
import com.vplayer.core.designsystem.theme.VPlayerMotion
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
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
    dotSpacing: Dp = 20.dp,
    dotRadius: Dp = 1.25.dp,
    dotColor: Color = VPlayerThemeExtras.colors.dotGrid,
    backgroundImagePath: String? = VPlayerThemeExtras.themeSpec.backgroundImagePath,
    dimPercent: Int = VPlayerThemeExtras.themeSpec.safeDimPercent,
    enableBackgroundPhoto: Boolean = true,
    ornamentStyle: VPlayerOrnamentStyle = VPlayerThemeExtras.ornamentStyle,
) {
    val backgroundColor = MaterialTheme.colorScheme.background
    val effectivePath = if (enableBackgroundPhoto) backgroundImagePath else null
    val backgroundBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = effectivePath) {
        value = ThemeBackgroundCache.load(effectivePath)
    }

    val isVelvet = ornamentStyle == VPlayerOrnamentStyle.HEARTS
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val isDarkBg = backgroundColor.luminance() < 0.35f

    Box(modifier = modifier.background(backgroundColor)) {
        if (isVelvet) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithCache {
                        val topColor = if (isDarkBg) {
                            lerp(backgroundColor, primaryColor, 0.18f)
                        } else {
                            lerp(backgroundColor, primaryColor, 0.10f)
                        }
                        val midColor = if (isDarkBg) {
                            lerp(backgroundColor, secondaryColor, 0.08f)
                        } else {
                            lerp(backgroundColor, secondaryColor, 0.04f)
                        }
                        val bottomColor = if (isDarkBg) {
                            lerp(backgroundColor, Color.Black, 0.25f)
                        } else {
                            backgroundColor
                        }
                        val verticalBrush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to topColor,
                                0.45f to midColor,
                                1.0f to bottomColor,
                            ),
                        )
                        val glowBrush = Brush.radialGradient(
                            colors = listOf(
                                primaryColor.copy(alpha = if (isDarkBg) 0.16f else 0.10f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.5f, size.height * 0.16f),
                            radius = size.maxDimension * 0.55f,
                        )
                        onDrawBehind {
                            drawRect(brush = verticalBrush)
                            drawRect(brush = glowBrush)
                        }
                    },
            )
        }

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

        // Strict heart rule: NEVER draw a grid of hearts in VelvetDusk.
        // Only draw the signature dot-matrix grid for NothingDot (DOTS).
        if (!isVelvet) {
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
                            val widthPx = size.width.roundToInt()
                            val heightPx = size.height.roundToInt()
                            val stepPx = dotSpacing.toPx()
                            val dotRadiusPx = dotRadius.toPx().coerceAtLeast(0.5f)
                            val cachedGrid = if (widthPx > 0 && heightPx > 0 && stepPx > 0f) {
                                DotGridBitmapCache.getOrCreate(
                                    widthPx = widthPx,
                                    heightPx = heightPx,
                                    stepPx = stepPx,
                                    dotRadiusPx = dotRadiusPx,
                                    dotArgb = resolvedDotColor.toArgb(),
                                    ornamentStyle = VPlayerOrnamentStyle.DOTS,
                                )
                            } else {
                                null
                            }
                            val dstSize = IntSize(widthPx.coerceAtLeast(0), heightPx.coerceAtLeast(0))
                            onDrawBehind {
                                if (cachedGrid != null && dstSize.width > 0 && dstSize.height > 0) {
                                    drawImage(image = cachedGrid, dstSize = dstSize)
                                }
                            }
                        },
                )
            }
        }
    }
}

private data class DotGridKey(
    val widthPx: Int,
    val heightPx: Int,
    val stepTenths: Int,
    val radiusTenths: Int,
    val dotArgb: Int,
    val ornamentStyle: VPlayerOrnamentStyle,
)

private object DotGridBitmapCache {
    private val cache = LruCache<DotGridKey, ImageBitmap>(4)

    fun getOrCreate(
        widthPx: Int,
        heightPx: Int,
        stepPx: Float,
        dotRadiusPx: Float,
        dotArgb: Int,
        ornamentStyle: VPlayerOrnamentStyle,
    ): ImageBitmap {
        val key = DotGridKey(
            widthPx = widthPx,
            heightPx = heightPx,
            stepTenths = (stepPx * 10f).roundToInt(),
            radiusTenths = (dotRadiusPx * 10f).roundToInt(),
            dotArgb = dotArgb,
            ornamentStyle = ornamentStyle,
        )
        synchronized(cache) {
            cache.get(key)?.let { return it }
            val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = dotArgb
            }
            if (ornamentStyle == VPlayerOrnamentStyle.HEARTS) {
                val heartPath = buildAndroidNormalizedHeartPath()
                val heartDiameter = dotRadiusPx * 2f
                var row = 0
                var y = stepPx / 2f
                while (y < heightPx + heartDiameter) {
                    val xOffset = if (row % 2 == 1) stepPx / 2f else 0f
                    var x = stepPx / 2f + xOffset
                    while (x < widthPx + heartDiameter) {
                        canvas.save()
                        canvas.translate(x, y)
                        canvas.scale(heartDiameter, heartDiameter)
                        canvas.drawPath(heartPath, paint)
                        canvas.restore()
                        x += stepPx
                    }
                    y += stepPx
                    row++
                }
            } else {
                var y = stepPx / 2f
                while (y < heightPx) {
                    var x = stepPx / 2f
                    while (x < widthPx) {
                        canvas.drawCircle(x, y, dotRadiusPx, paint)
                        x += stepPx
                    }
                    y += stepPx
                }
            }
            val imageBitmap = bitmap.asImageBitmap()
            cache.put(key, imageBitmap)
            return imageBitmap
        }
    }
}

/**
 * Minimalist status indicator used in headers and active rows.
 * Renders a crisp dot in [VPlayerOrnamentStyle.DOTS] and a delicate heart in [VPlayerOrnamentStyle.HEARTS].
 */
@Composable
fun NothingStatusDot(
    isActive: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp,
    ornamentStyle: VPlayerOrnamentStyle = VPlayerThemeExtras.ornamentStyle,
    pulseWhenActive: Boolean = false,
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
    if (ornamentStyle == VPlayerOrnamentStyle.HEARTS) {
        val pillWidth = (size * 1.6f).coerceAtLeast(10.dp)
        val pillHeight = (size * 0.55f).coerceAtLeast(4.dp)
        Box(
            modifier = modifier
                .size(width = pillWidth, height = pillHeight)
                .clip(CircleShape)
                .drawBehind {
                    drawRoundRect(
                        color = dotColorState.value,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                            this.size.height / 2f,
                            this.size.height / 2f,
                        ),
                    )
                }
                .semantics {
                    if (contentDescription != null) {
                        this.contentDescription = contentDescription
                    }
                },
        )
    } else {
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
