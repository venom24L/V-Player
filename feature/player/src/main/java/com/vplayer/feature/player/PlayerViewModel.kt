package com.vplayer.feature.player

import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplayer.core.data.local.mediastore.AudioFileEditFailureKind
import com.vplayer.core.data.local.mediastore.AudioFileUpdateResult
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.repository.MediaLibraryRepository
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.player.engine.ActiveTrackPlaybackSnapshot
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val bookmarkToggleMutex = Mutex()

    data class PendingFileTitleEdit(
        val track: MediaTrack,
        val newTitle: String,
        val fontKey: String?,
        val pickedCoverUri: String? = null,
        val removeCover: Boolean = false,
        val edgeSoftness: Float? = null,
        val renameFile: Boolean = false,
    )
    data class PendingRecoverableEditAction(
        val intentSender: IntentSender,
        val track: MediaTrack,
        val newTitle: String,
        val fontKey: String?,
        val pickedCoverUri: String? = null,
        val removeCover: Boolean = false,
        val edgeSoftness: Float? = null,
        val permissionTargetUri: String? = null,
        val backupFilePath: String? = null,
        val donorTrackIds: List<Long> = emptyList(),
        val renameFile: Boolean = false,
        val pendingMetadataValues: android.content.ContentValues? = null,
        val pendingDateModifiedSec: Long = 0L,
        val pendingDateAddedSec: Long = 0L,
        val pendingExpectedTitle: String = "",
        val pendingExpectedFileName: String = "",
        val pendingExpectedSizeBytes: Long = 0L,
        val pendingClearIsPending: Boolean = false,
        val pendingWorkingFilePath: String? = null,
        val pendingBeforeLastModifiedMs: Long = 0L,
        val pendingCandidatePaths: List<String> = emptyList(),
        val pendingWriteBeforeCommit: Boolean = false,
        val lyricsText: String? = null,
    )

    private var pendingFileTitleEdit: PendingFileTitleEdit? = null
    private val _fileEditMessageResId = MutableStateFlow<Int?>(null)
    val fileEditMessageResId: StateFlow<Int?> = _fileEditMessageResId.asStateFlow()
    private val _pendingRecoverableEdit = MutableStateFlow<PendingRecoverableEditAction?>(null)
    val pendingRecoverableEdit: StateFlow<PendingRecoverableEditAction?> = _pendingRecoverableEdit.asStateFlow()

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
            mediaLibraryRepository.markTrackHasLyrics(track.id, hasLyrics = true, lyricsDismissed = false)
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

    private val currentTrackBookmarkFlow = playerController.uiState
        .map { it.currentTrack?.id }
        .distinctUntilChanged()
        .flatMapLatest { trackId ->
            if (trackId == null) {
                flowOf(null)
            } else {
                mediaLibraryRepository.observeBookmarks(trackId)
                    .map { bookmarks -> bookmarks.lastOrNull()?.positionMs }
            }
        }

    private val currentTrackOverrideFlow = playerController.uiState
        .map { it.currentTrack?.id }
        .distinctUntilChanged()
        .flatMapLatest { trackId ->
            if (trackId == null) {
                flowOf(null)
            } else {
                mediaLibraryRepository.observeTrackOverride(trackId)
            }
        }

    private data class TrackUserFlags(
        val isFavorite: Boolean = false,
        val savedBookmarkPositionMs: Long? = null,
        val trackOverride: com.vplayer.core.data.model.TrackOverride? = null,
    )

    private val currentTrackUserFlagsFlow = combine(
        currentTrackFavoriteFlow,
        currentTrackBookmarkFlow,
        currentTrackOverrideFlow,
    ) { isFavorite, savedBookmarkPositionMs, trackOverride ->
        TrackUserFlags(
            isFavorite = isFavorite,
            savedBookmarkPositionMs = savedBookmarkPositionMs,
            trackOverride = trackOverride,
        )
    }

    val uiState: StateFlow<PlayerScreenUiState> = combine(
        playerController.uiState,
        equalizerManager.state,
        sleepTimerManager.state,
        extrasFlow,
        currentTrackUserFlagsFlow,
    ) { playerState, equalizerState, sleepTimerState, extras, userFlags ->
        val syncedPlayerState = playerState.currentTrack?.let { current ->
            val override = userFlags.trackOverride
            val resolvedOriginal = current.originalTitle.ifBlank { current.title }
            val resolvedTitle = override?.customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: resolvedOriginal
            val resolvedFontKey = override?.fontKey?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedCoverPath = override?.coverPath?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedEdgeSoftness = if (resolvedCoverPath != null) {
                override?.edgeSoftness?.coerceIn(0f, 1f)
            } else {
                null
            }
            val resolvedArtUri = when {
                resolvedCoverPath != null ->
                    android.net.Uri.fromFile(java.io.File(resolvedCoverPath)).toString()
                !current.coverPath.isNullOrBlank() && current.mediaType == com.vplayer.core.data.model.MediaType.AUDIO ->
                    com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.buildUri(
                        trackId = current.id,
                        dateModifiedSec = current.dateModifiedSec,
                        contentUri = current.contentUri,
                        sizeBytes = current.sizeBytes,
                    )
                else -> current.albumArtUri
            }
            if (
                current.isFavorite == userFlags.isFavorite &&
                current.title == resolvedTitle &&
                current.fontKey == resolvedFontKey &&
                current.originalTitle == resolvedOriginal &&
                current.coverPath == resolvedCoverPath &&
                current.edgeSoftness == resolvedEdgeSoftness &&
                current.albumArtUri == resolvedArtUri
            ) {
                playerState
            } else {
                playerState.copy(
                    currentTrack = current.copy(
                        isFavorite = userFlags.isFavorite,
                        title = resolvedTitle,
                        originalTitle = resolvedOriginal,
                        fontKey = resolvedFontKey,
                        albumArtUri = resolvedArtUri,
                        coverPath = resolvedCoverPath,
                        edgeSoftness = resolvedEdgeSoftness,
                    ),
                )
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
            savedBookmarkPositionMs = userFlags.savedBookmarkPositionMs,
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
                isLyricsLoadingFlow.value = false
                embedLyricsIntoTrackFile(track = currentTrack, lyricsText = loaded.rawText)
            } else {
                lyricsErrorFlow.value = appContext.getString(DsR.string.lyrics_pick_failed)
                isLyricsLoadingFlow.value = false
            }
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
            embedLyricsIntoTrackFile(track = currentTrack, lyricsText = cleaned)
        }
    }

    private suspend fun embedLyricsIntoTrackFile(
        track: MediaTrack,
        lyricsText: String,
        writePermissionGranted: Boolean = false,
    ) {
        val latestTrack = mediaLibraryRepository.resolveLatestTrack(track)
        var playbackSnapshot = ActiveTrackPlaybackSnapshot(isActiveTrack = false)
        val result = mediaLibraryRepository.applyTrackLyricsToFile(
            track = latestTrack,
            lyricsText = lyricsText,
            beforeReplaceOriginal = {
                playbackSnapshot = playerController.pauseAndPrepareForFileEdit(latestTrack.id)
            },
            onRollbackAfterPrepare = {
                if (playbackSnapshot.isActiveTrack) {
                    playerController.reloadTrackAfterFileEdit(
                        trackId = latestTrack.id,
                        displayTitle = latestTrack.title,
                        fontKey = latestTrack.fontKey,
                        contentUri = latestTrack.contentUri,
                        dateModifiedSec = latestTrack.dateModifiedSec,
                        positionMs = playbackSnapshot.positionMs,
                        wasPlaying = playbackSnapshot.wasPlaying,
                        sizeBytes = latestTrack.sizeBytes,
                    )
                }
            },
            writePermissionGranted = writePermissionGranted,
        )
        when (result) {
            is AudioFileUpdateResult.Success -> {
                val resolvedTrackId = result.newTrackId.takeIf { it > 0L } ?: latestTrack.id
                val idOrUriChanged = resolvedTrackId != latestTrack.id || result.newContentUri != latestTrack.contentUri
                val displayTitle = latestTrack.title.ifBlank { result.newTitle }
                if (playbackSnapshot.isActiveTrack) {
                    playerController.reloadTrackAfterFileEdit(
                        trackId = latestTrack.id,
                        displayTitle = displayTitle,
                        fontKey = latestTrack.fontKey,
                        contentUri = result.newContentUri,
                        dateModifiedSec = result.newDateModifiedSec,
                        positionMs = playbackSnapshot.positionMs,
                        wasPlaying = playbackSnapshot.wasPlaying,
                        newTrackId = resolvedTrackId,
                        sizeBytes = result.newSizeBytes,
                    )
                } else if (idOrUriChanged ||
                    playerController.uiState.value.queue.any { it.id == latestTrack.id }
                ) {
                    playerController.reloadTrackAfterFileEdit(
                        trackId = latestTrack.id,
                        displayTitle = displayTitle,
                        fontKey = latestTrack.fontKey,
                        contentUri = result.newContentUri,
                        dateModifiedSec = result.newDateModifiedSec,
                        positionMs = 0L,
                        wasPlaying = false,
                        newTrackId = resolvedTrackId,
                        sizeBytes = result.newSizeBytes,
                    )
                }
                _fileEditMessageResId.value = DsR.string.lyrics_embedded_saved
            }

            is AudioFileUpdateResult.Failure -> {
                val intentSender = result.recoverableIntentSender
                if (intentSender != null) {
                    _pendingRecoverableEdit.value = PendingRecoverableEditAction(
                        intentSender = intentSender,
                        track = latestTrack,
                        newTitle = "",
                        fontKey = latestTrack.fontKey,
                        permissionTargetUri = result.permissionTargetUri,
                        backupFilePath = result.backupFilePath,
                        pendingDateModifiedSec = result.pendingDateModifiedSec,
                        pendingDateAddedSec = result.pendingDateAddedSec,
                        pendingWriteBeforeCommit = result.pendingWriteBeforeCommit,
                        lyricsText = lyricsText,
                    )
                    return
                }
                if (result.message != "File editing not available" &&
                    result.message != "AudioFileTitleUpdater unavailable"
                ) {
                    _fileEditMessageResId.value = when (result.kind) {
                        AudioFileEditFailureKind.EMPTY_NAME -> null
                        AudioFileEditFailureKind.UNSUPPORTED_FORMAT -> DsR.string.lyrics_embedded_local_only_unsupported
                        AudioFileEditFailureKind.PERMISSION_DENIED -> DsR.string.lyrics_embedded_permission_denied
                        AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED -> DsR.string.lyrics_embedded_save_failed
                    }
                }
            }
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
            val safFolders = lyricsPreferencesStore.getSafFolderUris()
            mediaLibraryRepository.scanLibraryLyrics(safFolders)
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
    fun restoreQueueItem(track: MediaTrack, rawIndex: Int, shuffleDisplayPos: Int = -1) =
        playerController.restoreQueueItem(track, rawIndex, shuffleDisplayPos)

    // Visual & track actions
    fun toggleHalftoneFilter() {
        isHalftoneEnabledFlow.value = !isHalftoneEnabledFlow.value
    }

    fun toggleFavorite(track: MediaTrack) {
        viewModelScope.launch {
            mediaLibraryRepository.setFavorite(track.id, !track.isFavorite)
        }
    }

    /**
     * Manual progress bookmark toggle:
     * - If no bookmark is saved for the active track, saves the current playback position.
     * - If a bookmark already exists, clears it.
     * Serialized with [bookmarkToggleMutex] and checked against Room directly so rapid taps
     * never race or overwrite a bookmark accidentally.
     */
    fun toggleBookmark() {
        val currentState = playerController.uiState.value
        val track = currentState.currentTrack ?: return
        val trackId = track.id
        val currentPositionMs = currentState.positionMs.coerceAtLeast(0L)
        viewModelScope.launch {
            bookmarkToggleMutex.withLock {
                val hasSavedBookmark = mediaLibraryRepository.getBookmarks(trackId).isNotEmpty()
                if (hasSavedBookmark) {
                    mediaLibraryRepository.clearTrackBookmarks(trackId)
                } else {
                    mediaLibraryRepository.saveTrackBookmark(trackId, currentPositionMs)
                }
            }
        }
    }

    fun saveTrackTitleAndFont(
        track: MediaTrack,
        customTitle: String?,
        fontKey: String?,
    ) = saveTrackAppearance(
        track = track,
        customTitle = customTitle,
        fontKey = fontKey,
        pickedCoverUri = null,
        removeCover = false,
        edgeSoftness = null,
    )

    fun saveTrackAppearance(
        track: MediaTrack,
        customTitle: String?,
        fontKey: String?,
        pickedCoverUri: String?,
        removeCover: Boolean,
        edgeSoftness: Float?,
    ) {
        val originalTitle = track.originalTitle.ifBlank { track.title }
        val displayTitle = customTitle?.trim()?.takeIf { it.isNotEmpty() } ?: originalTitle
        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }
        val coverAction = when {
            removeCover -> com.vplayer.core.data.repository.TrackCoverAction.Remove
            !pickedCoverUri.isNullOrBlank() -> com.vplayer.core.data.repository.TrackCoverAction.ReplaceWithUri(pickedCoverUri)
            else -> com.vplayer.core.data.repository.TrackCoverAction.Keep
        }
        viewModelScope.launch {
            val saved = mediaLibraryRepository.updateTrackVisualOverride(
                trackId = track.id,
                customTitle = customTitle,
                fontKey = normalizedFontKey,
                coverAction = coverAction,
                edgeSoftness = edgeSoftness,
            )
            playerController.updateTrackAppearance(
                trackId = track.id,
                displayTitle = displayTitle,
                fontKey = normalizedFontKey,
                coverPath = saved?.coverPath,
                edgeSoftness = saved?.edgeSoftness,
                clearCover = removeCover || (saved?.coverPath == null && !track.coverPath.isNullOrBlank()),
            )
        }
    }

    fun resetTrackTitleAndFont(track: MediaTrack) {
        val originalTitle = track.originalTitle.ifBlank { track.title }
        viewModelScope.launch {
            mediaLibraryRepository.resetTrackTitleAndFont(track.id)
            playerController.updateTrackMetadata(
                trackId = track.id,
                displayTitle = originalTitle,
                fontKey = null,
            )
        }
    }

    fun setPendingFileTitleEdit(
        track: MediaTrack,
        newTitle: String,
        fontKey: String?,
        pickedCoverUri: String? = null,
        removeCover: Boolean = false,
        edgeSoftness: Float? = null,
        renameFile: Boolean = false,
    ) {
        pendingFileTitleEdit = PendingFileTitleEdit(
            track = track,
            newTitle = newTitle,
            fontKey = fontKey,
            pickedCoverUri = pickedCoverUri,
            removeCover = removeCover,
            edgeSoftness = edgeSoftness,
            renameFile = renameFile,
        )
    }

    fun consumePendingFileTitleEdit(): PendingFileTitleEdit? {
        val snapshot = pendingFileTitleEdit
        pendingFileTitleEdit = null
        return snapshot
    }

    fun clearFileEditMessage() {
        _fileEditMessageResId.value = null
    }

    fun notifyFileEditPermissionCancelled() {
        _fileEditMessageResId.value = DsR.string.edit_info_file_permission_denied
    }

    fun notifyFileEditFailed() {
        _fileEditMessageResId.value = DsR.string.edit_info_file_failed
    }

    fun notifyFileEditEmptyName() {
        _fileEditMessageResId.value = DsR.string.edit_info_file_empty_name_error
    }

    fun consumePendingRecoverableEdit(): PendingRecoverableEditAction? {
        val current = _pendingRecoverableEdit.value
        _pendingRecoverableEdit.value = null
        return current
    }

    fun onRecoverableEditPermissionResult(
        granted: Boolean,
        action: PendingRecoverableEditAction,
    ) {
        if (!granted) {
            if (action.lyricsText != null) {
                _fileEditMessageResId.value = DsR.string.lyrics_embedded_permission_denied
            } else {
                notifyFileEditPermissionCancelled()
            }
            return
        }
        val targetUri = action.permissionTargetUri
        val pendingValues = action.pendingMetadataValues
        if (!action.pendingWriteBeforeCommit && pendingValues != null && !targetUri.isNullOrBlank()) {
            val coverChangedInFile = action.removeCover || !action.pickedCoverUri.isNullOrBlank()
            val normalizedFontKey = action.fontKey?.trim()?.takeIf { it.isNotEmpty() }
            val resolvedSoftness = if (action.removeCover) null else action.edgeSoftness?.coerceIn(0f, 1f)?.takeIf { it > 0.005f }
            viewModelScope.launch {
                val result = mediaLibraryRepository.retryPendingFileEditMetadata(
                    track = action.track,
                    targetUri = targetUri,
                    pendingValues = pendingValues,
                    fontKey = normalizedFontKey,
                    coverChangedInFile = coverChangedInFile,
                    removeCover = action.removeCover,
                    edgeSoftness = action.edgeSoftness,
                    originalDateAddedSec = action.pendingDateAddedSec,
                    originalDateModifiedSec = action.pendingDateModifiedSec,
                    clearPending = action.pendingClearIsPending,
                    expectedTitle = action.pendingExpectedTitle,
                    expectedFileName = action.pendingExpectedFileName,
                    expectedSizeBytes = action.pendingExpectedSizeBytes,
                    backupFilePath = action.backupFilePath,
                    workingFilePath = action.pendingWorkingFilePath,
                    beforeLastModifiedMs = action.pendingBeforeLastModifiedMs,
                    candidatePaths = action.pendingCandidatePaths,
                    donorTrackIds = action.donorTrackIds,
                )
                when (result) {
                    is AudioFileUpdateResult.Success -> {
                        val resolvedTrackId = result.newTrackId.takeIf { it > 0L } ?: action.track.id
                        val isActive = playerController.uiState.value.currentTrack?.id == action.track.id
                        playerController.reloadTrackAfterFileEdit(
                            trackId = action.track.id,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            contentUri = result.newContentUri,
                            dateModifiedSec = result.newDateModifiedSec,
                            positionMs = if (isActive) playerController.uiState.value.positionMs else 0L,
                            wasPlaying = isActive && playerController.uiState.value.isPlaying,
                            newTrackId = resolvedTrackId,
                            sizeBytes = result.newSizeBytes,
                        )
                        if (coverChangedInFile) {
                            playerController.updateTrackAppearance(
                                trackId = resolvedTrackId,
                                displayTitle = result.newTitle,
                                fontKey = normalizedFontKey,
                                coverPath = null,
                                edgeSoftness = resolvedSoftness,
                                clearCover = true,
                                preserveEdgeSoftness = !action.removeCover,
                            )
                        } else if (action.edgeSoftness != null) {
                            playerController.updateTrackAppearance(
                                trackId = resolvedTrackId,
                                displayTitle = result.newTitle,
                                fontKey = normalizedFontKey,
                                coverPath = action.track.coverPath,
                                edgeSoftness = resolvedSoftness,
                                clearCover = false,
                            )
                        }
                        _fileEditMessageResId.value = DsR.string.edit_info_file_updated
                    }
                    is AudioFileUpdateResult.Failure -> {
                        val retrySender = result.recoverableIntentSender
                        if (retrySender != null) {
                            _pendingRecoverableEdit.value = action.copy(
                                intentSender = retrySender,
                                permissionTargetUri = result.permissionTargetUri ?: targetUri,
                                pendingMetadataValues = result.pendingMetadataValues ?: pendingValues,
                                backupFilePath = result.backupFilePath ?: action.backupFilePath,
                                pendingWorkingFilePath = result.pendingWorkingFilePath ?: action.pendingWorkingFilePath,
                                pendingWriteBeforeCommit = result.pendingWriteBeforeCommit,
                            )
                            return@launch
                        }
                        _fileEditMessageResId.value = when (result.kind) {
                            AudioFileEditFailureKind.EMPTY_NAME -> DsR.string.edit_info_file_empty_name_error
                            AudioFileEditFailureKind.UNSUPPORTED_FORMAT -> DsR.string.edit_info_file_unsupported_format
                            AudioFileEditFailureKind.PERMISSION_DENIED -> DsR.string.edit_info_file_permission_denied
                            AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED -> DsR.string.edit_info_file_failed
                        }
                    }
                }
            }
            return
        }
        if (!action.pendingWriteBeforeCommit && !action.backupFilePath.isNullOrBlank() && !targetUri.isNullOrBlank()) {
            viewModelScope.launch {
                val restored = mediaLibraryRepository.restoreFileEditBackup(
                    backupFilePath = action.backupFilePath,
                    targetUri = targetUri,
                    originalFileName = "",
                    originalTitle = action.track.originalTitle.ifBlank { action.track.title },
                    isSafTrack = action.track.source == MediaTrackSource.SAF_HIDDEN,
                )
                if (restored) {
                    val parsedId = runCatching { ContentUris.parseId(Uri.parse(targetUri)) }.getOrNull()
                    val resolvedTrackId = parsedId?.takeIf { it > 0L } ?: action.track.id
                    val allDonors = (action.donorTrackIds + action.track.id)
                        .filter { it > 0L && it != resolvedTrackId }
                        .distinct()
                    if (allDonors.isNotEmpty()) {
                        mediaLibraryRepository.reconcileRenamedTrackInDb(
                            oldTrackIds = allDonors,
                            newTrackId = resolvedTrackId,
                            newUri = targetUri,
                        )
                    }
                    playerController.reloadTrackAfterFileEdit(
                        trackId = action.track.id,
                        displayTitle = action.track.title,
                        fontKey = action.track.fontKey,
                        contentUri = targetUri,
                        dateModifiedSec = action.track.dateModifiedSec.takeIf { it > 0L }
                            ?: (System.currentTimeMillis() / 1000L),
                        positionMs = 0L,
                        wasPlaying = false,
                        newTrackId = resolvedTrackId,
                        sizeBytes = action.track.sizeBytes,
                    )
                }
                _fileEditMessageResId.value = if (action.lyricsText != null) {
                    DsR.string.lyrics_embedded_save_failed
                } else {
                    DsR.string.edit_info_file_failed
                }
            }
            return
        }
        val parsedId = targetUri?.let { uriStr ->
            runCatching { ContentUris.parseId(Uri.parse(uriStr)) }.getOrNull()
        }?.takeIf { it > 0L }
        val retryTrack = action.track.copy(
            id = parsedId ?: action.track.id,
            contentUri = targetUri ?: action.track.contentUri,
        )
        if (action.lyricsText != null) {
            viewModelScope.launch {
                embedLyricsIntoTrackFile(
                    track = retryTrack,
                    lyricsText = action.lyricsText,
                    writePermissionGranted = true,
                )
            }
            return
        }
        val retryDonorIds = (action.donorTrackIds + action.track.id)
            .filter { it > 0L && it != retryTrack.id }
            .distinct()
        applyTrackTitleToFile(
            track = retryTrack,
            newTitle = action.newTitle,
            fontKey = action.fontKey,
            pickedCoverUri = action.pickedCoverUri,
            removeCover = action.removeCover,
            edgeSoftness = action.edgeSoftness,
            donorTrackIds = retryDonorIds,
            renameFile = action.renameFile,
            writePermissionGranted = action.pendingWriteBeforeCommit,
        )
    }

    fun applyTrackTitleToFile(
        track: MediaTrack,
        newTitle: String,
        fontKey: String?,
        pickedCoverUri: String? = null,
        removeCover: Boolean = false,
        edgeSoftness: Float? = null,
        donorTrackIds: List<Long> = emptyList(),
        renameFile: Boolean = false,
        writePermissionGranted: Boolean = false,
    ) {
        val cleanTitle = newTitle.trim()
        val coverChangedInFile = removeCover || !pickedCoverUri.isNullOrBlank()
        if (cleanTitle.isEmpty() && !coverChangedInFile) {
            _fileEditMessageResId.value = DsR.string.edit_info_file_empty_name_error
            return
        }
        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedSoftness = if (removeCover) null else edgeSoftness?.coerceIn(0f, 1f)?.takeIf { it > 0.005f }
        viewModelScope.launch {
            val latestTrack = mediaLibraryRepository.resolveLatestTrack(track)
            val allDonorIds = (donorTrackIds + track.id)
                .filter { it > 0L && it != latestTrack.id }
                .distinct()
            var playbackSnapshot = ActiveTrackPlaybackSnapshot(isActiveTrack = false)
            val result = mediaLibraryRepository.applyTrackTitleToFile(
                track = latestTrack,
                newTitle = cleanTitle,
                fontKey = normalizedFontKey,
                beforeReplaceOriginal = {
                    val activeId = playerController.uiState.value.currentTrack?.id
                    val targetPauseId = if (activeId != null && activeId in allDonorIds) activeId else latestTrack.id
                    playbackSnapshot = playerController.pauseAndPrepareForFileEdit(targetPauseId)
                },
                onRollbackAfterPrepare = {
                    if (playbackSnapshot.isActiveTrack) {
                        playerController.reloadTrackAfterFileEdit(
                            trackId = latestTrack.id,
                            displayTitle = latestTrack.title,
                            fontKey = latestTrack.fontKey,
                            contentUri = latestTrack.contentUri,
                            dateModifiedSec = latestTrack.dateModifiedSec,
                            positionMs = playbackSnapshot.positionMs,
                            wasPlaying = playbackSnapshot.wasPlaying,
                            sizeBytes = latestTrack.sizeBytes,
                        )
                    }
                },
                pickedCoverUri = pickedCoverUri,
                removeCover = removeCover,
                edgeSoftness = edgeSoftness,
                donorTrackIds = allDonorIds,
                renameFile = renameFile,
                writePermissionGranted = writePermissionGranted,
            )
            when (result) {
                is AudioFileUpdateResult.Success -> {
                    val resolvedTrackId = result.newTrackId.takeIf { it > 0L } ?: latestTrack.id
                    val idOrUriChanged = resolvedTrackId != latestTrack.id || result.newContentUri != latestTrack.contentUri
                    if (playbackSnapshot.isActiveTrack) {
                        val reloadSourceId = playerController.uiState.value.currentTrack?.id
                            ?.takeIf { it == latestTrack.id || it in allDonorIds }
                            ?: latestTrack.id
                        playerController.reloadTrackAfterFileEdit(
                            trackId = reloadSourceId,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            contentUri = result.newContentUri,
                            dateModifiedSec = result.newDateModifiedSec,
                            positionMs = playbackSnapshot.positionMs,
                            wasPlaying = playbackSnapshot.wasPlaying,
                            newTrackId = resolvedTrackId,
                            sizeBytes = result.newSizeBytes,
                        )
                    } else if (idOrUriChanged ||
                        playerController.uiState.value.queue.any { it.id == latestTrack.id || it.id in allDonorIds }
                    ) {
                        playerController.reloadTrackAfterFileEdit(
                            trackId = latestTrack.id,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            contentUri = result.newContentUri,
                            dateModifiedSec = result.newDateModifiedSec,
                            positionMs = 0L,
                            wasPlaying = false,
                            newTrackId = resolvedTrackId,
                            sizeBytes = result.newSizeBytes,
                        )
                        for (donorId in allDonorIds) {
                            if (donorId != latestTrack.id) {
                                playerController.reloadTrackAfterFileEdit(
                                    trackId = donorId,
                                    displayTitle = result.newTitle,
                                    fontKey = normalizedFontKey,
                                    contentUri = result.newContentUri,
                                    dateModifiedSec = result.newDateModifiedSec,
                                    positionMs = 0L,
                                    wasPlaying = false,
                                    newTrackId = resolvedTrackId,
                                    sizeBytes = result.newSizeBytes,
                                )
                            }
                        }
                    }
                    if (coverChangedInFile) {
                        playerController.updateTrackAppearance(
                            trackId = resolvedTrackId,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            coverPath = null,
                            edgeSoftness = resolvedSoftness,
                            clearCover = true,
                            preserveEdgeSoftness = !removeCover,
                        )
                    } else if (edgeSoftness != null) {
                        playerController.updateTrackAppearance(
                            trackId = resolvedTrackId,
                            displayTitle = result.newTitle,
                            fontKey = normalizedFontKey,
                            coverPath = latestTrack.coverPath,
                            edgeSoftness = resolvedSoftness,
                            clearCover = false,
                        )
                    }
                    _fileEditMessageResId.value = DsR.string.edit_info_file_updated
                }

                is AudioFileUpdateResult.Failure -> {
                    val intentSender = result.recoverableIntentSender
                    if (intentSender != null) {
                        _pendingRecoverableEdit.value = PendingRecoverableEditAction(
                            intentSender = intentSender,
                            track = latestTrack,
                            newTitle = cleanTitle,
                            fontKey = normalizedFontKey,
                            pickedCoverUri = pickedCoverUri,
                            removeCover = removeCover,
                            edgeSoftness = edgeSoftness,
                            permissionTargetUri = result.permissionTargetUri,
                            backupFilePath = result.backupFilePath,
                            donorTrackIds = allDonorIds,
                            renameFile = renameFile,
                            pendingMetadataValues = result.pendingMetadataValues,
                            pendingDateModifiedSec = result.pendingDateModifiedSec,
                            pendingDateAddedSec = result.pendingDateAddedSec,
                            pendingExpectedTitle = result.pendingExpectedTitle,
                            pendingExpectedFileName = result.pendingExpectedFileName,
                            pendingExpectedSizeBytes = result.pendingExpectedSizeBytes,
                            pendingClearIsPending = result.pendingClearIsPending,
                            pendingWorkingFilePath = result.pendingWorkingFilePath,
                            pendingBeforeLastModifiedMs = result.pendingBeforeLastModifiedMs,
                            pendingCandidatePaths = result.pendingCandidatePaths,
                            pendingWriteBeforeCommit = result.pendingWriteBeforeCommit,
                        )
                        return@launch
                    }
                    _fileEditMessageResId.value = when (result.kind) {
                        AudioFileEditFailureKind.EMPTY_NAME -> DsR.string.edit_info_file_empty_name_error
                        AudioFileEditFailureKind.UNSUPPORTED_FORMAT -> DsR.string.edit_info_file_unsupported_format
                        AudioFileEditFailureKind.PERMISSION_DENIED -> DsR.string.edit_info_file_permission_denied
                        AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED -> DsR.string.edit_info_file_failed
                    }
                }
            }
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
