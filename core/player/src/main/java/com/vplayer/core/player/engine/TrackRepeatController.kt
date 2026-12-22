package com.vplayer.core.player.engine

/**
 * Pure state machine governing per-track repeat count independently from queue order
 * (Sequential vs Shuffle with automatic queue wrap-around).
 *
 * Semantics:
 * - [DEFAULT_COUNT] (`1`): play current track once, then advance to the next track in queue.
 * - [INFINITE_COUNT] (`0`, or any normalized value `< 1`): repeat current track indefinitely (`∞`).
 * - Positive count `N >= 2`: play current track `N` times total; each natural completion decrements
 *   `N -> N - 1` until `1`, after which the final play advances to the next track (which plays once).
 * - Manually selecting another track (library/queue/Next/Previous) resets count to [DEFAULT_COUNT]
 *   even when set to [INFINITE_COUNT].
 * - Pause and Seek never alter the counter.
 */
class TrackRepeatController(
    initialCount: Int = DEFAULT_COUNT,
) {
    @Volatile
    var count: Int = normalize(initialCount)
        private set

    val isInfinite: Boolean
        get() = count == INFINITE_COUNT

    /**
     * True when ExoPlayer should stay on `REPEAT_MODE_ONE` so the current track loops cleanly
     * inside the service (including while the screen is locked / CPU is dozing).
     * False when count is [DEFAULT_COUNT] (`1`), meaning ExoPlayer should use `REPEAT_MODE_ALL`
     * so the queue advances (Sequential or Shuffle) and wraps around when finished.
     */
    val shouldRepeatCurrentTrack: Boolean
        get() = count == INFINITE_COUNT || count > DEFAULT_COUNT

    fun setCount(rawCount: Int): Int {
        count = normalize(rawCount)
        return count
    }

    fun increment(): Int {
        count = when {
            count < DEFAULT_COUNT -> DEFAULT_COUNT
            count >= MAX_COUNT -> MAX_COUNT
            else -> count + 1
        }
        return count
    }

    fun decrement(): Int {
        count = if (count <= DEFAULT_COUNT) {
            INFINITE_COUNT
        } else {
            count - 1
        }
        return count
    }

    /**
     * Cycles repeat count from the system media notification (which cannot open a dialog):
     * `1 -> 2 -> 3 -> ∞ (0) -> 1`. Any finite value `> 3` cycles cleanly to `∞`.
     */
    fun cycleNotificationRepeat(): Int {
        count = when (count) {
            1 -> 2
            2 -> 3
            INFINITE_COUNT -> DEFAULT_COUNT
            else -> INFINITE_COUNT
        }
        return count
    }

    /**
     * Called when the current track finishes playing naturally (either `REASON_REPEAT` or `REASON_AUTO`).
     * Decrements finite counts (`3 -> 2 -> 1`). Leaves `1` and `∞` (`0`) unchanged.
     */
    fun onTrackCompletedNaturally(): Int {
        if (count > DEFAULT_COUNT) {
            count -= 1
        }
        return count
    }

    /**
     * Called when the user explicitly selects another track (from anywhere, queue tap, Next, or Previous).
     * Always resets to [DEFAULT_COUNT] (`1`), even if the counter was set to `∞` (`0`).
     */
    fun onManualTrackSelected(): Int {
        count = DEFAULT_COUNT
        return count
    }

    /**
     * Pause never changes the repeat counter.
     */
    fun onPause(): Int = count

    /**
     * Seek within the same track never changes the repeat counter.
     */
    fun onSeek(): Int = count

    companion object {
        const val INFINITE_COUNT: Int = 0
        const val DEFAULT_COUNT: Int = 1
        const val MAX_COUNT: Int = 999

        fun normalize(rawCount: Int): Int = when {
            rawCount < DEFAULT_COUNT -> INFINITE_COUNT
            rawCount > MAX_COUNT -> MAX_COUNT
            else -> rawCount
        }

        fun formatDisplay(count: Int): String =
            if (normalize(count) == INFINITE_COUNT) "∞" else normalize(count).toString()
    }
}
