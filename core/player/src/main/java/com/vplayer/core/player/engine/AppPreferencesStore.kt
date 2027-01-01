package com.vplayer.core.player.engine

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.model.TrackSortOption
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "vplayer_app_settings",
)

/**
 * Supported in-app display languages.
 * [SYSTEM] follows the Android device locale while [ARABIC] and [ENGLISH] apply immediately
 * without restarting playback.
 */
enum class AppLanguage(val storageKey: String, val languageTag: String?) {
    ARABIC(storageKey = "ar", languageTag = "ar"),
    ENGLISH(storageKey = "en", languageTag = "en"),
    SYSTEM(storageKey = "system", languageTag = null),
    ;

    companion object {
        fun fromStorageKey(raw: String?): AppLanguage =
            entries.firstOrNull { it.storageKey == raw } ?: ENGLISH
    }
}

/**
 * Persisted top-level design template selection stored in DataStore.
 * Kept free of Compose types so `:core:player` stays UI-independent.
 */
enum class AppThemeStyle(val storageKey: String) {
    NOTHING_DOT(storageKey = "nothing_dot"),
    VELVET_DUSK(storageKey = "velvet_dusk"),
    ;

    companion object {
        fun fromStorageKey(raw: String?): AppThemeStyle =
            entries.firstOrNull { it.storageKey == raw } ?: NOTHING_DOT
    }
}

/**
 * Persisted visual theme customization settings stored in DataStore.
 * Kept free of Compose types so `:core:player` stays UI-independent.
 */
data class AppThemePreferences(
    val themeStyleKey: String = DEFAULT_THEME_STYLE_KEY,
    val presetId: String = DEFAULT_PRESET_ID,
    val customAccentArgb: Long? = null,
    val customBackgroundArgb: Long? = null,
    val customCardArgb: Long? = null,
    val cornerStyleKey: String = DEFAULT_CORNER_STYLE_KEY,
    val fontScale: Float = 1.0f,
    val backgroundImagePath: String? = null,
    val backgroundDimPercent: Int = DEFAULT_DIM_PERCENT,
    val showMiniPlayerHeart: Boolean = true,
) {
    companion object {
        const val DEFAULT_THEME_STYLE_KEY = "nothing_dot"
        const val DEFAULT_PRESET_ID = "nothing_black"
        const val DEFAULT_CORNER_STYLE_KEY = "rounded"
        const val DEFAULT_DIM_PERCENT = 65
        const val MIN_FONT_SCALE = 0.85f
        const val MAX_FONT_SCALE = 1.30f
    }
}

/**
 * Persisted app-level preferences.
 * - [isRtl] defaults to `true` even when the system language is English.
 * - [language] defaults to [AppLanguage.ENGLISH] unless the user has saved another language.
 * - [showShortAudio] defaults to `false` (hides clips shorter than 15 seconds).
 * - [showSystemHiddenFiles] defaults to `false` (excludes SAF-indexed `.nomedia` / dot-prefixed files).
 * - [totalPlayTimeMs] is always derived from [musicPlayTimeMs] + [videoPlayTimeMs] and never stored separately.
 */
data class AppPreferences(
    val isRtl: Boolean = true,
    val language: AppLanguage = AppLanguage.ENGLISH,
    val musicPlayTimeMs: Long = 0L,
    val videoPlayTimeMs: Long = 0L,
    val dailyPlayTime: Map<String, DailyPlayTimeEntry> = emptyMap(),
    val showShortAudio: Boolean = false,
    val showSystemHiddenFiles: Boolean = false,
    val safHiddenTreeUris: Set<String> = emptySet(),
    val seekIntervalSeconds: Int = DEFAULT_SEEK_INTERVAL_SECONDS,
    val theme: AppThemePreferences = AppThemePreferences(),
    val onboardingPermissionsCompleted: Boolean = false,
    val sortByKey: String = DEFAULT_SORT_BY_KEY,
    val sortDirectionKey: String = DEFAULT_SORT_DIRECTION_KEY,
    val selectedTabKey: String = DEFAULT_SELECTED_TAB_KEY,
    val isShuffleEnabled: Boolean = false,
    val includeLongTracksInShuffle: Boolean = false,
    val excludedShuffleTrackIds: Set<Long> = emptySet(),
    val showMiniPlayerTotalDuration: Boolean = false,
    val defaultArtworkUri: String? = null,
    val defaultArtworkVersion: Long = 0L,
    val batteryOptimizationPromptDismissed: Boolean = false,
    val customHomeTitle: String? = null,
) {
    val totalPlayTimeMs: Long
        get() = musicPlayTimeMs + videoPlayTimeMs

    fun toTrackSortOption(): TrackSortOption =
        TrackSortOption.fromStorageKeys(sortByKey, sortDirectionKey)

    companion object {
        const val MIN_SEEK_INTERVAL_SECONDS = 1
        const val MAX_SEEK_INTERVAL_SECONDS = 600
        const val DEFAULT_SEEK_INTERVAL_SECONDS = 15
        const val DEFAULT_SORT_BY_KEY = "DATE_ADDED"
        const val DEFAULT_SORT_DIRECTION_KEY = "DESC"
        const val DEFAULT_SELECTED_TAB_KEY = "TRACKS"
        const val MAX_CUSTOM_HOME_TITLE_LENGTH = 40

        fun normalizeCustomHomeTitle(raw: String?): String? =
            raw?.trim()?.take(MAX_CUSTOM_HOME_TITLE_LENGTH)?.takeIf { it.isNotEmpty() }

        fun clampSeekIntervalSeconds(seconds: Int): Int =
            seconds.coerceIn(MIN_SEEK_INTERVAL_SECONDS, MAX_SEEK_INTERVAL_SECONDS)

        fun parseSeekIntervalSeconds(raw: String): Int? =
            raw.trim()
                .toIntOrNull()
                ?.takeIf { it in MIN_SEEK_INTERVAL_SECONDS..MAX_SEEK_INTERVAL_SECONDS }
    }
}

/**
 * DataStore persistence for UI layout direction (RTL/LTR), language, library visibility toggles,
 * SAF hidden-folder tree URIs, actual playback time totals, and full theme customization.
 * All disk I/O runs safely off the main thread on [ioDispatcher].
 */
@Singleton
class AppPreferencesStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    @Volatile
    private var cachedSortOption: TrackSortOption? = null

    @Volatile
    private var cachedExcludedShuffleTrackIds: Set<Long>? = null

    @Volatile
    private var cachedShuffleEnabled: Boolean? = null

    @Volatile
    private var cachedIncludeLongTracksInShuffle: Boolean? = null

    fun currentSortOption(): TrackSortOption =
        cachedSortOption ?: TrackSortOption.fromStorageKeys(
            AppPreferences.DEFAULT_SORT_BY_KEY,
            AppPreferences.DEFAULT_SORT_DIRECTION_KEY,
        )

    fun currentSortOptionOrNull(): TrackSortOption? = cachedSortOption

    fun currentExcludedShuffleTrackIdsOrNull(): Set<Long>? = cachedExcludedShuffleTrackIds

    fun currentShuffleEnabledOrNull(): Boolean? = cachedShuffleEnabled

    fun currentIncludeLongTracksInShuffleOrNull(): Boolean? = cachedIncludeLongTracksInShuffle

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
                language = AppLanguage.fromStorageKey(prefs[KEY_LANGUAGE]),
                musicPlayTimeMs = (prefs[KEY_MUSIC_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L),
                videoPlayTimeMs = (prefs[KEY_VIDEO_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L),
                dailyPlayTime = PlayTimeDailyHistory.parse(prefs[KEY_DAILY_PLAY_TIME]),
                showShortAudio = prefs[KEY_SHOW_SHORT_AUDIO] ?: false,
                showSystemHiddenFiles = prefs[KEY_SHOW_SYSTEM_HIDDEN_FILES] ?: false,
                safHiddenTreeUris = prefs[KEY_SAF_HIDDEN_TREE_URIS].orEmpty(),
                seekIntervalSeconds = AppPreferences.clampSeekIntervalSeconds(
                    prefs[KEY_SEEK_INTERVAL_SECONDS] ?: AppPreferences.DEFAULT_SEEK_INTERVAL_SECONDS,
                ),
                theme = run {
                    val activeStyle = AppThemeStyle.fromStorageKey(prefs[KEY_THEME_STYLE])
                    if (activeStyle == AppThemeStyle.VELVET_DUSK) {
                        AppThemePreferences(
                            themeStyleKey = AppThemeStyle.VELVET_DUSK.storageKey,
                            presetId = AppThemeStyle.VELVET_DUSK.storageKey,
                            customAccentArgb = prefs[KEY_VELVET_ACCENT_ARGB],
                            customBackgroundArgb = prefs[KEY_VELVET_BG_ARGB],
                            customCardArgb = prefs[KEY_VELVET_CARD_ARGB],
                            cornerStyleKey = prefs[KEY_VELVET_CORNER_STYLE]
                                ?: AppThemePreferences.DEFAULT_CORNER_STYLE_KEY,
                            fontScale = (prefs[KEY_VELVET_FONT_SCALE] ?: 1.0f)
                                .coerceIn(AppThemePreferences.MIN_FONT_SCALE, AppThemePreferences.MAX_FONT_SCALE),
                            backgroundImagePath = prefs[KEY_VELVET_BG_IMAGE_PATH],
                            backgroundDimPercent = (prefs[KEY_VELVET_BG_DIM_PERCENT]
                                ?: AppThemePreferences.DEFAULT_DIM_PERCENT).coerceIn(0, 100),
                            showMiniPlayerHeart = prefs[KEY_VELVET_MINI_PLAYER_HEART] ?: true,
                        )
                    } else {
                        AppThemePreferences(
                            themeStyleKey = AppThemeStyle.NOTHING_DOT.storageKey,
                            presetId = prefs[KEY_THEME_PRESET_ID] ?: AppThemePreferences.DEFAULT_PRESET_ID,
                            customAccentArgb = prefs[KEY_THEME_ACCENT_ARGB],
                            customBackgroundArgb = prefs[KEY_THEME_BG_ARGB],
                            customCardArgb = prefs[KEY_THEME_CARD_ARGB],
                            cornerStyleKey = prefs[KEY_THEME_CORNER_STYLE]
                                ?: AppThemePreferences.DEFAULT_CORNER_STYLE_KEY,
                            fontScale = (prefs[KEY_THEME_FONT_SCALE] ?: 1.0f)
                                .coerceIn(AppThemePreferences.MIN_FONT_SCALE, AppThemePreferences.MAX_FONT_SCALE),
                            backgroundImagePath = prefs[KEY_THEME_BG_IMAGE_PATH],
                            backgroundDimPercent = (prefs[KEY_THEME_BG_DIM_PERCENT]
                                ?: AppThemePreferences.DEFAULT_DIM_PERCENT).coerceIn(0, 100),
                            showMiniPlayerHeart = true,
                        )
                    }
                },
                onboardingPermissionsCompleted = prefs[KEY_ONBOARDING_PERMISSIONS_COMPLETED] ?: false,
                sortByKey = prefs[KEY_SORT_BY] ?: AppPreferences.DEFAULT_SORT_BY_KEY,
                sortDirectionKey = prefs[KEY_SORT_DIRECTION] ?: AppPreferences.DEFAULT_SORT_DIRECTION_KEY,
                selectedTabKey = prefs[KEY_SELECTED_TAB] ?: AppPreferences.DEFAULT_SELECTED_TAB_KEY,
                isShuffleEnabled = prefs[KEY_IS_SHUFFLE_ENABLED] ?: false,
                includeLongTracksInShuffle = prefs[KEY_INCLUDE_LONG_TRACKS_IN_SHUFFLE] ?: false,
                excludedShuffleTrackIds = prefs[KEY_EXCLUDED_SHUFFLE_TRACK_IDS]
                    .orEmpty()
                    .mapNotNull { it.toLongOrNull() }
                    .toSet(),
                showMiniPlayerTotalDuration = prefs[KEY_MINI_PLAYER_SHOW_TOTAL_DURATION] ?: false,
                defaultArtworkUri = prefs[KEY_DEFAULT_ARTWORK_URI]?.trim()?.takeIf { it.isNotEmpty() },
                defaultArtworkVersion = (prefs[KEY_DEFAULT_ARTWORK_VERSION] ?: 0L).coerceAtLeast(0L),
                batteryOptimizationPromptDismissed = prefs[KEY_BATTERY_OPT_PROMPT_DISMISSED] ?: false,
                customHomeTitle = AppPreferences.normalizeCustomHomeTitle(prefs[KEY_CUSTOM_HOME_TITLE]),
            )
        }
        .onEach { prefs ->
            cachedSortOption = prefs.toTrackSortOption()
            cachedExcludedShuffleTrackIds = prefs.excludedShuffleTrackIds
            cachedShuffleEnabled = prefs.isShuffleEnabled
            cachedIncludeLongTracksInShuffle = prefs.includeLongTracksInShuffle
        }
        .flowOn(ioDispatcher)

    suspend fun setRtl(isRtl: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_IS_RTL] = isRtl
        }
    }

    suspend fun setLanguage(language: AppLanguage): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_LANGUAGE] = language.storageKey
        }
    }

    suspend fun setOnboardingPermissionsCompleted(completed: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_PERMISSIONS_COMPLETED] = completed
        }
    }

    suspend fun setBatteryOptimizationPromptDismissed(dismissed: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_BATTERY_OPT_PROMPT_DISMISSED] = dismissed
        }
    }

    suspend fun setSortOption(sortByKey: String, sortDirectionKey: String): Unit = withContext(ioDispatcher) {
        cachedSortOption = TrackSortOption.fromStorageKeys(sortByKey, sortDirectionKey)
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_SORT_BY] = sortByKey
            prefs[KEY_SORT_DIRECTION] = sortDirectionKey
        }
    }

    suspend fun setSelectedTabKey(tabKey: String): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_SELECTED_TAB] = tabKey
        }
    }

    suspend fun setShuffleEnabled(enabled: Boolean): Unit = withContext(ioDispatcher) {
        cachedShuffleEnabled = enabled
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_IS_SHUFFLE_ENABLED] = enabled
        }
    }

    suspend fun setIncludeLongTracksInShuffle(enabled: Boolean): Unit = withContext(ioDispatcher) {
        cachedIncludeLongTracksInShuffle = enabled
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_INCLUDE_LONG_TRACKS_IN_SHUFFLE] = enabled
        }
    }

    suspend fun setExcludedShuffleTrackIds(trackIds: Set<Long>): Unit = withContext(ioDispatcher) {
        val snapshot = trackIds.toSet()
        cachedExcludedShuffleTrackIds = snapshot
        context.appSettingsDataStore.edit { prefs ->
            if (snapshot.isEmpty()) {
                prefs.remove(KEY_EXCLUDED_SHUFFLE_TRACK_IDS)
            } else {
                prefs[KEY_EXCLUDED_SHUFFLE_TRACK_IDS] = snapshot.map { it.toString() }.toSet()
            }
        }
    }

    suspend fun setMiniPlayerShowTotalDuration(showTotal: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_MINI_PLAYER_SHOW_TOTAL_DURATION] = showTotal
        }
    }

    suspend fun setShowShortAudio(enabled: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_SHOW_SHORT_AUDIO] = enabled
        }
    }

    suspend fun setShowSystemHiddenFiles(enabled: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_SHOW_SYSTEM_HIDDEN_FILES] = enabled
        }
    }

    suspend fun setSeekIntervalSeconds(seconds: Int): Unit = withContext(ioDispatcher) {
        val clamped = AppPreferences.clampSeekIntervalSeconds(seconds)
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_SEEK_INTERVAL_SECONDS] = clamped
        }
    }

    suspend fun addSafHiddenTreeUri(uriString: String): Unit = withContext(ioDispatcher) {
        val cleaned = uriString.trim()
        if (cleaned.isEmpty()) return@withContext
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[KEY_SAF_HIDDEN_TREE_URIS].orEmpty()
            prefs[KEY_SAF_HIDDEN_TREE_URIS] = current + cleaned
        }
    }

    suspend fun removeSafHiddenTreeUri(uriString: String): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[KEY_SAF_HIDDEN_TREE_URIS].orEmpty()
            prefs[KEY_SAF_HIDDEN_TREE_URIS] = current - uriString
        }
    }

    suspend fun setThemeStyle(styleKey: String): Unit = withContext(ioDispatcher) {
        val resolvedKey = AppThemeStyle.fromStorageKey(styleKey).storageKey
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_THEME_STYLE] = resolvedKey
        }
    }

    suspend fun applyThemePreset(presetId: String): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_THEME_STYLE] = AppThemeStyle.NOTHING_DOT.storageKey
            prefs[KEY_THEME_PRESET_ID] = presetId
            prefs.remove(KEY_THEME_ACCENT_ARGB)
            prefs.remove(KEY_THEME_BG_ARGB)
            prefs.remove(KEY_THEME_CARD_ARGB)
        }
    }

    suspend fun setCustomAccentColor(argb: Long?): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            val key = if (isVelvetSelected(prefs)) KEY_VELVET_ACCENT_ARGB else KEY_THEME_ACCENT_ARGB
            if (argb == null) prefs.remove(key) else prefs[key] = argb
        }
    }

    suspend fun setCustomBackgroundColor(argb: Long?): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            val key = if (isVelvetSelected(prefs)) KEY_VELVET_BG_ARGB else KEY_THEME_BG_ARGB
            if (argb == null) prefs.remove(key) else prefs[key] = argb
        }
    }

    suspend fun setCustomCardColor(argb: Long?): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            val key = if (isVelvetSelected(prefs)) KEY_VELVET_CARD_ARGB else KEY_THEME_CARD_ARGB
            if (argb == null) prefs.remove(key) else prefs[key] = argb
        }
    }

    suspend fun setThemeCornerStyle(styleKey: String): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            val key = if (isVelvetSelected(prefs)) KEY_VELVET_CORNER_STYLE else KEY_THEME_CORNER_STYLE
            prefs[key] = styleKey
        }
    }

    suspend fun setThemeFontScale(scale: Float): Unit = withContext(ioDispatcher) {
        val clamped = scale.coerceIn(
            AppThemePreferences.MIN_FONT_SCALE,
            AppThemePreferences.MAX_FONT_SCALE,
        )
        context.appSettingsDataStore.edit { prefs ->
            val key = if (isVelvetSelected(prefs)) KEY_VELVET_FONT_SCALE else KEY_THEME_FONT_SCALE
            prefs[key] = clamped
        }
    }

    suspend fun setThemeBackgroundImage(path: String?): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            val key = if (isVelvetSelected(prefs)) KEY_VELVET_BG_IMAGE_PATH else KEY_THEME_BG_IMAGE_PATH
            if (path.isNullOrBlank()) {
                prefs.remove(key)
            } else {
                prefs[key] = path
            }
        }
    }

    suspend fun setThemeBackgroundDimPercent(percent: Int): Unit = withContext(ioDispatcher) {
        val clamped = percent.coerceIn(0, 100)
        context.appSettingsDataStore.edit { prefs ->
            val key = if (isVelvetSelected(prefs)) KEY_VELVET_BG_DIM_PERCENT else KEY_THEME_BG_DIM_PERCENT
            prefs[key] = clamped
        }
    }

    suspend fun setVelvetMiniPlayerHeartEnabled(enabled: Boolean): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[KEY_VELVET_MINI_PLAYER_HEART] = enabled
        }
    }

    suspend fun setDefaultArtwork(uri: String?, version: Long): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            val cleaned = uri?.trim()?.takeIf { it.isNotEmpty() }
            if (cleaned == null) {
                prefs.remove(KEY_DEFAULT_ARTWORK_URI)
            } else {
                prefs[KEY_DEFAULT_ARTWORK_URI] = cleaned
            }
            prefs[KEY_DEFAULT_ARTWORK_VERSION] = version.coerceAtLeast(0L)
        }
    }

    suspend fun setCustomHomeTitle(title: String?): Unit = withContext(ioDispatcher) {
        val cleaned = AppPreferences.normalizeCustomHomeTitle(title)
        context.appSettingsDataStore.edit { prefs ->
            if (cleaned == null) {
                prefs.remove(KEY_CUSTOM_HOME_TITLE)
            } else {
                prefs[KEY_CUSTOM_HOME_TITLE] = cleaned
            }
        }
    }

    suspend fun resetThemeToDefault(): Unit = withContext(ioDispatcher) {
        context.appSettingsDataStore.edit { prefs ->
            if (isVelvetSelected(prefs)) {
                prefs.remove(KEY_VELVET_ACCENT_ARGB)
                prefs.remove(KEY_VELVET_BG_ARGB)
                prefs.remove(KEY_VELVET_CARD_ARGB)
                prefs[KEY_VELVET_CORNER_STYLE] = AppThemePreferences.DEFAULT_CORNER_STYLE_KEY
                prefs[KEY_VELVET_FONT_SCALE] = 1.0f
                prefs.remove(KEY_VELVET_BG_IMAGE_PATH)
                prefs[KEY_VELVET_BG_DIM_PERCENT] = AppThemePreferences.DEFAULT_DIM_PERCENT
                prefs[KEY_VELVET_MINI_PLAYER_HEART] = true
            } else {
                prefs[KEY_THEME_STYLE] = AppThemePreferences.DEFAULT_THEME_STYLE_KEY
                prefs[KEY_THEME_PRESET_ID] = AppThemePreferences.DEFAULT_PRESET_ID
                prefs.remove(KEY_THEME_ACCENT_ARGB)
                prefs.remove(KEY_THEME_BG_ARGB)
                prefs.remove(KEY_THEME_CARD_ARGB)
                prefs[KEY_THEME_CORNER_STYLE] = AppThemePreferences.DEFAULT_CORNER_STYLE_KEY
                prefs[KEY_THEME_FONT_SCALE] = 1.0f
                prefs.remove(KEY_THEME_BG_IMAGE_PATH)
                prefs[KEY_THEME_BG_DIM_PERCENT] = AppThemePreferences.DEFAULT_DIM_PERCENT
            }
        }
    }

    private fun isVelvetSelected(prefs: Preferences): Boolean =
        AppThemeStyle.fromStorageKey(prefs[KEY_THEME_STYLE]) == AppThemeStyle.VELVET_DUSK

    suspend fun addPlayTime(
        musicDeltaMs: Long,
        videoDeltaMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: java.util.TimeZone = java.util.TimeZone.getDefault(),
        dateKey: String = PlayTimeDailyHistory.todayDateKey(nowMs = nowMs, timeZone = timeZone),
    ): Unit = withContext(ioDispatcher) {
        val safeMusic = musicDeltaMs.coerceAtLeast(0L)
        val safeVideo = videoDeltaMs.coerceAtLeast(0L)
        if (safeMusic == 0L && safeVideo == 0L) return@withContext
        context.appSettingsDataStore.edit { prefs ->
            // Lifetime cumulative counters are strictly independent of daily-bucket pruning.
            if (safeMusic > 0L) {
                val current = (prefs[KEY_MUSIC_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L)
                prefs[KEY_MUSIC_PLAY_TIME_MS] = if (Long.MAX_VALUE - current < safeMusic) {
                    Long.MAX_VALUE
                } else {
                    current + safeMusic
                }
            }
            if (safeVideo > 0L) {
                val current = (prefs[KEY_VIDEO_PLAY_TIME_MS] ?: 0L).coerceAtLeast(0L)
                prefs[KEY_VIDEO_PLAY_TIME_MS] = if (Long.MAX_VALUE - current < safeVideo) {
                    Long.MAX_VALUE
                } else {
                    current + safeVideo
                }
            }
            val currentDaily = PlayTimeDailyHistory.parse(
                raw = prefs[KEY_DAILY_PLAY_TIME],
                nowMs = nowMs,
                timeZone = timeZone,
            )
            val updatedDaily = PlayTimeDailyHistory.addDelta(
                current = currentDaily,
                dateKey = dateKey,
                musicDeltaMs = safeMusic,
                videoDeltaMs = safeVideo,
                nowMs = nowMs,
                timeZone = timeZone,
            )
            val serialized = PlayTimeDailyHistory.serialize(
                entries = updatedDaily,
                nowMs = nowMs,
                timeZone = timeZone,
            )
            if (serialized.isEmpty()) {
                prefs.remove(KEY_DAILY_PLAY_TIME)
            } else {
                prefs[KEY_DAILY_PLAY_TIME] = serialized
            }
        }
    }

    private companion object {
        val KEY_IS_RTL = booleanPreferencesKey("ui_is_rtl")
        val KEY_LANGUAGE = stringPreferencesKey("ui_language")
        val KEY_MUSIC_PLAY_TIME_MS = longPreferencesKey("play_time_music_ms")
        val KEY_VIDEO_PLAY_TIME_MS = longPreferencesKey("play_time_video_ms")
        val KEY_DAILY_PLAY_TIME = stringPreferencesKey("play_time_daily_buckets")
        val KEY_SHOW_SHORT_AUDIO = booleanPreferencesKey("ui_show_short_audio")
        val KEY_SHOW_SYSTEM_HIDDEN_FILES = booleanPreferencesKey("ui_show_system_hidden_files")
        val KEY_SAF_HIDDEN_TREE_URIS = stringSetPreferencesKey("saf_hidden_tree_uris")
        val KEY_SEEK_INTERVAL_SECONDS = intPreferencesKey("playback_seek_interval_seconds")
        val KEY_THEME_STYLE = stringPreferencesKey("theme_style")
        val KEY_THEME_PRESET_ID = stringPreferencesKey("theme_preset_id")
        val KEY_THEME_ACCENT_ARGB = longPreferencesKey("theme_accent_argb")
        val KEY_THEME_BG_ARGB = longPreferencesKey("theme_bg_argb")
        val KEY_THEME_CARD_ARGB = longPreferencesKey("theme_card_argb")
        val KEY_THEME_CORNER_STYLE = stringPreferencesKey("theme_corner_style")
        val KEY_THEME_FONT_SCALE = floatPreferencesKey("theme_font_scale")
        val KEY_THEME_BG_IMAGE_PATH = stringPreferencesKey("theme_bg_image_path")
        val KEY_THEME_BG_DIM_PERCENT = intPreferencesKey("theme_bg_dim_percent")
        val KEY_VELVET_ACCENT_ARGB = longPreferencesKey("velvet_theme_accent_argb")
        val KEY_VELVET_BG_ARGB = longPreferencesKey("velvet_theme_bg_argb")
        val KEY_VELVET_CARD_ARGB = longPreferencesKey("velvet_theme_card_argb")
        val KEY_VELVET_CORNER_STYLE = stringPreferencesKey("velvet_theme_corner_style")
        val KEY_VELVET_FONT_SCALE = floatPreferencesKey("velvet_theme_font_scale")
        val KEY_VELVET_BG_IMAGE_PATH = stringPreferencesKey("velvet_theme_bg_image_path")
        val KEY_VELVET_BG_DIM_PERCENT = intPreferencesKey("velvet_theme_bg_dim_percent")
        val KEY_VELVET_MINI_PLAYER_HEART = booleanPreferencesKey("velvet_mini_player_heart_enabled")
        val KEY_ONBOARDING_PERMISSIONS_COMPLETED = booleanPreferencesKey("onboarding_permissions_completed")
        val KEY_SORT_BY = stringPreferencesKey("library_sort_by")
        val KEY_SORT_DIRECTION = stringPreferencesKey("library_sort_direction")
        val KEY_SELECTED_TAB = stringPreferencesKey("library_selected_tab")
        val KEY_IS_SHUFFLE_ENABLED = booleanPreferencesKey("playback_shuffle_enabled")
        val KEY_INCLUDE_LONG_TRACKS_IN_SHUFFLE = booleanPreferencesKey("playback_include_long_tracks_in_shuffle")
        val KEY_EXCLUDED_SHUFFLE_TRACK_IDS = stringSetPreferencesKey("playback_custom_shuffle_excluded_track_ids")
        val KEY_MINI_PLAYER_SHOW_TOTAL_DURATION = booleanPreferencesKey("mini_player_show_total_duration")
        val KEY_DEFAULT_ARTWORK_URI = stringPreferencesKey("default_artwork_uri")
        val KEY_DEFAULT_ARTWORK_VERSION = longPreferencesKey("default_artwork_version")
        val KEY_BATTERY_OPT_PROMPT_DISMISSED = booleanPreferencesKey("battery_opt_prompt_dismissed")
        val KEY_CUSTOM_HOME_TITLE = stringPreferencesKey("ui_custom_home_title")
    }
}
