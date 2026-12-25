package com.vplayer.feature.player

import com.vplayer.core.player.model.EqualizerUiState
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.model.SleepTimerState

/**
 * Screen-level state for [NowPlayingScreen], including real extracted audio metadata,
 * cached halftone toggle, local synced LRC lyrics, equalizer, BassBoost, speed, and sleep timer.
 */
data class PlayerScreenUiState(
    val playerState: PlayerUiState = PlayerUiState(),
    val equalizerState: EqualizerUiState = EqualizerUiState(),
    val sleepTimerState: SleepTimerState = SleepTimerState(),
    val audioDetails: TrackAudioDetails = TrackAudioDetails(),
    val lyricsLines: List<LyricLine> = emptyList(),
    val rawLyricsText: String = "",
    val isLyricsLoading: Boolean = false,
    val lyricsErrorMessage: String? = null,
    val isHalftoneEnabled: Boolean = true,
    val savedBookmarkPositionMs: Long? = null,
)
