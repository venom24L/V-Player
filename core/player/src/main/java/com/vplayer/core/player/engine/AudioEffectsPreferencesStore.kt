package com.vplayer.core.player.engine

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.player.model.EqualizerPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.audioEffectsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vplayer_audio_effects",
)

data class SavedAudioPreferences(
    val isEqualizerEnabled: Boolean = false,
    val selectedPreset: EqualizerPreset = EqualizerPreset.FLAT,
    val customBandLevels: List<Short> = emptyList(),
    val bassBoostStrength: Int = 0,
    val playbackSpeed: Float = 1.0f,
)

/**
 * DataStore persistence for Equalizer, BassBoost, and Playback Speed settings.
 * All reads and writes run safely off the main thread on [ioDispatcher].
 */
@Singleton
class AudioEffectsPreferencesStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    val preferencesFlow: Flow<SavedAudioPreferences> = context.audioEffectsDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val presetName = prefs[KEY_PRESET] ?: EqualizerPreset.FLAT.name
            val preset = runCatching { EqualizerPreset.valueOf(presetName) }
                .getOrDefault(EqualizerPreset.FLAT)
            val customBandsRaw = prefs[KEY_CUSTOM_BANDS].orEmpty()
            val customBands = if (customBandsRaw.isBlank()) {
                emptyList()
            } else {
                customBandsRaw.split(',').mapNotNull { it.trim().toShortOrNull() }
            }
            SavedAudioPreferences(
                isEqualizerEnabled = prefs[KEY_EQ_ENABLED] ?: false,
                selectedPreset = preset,
                customBandLevels = customBands,
                bassBoostStrength = (prefs[KEY_BASS_BOOST] ?: 0).coerceIn(0, 1000),
                playbackSpeed = PlaybackTuningMath.normalizePlaybackSpeed(prefs[KEY_PLAYBACK_SPEED] ?: 1.0f),
            )
        }
        .flowOn(ioDispatcher)

    suspend fun getSavedPreferences(): SavedAudioPreferences = withContext(ioDispatcher) {
        runCatching { preferencesFlow.first() }.getOrDefault(SavedAudioPreferences())
    }

    suspend fun saveEqualizerEnabled(enabled: Boolean) = withContext(ioDispatcher) {
        context.audioEffectsDataStore.edit { prefs ->
            prefs[KEY_EQ_ENABLED] = enabled
        }
    }

    suspend fun savePreset(preset: EqualizerPreset) = withContext(ioDispatcher) {
        context.audioEffectsDataStore.edit { prefs ->
            prefs[KEY_PRESET] = preset.name
        }
    }

    suspend fun saveCustomBandLevels(levels: List<Short>) = withContext(ioDispatcher) {
        context.audioEffectsDataStore.edit { prefs ->
            prefs[KEY_PRESET] = EqualizerPreset.CUSTOM.name
            prefs[KEY_CUSTOM_BANDS] = levels.joinToString(",")
        }
    }

    suspend fun saveBassBoostStrength(strength: Int) = withContext(ioDispatcher) {
        context.audioEffectsDataStore.edit { prefs ->
            prefs[KEY_BASS_BOOST] = strength.coerceIn(0, 1000)
        }
    }

    suspend fun savePlaybackSpeed(speed: Float) = withContext(ioDispatcher) {
        context.audioEffectsDataStore.edit { prefs ->
            prefs[KEY_PLAYBACK_SPEED] = PlaybackTuningMath.normalizePlaybackSpeed(speed)
        }
    }

    private companion object {
        val KEY_EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val KEY_PRESET = stringPreferencesKey("eq_preset")
        val KEY_CUSTOM_BANDS = stringPreferencesKey("eq_custom_bands")
        val KEY_BASS_BOOST = intPreferencesKey("bass_boost_strength")
        val KEY_PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
    }
}
