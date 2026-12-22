package com.vplayer.core.player.engine

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.player.model.EqualizerBandState
import com.vplayer.core.player.model.EqualizerPreset
import com.vplayer.core.player.model.EqualizerUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Hardware Equalizer and BassBoost controller bound safely to ExoPlayer's `audioSessionId`.
 * - Adapts dynamically to each device's reported `numberOfBands`.
 * - Verifies hardware support before instantiating Equalizer or BassBoost.
 * - Persists user selections in DataStore and re-applies them automatically on session attach.
 * - Releases native audio effect handles cleanly to avoid audio server leaks.
 */
interface EqualizerManager {
    val state: StateFlow<EqualizerUiState>

    fun attachAudioSession(audioSessionId: Int)
    fun setEnabled(enabled: Boolean)
    fun selectPreset(preset: EqualizerPreset)
    fun setBandLevel(bandIndex: Short, levelMb: Short)
    fun setBassBoostStrength(strength: Int)
    fun release()
}

@Singleton
class AndroidEqualizerManager @Inject constructor(
    private val preferencesStore: AudioEffectsPreferencesStore,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : EqualizerManager {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var attachedSessionId: Int = INVALID_SESSION_ID

    private var cachedCustomBands: List<Short> = emptyList()

    private val _state = MutableStateFlow(EqualizerUiState())
    override val state: StateFlow<EqualizerUiState> = _state.asStateFlow()

    init {
        scope.launch {
            val saved = preferencesStore.getSavedPreferences()
            cachedCustomBands = saved.customBandLevels
            _state.update {
                it.copy(
                    isEnabled = saved.isEqualizerEnabled,
                    selectedPreset = saved.selectedPreset,
                    bassBoostStrength = saved.bassBoostStrength,
                )
            }
            applyCurrentStateToHardware()
        }
    }

    @Synchronized
    override fun attachAudioSession(audioSessionId: Int) {
        if (audioSessionId <= 0) return
        if (audioSessionId == attachedSessionId && (equalizer != null || bassBoost != null)) return

        release()
        attachedSessionId = audioSessionId

        val newEqualizer = runCatching {
            Equalizer(0, audioSessionId)
        }.getOrNull()

        val newBassBoost = runCatching {
            val candidate = BassBoost(0, audioSessionId)
            if (candidate.strengthSupported) {
                candidate
            } else {
                // Release native handle immediately when strength adjustment is unsupported.
                runCatching { candidate.release() }
                null
            }
        }.getOrNull()

        equalizer = newEqualizer
        bassBoost = newBassBoost

        _state.update { current ->
            current.copy(
                isEqualizerSupported = newEqualizer != null,
                isBassBoostSupported = newBassBoost != null,
                bands = newEqualizer?.let { readBands(it) }.orEmpty(),
            )
        }

        // Re-apply persisted settings onto the newly attached audio session immediately.
        scope.launch {
            val saved = preferencesStore.getSavedPreferences()
            cachedCustomBands = saved.customBandLevels
            _state.update {
                it.copy(
                    isEnabled = saved.isEqualizerEnabled,
                    selectedPreset = saved.selectedPreset,
                    bassBoostStrength = saved.bassBoostStrength,
                )
            }
            applyCurrentStateToHardware()
        }
    }

    override fun setEnabled(enabled: Boolean) {
        _state.update { it.copy(isEnabled = enabled) }
        applyEnabledState(enabled)
        scope.launch { preferencesStore.saveEqualizerEnabled(enabled) }
    }

    override fun selectPreset(preset: EqualizerPreset) {
        _state.update { it.copy(selectedPreset = preset) }
        applyPresetToHardware(preset)
        scope.launch { preferencesStore.savePreset(preset) }
    }

    override fun setBandLevel(bandIndex: Short, levelMb: Short) {
        val fx = equalizer ?: return
        val updatedLevels = runCatching {
            val range = fx.bandLevelRange
            val clamped = levelMb.coerceIn(range[0], range[1])
            fx.setBandLevel(bandIndex, clamped)
            val bands = readBands(fx)
            _state.update {
                it.copy(
                    selectedPreset = EqualizerPreset.CUSTOM,
                    bands = bands,
                )
            }
            bands.map { it.levelMb }
        }.getOrNull() ?: return

        cachedCustomBands = updatedLevels
        scope.launch { preferencesStore.saveCustomBandLevels(updatedLevels) }
    }

    override fun setBassBoostStrength(strength: Int) {
        val clamped = strength.coerceIn(0, MAX_BASS_BOOST_STRENGTH)
        _state.update { it.copy(bassBoostStrength = clamped) }
        applyBassBoostToHardware(clamped)
        scope.launch { preferencesStore.saveBassBoostStrength(clamped) }
    }

    @Synchronized
    override fun release() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        equalizer = null
        bassBoost = null
        attachedSessionId = INVALID_SESSION_ID
        _state.update {
            it.copy(
                isEqualizerSupported = false,
                isBassBoostSupported = false,
                bands = emptyList(),
            )
        }
    }

    @Synchronized
    private fun applyCurrentStateToHardware() {
        val snapshot = _state.value
        applyEnabledState(snapshot.isEnabled)
        if (snapshot.selectedPreset == EqualizerPreset.CUSTOM && cachedCustomBands.isNotEmpty()) {
            applyCustomBandsToHardware(cachedCustomBands)
        } else {
            applyPresetToHardware(snapshot.selectedPreset)
        }
        applyBassBoostToHardware(snapshot.bassBoostStrength)
    }

    @Synchronized
    private fun applyEnabledState(enabled: Boolean) {
        runCatching { equalizer?.enabled = enabled }
        runCatching { bassBoost?.enabled = enabled }
    }

    @Synchronized
    private fun applyPresetToHardware(preset: EqualizerPreset) {
        val fx = equalizer ?: return
        runCatching {
            val bandCount = fx.numberOfBands.toInt()
            val range = fx.bandLevelRange
            val targetLevels = EqualizerPresetMapper.computeBandLevels(
                preset = preset,
                bandCount = bandCount,
                minLevelMb = range[0],
                maxLevelMb = range[1],
            )
            targetLevels.forEachIndexed { index, levelMb ->
                fx.setBandLevel(index.toShort(), levelMb)
            }
            val updatedBands = readBands(fx)
            _state.update { it.copy(bands = updatedBands) }
        }
    }

    @Synchronized
    private fun applyCustomBandsToHardware(savedLevels: List<Short>) {
        val fx = equalizer ?: return
        runCatching {
            val bandCount = fx.numberOfBands.toInt()
            val range = fx.bandLevelRange
            for (index in 0 until bandCount) {
                val level = savedLevels.getOrNull(index) ?: 0
                fx.setBandLevel(index.toShort(), level.coerceIn(range[0], range[1]))
            }
            val updatedBands = readBands(fx)
            _state.update { it.copy(bands = updatedBands) }
        }
    }

    @Synchronized
    private fun applyBassBoostToHardware(strength: Int) {
        val boost = bassBoost ?: return
        runCatching {
            if (boost.strengthSupported) {
                boost.setStrength(strength.coerceIn(0, MAX_BASS_BOOST_STRENGTH).toShort())
            }
        }
    }

    private fun readBands(fx: Equalizer): List<EqualizerBandState> {
        val range = fx.bandLevelRange
        val bandCount = fx.numberOfBands.toInt()
        return (0 until bandCount).map { index ->
            val shortIndex = index.toShort()
            EqualizerBandState(
                index = shortIndex,
                centerFreqHz = fx.getCenterFreq(shortIndex) / 1000,
                levelMb = fx.getBandLevel(shortIndex),
                minLevelMb = range[0],
                maxLevelMb = range[1],
            )
        }
    }

    private companion object {
        const val INVALID_SESSION_ID = -1
        const val MAX_BASS_BOOST_STRENGTH = 1000
    }
}
