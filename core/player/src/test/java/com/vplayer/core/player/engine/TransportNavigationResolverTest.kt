package com.vplayer.core.player.engine

import com.vplayer.core.player.model.RepeatModeState
import org.junit.Assert.assertEquals
import org.junit.Test

class TransportNavigationResolverTest {

    // Simulates ExoPlayer ShuffleOrder: [2, 0, 3, 1]
    private val shuffleOrder = listOf(2, 0, 3, 1)

    private fun nextInOrder(current: Int, shuffled: Boolean, size: Int = 4): Int? =
        if (!shuffled) {
            (current + 1).takeIf { it < size }
        } else {
            val pos = shuffleOrder.indexOf(current)
            shuffleOrder.getOrNull(pos + 1)
        }

    private fun prevInOrder(current: Int, shuffled: Boolean): Int? =
        if (!shuffled) {
            (current - 1).takeIf { it >= 0 }
        } else {
            val pos = shuffleOrder.indexOf(current)
            shuffleOrder.getOrNull(pos - 1)
        }

    private fun firstInOrder(shuffled: Boolean): Int = if (shuffled) shuffleOrder.first() else 0
    private fun lastInOrder(shuffled: Boolean, size: Int = 4): Int =
        if (shuffled) shuffleOrder.last() else size - 1

    @Test
    fun `next with shuffle enabled follows shuffled order and respects OFF ALL ONE`() {
        // Middle of shuffled order [2 -> 0 -> 3 -> 1]: all modes advance to shuffled next (0)
        RepeatModeState.entries.forEach { mode ->
            val action = TransportNavigationResolver.resolveSkipNext(
                currentIndex = 2,
                queueSize = 4,
                repeatMode = mode,
                nextIndexInOrder = nextInOrder(2, shuffled = true),
                firstIndexInOrder = firstInOrder(shuffled = true),
            )
            assertEquals(TransportNavigationAction.SeekToIndex(0), action)
        }

        // End of shuffled order (index 1): OFF and ONE stop, ALL wraps to shuffled first (2)
        assertEquals(
            TransportNavigationAction.None,
            TransportNavigationResolver.resolveSkipNext(
                currentIndex = 1,
                queueSize = 4,
                repeatMode = RepeatModeState.OFF,
                nextIndexInOrder = nextInOrder(1, shuffled = true),
                firstIndexInOrder = firstInOrder(shuffled = true),
            ),
        )
        assertEquals(
            TransportNavigationAction.None,
            TransportNavigationResolver.resolveSkipNext(
                currentIndex = 1,
                queueSize = 4,
                repeatMode = RepeatModeState.ONE,
                nextIndexInOrder = nextInOrder(1, shuffled = true),
                firstIndexInOrder = firstInOrder(shuffled = true),
            ),
        )
        assertEquals(
            TransportNavigationAction.SeekToIndex(2),
            TransportNavigationResolver.resolveSkipNext(
                currentIndex = 1,
                queueSize = 4,
                repeatMode = RepeatModeState.ALL,
                nextIndexInOrder = nextInOrder(1, shuffled = true),
                firstIndexInOrder = firstInOrder(shuffled = true),
            ),
        )
    }

    @Test
    fun `previous with shuffle enabled respects 3s restart rule and OFF ALL ONE boundaries`() {
        // Past 3 seconds: always restart current track regardless of mode or shuffle
        RepeatModeState.entries.forEach { mode ->
            assertEquals(
                TransportNavigationAction.RestartCurrent,
                TransportNavigationResolver.resolveSkipPrevious(
                    currentIndex = 3,
                    queueSize = 4,
                    positionMs = 4_000L,
                    repeatMode = mode,
                    previousIndexInOrder = prevInOrder(3, shuffled = true),
                    lastIndexInOrder = lastInOrder(shuffled = true),
                ),
            )
        }

        // Inside 3 seconds in middle of shuffled order (3 -> prev is 0)
        assertEquals(
            TransportNavigationAction.SeekToIndex(0),
            TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = 3,
                queueSize = 4,
                positionMs = 1_500L,
                repeatMode = RepeatModeState.OFF,
                previousIndexInOrder = prevInOrder(3, shuffled = true),
                lastIndexInOrder = lastInOrder(shuffled = true),
            ),
        )

        // Inside 3 seconds at start of shuffled order (index 2):
        // OFF / ONE restart current; ALL wraps to shuffled last (1)
        assertEquals(
            TransportNavigationAction.RestartCurrent,
            TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = 2,
                queueSize = 4,
                positionMs = 1_000L,
                repeatMode = RepeatModeState.OFF,
                previousIndexInOrder = prevInOrder(2, shuffled = true),
                lastIndexInOrder = lastInOrder(shuffled = true),
            ),
        )
        assertEquals(
            TransportNavigationAction.RestartCurrent,
            TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = 2,
                queueSize = 4,
                positionMs = 1_000L,
                repeatMode = RepeatModeState.ONE,
                previousIndexInOrder = prevInOrder(2, shuffled = true),
                lastIndexInOrder = lastInOrder(shuffled = true),
            ),
        )
        assertEquals(
            TransportNavigationAction.SeekToIndex(1),
            TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = 2,
                queueSize = 4,
                positionMs = 1_000L,
                repeatMode = RepeatModeState.ALL,
                previousIndexInOrder = prevInOrder(2, shuffled = true),
                lastIndexInOrder = lastInOrder(shuffled = true),
            ),
        )
    }

    @Test
    fun `linear order when shuffle is disabled preserves exact OFF ALL ONE behavior`() {
        // Last item -> ALL wraps to 0, OFF/ONE stop
        assertEquals(
            TransportNavigationAction.SeekToIndex(0),
            TransportNavigationResolver.resolveSkipNext(
                currentIndex = 3,
                queueSize = 4,
                repeatMode = RepeatModeState.ALL,
                nextIndexInOrder = nextInOrder(3, shuffled = false),
                firstIndexInOrder = firstInOrder(shuffled = false),
            ),
        )
        assertEquals(
            TransportNavigationAction.None,
            TransportNavigationResolver.resolveSkipNext(
                currentIndex = 3,
                queueSize = 4,
                repeatMode = RepeatModeState.OFF,
                nextIndexInOrder = nextInOrder(3, shuffled = false),
                firstIndexInOrder = firstInOrder(shuffled = false),
            ),
        )
        assertEquals(
            TransportNavigationAction.SeekToIndex(2),
            TransportNavigationResolver.resolveSkipNext(
                currentIndex = 1,
                queueSize = 4,
                repeatMode = RepeatModeState.ONE,
                nextIndexInOrder = nextInOrder(1, shuffled = false),
                firstIndexInOrder = firstInOrder(shuffled = false),
            ),
        )

        // First item <= 3s -> ALL wraps to 3, OFF/ONE restart
        assertEquals(
            TransportNavigationAction.SeekToIndex(3),
            TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = 0,
                queueSize = 4,
                positionMs = 500L,
                repeatMode = RepeatModeState.ALL,
                previousIndexInOrder = prevInOrder(0, shuffled = false),
                lastIndexInOrder = lastInOrder(shuffled = false),
            ),
        )
        assertEquals(
            TransportNavigationAction.RestartCurrent,
            TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = 0,
                queueSize = 4,
                positionMs = 500L,
                repeatMode = RepeatModeState.OFF,
                previousIndexInOrder = prevInOrder(0, shuffled = false),
                lastIndexInOrder = lastInOrder(shuffled = false),
            ),
        )
    }

    @Test
    fun `empty queue returns None safely`() {
        assertEquals(
            TransportNavigationAction.None,
            TransportNavigationResolver.resolveSkipNext(
                currentIndex = 0,
                queueSize = 0,
                repeatMode = RepeatModeState.ALL,
                nextIndexInOrder = null,
                firstIndexInOrder = null,
            ),
        )
        assertEquals(
            TransportNavigationAction.None,
            TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = 0,
                queueSize = 0,
                positionMs = 0L,
                repeatMode = RepeatModeState.ALL,
                previousIndexInOrder = null,
                lastIndexInOrder = null,
            ),
        )
    }
}
