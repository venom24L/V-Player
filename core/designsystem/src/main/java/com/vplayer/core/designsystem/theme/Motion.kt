package com.vplayer.core.designsystem.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset

/**
 * Single source of truth for all V-Player durations, easings, and GPU-only motion specs.
 * Strict performance contract:
 * - Only animate `scale`, `alpha`, and `translation` (never layout size or padding).
 * - Read animated values strictly inside `graphicsLayer {}` or `drawBehind {}`.
 * - Respect system `Settings.Global.ANIMATOR_DURATION_SCALE == 0` globally via [LocalAnimationsEnabled].
 */
object VPlayerMotion {
    const val PRESS_DURATION_MS: Int = 150
    const val STATE_DURATION_MS: Int = 200
    const val SCREEN_DURATION_MS: Int = 250
    const val WAVE_CYCLE_MS: Int = 900

    const val BUTTON_PRESSED_SCALE: Float = 0.94f
    const val SCREEN_SLIDE_OFFSET_FRACTION: Float = 0.14f

    val PressEasing: Easing = FastOutSlowInEasing
    val StandardEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ExitEasing: Easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    fun pressScaleSpec(enabled: Boolean): FiniteAnimationSpec<Float> =
        if (enabled) tween(durationMillis = PRESS_DURATION_MS, easing = PressEasing) else snap()

    fun stateFloatSpec(enabled: Boolean): FiniteAnimationSpec<Float> =
        if (enabled) tween(durationMillis = STATE_DURATION_MS, easing = StandardEasing) else snap()

    fun stateIntOffsetSpec(enabled: Boolean): FiniteAnimationSpec<IntOffset> =
        if (enabled) tween(durationMillis = STATE_DURATION_MS, easing = StandardEasing) else snap()

    fun stateColorSpec(enabled: Boolean): FiniteAnimationSpec<Color> =
        if (enabled) tween(durationMillis = STATE_DURATION_MS, easing = StandardEasing) else snap()

    fun screenEnterFloatSpec(enabled: Boolean): FiniteAnimationSpec<Float> =
        if (enabled) tween(durationMillis = SCREEN_DURATION_MS, easing = StandardEasing) else snap()

    fun screenEnterOffsetSpec(enabled: Boolean): FiniteAnimationSpec<IntOffset> =
        if (enabled) tween(durationMillis = SCREEN_DURATION_MS, easing = StandardEasing) else snap()

    fun screenExitFloatSpec(enabled: Boolean): FiniteAnimationSpec<Float> =
        if (enabled) tween(durationMillis = SCREEN_DURATION_MS, easing = ExitEasing) else snap()

    fun screenExitOffsetSpec(enabled: Boolean): FiniteAnimationSpec<IntOffset> =
        if (enabled) tween(durationMillis = SCREEN_DURATION_MS, easing = ExitEasing) else snap()

    fun areSystemAnimationsEnabled(context: Context): Boolean {
        val scale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        return scale > 0f
    }
}

/**
 * CompositionLocal reflecting whether `Settings.Global.ANIMATOR_DURATION_SCALE > 0`.
 * Observed once at the root in [VPlayerTheme] so all components stay lightweight.
 */
val LocalAnimationsEnabled = staticCompositionLocalOf { true }

/**
 * Observes `Settings.Global.ANIMATOR_DURATION_SCALE` reactively so changing the
 * system setting takes effect immediately without recreating the Activity.
 */
@Composable
fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember(context) {
        mutableStateOf(VPlayerMotion.areSystemAnimationsEnabled(context))
    }

    DisposableEffect(context) {
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = VPlayerMotion.areSystemAnimationsEnabled(context)
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(uri, false, observer)
        }
        onDispose {
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }

    return enabled
}

/**
 * Scales an interactive control down to `0.94` while pressed using GPU-only `graphicsLayer`.
 * Animated `State<Float>` is read strictly inside the layer lambda (zero recomposition per frame).
 */
@Composable
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
): Modifier {
    val animationsEnabled = LocalAnimationsEnabled.current
    val isPressed by interactionSource.collectIsPressedAsState()
    val targetScale = if (enabled && isPressed && animationsEnabled) {
        VPlayerMotion.BUTTON_PRESSED_SCALE
    } else {
        1f
    }
    val scaleState = animateFloatAsState(
        targetValue = targetScale,
        animationSpec = VPlayerMotion.pressScaleSpec(animationsEnabled),
        label = "press_scale",
    )
    return this.graphicsLayer {
        val s = scaleState.value
        scaleX = s
        scaleY = s
    }
}
