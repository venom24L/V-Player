package com.vplayer.core.player.engine

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.player.model.PlaybackErrorCode
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.model.RepeatModeState
import com.vplayer.core.player.service.PlaybackService
import java.io.FileNotFoundException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Main-thread-safe MediaController client connected lazily to [PlaybackService].
 * - UI position ticks run ONLY when UI is visible AND playback is active.
 * - Handles OFF / ALL / ONE repeat boundary behavior cleanly.
 * - Supports playback speed 0.5x..2.0x with natural pitch (pitch = 1.0f), persisted in DataStore.
 * - Applies [PlaybackResumePolicy] when starting long tracks (> 5 min).
 */
@Singleton
class Media3PlayerController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val preferencesStore: AudioEffectsPreferencesStore,
    private val appPreferencesStore: AppPreferencesStore,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PlayerController {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var positionTickerJob: Job? = null
    private var isUiVisible: Boolean = false

    private val _uiState = MutableStateFlow(PlayerUiState())
    override val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    init {
        controllerScope.launch {
            val savedSpeed = preferencesStore.getSavedPreferences().playbackSpeed
            _uiState.update { it.copy(playbackSpeed = savedSpeed) }
        }
        controllerScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.seekIntervalSeconds }
                .distinctUntilChanged()
                .collect { seconds ->
                    _uiState.update { it.copy(seekIntervalSeconds = seconds) }
                }
        }
    }

    private val mediaControllerListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            syncFromController()
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) = syncFromController()
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                _uiState.update { it.copy(errorMessage = null, errorCode = null) }
            }
            syncFromController()
            updatePositionTicker()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = syncFromController()
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = syncFromController()
        override fun onRepeatModeChanged(repeatMode: Int) = syncFromController()
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
            syncFromController()

        override fun onPlayerError(error: PlaybackException) {
            _uiState.update { state ->
                state.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = error.localizedMessage,
                    errorCode = error.toPlaybackErrorCode(),
                )
            }
            stopPositionTicker()
        }
    }

    override fun playTrack(track: MediaTrack, queue: List<MediaTrack>) {
        val effectiveQueue = if (queue.isEmpty()) listOf(track) else queue
        val startIndex = effectiveQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        val resumeStartPositionMs = if (track.mediaType == MediaType.VIDEO) {
            PlaybackResumePolicy.resolveVideoStartPosition(
                durationMs = track.durationMs,
                lastPlayedPositionMs = track.lastPlayedPositionMs,
            )
        } else {
            PlaybackResumePolicy.resolveStartPosition(
                durationMs = track.durationMs,
                lastPlayedPositionMs = track.lastPlayedPositionMs,
            )
        }

        val isDifferentTrack = _uiState.value.currentTrack?.id != track.id
        _uiState.update {
            it.copy(
                currentTrack = track,
                queue = effectiveQueue,
                positionMs = resumeStartPositionMs,
                durationMs = track.durationMs,
                trackRepeatCount = if (isDifferentTrack) {
                    TrackRepeatController.DEFAULT_COUNT
                } else {
                    it.trackRepeatCount
                },
                errorMessage = null,
                errorCode = null,
            )
        }

        withControllerOnMain { controller ->
            val items = effectiveQueue.map { it.toMediaItem() }
            controller.setMediaItems(items, startIndex, resumeStartPositionMs)
            controller.prepare()
            controller.play()
        }
    }

    override fun togglePlayPause() {
        withControllerOnMain { controller ->
            if (controller.isPlaying) {
                controller.pause()
            } else {
                if (controller.playbackState == Player.STATE_ENDED) {
                    controller.seekTo(0L)
                }
                controller.play()
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        withControllerOnMain { controller ->
            val maxDuration = controller.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                ?: _uiState.value.durationMs
            val clamped = if (maxDuration > 0L) {
                positionMs.coerceIn(0L, maxDuration)
            } else {
                positionMs.coerceAtLeast(0L)
            }
            controller.seekTo(clamped)
            syncFromController()
        }
    }

    private val seekStepMs: Long
        get() = AppPreferences.clampSeekIntervalSeconds(_uiState.value.seekIntervalSeconds) * 1_000L

    override fun seekForward() {
        val currentPos = mediaController?.currentPosition ?: _uiState.value.positionMs
        seekTo(currentPos + seekStepMs)
    }

    override fun seekBackward() {
        val currentPos = mediaController?.currentPosition ?: _uiState.value.positionMs
        seekTo((currentPos - seekStepMs).coerceAtLeast(0L))
    }

    override fun seekForward15s() = seekForward()

    override fun seekBackward15s() = seekBackward()

    override fun skipToNext() {
        withControllerOnMain { controller ->
            if (controller.mediaItemCount == 0) return@withControllerOnMain
            val command = SessionCommand(PlaybackService.COMMAND_SKIP_NEXT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                controller.sendCustomCommand(command, Bundle.EMPTY)
                syncFromController()
                return@withControllerOnMain
            }
            val queueSize = controller.mediaItemCount
            val currentIndex = controller.currentMediaItemIndex
            val decision = TransportNavigationResolver.resolveSkipNext(
                currentIndex = currentIndex,
                queueSize = queueSize,
                repeatMode = controller.repeatMode.toRepeatModeState(),
                nextIndexInOrder = (currentIndex + 1).takeIf { it < queueSize },
                firstIndexInOrder = 0,
            )
            if (decision is TransportNavigationAction.SeekToIndex) {
                controller.seekToDefaultPosition(decision.index)
                if (!controller.isPlaying && controller.playbackState == Player.STATE_READY) {
                    controller.play()
                }
                syncFromController()
            }
        }
    }

    override fun skipToPrevious() {
        withControllerOnMain { controller ->
            if (controller.mediaItemCount == 0) return@withControllerOnMain
            val command = SessionCommand(PlaybackService.COMMAND_SKIP_PREVIOUS, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                controller.sendCustomCommand(command, Bundle.EMPTY)
                syncFromController()
                return@withControllerOnMain
            }
            val queueSize = controller.mediaItemCount
            val currentIndex = controller.currentMediaItemIndex
            when (
                val decision = TransportNavigationResolver.resolveSkipPrevious(
                    currentIndex = currentIndex,
                    queueSize = queueSize,
                    positionMs = controller.currentPosition,
                    repeatMode = controller.repeatMode.toRepeatModeState(),
                    previousIndexInOrder = (currentIndex - 1).takeIf { it >= 0 },
                    lastIndexInOrder = queueSize - 1,
                )
            ) {
                is TransportNavigationAction.SeekToIndex -> controller.seekToDefaultPosition(decision.index)
                TransportNavigationAction.RestartCurrent -> controller.seekTo(0L)
                TransportNavigationAction.None -> return@withControllerOnMain
            }
            syncFromController()
        }
    }

    override fun setRepeatMode(mode: RepeatModeState) {
        _uiState.update { it.copy(repeatMode = mode) }
        withControllerOnMain { controller ->
            controller.repeatMode = mode.toMedia3RepeatMode()
            syncFromController()
        }
    }

    override fun setTrackRepeatCount(count: Int) {
        val normalized = TrackRepeatController.normalize(count)
        _uiState.update { it.copy(trackRepeatCount = normalized) }
        withControllerOnMain { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_SET_REPEAT_COUNT, Bundle.EMPTY)
            val args = Bundle().apply { putInt(PlaybackService.EXTRA_REPEAT_COUNT, normalized) }
            if (controller.isSessionCommandAvailable(command)) {
                controller.sendCustomCommand(command, args)
            } else {
                controller.repeatMode = if (normalized == TrackRepeatController.INFINITE_COUNT ||
                    normalized > TrackRepeatController.DEFAULT_COUNT
                ) {
                    Player.REPEAT_MODE_ONE
                } else {
                    Player.REPEAT_MODE_ALL
                }
            }
            syncFromController()
        }
    }

    override fun incrementTrackRepeatCount() {
        val temp = TrackRepeatController(_uiState.value.trackRepeatCount)
        val next = temp.increment()
        _uiState.update { it.copy(trackRepeatCount = next) }
        withControllerOnMain { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_INCREMENT_REPEAT_COUNT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                controller.sendCustomCommand(command, Bundle.EMPTY)
            }
            syncFromController()
        }
    }

    override fun decrementTrackRepeatCount() {
        val temp = TrackRepeatController(_uiState.value.trackRepeatCount)
        val next = temp.decrement()
        _uiState.update { it.copy(trackRepeatCount = next) }
        withControllerOnMain { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_DECREMENT_REPEAT_COUNT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                controller.sendCustomCommand(command, Bundle.EMPTY)
            }
            syncFromController()
        }
    }

    override fun cycleTrackRepeatCount() {
        val temp = TrackRepeatController(_uiState.value.trackRepeatCount)
        val next = temp.cycleNotificationRepeat()
        _uiState.update { it.copy(trackRepeatCount = next) }
        withControllerOnMain { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_CYCLE_NOTIFICATION_REPEAT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                controller.sendCustomCommand(command, Bundle.EMPTY)
            }
            syncFromController()
        }
    }

    override fun toggleShuffle() {
        withControllerOnMain { controller ->
            controller.shuffleModeEnabled = !controller.shuffleModeEnabled
            syncFromController()
        }
    }

    override fun setShuffleEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isShuffleEnabled = enabled) }
        withControllerOnMain { controller ->
            controller.shuffleModeEnabled = enabled
            syncFromController()
        }
    }

    override fun setPlaybackSpeed(speed: Float) {
        val normalizedSpeed = PlaybackTuningMath.normalizePlaybackSpeed(speed)
        _uiState.update { it.copy(playbackSpeed = normalizedSpeed) }
        controllerScope.launch(ioDispatcher) {
            preferencesStore.savePlaybackSpeed(normalizedSpeed)
        }
        withControllerOnMain { controller ->
            // Explicitly keep pitch = 1.0f so voice timbre remains natural at every speed.
            controller.setPlaybackParameters(
                PlaybackParameters(normalizedSpeed, PlaybackTuningMath.DEFAULT_PITCH),
            )
            syncFromController()
        }
    }

    override fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val currentQueue = _uiState.value.queue
        if (fromIndex == toIndex ||
            fromIndex !in currentQueue.indices ||
            toIndex !in currentQueue.indices
        ) {
            return
        }

        val updated = currentQueue.toMutableList().apply {
            val moved = removeAt(fromIndex)
            add(toIndex, moved)
        }
        _uiState.update { it.copy(queue = updated) }

        withControllerOnMain { controller ->
            if (fromIndex < controller.mediaItemCount && toIndex < controller.mediaItemCount) {
                controller.moveMediaItem(fromIndex, toIndex)
            }
            syncFromController()
        }
    }

    override fun playQueueIndex(index: Int) {
        val currentQueue = _uiState.value.queue
        if (index !in currentQueue.indices) return
        val target = currentQueue[index]
        val isDifferentTrack = _uiState.value.currentTrack?.id != target.id
        _uiState.update {
            it.copy(
                currentTrack = target,
                positionMs = 0L,
                durationMs = target.durationMs,
                trackRepeatCount = if (isDifferentTrack) {
                    TrackRepeatController.DEFAULT_COUNT
                } else {
                    it.trackRepeatCount
                },
                errorMessage = null,
                errorCode = null,
            )
        }
        withControllerOnMain { controller ->
            if (index < controller.mediaItemCount) {
                controller.seekToDefaultPosition(index)
                controller.prepare()
                controller.play()
                syncFromController()
            }
        }
    }

    override fun removeQueueItem(index: Int) {
        val currentQueue = _uiState.value.queue
        if (index !in currentQueue.indices) return
        val updated = currentQueue.toMutableList().apply { removeAt(index) }
        _uiState.update { it.copy(queue = updated) }

        withControllerOnMain { controller ->
            if (index < controller.mediaItemCount) {
                controller.removeMediaItem(index)
            }
            syncFromController()
        }
    }

    override fun setUiVisible(visible: Boolean) {
        if (isUiVisible == visible) return
        isUiVisible = visible
        if (visible) {
            syncFromController()
        }
        updatePositionTicker()
    }

    override fun attachVideoPlayerSink(onPlayerReady: (Player?) -> Unit) {
        if (mediaController != null) {
            onPlayerReady(mediaController)
        } else {
            withControllerOnMain { controller ->
                onPlayerReady(controller)
            }
        }
    }

    override fun clearError() {
        _uiState.update { it.copy(errorMessage = null, errorCode = null) }
    }

    override fun release() {
        stopPositionTicker()
        mediaController?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        mediaController = null
        controllerScope.cancel()
        _uiState.value = PlayerUiState()
    }

    private fun withControllerOnMain(action: (MediaController) -> Unit) {
        val existing = mediaController
        if (existing != null) {
            controllerScope.launch { action(existing) }
            return
        }

        val future = controllerFuture ?: SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java),
        ).let { token ->
            MediaController.Builder(context, token)
                .setListener(mediaControllerListener)
                .buildAsync()
                .also {
                    controllerFuture = it
                }
        }

        future.addListener(
            {
                runCatching { future.get() }.onSuccess { controller ->
                    if (mediaController == null) {
                        mediaController = controller
                        controller.addListener(playerListener)
                    }
                    action(controller)
                    syncFromController()
                    updatePositionTicker()
                }.onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            errorMessage = throwable.localizedMessage,
                            errorCode = PlaybackErrorCode.CONNECTION_FAILED,
                        )
                    }
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private fun syncFromController() {
        val controller = mediaController ?: return
        val currentQueue = _uiState.value.queue
        val currentMediaId = controller.currentMediaItem?.mediaId?.toLongOrNull()
        val resolvedTrack = currentQueue.firstOrNull { it.id == currentMediaId }
            ?: currentQueue.getOrNull(controller.currentMediaItemIndex)
        val durationMs = controller.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: resolvedTrack?.durationMs
            ?: 0L

        val reportedRepeatCount = controller.sessionExtras.getInt(
            PlaybackService.EXTRA_REPEAT_COUNT,
            TrackRepeatController.DEFAULT_COUNT,
        )
        val reportedShuffleOrder = if (controller.shuffleModeEnabled) {
            controller.sessionExtras
                .getIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER)
                ?.toList()
                .orEmpty()
        } else {
            emptyList()
        }

        _uiState.update { state ->
            state.copy(
                currentTrack = resolvedTrack,
                isPlaying = controller.isPlaying,
                isBuffering = controller.playbackState == Player.STATE_BUFFERING,
                positionMs = controller.currentPosition.coerceAtLeast(0L),
                durationMs = durationMs,
                playbackSpeed = PlaybackTuningMath.normalizePlaybackSpeed(
                    controller.playbackParameters.speed,
                ),
                repeatMode = controller.repeatMode.toRepeatModeState(),
                isShuffleEnabled = controller.shuffleModeEnabled,
                shuffleOrder = reportedShuffleOrder,
                trackRepeatCount = TrackRepeatController.normalize(reportedRepeatCount),
                errorMessage = state.errorMessage,
                errorCode = state.errorCode,
            )
        }
    }

    private fun updatePositionTicker() {
        val shouldTick = isUiVisible && mediaController?.isPlaying == true
        if (shouldTick) {
            if (positionTickerJob?.isActive == true) return
            positionTickerJob = controllerScope.launch {
                while (isActive) {
                    val controller = mediaController ?: break
                    if (!controller.isPlaying || !isUiVisible) break
                    _uiState.update { state ->
                        val durationMs = controller.duration
                            .takeIf { it > 0L && it != C.TIME_UNSET }
                            ?: state.durationMs
                        state.copy(
                            positionMs = controller.currentPosition.coerceAtLeast(0L),
                            durationMs = durationMs,
                        )
                    }
                    delay(UI_POSITION_POLL_INTERVAL_MS)
                }
            }
        } else {
            stopPositionTicker()
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    private fun Int.toRepeatModeState(): RepeatModeState = when (this) {
        Player.REPEAT_MODE_ONE -> RepeatModeState.ONE
        Player.REPEAT_MODE_ALL -> RepeatModeState.ALL
        else -> RepeatModeState.OFF
    }

    private fun RepeatModeState.toMedia3RepeatMode(): Int = when (this) {
        RepeatModeState.OFF -> Player.REPEAT_MODE_OFF
        RepeatModeState.ONE -> Player.REPEAT_MODE_ONE
        RepeatModeState.ALL -> Player.REPEAT_MODE_ALL
    }

    private fun PlaybackException.toPlaybackErrorCode(): PlaybackErrorCode = when {
        errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            cause is FileNotFoundException ||
            cause?.cause is FileNotFoundException -> PlaybackErrorCode.FILE_NOT_FOUND

        errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
            errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> PlaybackErrorCode.UNSUPPORTED_OR_CORRUPTED

        else -> PlaybackErrorCode.GENERIC
    }

    private fun MediaTrack.toMediaItem(): MediaItem {
        val extras = Bundle().apply {
            putString(PlaybackService.EXTRA_MEDIA_TYPE, mediaType.name)
        }
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(Uri.parse(contentUri))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setArtworkUri(albumArtUri?.let(Uri::parse))
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    companion object {
        private const val UI_POSITION_POLL_INTERVAL_MS: Long = 500L
    }
}
