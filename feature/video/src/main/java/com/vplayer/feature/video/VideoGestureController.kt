package com.vplayer.feature.video

import kotlin.math.abs

/**
 * Exclusive gesture mode locked once on the first movement exceeding [touchSlopPx].
 * Never activates horizontal and vertical gestures simultaneously within the same touch sequence.
 */
enum class VideoGestureAxis {
    NONE,
    HORIZONTAL_SEEK,
    VERTICAL_VOLUME,
    VERTICAL_BRIGHTNESS,
}

/**
 * Pure Kotlin state machine enforcing strict single-axis gesture locking for [VideoPlayerScreen]:
 * - First movement >= [touchSlopPx] locks the axis for the entire drag gesture.
 * - Horizontal lock -> seek forward/backward.
 * - Vertical lock on right half -> system media volume.
 * - Vertical lock on left half -> window brightness.
 */
class VideoGestureController(
    private val touchSlopPx: Float = 18f,
    private val fullWidthSeekRangeMs: Long = 90_000L,
) {
    var lockedAxis: VideoGestureAxis = VideoGestureAxis.NONE
        private set

    private var startX: Float = 0f
    private var accumulatedX: Float = 0f
    private var accumulatedY: Float = 0f
    private var containerWidthPx: Float = 1f
    private var containerHeightPx: Float = 1f

    fun beginDrag(
        initialX: Float,
        widthPx: Float,
        heightPx: Float,
    ) {
        lockedAxis = VideoGestureAxis.NONE
        startX = initialX
        accumulatedX = 0f
        accumulatedY = 0f
        containerWidthPx = widthPx.coerceAtLeast(1f)
        containerHeightPx = heightPx.coerceAtLeast(1f)
    }

    /**
     * Feeds incremental drag deltas and returns the locked [VideoGestureAxis].
     * Once locked away from [VideoGestureAxis.NONE], the axis NEVER changes until [endDrag].
     */
    fun onDragDelta(deltaX: Float, deltaY: Float): VideoGestureAxis {
        accumulatedX += deltaX
        accumulatedY += deltaY

        if (lockedAxis == VideoGestureAxis.NONE) {
            val absX = abs(accumulatedX)
            val absY = abs(accumulatedY)
            if (absX >= touchSlopPx || absY >= touchSlopPx) {
                lockedAxis = if (absX >= absY) {
                    VideoGestureAxis.HORIZONTAL_SEEK
                } else if (startX >= containerWidthPx / 2f) {
                    VideoGestureAxis.VERTICAL_VOLUME
                } else {
                    VideoGestureAxis.VERTICAL_BRIGHTNESS
                }
            }
        }
        return lockedAxis
    }

    fun endDrag() {
        lockedAxis = VideoGestureAxis.NONE
        accumulatedX = 0f
        accumulatedY = 0f
    }

    /**
     * Computes clamped seek target position from total horizontal drag.
     */
    fun computeSeekTargetMs(
        startPositionMs: Long,
        durationMs: Long,
    ): Long {
        if (durationMs <= 0L) return startPositionMs.coerceAtLeast(0L)
        val fraction = (accumulatedX / containerWidthPx).coerceIn(-1f, 1f)
        val deltaMs = (fraction * fullWidthSeekRangeMs).toLong()
        return (startPositionMs + deltaMs).coerceIn(0L, durationMs)
    }

    /**
     * Computes updated normalized level (`minLevel..1f`) for vertical drag (dragging up increases level).
     */
    fun computeVerticalLevel(
        startLevel: Float,
        minLevel: Float = 0f,
    ): Float {
        val fraction = (-accumulatedY / (containerHeightPx * 0.75f))
        return (startLevel + fraction).coerceIn(minLevel, 1f)
    }
}
