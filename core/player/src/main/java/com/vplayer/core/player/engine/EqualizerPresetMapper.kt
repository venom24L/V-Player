package com.vplayer.core.player.engine

import com.vplayer.core.player.model.EqualizerPreset
import com.vplayer.core.player.model.SUPPORTED_PLAYBACK_SPEEDS
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure, hardware-agnostic preset distributor that maps normalized frequency curves
 * onto ANY device's reported `numberOfBands` and `bandLevelRange`.
 */
object EqualizerPresetMapper {

    // Normalized anchor points in [-1.0..+1.0] across low -> high frequency spectrum (5 reference anchors).
    private val presetCurves: Map<EqualizerPreset, FloatArray> = mapOf(
        EqualizerPreset.FLAT to floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
        EqualizerPreset.BASS_BOOST to floatArrayOf(0.85f, 0.55f, 0.05f, 0.0f, 0.0f),
        EqualizerPreset.ROCK to floatArrayOf(0.55f, 0.25f, -0.20f, 0.30f, 0.60f),
        EqualizerPreset.POP to floatArrayOf(-0.15f, 0.35f, 0.55f, 0.30f, -0.10f),
        EqualizerPreset.VOCAL to floatArrayOf(-0.30f, 0.10f, 0.65f, 0.50f, -0.15f),
        EqualizerPreset.NIGHT to floatArrayOf(0.30f, 0.15f, -0.10f, -0.35f, -0.55f),
    )

    /**
     * Distributes [preset] evenly across [bandCount] hardware bands, clamped within [minLevelMb]..[maxLevelMb].
     */
    fun computeBandLevels(
        preset: EqualizerPreset,
        bandCount: Int,
        minLevelMb: Short,
        maxLevelMb: Short,
    ): List<Short> {
        if (bandCount <= 0) return emptyList()
        if (preset == EqualizerPreset.FLAT) {
            val zeroClamped = 0.coerceIn(minLevelMb.toInt(), maxLevelMb.toInt()).toShort()
            return List(bandCount) { zeroClamped }
        }

        val curve = presetCurves[preset] ?: return List(bandCount) {
            0.coerceIn(minLevelMb.toInt(), maxLevelMb.toInt()).toShort()
        }

        return List(bandCount) { index ->
            val normalizedPos = if (bandCount == 1) 0.5f else index.toFloat() / (bandCount - 1).toFloat()
            val sample = interpolateCurve(curve, normalizedPos)
            val scaledMb = if (sample >= 0f) {
                (sample * maxLevelMb.toFloat()).roundToInt()
            } else {
                (abs(sample) * minLevelMb.toFloat()).roundToInt()
            }
            scaledMb.coerceIn(minLevelMb.toInt(), maxLevelMb.toInt()).toShort()
        }
    }

    private fun interpolateCurve(curve: FloatArray, normalizedPos: Float): Float {
        if (curve.isEmpty()) return 0f
        if (curve.size == 1) return curve[0]

        val clampedPos = normalizedPos.coerceIn(0f, 1f)
        val scaledIndex = clampedPos * (curve.size - 1)
        val lowIndex = scaledIndex.toInt().coerceIn(0, curve.lastIndex)
        val highIndex = (lowIndex + 1).coerceAtMost(curve.lastIndex)
        val fraction = scaledIndex - lowIndex
        return curve[lowIndex] + (curve[highIndex] - curve[lowIndex]) * fraction
    }
}

/**
 * Pure playback speed and sleep-timer volume fade math utilities.
 */
object PlaybackTuningMath {
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2.0f
    const val DEFAULT_PITCH = 1.0f
    const val FADE_OUT_DURATION_MS = 10_000L

    fun normalizePlaybackSpeed(requested: Float): Float {
        if (requested.isNaN() || requested.isInfinite()) return 1.0f
        return SUPPORTED_PLAYBACK_SPEEDS.minByOrNull { abs(it - requested) } ?: 1.0f
    }

    /**
     * Returns linear fade-out volume multiplier in [0f..1f] during the final 10 seconds.
     */
    fun computeFadeVolume(remainingMs: Long): Float = when {
        remainingMs <= 0L -> 0f
        remainingMs >= FADE_OUT_DURATION_MS -> 1f
        else -> (remainingMs.toFloat() / FADE_OUT_DURATION_MS.toFloat()).coerceIn(0f, 1f)
    }
}
