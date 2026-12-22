package com.vplayer.core.player.engine

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplayer.core.data.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vplayer_app_settings",
)

/**
 * Persisted app-level preferences.
 * - [isRtl] defaults to `true` even when the system language is English.
 * - [totalPlayTimeMs] is always derived from [musicPlayTimeMs] + [videoPlayTimeMs] and never stored separately.
 */
data class AppPreferences(
    val isRtl: Boolean = true,
    val musicPlayTimeMs: Long = 0L,
    val videoPlayTimeMs: Long = 0L,
) {
    val totalPlayTimeMs: Long
        get() = musicPlayTimeMs + videoPlayTimeMs
}

/**
 * DataStore persistence for UI layout direction (RTL/LTR) and actual playback time totals.
 * All disk I/O runs safely off the main thread on [ioDispatcher].
 */
@Singleton
class AppPreferencesStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    val preferencesFlow: Flow<AppPreferences> = context.appSettingsDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            AppPreferences(
                isRtl = prefs[KEY_IS_RTL] ?: true,
                musicPlayTimeMs = (prefs[KEY_MUSIC_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L),
                videoPlayTimeMs = (prefs[KEY_VIDEO_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L),
            )
        }
        .flowOn(ioDispatcher)

    suspend fun setRtl(isRtl: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_IS_RTL] = isRtl
        }
    }

    suspend fun addPlayTime(musicDeltaMs: Long, videoDeltaMs: Long): Unit = withContext(ioDispatcher) {
        val safeMusic = musicDeltaMs.coerceAtLeast(0L)
        val safeVideo = videoDeltaMs.coerceAtLeast(0L)
        if (safeMusic == 0L && safeVideo == 0L) return@withContext
        context.appSettingsDataStore.edit { prefs ->
            if (safeMusic > 0L) {
                val current = (prefs[KEY_MUSIC_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L)
                prefs[KEY_MUSIC_PLAY_TIME_MS] = current + safeMusic
            }
            if (safeVideo > 0L) {
                val current = (prefs[KEY_VIDEO_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L)
                prefs[KEY_VIDEO_PLAY_TIME_MS] = current + safeVideo
            }
        }
    }

    private companion object {
        val KEY_IS_RTL = booleanPreferencesKey("ui_is_rtl")
        val KEY_MUSIC_PLAY_TIME_MS = longPreferencesKey("play_time_music_ms")
        val KEY_VIDEO_PLAY_TIME_MS = longPreferencesKey("play_time_video_ms")
    }
}
