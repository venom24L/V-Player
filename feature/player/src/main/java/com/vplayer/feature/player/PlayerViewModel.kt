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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MVVM ViewModel driving [NowPlayingScreen], real metadata loading, SAF-backed local LRC lyrics,
 * Equalizer, BassBoost, playback speed, sleep timer, and drag-reorderable queue.
 */
@HiltViewModel
class PlayerViewModel @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val playerController: PlayerController,
    private val equalizerManager: EqualizerManager,
    private val sleepTimerManager: SleepTimerManager,
    private val mediaLibraryRepository: MediaLibraryRepository,
    private val lyricsPreferencesStore: LyricsPreferencesStore,
) : ViewModel() {

    private val audioDetailsFlow = MutableStateFlow(TrackAudioDetails())
    private val lyricsFlow = MutableStateFlow<List<LyricLine>>(emptyList())
    private val isLyricsLoadingFlow = MutableStateFlow(false)
    private val lyricsErrorFlow = MutableStateFlow<String?>(null)
    private val isHalftoneEnabledFlow = MutableStateFlow(true)

    init {
        viewModelScope.launch {
            playerController.uiState
                .map { it.currentTrack }
                .distinctUntilChanged { old, new -> old?.id == new?.id && old?.contentUri == new?.contentUri }
                .collect { track ->
                    if (track == null) {
                        audioDetailsFlow.value = TrackAudioDetails()
                        lyricsFlow.value = emptyList()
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
        val manualUri = lyricsPreferencesStore.getManualLrcUri(track.id)
        val safFolders = lyricsPreferencesStore.getSafFolderUris()
        lyricsFlow.value = LrcParser.loadLyricsForTrack(
            context = appContext,
            track = track,
            manualLrcUri = manualUri,
            safFolderUris = safFolders,
        )
        isLyricsLoadingFlow.value = false
    }

    private data class ExtraUiState(
        val audioDetails: TrackAudioDetails,
        val lyricsLines: List<LyricLine>,
        val isLyricsLoading: Boolean,
        val lyricsErrorMessage: String?,
        val isHalftoneEnabled: Boolean,
    )

    private val extrasFlow = combine(
        audioDetailsFlow,
        lyricsFlow,
        isLyricsLoadingFlow,
        lyricsErrorFlow,
        isHalftoneEnabledFlow,
    ) { details, lyrics, lyricsLoading, lyricsError, halftone ->
        ExtraUiState(details, lyrics, lyricsLoading, lyricsError, halftone)
    }

    val uiState: StateFlow<PlayerScreenUiState> = combine(
        playerController.uiState,
        equalizerManager.state,
        sleepTimerManager.state,
        extrasFlow,
    ) { playerState, equalizerState, sleepTimerState, extras ->
        PlayerScreenUiState(
            playerState = playerState,
            equalizerState = equalizerState,
            sleepTimerState = sleepTimerState,
            audioDetails = extras.audioDetails,
            lyricsLines = extras.lyricsLines,
            isLyricsLoading = extras.isLyricsLoading,
            lyricsErrorMessage = extras.lyricsErrorMessage,
            isHalftoneEnabled = extras.isHalftoneEnabled,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = PlayerScreenUiState(),
    )

    // SAF lyrics selection & persistent folder grants
    fun onManualLrcPicked(uri: Uri) {
        val currentTrack = playerController.uiState.value.currentTrack ?: return
        viewModelScope.launch {
            isLyricsLoadingFlow.value = true
            lyricsErrorFlow.value = null
            val parsed = LrcParser.readAndParseUri(appContext, uri)
            if (parsed.isNotEmpty()) {
                lyricsPreferencesStore.saveManualLrcUri(currentTrack.id, uri)
                lyricsFlow.value = parsed
            } else {
                lyricsErrorFlow.value = appContext.getString(DsR.string.lyrics_pick_failed)
            }
            isLyricsLoadingFlow.value = false
        }
    }

    fun onLyricsFolderGranted(treeUri: Uri) {
        viewModelScope.launch {
            lyricsPreferencesStore.addSafFolderUri(treeUri)
            playerController.uiState.value.currentTrack?.let { loadLyricsInternal(it) }
        }
    }

    // Transport & speed
    fun setUiVisible(visible: Boolean) = playerController.setUiVisible(visible)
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
    fun setRepeatMode(mode: RepeatModeState) = playerController.setRepeatMode(mode)
    fun setPlaybackSpeed(speed: Float) = playerController.setPlaybackSpeed(speed)

    // Queue management
    fun moveQueueItem(fromIndex: Int, toIndex: Int) = playerController.moveQueueItem(fromIndex, toIndex)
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
