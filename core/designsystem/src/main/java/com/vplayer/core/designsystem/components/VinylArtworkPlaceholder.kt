package com.vplayer.core.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight Nothing-style vinyl record default album artwork rendered in a single cached draw pass.
 * Adapts to both small thumbnails (40–52.dp) and the large Now Playing square frame.
 */
@Composable
fun VinylArtworkPlaceholder(
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    discColor: Color = Color(0xFF111113),
    backdropColor: Color = MaterialTheme.colorScheme.surface,
    grooveColor: Color = Color(0xFF2B2B30),
    dotColor: Color = Color(0xFF6B6B73),
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val minDim = minOf(w, h)
                val center = Offset(w / 2f, h / 2f)
                val outerRadius = minDim * 0.44f
                val labelRadius = outerRadius * 0.36f
                val spindleRadius = (labelRadius * 0.24f).coerceAtLeast(1.8f)
                val isCompact = minDim < 140f

                val rimStroke = Stroke(width = (minDim * 0.012f).coerceAtLeast(1f))
                val grooveStroke = Stroke(width = (minDim * 0.007f).coerceAtLeast(0.8f))

                val grooveRadii = if (isCompact) {
                    floatArrayOf(outerRadius * 0.80f, outerRadius * 0.62f)
                } else {
                    floatArrayOf(
                        outerRadius * 0.90f,
                        outerRadius * 0.80f,
                        outerRadius * 0.70f,
                        outerRadius * 0.60f,
                        outerRadius * 0.50f,
                    )
                }

                // Nothing-style dot ring around the record perimeter
                val dotCount = if (isCompact) 12 else 28
                val dotRadiusRing = outerRadius * 0.72f
                val dotStrokeWidth = (minDim * (if (isCompact) 0.022f else 0.013f)).coerceAtLeast(1.6f)
                val ringDots = ArrayList<Offset>(dotCount)
                for (i in 0 until dotCount) {
                    val angle = (2.0 * PI * i) / dotCount
                    ringDots.add(
                        Offset(
                            x = center.x + (dotRadiusRing * cos(angle)).toFloat(),
                            y = center.y + (dotRadiusRing * sin(angle)).toFloat(),
                        ),
                    )
                }

                // Subtle Nothing corner dots on larger artwork frames
                val cornerDots = if (!isCompact) {
                    val pad = minDim * 0.09f
                    listOf(
                        Offset(pad, pad),
                        Offset(w - pad, pad),
                        Offset(pad, h - pad),
                        Offset(w - pad, h - pad),
                    )
                } else {
                    emptyList()
                }
                val accentDotPos = Offset(
                    x = center.x + labelRadius * 0.56f,
                    y = center.y - labelRadius * 0.42f,
                )
                val labelRingStroke = Stroke(width = (minDim * 0.01f).coerceAtLeast(1f))
                val cornerDotWidth = (minDim * 0.016f).coerceAtLeast(2.5f)
                val sheenStart = Offset(
                    x = center.x - outerRadius * 0.68f,
                    y = center.y - outerRadius * 0.68f,
                )
                val sheenEnd = Offset(
                    x = center.x + outerRadius * 0.2f,
                    y = center.y + outerRadius * 0.2f,
                )

                onDrawBehind {
                    drawRect(color = backdropColor)

                    // Subtle diagonal corner dots (Nothing signature)
                    if (cornerDots.isNotEmpty()) {
                        drawPoints(
                            points = cornerDots,
                            pointMode = PointMode.Points,
                            color = dotColor.copy(alpha = 0.45f),
                            strokeWidth = cornerDotWidth,
                            cap = StrokeCap.Round,
                        )
                    }

                    // Main vinyl disc body
                    drawCircle(
                        color = discColor,
                        radius = outerRadius,
                        center = center,
                    )

                    // Crisp outer rim
                    drawCircle(
                        color = grooveColor.copy(alpha = 0.9f),
                        radius = outerRadius,
                        center = center,
                        style = rimStroke,
                    )

                    // Concentric record grooves
                    for (r in grooveRadii) {
                        drawCircle(
                            color = grooveColor.copy(alpha = 0.72f),
                            radius = r,
                            center = center,
                            style = grooveStroke,
                        )
                    }

                    // Soft matte light reflection arc line across top-left
                    if (!isCompact) {
                        drawLine(
                            color = Color.White.copy(alpha = 0.06f),
                            start = sheenStart,
                            end = sheenEnd,
                            strokeWidth = minDim * 0.045f,
                            cap = StrokeCap.Round,
                        )
                    }

                    // Nothing dot matrix ring around grooves
                    drawPoints(
                        points = ringDots,
                        pointMode = PointMode.Points,
                        color = dotColor.copy(alpha = 0.55f),
                        strokeWidth = dotStrokeWidth,
                        cap = StrokeCap.Round,
                    )

                    // Theme accent center vinyl label
                    drawCircle(
                        color = accentColor,
                        radius = labelRadius,
                        center = center,
                    )

                    // Subtle inner label ring
                    drawCircle(
                        color = Color.White.copy(alpha = 0.22f),
                        radius = labelRadius * 0.78f,
                        center = center,
                        style = labelRingStroke,
                    )

                    // Signature crisp white micro dot on label
                    if (!isCompact) {
                        drawCircle(
                            color = Color.White.copy(alpha = 0.9f),
                            radius = (labelRadius * 0.10f).coerceAtLeast(2f),
                            center = accentDotPos,
                        )
                    }

                    // Center spindle hole
                    drawCircle(
                        color = discColor,
                        radius = spindleRadius,
                        center = center,
                    )
                    drawCircle(
                        color = backdropColor.copy(alpha = 0.75f),
                        radius = spindleRadius * 0.62f,
                        center = center,
                    )
                }
            },
    )
}
