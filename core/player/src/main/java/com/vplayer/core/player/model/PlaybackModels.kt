package com.vplayer.core.player.model

import com.vplayer.core.data.model.MediaTrack

/**
 * Repeat modes exposed cleanly to UI layers without leaking Media3 integer constants.
 */
enum class RepeatModeState {
    OFF,
    ALL,
    ONE,
}

/**
 * Built-in equalizer presets inspired by Lark Player.
 * [CUSTOM] is entered automatically whenever the user adjusts a frequency band manually.
 */
enum class EqualizerPreset(val displayName: String) {
    FLAT("Flat"),
    BASS_BOOST("Bass Boost"),
    ROCK("Rock"),
    POP("Pop"),
    VOCAL("Vocal"),
    NIGHT("Night"),
    CUSTOM("Custom"),
}

/**
 * Supported playback speeds preserving natural pitch (pitch = 1.0f).
 */
val SUPPORTED_PLAYBACK_SPEEDS: List<Float> = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

/**
 * Countdown choices for [com.vplayer.core.player.engine.SleepTimerManager].
 */
enum class SleepTimerOption(val minutes: Int?) {
    MINUTES_15(15),
    MINUTES_30(30),
    MINUTES_45(45),
    MINUTES_60(60),
    END_OF_TRACK(null),
}

/**
 * Observable countdown and fade-out state for the sleep timer.
 */
data class SleepTimerState(
    val isActive: Boolean = false,
    val option: SleepTimerOption? = null,
    val remainingMs: Long = 0L,
    val isFadingOut: Boolean = false,
)

/**
 * Categorized playback error codes mapped to localized strings in UI modules.
 */
enum class PlaybackErrorCode {
    FILE_NOT_FOUND,
    UNSUPPORTED_OR_CORRUPTED,
    CONNECTION_FAILED,
    GENERIC,
}

/**
 * Unified UI-facing playback state emitted by [com.vplayer.core.player.engine.PlayerController].
 * Contains everything required for mini-player, full player, and future video overlay controls.
 */
data class PlayerUiState(
    val currentTrack: MediaTrack? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val repeatMode: RepeatModeState = RepeatModeState.OFF,
    val isShuffleEnabled: Boolean = false,
    val shuffleOrder: List<Int> = emptyList(),
    val trackRepeatCount: Int = 1,
    val queue: List<MediaTrack> = emptyList(),
    val seekIntervalSeconds: Int = 15,
    val errorMessage: String? = null,
    val errorCode: PlaybackErrorCode? = null,
)

/**
 * Hardware equalizer band projection safe for Compose state observation.
 */
data class EqualizerBandState(
    val index: Short,
    val centerFreqHz: Int,
    val levelMb: Short,
    val minLevelMb: Short,
    val maxLevelMb: Short,
)

/**
 * Complete observable state for Equalizer and BassBoost controls.
 */
data class EqualizerUiState(
    val isEqualizerSupported: Boolean = false,
    val isBassBoostSupported: Boolean = false,
    val isEnabled: Boolean = false,
    val selectedPreset: EqualizerPreset = EqualizerPreset.FLAT,
    val bands: List<EqualizerBandState> = emptyList(),
    val bassBoostStrength: Int = 0, // 0..1000 per Android BassBoost API
)
