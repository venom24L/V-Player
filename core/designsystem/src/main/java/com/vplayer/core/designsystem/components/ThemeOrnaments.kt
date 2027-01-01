package com.vplayer.core.designsystem.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Shape
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vplayer.core.designsystem.theme.LocalAnimationsEnabled
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerThemeExtras

/**
 * Symmetrical heart [Shape] scaled to fit the target composable bounds, keeping balanced margins
 * so heart-shaped album covers look smooth and unclipped on every screen size.
 */
val HeartShape: Shape = GenericShape { size, _ ->
    val heart = buildNormalizedHeartPath()
    val matrix = Matrix().apply {
        translate(size.width / 2f, size.height / 2f + size.height * 0.02f)
        scale(size.width * 0.98f, size.height * 0.98f)
    }
    heart.transform(matrix)
    addPath(heart)
}

/**
 * Builds a single smooth, symmetrical heart [Path] normalized to the unit square `[-0.5..0.5]`
 * centered around `(0, 0)` so callers can reuse and transform it without re-allocating curves.
 */
fun buildNormalizedHeartPath(): Path = Path().apply {
    moveTo(0f, 0.44f)
    cubicTo(-0.04f, 0.41f, -0.50f, 0.14f, -0.50f, -0.17f)
    cubicTo(-0.50f, -0.37f, -0.34f, -0.48f, -0.18f, -0.48f)
    cubicTo(-0.08f, -0.48f, -0.02f, -0.42f, 0f, -0.34f)
    cubicTo(0.02f, -0.42f, 0.08f, -0.48f, 0.18f, -0.48f)
    cubicTo(0.34f, -0.48f, 0.50f, -0.37f, 0.50f, -0.17f)
    cubicTo(0.50f, 0.14f, 0.04f, 0.41f, 0f, 0.44f)
    close()
}

/**
 * Builds an equivalent Android framework [android.graphics.Path] normalized to `[-0.5..0.5]`
 * for cached tile bitmap rendering in [DotGridBitmapCache].
 */
internal fun buildAndroidNormalizedHeartPath(): android.graphics.Path = android.graphics.Path().apply {
    moveTo(0f, 0.44f)
    cubicTo(-0.04f, 0.41f, -0.50f, 0.14f, -0.50f, -0.17f)
    cubicTo(-0.50f, -0.37f, -0.34f, -0.48f, -0.18f, -0.48f)
    cubicTo(-0.08f, -0.48f, -0.02f, -0.42f, 0f, -0.34f)
    cubicTo(0.02f, -0.42f, 0.08f, -0.48f, 0.18f, -0.48f)
    cubicTo(0.34f, -0.48f, 0.50f, -0.37f, 0.50f, -0.17f)
    cubicTo(0.50f, 0.14f, 0.04f, 0.41f, 0f, 0.44f)
    close()
}

/**
 * Draws a single ornament glyph (circle dot for [VPlayerOrnamentStyle.DOTS] or delicate heart
 * for [VPlayerOrnamentStyle.HEARTS]) centered at [center] using a pre-allocated [heartPath].
 */
fun DrawScope.drawThemeOrnament(
    style: VPlayerOrnamentStyle,
    color: Color,
    center: Offset,
    diameterPx: Float,
    heartPath: Path,
    outlined: Boolean = false,
    strokeWidthPx: Float = 1.dp.toPx(),
) {
    if (diameterPx <= 0f) return
    when (style) {
        VPlayerOrnamentStyle.DOTS -> {
            if (outlined) {
                drawCircle(
                    color = color,
                    radius = (diameterPx / 2f - strokeWidthPx / 2f).coerceAtLeast(0.5f),
                    center = center,
                    style = Stroke(width = strokeWidthPx),
                )
            } else {
                drawCircle(
                    color = color,
                    radius = diameterPx / 2f,
                    center = center,
                )
            }
        }

        VPlayerOrnamentStyle.HEARTS -> {
            withTransform({
                translate(left = center.x, top = center.y)
                scale(scaleX = diameterPx, scaleY = diameterPx, pivot = Offset.Zero)
            }) {
                if (outlined) {
                    drawPath(
                        path = heartPath,
                        color = color,
                        style = Stroke(width = (strokeWidthPx / diameterPx).coerceAtLeast(0.05f)),
                    )
                } else {
                    drawPath(
                        path = heartPath,
                        color = color,
                        style = Fill,
                    )
                }
            }
        }
    }
}

/**
 * Lifecycle-aware calm heartbeat scale animation.
 * Automatically stops and stays at `1f` when:
 * - [active] is false (paused or inactive),
 * - system animations are disabled via [LocalAnimationsEnabled], or
 * - the hosting screen lifecycle is not at least [Lifecycle.State.RESUMED].
 *
 * Read the returned [State.value] strictly inside `graphicsLayer {}` or `drawBehind {}`
 * to avoid per-frame recomposition.
 */
@Composable
fun rememberCalmHeartPulseScale(
    active: Boolean,
    peakScale: Float = 1.12f,
    cycleDurationMs: Int = 1400,
): State<Float> {
    val animationsEnabled = LocalAnimationsEnabled.current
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

    val staticScale = rememberUpdatedState(1f)
    if (!active || !animationsEnabled || !isResumed) {
        return staticScale
    }

    val infiniteTransition = rememberInfiniteTransition(label = "calm_heart_pulse")
    return infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = keyframes {
                durationMillis = cycleDurationMs
                1.00f at 0 using LinearEasing
                peakScale at (cycleDurationMs * 0.16f).toInt()
                1.03f at (cycleDurationMs * 0.30f).toInt()
                (1f + (peakScale - 1f) * 0.65f) at (cycleDurationMs * 0.42f).toInt()
                1.00f at (cycleDurationMs * 0.62f).toInt()
                1.00f at cycleDurationMs
            },
            repeatMode = RepeatMode.Restart,
        ),
        label = "heart_pulse_scale",
    )
}

/**
 * Reusable single-glyph theme ornament composable (dot in NothingDot, heart in VelvetDusk).
 * Caches its heart [Path] once via [drawWithCache] and supports a subtle lifecycle-aware pulse.
 */
@Composable
fun ThemeOrnamentGlyph(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp,
    style: VPlayerOrnamentStyle = VPlayerThemeExtras.ornamentStyle,
    pulseWhenActive: Boolean = false,
    contentDescription: String? = null,
) {
    val shouldPulse = pulseWhenActive && style == VPlayerOrnamentStyle.HEARTS
    val pulseScale = rememberCalmHeartPulseScale(active = shouldPulse, peakScale = 1.15f)
    val effectiveSize = if (style == VPlayerOrnamentStyle.HEARTS) size * 1.25f else size

    Box(
        modifier = modifier
            .size(effectiveSize)
            .graphicsLayer {
                if (shouldPulse) {
                    val s = pulseScale.value
                    scaleX = s
                    scaleY = s
                }
            }
            .drawWithCache {
                val heartPath = buildNormalizedHeartPath()
                onDrawBehind {
                    drawThemeOrnament(
                        style = style,
                        color = color,
                        center = Offset(this.size.width / 2f, this.size.height / 2f),
                        diameterPx = this.size.minDimension,
                        heartPath = heartPath,
                    )
                }
            }
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            },
    )
}
