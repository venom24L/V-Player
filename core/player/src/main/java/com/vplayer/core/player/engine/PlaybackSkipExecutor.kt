package com.vplayer.core.player.engine

import com.vplayer.core.player.model.RepeatModeState

/**
 * Player abstraction used by [PlaybackSkipExecutor] so skip-next / skip-previous behavior
 * (including always-play guarantees from notifications and Bluetooth headsets) is 100% JVM-testable.
 */
interface SkipPlayerAdapter {
    val mediaItemCount: Int
    val currentMediaItemIndex: Int
    val currentPositionMs: Long
    val playbackState: Int
    val isPlaying: Boolean
    val playWhenReady: Boolean
    val repeatMode: RepeatModeState
    val isShuffleEnabled: Boolean

    fun nextWindowIndex(currentIndex: Int, shuffled: Boolean): Int?
    fun firstWindowIndex(shuffled: Boolean): Int?
    fun previousWindowIndex(currentIndex: Int, shuffled: Boolean): Int?
    fun lastWindowIndex(shuffled: Boolean): Int?

    fun seekToDefaultPosition(index: Int)
    fun seekTo(positionMs: Long)
    fun setPlayWhenReady(playWhenReady: Boolean)
    fun prepare()
    fun play()

    companion object {
        const val STATE_IDLE = 1
        const val STATE_BUFFERING = 2
        const val STATE_READY = 3
        const val STATE_ENDED = 4
    }
}

/**
 * Outcome returned by [PlaybackSkipExecutor] for logging and unit-test verification.
 */
data class SkipExecutionResult(
    val action: TransportNavigationAction,
    val fromIndex: Int,
    val didPrepare: Boolean,
    val didPlay: Boolean,
)

/**
 * Central skip-next / skip-previous executor guaranteeing:
 * - Respects active timeline / shuffle order with safe modular wrap fallback if timeline is empty.
 * - `forcePreviousTrack = true` jumps straight to the previous song instead of restarting current.
 * - `ensurePlay = true` ALWAYS prepares (when `STATE_IDLE`), sets `playWhenReady = true`, and
 *   calls `play()` so notification and Bluetooth Next/Previous never leave playback paused/stopped.
 */
object PlaybackSkipExecutor {

    fun executeSkipNext(
        adapter: SkipPlayerAdapter,
        overrideRepeatMode: RepeatModeState? = null,
        ensurePlay: Boolean = true,
        onBeforeSeek: () -> Unit = {},
    ): SkipExecutionResult? {
        val queueSize = adapter.mediaItemCount
        if (queueSize <= 0) return null

        val fromIndex = adapter.currentMediaItemIndex.coerceIn(0, queueSize - 1)
        val repeatMode = overrideRepeatMode ?: adapter.repeatMode
        val shuffled = adapter.isShuffleEnabled

        val firstInOrder = adapter.firstWindowIndex(shuffled)
            ?: if (repeatMode == RepeatModeState.ALL) 0 else null
        val nextInOrder = adapter.nextWindowIndex(fromIndex, shuffled)
            ?: if (queueSize > 1 && repeatMode == RepeatModeState.ALL) {
                firstInOrder ?: ((fromIndex + 1) % queueSize)
            } else {
                null
            }

        val decision = TransportNavigationResolver.resolveSkipNext(
            currentIndex = fromIndex,
            queueSize = queueSize,
            repeatMode = repeatMode,
            nextIndexInOrder = nextInOrder,
            firstIndexInOrder = firstInOrder,
        )

        if (decision is TransportNavigationAction.SeekToIndex) {
            onBeforeSeek()
            adapter.seekToDefaultPosition(decision.index)
            val (didPrepare, didPlay) = ensurePlayingIfRequested(adapter, ensurePlay)
            return SkipExecutionResult(
                action = decision,
                fromIndex = fromIndex,
                didPrepare = didPrepare,
                didPlay = didPlay,
            )
        }
        return SkipExecutionResult(
            action = decision,
            fromIndex = fromIndex,
            didPrepare = false,
            didPlay = false,
        )
    }

    fun executeSkipPrevious(
        adapter: SkipPlayerAdapter,
        overrideRepeatMode: RepeatModeState? = null,
        forcePreviousTrack: Boolean = true,
        ensurePlay: Boolean = true,
        onBeforeSeek: () -> Unit = {},
    ): SkipExecutionResult? {
        val queueSize = adapter.mediaItemCount
        if (queueSize <= 0) return null

        val fromIndex = adapter.currentMediaItemIndex.coerceIn(0, queueSize - 1)
        val repeatMode = overrideRepeatMode ?: adapter.repeatMode
        val shuffled = adapter.isShuffleEnabled

        val lastInOrder = adapter.lastWindowIndex(shuffled)
            ?: if (repeatMode == RepeatModeState.ALL) queueSize - 1 else null
        val prevInOrder = adapter.previousWindowIndex(fromIndex, shuffled)
            ?: if (queueSize > 1 && repeatMode == RepeatModeState.ALL) {
                lastInOrder ?: ((fromIndex - 1 + queueSize) % queueSize)
            } else {
                null
            }

        val decision = TransportNavigationResolver.resolveSkipPrevious(
            currentIndex = fromIndex,
            queueSize = queueSize,
            positionMs = if (forcePreviousTrack) 0L else adapter.currentPositionMs,
            repeatMode = repeatMode,
            previousIndexInOrder = prevInOrder,
            lastIndexInOrder = lastInOrder,
        )

        return when (decision) {
            is TransportNavigationAction.SeekToIndex -> {
                onBeforeSeek()
                adapter.seekToDefaultPosition(decision.index)
                val (didPrepare, didPlay) = ensurePlayingIfRequested(adapter, ensurePlay)
                SkipExecutionResult(
                    action = decision,
                    fromIndex = fromIndex,
                    didPrepare = didPrepare,
                    didPlay = didPlay,
                )
            }
            TransportNavigationAction.RestartCurrent -> {
                adapter.seekTo(0L)
                val (didPrepare, didPlay) = ensurePlayingIfRequested(adapter, ensurePlay)
                SkipExecutionResult(
                    action = decision,
                    fromIndex = fromIndex,
                    didPrepare = didPrepare,
                    didPlay = didPlay,
                )
            }
            TransportNavigationAction.None -> {
                SkipExecutionResult(
                    action = decision,
                    fromIndex = fromIndex,
                    didPrepare = false,
                    didPlay = false,
                )
            }
        }
    }

    private fun ensurePlayingIfRequested(
        adapter: SkipPlayerAdapter,
        ensurePlay: Boolean,
    ): Pair<Boolean, Boolean> {
        if (!ensurePlay) return false to false
        var didPrepare = false
        if (adapter.playbackState == SkipPlayerAdapter.STATE_IDLE) {
            adapter.prepare()
            didPrepare = true
        }
        adapter.setPlayWhenReady(true)
        adapter.play()
        return didPrepare to true
    }
}
