package com.vplayer.feature.player

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.repository.MediaLibraryRepository
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.player.engine.EqualizerManager
import com.vplayer.core.player.engine.PlayerController
import com.vplayer.core.player.engine.SleepTimerManager
import com.vplayer.core.player.model.EqualizerPreset
import com.vplayer.core.player.model.RepeatModeState
import com.vplayer.core.player.model.SleepTimerOption
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MVVM ViewModel driving [NowPlayingScreen], real metadata loading, SAF-backed local LRC lyrics,
 * Equalizer, BassBoost, playback speed, sleep timer, and drag-reorderable queue.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val playerController: PlayerController,
    private val equalizerManager: EqualizerManager,
    private val sleepTimerManager: SleepTimerManager,
    private val mediaLibraryRepository: MediaLibraryRepository,
    private val lyricsPreferencesStore: LyricsPreferencesStore,
) : ViewModel() {

    private data class LyricsBundle(
        val lines: List<LyricLine> = emptyList(),
        val rawText: String = "",
    )

    private val audioDetailsFlow = MutableStateFlow(TrackAudioDetails())
    private val lyricsBundleFlow = MutableStateFlow(LyricsBundle())
    private val isLyricsLoadingFlow = MutableStateFlow(false)
    private val lyricsErrorFlow = MutableStateFlow<String?>(null)
    private val isHalftoneEnabledFlow = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            playerController.uiState
                .map { it.currentTrack }
                .distinctUntilChanged { old, new -> old?.id == new?.id && old?.contentUri == new?.contentUri }
                .collect { track ->
                    if (track == null) {
                        audioDetailsFlow.value = TrackAudioDetails()
                        lyricsBundleFlow.value = LyricsBundle()
                        lyricsErrorFlow.value = null
                        isLyricsLoadingFlow.value = false
                    } else {
                        audioDetailsFlow.value = TrackAudioDetails()
                        lyricsErrorFlow.value = null
                        isLyricsLoadingFlow.value = true
                        audioDetailsFlow.value = AudioTrackMetadataLoader.loadAudioDetails(appContext, track)
                        loadLyricsInternal(track)
                    }
                }
        }
    }

    private suspend fun loadLyricsInternal(track: MediaTrack) {
        isLyricsLoadingFlow.value = true
        lyricsErrorFlow.value = null

        // 1. Prefer lyrics saved directly inside the app's Room DB for this track.
        val savedRaw = mediaLibraryRepository.getTrackLyrics(track.id)?.removePrefix("\uFEFF")
        if (!savedRaw.isNullOrBlank()) {
            val parsedSaved = LrcParser.parse(savedRaw)
            if (parsedSaved.isNotEmpty()) {
                lyricsBundleFlow.value = LyricsBundle(lines = parsedSaved, rawText = savedRaw)
                isLyricsLoadingFlow.value = false
                return
            }
        }

        // 2. If the user explicitly deleted lyrics for this track, don't auto-reload embedded/sidecar files.
        if (lyricsPreferencesStore.isLyricsDismissed(track.id)) {
            lyricsBundleFlow.value = LyricsBundle()
            isLyricsLoadingFlow.value = false
            return
        }

        // 3. Legacy fallback: manual URI, SAF folders, direct folder, or embedded audio tags.
        val manualUri = lyricsPreferencesStore.getManualLrcUri(track.id)
        val safFolders = lyricsPreferencesStore.getSafFolderUris()
        val loaded = LrcParser.loadLyricsTextForTrack(
            context = appContext,
            track = track,
            manualLrcUri = manualUri,
            safFolderUris = safFolders,
        )
        lyricsBundleFlow.value = if (loaded != null) {
            LyricsBundle(lines = loaded.lines, rawText = loaded.rawText)
        } else {
            LyricsBundle()
        }
        isLyricsLoadingFlow.value = false
    }

    private data class ExtraUiState(
        val audioDetails: TrackAudioDetails,
        val lyricsLines: List<LyricLine>,
        val rawLyricsText: String,
        val isLyricsLoading: Boolean,
        val lyricsErrorMessage: String?,
        val isHalftoneEnabled: Boolean,
    )

    private val extrasFlow = combine(
        audioDetailsFlow,
        lyricsBundleFlow,
        isLyricsLoadingFlow,
        lyricsErrorFlow,
        isHalftoneEnabledFlow,
    ) { details, lyricsBundle, lyricsLoading, lyricsError, halftone ->
        ExtraUiState(
            audioDetails = details,
            lyricsLines = lyricsBundle.lines,
            rawLyricsText = lyricsBundle.rawText,
            isLyricsLoading = lyricsLoading,
            lyricsErrorMessage = lyricsError,
            isHalftoneEnabled = halftone,
        )
    }

    private val currentTrackFavoriteFlow = playerController.uiState
        .map { it.currentTrack?.id }
        .distinctUntilChanged()
        .flatMapLatest { trackId ->
            if (trackId == null) {
                flowOf(false)
            } else {
                mediaLibraryRepository.observeIsTrackFavorite(trackId)
            }
        }

    val uiState: StateFlow<PlayerScreenUiState> = combine(
        playerController.uiState,
        equalizerManager.state,
        sleepTimerManager.state,
        extrasFlow,
        currentTrackFavoriteFlow,
    ) { playerState, equalizerState, sleepTimerState, extras, isCurrentFavorite ->
        val syncedPlayerState = playerState.currentTrack?.let { current ->
            if (current.isFavorite == isCurrentFavorite) {
                playerState
            } else {
                playerState.copy(currentTrack = current.copy(isFavorite = isCurrentFavorite))
            }
        } ?: playerState
        PlayerScreenUiState(
            playerState = syncedPlayerState,
            equalizerState = equalizerState,
            sleepTimerState = sleepTimerState,
            audioDetails = extras.audioDetails,
            lyricsLines = extras.lyricsLines,
            rawLyricsText = extras.rawLyricsText,
            isLyricsLoading = extras.isLyricsLoading,
            lyricsErrorMessage = extras.lyricsErrorMessage,
            isHalftoneEnabled = extras.isHalftoneEnabled,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = PlayerScreenUiState(),
    )

    // In-app lyrics import (.lrc / .txt UTF-8), paste/edit, and delete
    fun onManualLrcPicked(uri: Uri) = onLyricsFilePicked(uri)

    fun onLyricsFilePicked(uri: Uri) {
        val currentTrack = playerController.uiState.value.currentTrack ?: return
        viewModelScope.launch {
            isLyricsLoadingFlow.value = true
            lyricsErrorFlow.value = null
            val loaded = LrcParser.readAndParseTextUri(appContext, uri)
            if (loaded != null) {
                mediaLibraryRepository.saveTrackLyrics(currentTrack.id, loaded.rawText)
                lyricsPreferencesStore.setLyricsDismissed(currentTrack.id, false)
                lyricsPreferencesStore.removeManualLrcUri(currentTrack.id)
                lyricsBundleFlow.value = LyricsBundle(lines = loaded.lines, rawText = loaded.rawText)
            } else {
                lyricsErrorFlow.value = appContext.getString(DsR.string.lyrics_pick_failed)
            }
            isLyricsLoadingFlow.value = false
        }
    }

    fun savePastedOrEditedLyrics(rawText: String) {
        val currentTrack = playerController.uiState.value.currentTrack ?: return
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) {
            lyricsErrorFlow.value = appContext.getString(DsR.string.lyrics_empty_input_error)
            return
        }
        val parsed = LrcParser.parse(cleaned)
        if (parsed.isEmpty()) {
            lyricsErrorFlow.value = appContext.getString(DsR.string.lyrics_empty_input_error)
            return
        }
        viewModelScope.launch {
            isLyricsLoadingFlow.value = true
            lyricsErrorFlow.value = null
            mediaLibraryRepository.saveTrackLyrics(currentTrack.id, cleaned)
            lyricsPreferencesStore.setLyricsDismissed(currentTrack.id, false)
            lyricsPreferencesStore.removeManualLrcUri(currentTrack.id)
            lyricsBundleFlow.value = LyricsBundle(lines = parsed, rawText = cleaned)
            isLyricsLoadingFlow.value = false
        }
    }

    fun deleteLyrics() {
        val currentTrack = playerController.uiState.value.currentTrack ?: return
        viewModelScope.launch {
            mediaLibraryRepository.deleteTrackLyrics(currentTrack.id)
            lyricsPreferencesStore.removeManualLrcUri(currentTrack.id)
            lyricsPreferencesStore.setLyricsDismissed(currentTrack.id, true)
            lyricsBundleFlow.value = LyricsBundle()
            lyricsErrorFlow.value = null
        }
    }

    fun clearLyricsError() {
        lyricsErrorFlow.value = null
    }

    fun onLyricsFolderGranted(treeUri: Uri) {
        viewModelScope.launch {
            lyricsPreferencesStore.addSafFolderUri(treeUri)
            playerController.uiState.value.currentTrack?.let { loadLyricsInternal(it) }
        }
    }

    // Transport & speed
    fun setUiVisible(visible: Boolean) = playerController.setUiVisible(visible, source = "player")
    fun clearError() = playerController.clearError()
    fun togglePlayPause() = playerController.togglePlayPause()
    fun seekTo(positionMs: Long) = playerController.seekTo(positionMs)
    fun seekForward() = playerController.seekForward()
    fun seekBackward() = playerController.seekBackward()
    fun seekForward15s() = seekForward()
    fun seekBackward15s() = seekBackward()
    fun skipToNext() = playerController.skipToNext()
    fun skipToPrevious() = playerController.skipToPrevious()
    fun toggleShuffle() = playerController.toggleShuffle()
    fun enableOrReshuffle() = playerController.enableOrReshuffle()
    fun setShuffleEnabled(enabled: Boolean) = playerController.setShuffleEnabled(enabled)
    fun setRepeatMode(mode: RepeatModeState) = playerController.setRepeatMode(mode)
    fun setTrackRepeatCount(count: Int) = playerController.setTrackRepeatCount(count)
    fun incrementTrackRepeatCount() = playerController.incrementTrackRepeatCount()
    fun decrementTrackRepeatCount() = playerController.decrementTrackRepeatCount()
    fun cycleTrackRepeatCount() = playerController.cycleTrackRepeatCount()
    fun setPlaybackSpeed(speed: Float) = playerController.setPlaybackSpeed(speed)

    // Queue management
    fun moveQueueItem(fromIndex: Int, toIndex: Int) = playerController.moveQueueItem(fromIndex, toIndex)
    fun moveQueueItemInEffectiveOrder(
        fromDisplayPos: Int,
        toDisplayPos: Int,
        rotateFromCurrent: Boolean = true,
    ) = playerController.moveQueueItemInEffectiveOrder(fromDisplayPos, toDisplayPos, rotateFromCurrent)
    fun playQueueIndex(index: Int) = playerController.playQueueIndex(index)
    fun removeQueueItem(index: Int) = playerController.removeQueueItem(index)

    // Visual & track actions
    fun toggleHalftoneFilter() {
        isHalftoneEnabledFlow.value = !isHalftoneEnabledFlow.value
    }

    fun toggleFavorite(track: MediaTrack) {
        viewModelScope.launch {
            mediaLibraryRepository.setFavorite(track.id, !track.isFavorite)
        }
    }

    // Equalizer & BassBoost
    fun setEqualizerEnabled(enabled: Boolean) = equalizerManager.setEnabled(enabled)
    fun selectEqualizerPreset(preset: EqualizerPreset) = equalizerManager.selectPreset(preset)
    fun setEqualizerBandLevel(bandIndex: Short, levelMb: Short) =
        equalizerManager.setBandLevel(bandIndex, levelMb)
    fun setBassBoostStrength(strength: Int) = equalizerManager.setBassBoostStrength(strength)

    // Sleep timer
    fun startSleepTimer(option: SleepTimerOption) = sleepTimerManager.start(option)
    fun cancelSleepTimer() = sleepTimerManager.cancel()
}
