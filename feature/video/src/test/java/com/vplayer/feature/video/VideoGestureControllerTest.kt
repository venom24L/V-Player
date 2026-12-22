package com.vplayer.feature.video

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoGestureControllerTest {

    @Test
    fun onDragDelta_locksHorizontalAndIgnoresSubsequentVerticalDrift() {
        val controller = VideoGestureController(touchSlopPx = 10f)
        controller.beginDrag(initialX = 100f, widthPx = 1000f, heightPx = 500f)

        val locked = controller.onDragDelta(deltaX = 20f, deltaY = 2f)
        assertEquals(VideoGestureAxis.HORIZONTAL_SEEK, locked)

        // Large vertical movement later must NOT switch the locked axis.
        val stillLocked = controller.onDragDelta(deltaX = 0f, deltaY = 300f)
        assertEquals(VideoGestureAxis.HORIZONTAL_SEEK, stillLocked)
    }

    @Test
    fun onDragDelta_locksVolumeOnRightHalfAndBrightnessOnLeftHalf() {
        val controller = VideoGestureController(touchSlopPx = 10f)

        // Right half -> volume
        controller.beginDrag(initialX = 750f, widthPx = 1000f, heightPx = 500f)
        assertEquals(
            VideoGestureAxis.VERTICAL_VOLUME,
            controller.onDragDelta(deltaX = 2f, deltaY = -25f),
        )
        // Horizontal drift later must NOT switch axis.
        assertEquals(
            VideoGestureAxis.VERTICAL_VOLUME,
            controller.onDragDelta(deltaX = 400f, deltaY = 0f),
        )
        controller.endDrag()

        // Left half -> brightness
        controller.beginDrag(initialX = 250f, widthPx = 1000f, heightPx = 500f)
        assertEquals(
            VideoGestureAxis.VERTICAL_BRIGHTNESS,
            controller.onDragDelta(deltaX = 1f, deltaY = 30f),
        )
    }

    @Test
    fun computeSeekTargetMs_clampsInsideDurationBounds() {
        val controller = VideoGestureController(touchSlopPx = 10f, fullWidthSeekRangeMs = 90_000L)
        controller.beginDrag(initialX = 500f, widthPx = 1000f, heightPx = 500f)
        controller.onDragDelta(deltaX = 500f, deltaY = 0f)

        assertEquals(145_000L, controller.computeSeekTargetMs(startPositionMs = 100_000L, durationMs = 300_000L))
        assertEquals(120_000L, controller.computeSeekTargetMs(startPositionMs = 100_000L, durationMs = 120_000L))

        controller.endDrag()
        controller.beginDrag(initialX = 500f, widthPx = 1000f, heightPx = 500f)
        controller.onDragDelta(deltaX = -1000f, deltaY = 0f)
        assertEquals(0L, controller.computeSeekTargetMs(startPositionMs = 10_000L, durationMs = 300_000L))
    }

    @Test
    fun computeVerticalLevel_increasesWhenDraggingUpAndClamps() {
        val controller = VideoGestureController(touchSlopPx = 10f)
        controller.beginDrag(initialX = 800f, widthPx = 1000f, heightPx = 400f)
        controller.onDragDelta(deltaX = 0f, deltaY = -150f) // up by half of 0.75 * 400

        assertEquals(1f, controller.computeVerticalLevel(startLevel = 0.6f, minLevel = 0.05f), 0.01f)
    }
}
