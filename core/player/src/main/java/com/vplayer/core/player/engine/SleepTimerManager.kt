package com.vplayer.core.player.engine

import com.vplayer.core.player.model.SleepTimerOption
import com.vplayer.core.player.model.SleepTimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Countdown sleep timer supporting 15 / 30 / 45 / 60 minutes or End-of-Track.
 * - Gradually fades player volume down during the final 10 seconds.
 * - Pauses playback and restores volume back to 1.0f when time expires.
 * - Cancelling the timer (even mid-fade) restores volume to 1.0f immediately.
 */
interface SleepTimerManager {
    val state: StateFlow<SleepTimerState>

    fun start(option: SleepTimerOption)
    fun cancel()

    /**
     * Attached by [com.vplayer.core.player.service.PlaybackService] on the Main thread.
     */
    fun bindPlayerCallbacks(
        onSetVolume: (Float) -> Unit,
        onPausePlayback: () -> Unit,
    )

    fun unbindPlayerCallbacks()

    /**
     * Invoked by [com.vplayer.core.player.service.PlaybackService] when a track finishes naturally.
     */
    fun onTrackEnded(): Boolean
}

@Singleton
class DefaultSleepTimerManager @Inject constructor() : SleepTimerManager {

    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var countdownJob: Job? = null

    private var onSetVolume: ((Float) -> Unit)? = null
    private var onPausePlayback: (() -> Unit)? = null

    private val _state = MutableStateFlow(SleepTimerState())
    override val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    override fun bindPlayerCallbacks(
        onSetVolume: (Float) -> Unit,
        onPausePlayback: () -> Unit,
    ) {
        this.onSetVolume = onSetVolume
        this.onPausePlayback = onPausePlayback
    }

    override fun unbindPlayerCallbacks() {
        restoreFullVolume()
        onSetVolume = null
        onPausePlayback = null
    }

    override fun start(option: SleepTimerOption) {
        cancel()

        val minutes = option.minutes
        if (minutes == null) {
            // End-of-track mode: stay active until PlaybackService notifies track completion.
            _state.value = SleepTimerState(
                isActive = true,
                option = SleepTimerOption.END_OF_TRACK,
                remainingMs = 0L,
                isFadingOut = false,
            )
            return
        }

        val totalMs = minutes * 60_000L
        val endTimeMs = System.currentTimeMillis() + totalMs

        _state.value = SleepTimerState(
            isActive = true,
            option = option,
            remainingMs = totalMs,
            isFadingOut = false,
        )

        countdownJob = timerScope.launch {
            while (isActive) {
                val remaining = (endTimeMs - System.currentTimeMillis()).coerceAtLeast(0L)
                val fading = remaining <= PlaybackTuningMath.FADE_OUT_DURATION_MS

                _state.value = SleepTimerState(
                    isActive = true,
                    option = option,
                    remainingMs = remaining,
                    isFadingOut = fading,
                )

                if (fading) {
                    val fadeVolume = PlaybackTuningMath.computeFadeVolume(remaining)
                    onSetVolume?.invoke(fadeVolume)
                }

                if (remaining <= 0L) {
                    onPausePlayback?.invoke()
                    restoreFullVolume()
                    _state.value = SleepTimerState()
                    break
                }

                delay(if (fading) FADE_TICK_MS else NORMAL_TICK_MS)
            }
        }
    }

    override fun cancel() {
        countdownJob?.cancel()
        countdownJob = null
        // Always restore full volume immediately even if cancelled mid-fade.
        restoreFullVolume()
        _state.value = SleepTimerState()
    }

    override fun onTrackEnded(): Boolean {
        val current = _state.value
        if (!current.isActive || current.option != SleepTimerOption.END_OF_TRACK) {
            return false
        }
        onPausePlayback?.invoke()
        restoreFullVolume()
        _state.value = SleepTimerState()
        return true
    }

    private fun restoreFullVolume() {
        onSetVolume?.invoke(1.0f)
    }

    private companion object {
        const val NORMAL_TICK_MS = 500L
        const val FADE_TICK_MS = 200L
    }
}
