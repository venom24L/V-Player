package com.vplayer.core.player.engine

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates the intentional true-silence gap between automatic track transitions.
 *
 * When a track finishes naturally while ExoPlayer uses `pauseAtEndOfMediaItems = true`,
 * audio output stops completely (`PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM`) before any
 * samples of the next track are decoded or rendered. This coordinator waits [gapMs] (400 ms) of
 * total silence before triggering a single clean transition (`seekTo(nextIndex, 0L)` + `play()`),
 * and cancels cleanly if the user pauses, skips, seeks, or selects another track mid-gap.
 */
class AutoTransitionGapCoordinator(
    private val gapMs: Long = AUTO_TRANSITION_GAP_MS,
    private val delayFn: suspend (Long) -> Unit = { durationMs -> delay(durationMs) },
) {
    private var gapJob: Job? = null

    var isGapPending: Boolean = false
        private set

    var isPausedAtMediaItemEnd: Boolean = false
        private set

    var isExecutingTransition: Boolean = false

    var pendingFromTrackId: Long? = null
        private set

    fun scheduleGap(
        scope: CoroutineScope,
        fromTrackId: Long?,
        onStateChanged: (Boolean) -> Unit,
        onComplete: () -> Unit,
    ) {
        gapJob?.cancel()
        gapJob = null
        pendingFromTrackId = fromTrackId
        isPausedAtMediaItemEnd = true
        if (!isGapPending) {
            isGapPending = true
            onStateChanged(true)
        }
        gapJob = scope.launch {
            delayFn(gapMs)
            if (!isActive || !isGapPending) return@launch
            gapJob = null
            isGapPending = false
            isPausedAtMediaItemEnd = false
            onStateChanged(false)
            onComplete()
        }
    }

    fun markPausedAtBoundary(fromTrackId: Long?) {
        gapJob?.cancel()
        gapJob = null
        pendingFromTrackId = fromTrackId
        isPausedAtMediaItemEnd = true
        isGapPending = false
    }

    fun cancelGap(
        clearBoundary: Boolean,
        onStateChanged: (Boolean) -> Unit = {},
    ) {
        gapJob?.cancel()
        gapJob = null
        val wasPending = isGapPending
        isGapPending = false
        if (clearBoundary) {
            isPausedAtMediaItemEnd = false
            pendingFromTrackId = null
        }
        if (wasPending) {
            onStateChanged(false)
        }
    }

    fun consumeBoundaryOnResume(onStateChanged: (Boolean) -> Unit = {}): Boolean {
        if (!isPausedAtMediaItemEnd && !isGapPending) return false
        gapJob?.cancel()
        gapJob = null
        val wasPending = isGapPending
        isGapPending = false
        isPausedAtMediaItemEnd = false
        if (wasPending) {
            onStateChanged(false)
        }
        return true
    }

    fun clearAll() {
        gapJob?.cancel()
        gapJob = null
        isGapPending = false
        isPausedAtMediaItemEnd = false
        isExecutingTransition = false
        pendingFromTrackId = null
    }

    companion object {
        const val AUTO_TRANSITION_GAP_MS: Long = 400L

        fun resolveNextWindowIndex(player: Player): Int? {
            val count = player.mediaItemCount
            if (count <= 0) return null
            val currentIndex = player.currentMediaItemIndex.coerceIn(0, count - 1)
            val timeline = player.currentTimeline
            val fromTimeline = if (!timeline.isEmpty) {
                timeline.getNextWindowIndex(currentIndex, player.repeatMode, player.shuffleModeEnabled)
                    .takeIf { it != C.INDEX_UNSET && it in 0 until count }
            } else {
                null
            }
            return fromTimeline ?: if (player.repeatMode == Player.REPEAT_MODE_ALL) {
                if (count == 1) 0 else (currentIndex + 1) % count
            } else {
                null
            }
        }
    }
}
