package com.vplayer.core.player.engine

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.data.repository.MediaLibraryRepository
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Main-thread-safe MediaController client connected lazily to [PlaybackService].
 * - UI position ticks run ONLY when UI is visible AND playback is active.
 * - Handles OFF / ALL / ONE repeat boundary behavior cleanly.
 * - Supports playback speed 0.5x..2.0x with natural pitch (pitch = 1.0f), persisted in DataStore.
 * - Audio tracks resume ONLY from an explicit manual bookmark when opened manually.
 */
@Singleton
class Media3PlayerController private constructor(
    private val context: Context,
    private val preferencesStore: AudioEffectsPreferencesStore,
    private val appPreferencesStore: AppPreferencesStore,
    private val playbackSessionStore: PlaybackSessionStore,
    private val ioDispatcher: CoroutineDispatcher,
    private val mediaLibraryRepository: MediaLibraryRepository?,
) : PlayerController {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        preferencesStore: AudioEffectsPreferencesStore,
        appPreferencesStore: AppPreferencesStore,
        playbackSessionStore: PlaybackSessionStore,
        mediaLibraryRepository: MediaLibraryRepository,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        context,
        preferencesStore,
        appPreferencesStore,
        playbackSessionStore,
        ioDispatcher,
        mediaLibraryRepository,
    )

    @JvmOverloads
    constructor(
        context: Context,
        preferencesStore: AudioEffectsPreferencesStore,
        appPreferencesStore: AppPreferencesStore,
        ioDispatcher: CoroutineDispatcher,
        playbackSessionStore: PlaybackSessionStore = PlaybackSessionStore(context, ioDispatcher),
    ) : this(
        context,
        preferencesStore,
        appPreferencesStore,
        playbackSessionStore,
        ioDispatcher,
        null,
    )

    private data class PendingControllerAction(
        val label: String,
        val action: (MediaController) -> Unit,
    )

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    private val pendingActions = ArrayDeque<PendingControllerAction>()

    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var positionTickerJob: Job? = null
    private val visibleUiSources = mutableSetOf<String>()
    private val isUiVisible: Boolean
        get() = visibleUiSources.isNotEmpty()

    private val initialCachedShuffle: Boolean? = appPreferencesStore.currentShuffleEnabledOrNull()
    private val _uiState = MutableStateFlow(
        PlayerUiState(
            isShuffleEnabled = initialCachedShuffle ?: false,
        ),
    )
    override val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
    private var pendingPlayRequestSeq: Long = 0L
    private var reloadingTrackId: Long? = null
    private var isAutoTransitionGapObserved: Boolean = false
    private var savedShufflePreferenceLoaded: Boolean = initialCachedShuffle != null
    private var savedShuffleValue: Boolean = initialCachedShuffle ?: false
    private var userToggledShuffleBeforeRestore: Boolean = false
    private var appliedSavedShuffleToController: Boolean = false
    private var awaitingShuffleAckValue: Boolean? = null
    private var awaitingShuffleAckAtMs: Long = 0L
    private var originalQueueSnapshot: List<MediaTrack> = emptyList()
    @Volatile
    private var includeLongTracksInShuffle: Boolean =
        appPreferencesStore.currentIncludeLongTracksInShuffleOrNull() ?: false
    @Volatile
    private var customExcludedShuffleTrackIds: Set<Long> =
        appPreferencesStore.currentExcludedShuffleTrackIdsOrNull() ?: emptySet()
    @Volatile
    private var currentTrackSortOption: TrackSortOption = appPreferencesStore.currentSortOption()
    private var isMutatingControllerQueue: Boolean = false
    private val excludedLongTracksById = LinkedHashMap<Long, MediaTrack>()
    private val renamedTracksByOldId = java.util.concurrent.ConcurrentHashMap<Long, MediaTrack>()
    private var pendingSeekTrackId: Long? = null
    private var pendingSeekPositionMs: Long? = null
    private var awaitingSeekAckTrackId: Long? = null
    private var awaitingSeekAckPositionMs: Long? = null
    private var awaitingSeekAckAtMs: Long = 0L
    private var isApplyingPendingSeek: Boolean = false
    private var inFlightPlayRequestSeq: Long? = null
    private var deferredPlayStartPositionMs: Long? = null

    private fun clearPendingSeek() {
        pendingSeekTrackId = null
        pendingSeekPositionMs = null
        awaitingSeekAckTrackId = null
        awaitingSeekAckPositionMs = null
        awaitingSeekAckAtMs = 0L
    }

    private fun markAwaitingSeekAck(trackId: Long?, positionMs: Long) {
        awaitingSeekAckTrackId = trackId
        awaitingSeekAckPositionMs = positionMs.coerceAtLeast(0L)
        awaitingSeekAckAtMs = SystemClock.elapsedRealtime()
    }

    private fun resolveActiveAwaitingSeekAck(
        controller: MediaController,
        resolvedTrackId: Long?,
        controllerPosMs: Long,
    ): Long? {
        val ackPos = awaitingSeekAckPositionMs ?: return null
        val trackMatches = awaitingSeekAckTrackId == null ||
            resolvedTrackId == null ||
            awaitingSeekAckTrackId == resolvedTrackId
        val stillPreparingOrBuffering = controller.playbackState == Player.STATE_BUFFERING ||
            !controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        val elapsedMs = (SystemClock.elapsedRealtime() - awaitingSeekAckAtMs).coerceAtLeast(0L)
        val expired = elapsedMs > MAX_SEEK_ACK_TIMEOUT_MS ||
            (!stillPreparingOrBuffering && elapsedMs > SEEK_ACK_TIMEOUT_MS)
        val converged = abs(controllerPosMs - ackPos) <= SEEK_ACK_TOLERANCE_MS
        if (!trackMatches || expired || converged) {
            awaitingSeekAckTrackId = null
            awaitingSeekAckPositionMs = null
            awaitingSeekAckAtMs = 0L
            return null
        }
        return ackPos
    }

    private fun cancelInFlightPlayRequest() {
        pendingPlayRequestSeq++
        inFlightPlayRequestSeq = null
        deferredPlayStartPositionMs = null
    }

    private fun resolveRemappedTrack(track: MediaTrack): MediaTrack {
        var current = track
        val visited = HashSet<Long>(4)
        while (visited.add(current.id)) {
            val mapped = renamedTracksByOldId[current.id] ?: break
            if (mapped.id == current.id && mapped.contentUri == current.contentUri) break
            current = mapped
        }
        return current
    }

    private fun resolveRemappedQueue(queue: List<MediaTrack>): List<MediaTrack> {
        if (queue.isEmpty() || renamedTracksByOldId.isEmpty()) return queue
        var changed = false
        val mapped = queue.map { item ->
            val resolved = resolveRemappedTrack(item)
            if (resolved !== item) changed = true
            resolved
        }
        return if (changed) mapped else queue
    }

    init {
        controllerScope.launch {
            val loadedPrefs = runCatching { appPreferencesStore.preferencesFlow.first() }.getOrNull()
            if (loadedPrefs != null) {
                savedShuffleValue = loadedPrefs.isShuffleEnabled
                savedShufflePreferenceLoaded = true
                includeLongTracksInShuffle = loadedPrefs.includeLongTracksInShuffle
                customExcludedShuffleTrackIds = loadedPrefs.excludedShuffleTrackIds
                if (!userToggledShuffleBeforeRestore) {
                    _uiState.update { it.copy(isShuffleEnabled = loadedPrefs.isShuffleEnabled) }
                }
                val connected = mediaController
                if (connected != null && connected.isConnected) {
                    applySavedShuffleIfNeeded(connected)
                    syncFromController()
                }
            } else {
                savedShufflePreferenceLoaded = true
            }
        }
        controllerScope.launch {
            val savedSpeed = preferencesStore.getSavedPreferences().playbackSpeed
            _uiState.update { it.copy(playbackSpeed = savedSpeed) }
        }
        controllerScope.launch {
            restoreLastSession()
        }
        controllerScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.seekIntervalSeconds }
                .distinctUntilChanged()
                .collect { seconds ->
                    _uiState.update { it.copy(seekIntervalSeconds = seconds) }
                }
        }
        controllerScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.includeLongTracksInShuffle }
                .distinctUntilChanged()
                .collect { include ->
                    includeLongTracksInShuffle = include
                }
        }
        controllerScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.excludedShuffleTrackIds }
                .distinctUntilChanged()
                .collect { ids ->
                    customExcludedShuffleTrackIds = ids
                }
        }
        controllerScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.toTrackSortOption() }
                .distinctUntilChanged()
                .collect { option ->
                    currentTrackSortOption = option
                }
        }
    }

    private suspend fun restoreLastSession() {
        val snapshot = withContext(ioDispatcher) {
            runCatching { playbackSessionStore.getSnapshot() }.getOrNull()
        } ?: return
        val fallbackTrack = snapshot.toFallbackMediaTrack() ?: return
        val restoredPositionMs = snapshot.resolveRestoredPositionMs()

        val activeController = mediaController
        if (_uiState.value.currentTrack != null ||
            (activeController != null && activeController.mediaItemCount > 0)
        ) {
            return
        }

        _uiState.update { state ->
            if (state.currentTrack != null) {
                state
            } else {
                state.copy(
                    currentTrack = fallbackTrack,
                    queue = listOf(fallbackTrack),
                    isPlaying = false,
                    isBuffering = false,
                    positionMs = restoredPositionMs,
                    durationMs = fallbackTrack.durationMs,
                )
            }
        }

        val repo = mediaLibraryRepository ?: return
        val remappedSnapshotTrackId = repo.resolveCurrentTrackId(fallbackTrack.id)
        val rawIdsToLoad = if (snapshot.queueTrackIds.isNotEmpty()) {
            if (fallbackTrack.id in snapshot.queueTrackIds) snapshot.queueTrackIds
            else listOf(fallbackTrack.id) + snapshot.queueTrackIds
        } else {
            listOf(fallbackTrack.id)
        }
        val idsToLoad = rawIdsToLoad.map { repo.resolveCurrentTrackId(it) }.distinct()
        val enrichedTracks = withContext(ioDispatcher) {
            runCatching { repo.getTracksByIds(idsToLoad) }.getOrDefault(emptyList())
        }
        if (enrichedTracks.isEmpty()) return
        val enrichedCurrent = enrichedTracks.firstOrNull { it.id == remappedSnapshotTrackId }
            ?: enrichedTracks.firstOrNull { it.id == fallbackTrack.id }
            ?: fallbackTrack
        _uiState.update { state ->
            if (state.currentTrack?.id != fallbackTrack.id && state.currentTrack?.id != remappedSnapshotTrackId) {
                state
            } else if (state.queue.size <= 1) {
                val finalQueue = if (enrichedTracks.any { it.id == enrichedCurrent.id }) {
                    enrichedTracks
                } else {
                    listOf(enrichedCurrent) + enrichedTracks
                }
                state.copy(
                    currentTrack = enrichedCurrent,
                    queue = finalQueue,
                    shuffleOrder = emptyList(),
                    durationMs = state.durationMs.takeIf { it > 0L } ?: enrichedCurrent.durationMs,
                )
            } else {
                state
            }
        }
    }

    private val mediaControllerListener = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            isAutoTransitionGapObserved = extras.getBoolean(
                PlaybackService.EXTRA_AUTO_TRANSITION_GAP_PENDING,
                false,
            )
            syncFromController()
        }

        override fun onDisconnected(controller: MediaController) {
            AppErrorLog.warn("MediaController.onDisconnected", "MediaController disconnected from PlaybackService")
            controller.removeListener(playerListener)
            if (mediaController === controller) {
                mediaController = null
            }
            controllerFuture = null
            isAutoTransitionGapObserved = false
            clearPendingSeek()
            stopPositionTicker()
        }

        override fun onError(controller: MediaController, sessionError: SessionError) {
            AppErrorLog.record(
                tag = "MediaController.onSessionError",
                message = "code=${sessionError.code} msg=${sessionError.message}",
            )
            _uiState.update { state ->
                if (state.errorMessage == null) {
                    state.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = sessionError.message,
                        errorCode = PlaybackErrorCode.GENERIC,
                    )
                } else {
                    state
                }
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                isAutoTransitionGapObserved = false
            }
            if (playbackState == Player.STATE_ENDED) {
                clearPendingSeek()
            }
            mediaController?.let { applyPendingSeekIfReady(it) }
            syncFromController()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                val controller = mediaController
                AppErrorLog.info(
                    tag = "MediaController.timeline",
                    message = "Playlist updated: mediaItemCount=${controller?.mediaItemCount ?: 0} index=${controller?.currentMediaItemIndex ?: -1}",
                )
            }
            mediaController?.let { applyPendingSeekIfReady(it) }
            syncFromController()
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            mediaController?.let { applyPendingSeekIfReady(it) }
            syncFromController()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            isAutoTransitionGapObserved = !playWhenReady &&
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
            syncFromController()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                isAutoTransitionGapObserved = false
                _uiState.update { it.copy(errorMessage = null, errorCode = null) }
            }
            syncFromController()
            updatePositionTicker()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            isAutoTransitionGapObserved = false
            val newMediaId = mediaItem?.mediaId?.toLongOrNull()
            val pendingId = pendingSeekTrackId
            if (pendingId != null && newMediaId != null && newMediaId != pendingId) {
                clearPendingSeek()
            }
            mediaController?.let { applyPendingSeekIfReady(it) }
            syncFromController()
        }
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                // Only clear awaitingSeekAck once controller.currentPosition itself converges inside
                // resolveActiveAwaitingSeekAck(); clearing early lets syncFromController read a
                // stale 0ms position during MediaSession IPC catch-up.
                val ackPos = awaitingSeekAckPositionMs
                if (ackPos != null && abs(newPosition.positionMs - ackPos) <= SEEK_ACK_TOLERANCE_MS) {
                    val controllerPos = mediaController?.currentPosition?.coerceAtLeast(0L)
                    if (controllerPos != null && abs(controllerPos - ackPos) <= SEEK_ACK_TOLERANCE_MS) {
                        awaitingSeekAckTrackId = null
                        awaitingSeekAckPositionMs = null
                        awaitingSeekAckAtMs = 0L
                    }
                }
            }
            syncFromController()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = syncFromController()
        override fun onRepeatModeChanged(repeatMode: Int) = syncFromController()
        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
            syncFromController()

        override fun onPlayerError(error: PlaybackException) {
            isAutoTransitionGapObserved = false
            clearPendingSeek()
            AppErrorLog.record(
                tag = "MediaController.onPlayerError",
                message = "code=${error.errorCodeName}(${error.errorCode}) trackId=${_uiState.value.currentTrack?.id} uri=${_uiState.value.currentTrack?.contentUri} msg=${error.message}",
                throwable = error,
            )
            _uiState.update { state ->
                state.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = error.localizedMessage ?: error.errorCodeName,
                    errorCode = error.toPlaybackErrorCode(),
                )
            }
            stopPositionTicker()
        }
    }

    override fun playTrack(
        track: MediaTrack,
        queue: List<MediaTrack>,
        source: PlaybackSource,
    ) {
        val localTrack = resolveRemappedTrack(track)
        val localQueue = resolveRemappedQueue(if (queue.isEmpty()) listOf(localTrack) else queue)
        val repo = mediaLibraryRepository
        val requestSeq = ++pendingPlayRequestSeq
        inFlightPlayRequestSeq = null
        deferredPlayStartPositionMs = null
        clearPendingSeek()

        if (localTrack.id != track.id) {
            AppErrorLog.info(
                tag = "MediaController.playTrack",
                message = "Remapped stale trackId=${track.id} -> ${localTrack.id} uri=${localTrack.contentUri}",
            )
        }

        if (localTrack.mediaType == MediaType.VIDEO) {
            val startIndex = localQueue.indexOfFirst { it.id == localTrack.id }.coerceAtLeast(0)
            val videoStartMs = PlaybackResumePolicy.resolveVideoStartPosition(
                durationMs = localTrack.durationMs,
                lastPlayedPositionMs = localTrack.lastPlayedPositionMs,
            )
            dispatchPlayTrack(
                track = localTrack,
                effectiveQueue = localQueue,
                startIndex = startIndex,
                source = source,
                startPositionMs = videoStartMs,
            )
            return
        }

        appPreferencesStore.currentIncludeLongTracksInShuffleOrNull()?.let {
            includeLongTracksInShuffle = it
        }
        appPreferencesStore.currentExcludedShuffleTrackIdsOrNull()?.let {
            customExcludedShuffleTrackIds = it
        }
        if (!userToggledShuffleBeforeRestore && !savedShufflePreferenceLoaded) {
            appPreferencesStore.currentShuffleEnabledOrNull()?.let { cachedShuffle ->
                savedShuffleValue = cachedShuffle
                savedShufflePreferenceLoaded = true
                _uiState.update { it.copy(isShuffleEnabled = cachedShuffle) }
            }
        }

        val needsShufflePrefWait = localTrack.mediaType == MediaType.AUDIO &&
            source.isManualLibrarySelection() &&
            !userToggledShuffleBeforeRestore &&
            !savedShufflePreferenceLoaded

        if (repo != null) {
            val needsRepoRemap = repo.resolveCurrentTrackId(localTrack.id) != localTrack.id ||
                localQueue.any { repo.resolveCurrentTrackId(it.id) != it.id }
            if (source.isManualResumeEligible || needsRepoRemap || needsShufflePrefWait) {
                inFlightPlayRequestSeq = requestSeq
                controllerScope.launch {
                    val freshTrack = withContext(ioDispatcher) {
                        runCatching { repo.resolveLatestTrack(localTrack) }.getOrDefault(localTrack)
                    }
                    val freshQueue = withContext(ioDispatcher) {
                        runCatching { repo.resolveLatestQueue(localQueue) }.getOrDefault(localQueue)
                    }
                    val savedBookmarkMs = if (source.isManualResumeEligible) {
                        withContext(ioDispatcher) {
                            runCatching { repo.getBookmarks(freshTrack.id).lastOrNull()?.positionMs }.getOrNull()
                        }
                    } else {
                        null
                    }
                    if (needsShufflePrefWait) {
                        val loadedPrefs = runCatching {
                            appPreferencesStore.preferencesFlow.first()
                        }.getOrNull()
                        val savedShuffle = loadedPrefs?.isShuffleEnabled ?: false
                        savedShuffleValue = savedShuffle
                        savedShufflePreferenceLoaded = true
                        if (loadedPrefs != null) {
                            includeLongTracksInShuffle = loadedPrefs.includeLongTracksInShuffle
                            customExcludedShuffleTrackIds = loadedPrefs.excludedShuffleTrackIds
                        }
                        if (!userToggledShuffleBeforeRestore) {
                            _uiState.update { it.copy(isShuffleEnabled = savedShuffle) }
                        }
                    }
                    if (requestSeq != pendingPlayRequestSeq) return@launch
                    val deferredSeekOverrideMs = if (inFlightPlayRequestSeq == requestSeq) {
                        deferredPlayStartPositionMs
                    } else {
                        null
                    }
                    inFlightPlayRequestSeq = null
                    deferredPlayStartPositionMs = null
                    if (freshTrack.id != track.id) {
                        AppErrorLog.info(
                            tag = "MediaController.playTrack",
                            message = "Repo remapped stale trackId=${track.id} -> ${freshTrack.id} uri=${freshTrack.contentUri}",
                        )
                    }
                    val manualStartMs = if (source.isManualResumeEligible) {
                        PlaybackResumePolicy.resolveManualBookmarkStartPosition(
                            durationMs = freshTrack.durationMs,
                            savedBookmarkPositionMs = savedBookmarkMs,
                        )
                    } else {
                        0L
                    }
                    val effectiveStartMs = if (deferredSeekOverrideMs != null) {
                        val safeMax = if (freshTrack.durationMs > 1_000L) freshTrack.durationMs - 1_000L else freshTrack.durationMs
                        if (safeMax > 0L) deferredSeekOverrideMs.coerceIn(0L, safeMax) else deferredSeekOverrideMs.coerceAtLeast(0L)
                    } else {
                        manualStartMs
                    }
                    val freshStartIndex = freshQueue.indexOfFirst { it.id == freshTrack.id }.coerceAtLeast(0)
                    dispatchPlayTrack(
                        track = freshTrack,
                        effectiveQueue = freshQueue,
                        startIndex = freshStartIndex,
                        source = source,
                        startPositionMs = effectiveStartMs,
                    )
                }
                return
            }
        } else if (needsShufflePrefWait) {
            inFlightPlayRequestSeq = requestSeq
            controllerScope.launch {
                val loadedPrefs = runCatching {
                    appPreferencesStore.preferencesFlow.first()
                }.getOrNull()
                val savedShuffle = loadedPrefs?.isShuffleEnabled ?: false
                savedShuffleValue = savedShuffle
                savedShufflePreferenceLoaded = true
                if (loadedPrefs != null) {
                    includeLongTracksInShuffle = loadedPrefs.includeLongTracksInShuffle
                    customExcludedShuffleTrackIds = loadedPrefs.excludedShuffleTrackIds
                }
                if (!userToggledShuffleBeforeRestore) {
                    _uiState.update { it.copy(isShuffleEnabled = savedShuffle) }
                }
                if (requestSeq != pendingPlayRequestSeq) return@launch
                val deferredSeekOverrideMs = if (inFlightPlayRequestSeq == requestSeq) {
                    deferredPlayStartPositionMs
                } else {
                    null
                }
                inFlightPlayRequestSeq = null
                deferredPlayStartPositionMs = null
                val effectiveStartMs = if (deferredSeekOverrideMs != null) {
                    val safeMax = if (localTrack.durationMs > 1_000L) localTrack.durationMs - 1_000L else localTrack.durationMs
                    if (safeMax > 0L) deferredSeekOverrideMs.coerceIn(0L, safeMax) else deferredSeekOverrideMs.coerceAtLeast(0L)
                } else {
                    0L
                }
                val startIndex = localQueue.indexOfFirst { it.id == localTrack.id }.coerceAtLeast(0)
                dispatchPlayTrack(
                    track = localTrack,
                    effectiveQueue = localQueue,
                    startIndex = startIndex,
                    source = source,
                    startPositionMs = effectiveStartMs,
                )
            }
            return
        }

        val startIndex = localQueue.indexOfFirst { it.id == localTrack.id }.coerceAtLeast(0)
        dispatchPlayTrack(
            track = localTrack,
            effectiveQueue = localQueue,
            startIndex = startIndex,
            source = source,
            startPositionMs = 0L,
        )
    }

    private fun PlaybackSource.isManualLibrarySelection(): Boolean =
        this == PlaybackSource.LIBRARY ||
            this == PlaybackSource.SEARCH ||
            this == PlaybackSource.PLAYLIST ||
            this == PlaybackSource.UNKNOWN

    private fun dispatchPlayTrack(
        track: MediaTrack,
        effectiveQueue: List<MediaTrack>,
        startIndex: Int,
        source: PlaybackSource,
        startPositionMs: Long,
        markAllPlayNext: Boolean = false,
    ) {
        val resumeStartPositionMs = startPositionMs.coerceAtLeast(0L)
        clearPendingSeek()
        val isDifferentTrack = _uiState.value.currentTrack?.id != track.id
        val isShuffleOn = _uiState.value.isShuffleEnabled
        if (track.mediaType == MediaType.AUDIO &&
            source != PlaybackSource.SHUFFLE &&
            source != PlaybackSource.RESTORE &&
            source != PlaybackSource.QUEUE
        ) {
            originalQueueSnapshot = ArrayList(effectiveQueue)
            excludedLongTracksById.clear()
        }

        val queueToPlay: List<MediaTrack>
        val startIndexToPlay: Int
        if (track.mediaType == MediaType.AUDIO &&
            isShuffleOn &&
            source.isManualLibrarySelection()
        ) {
            val remaining = effectiveQueue.filterIndexed { i, _ -> i != startIndex }
            val includeLong = includeLongTracksInShuffle
            val customExcluded = appPreferencesStore.currentExcludedShuffleTrackIdsOrNull()
                ?: customExcludedShuffleTrackIds
            var shuffledRest = UniformShuffle.weightedShuffleTracks(
                tracks = remaining,
                includeLongTracks = includeLong,
                excludedTrackIds = customExcluded,
                avoidLeadingArtist = track.artist,
                fallbackToAllIfEmpty = false,
            )
            if (shuffledRest.size >= 2 && sameTrackIdOrder(shuffledRest, remaining)) {
                for (attempt in 0 until 4) {
                    val retry = UniformShuffle.weightedShuffleTracks(
                        tracks = remaining,
                        includeLongTracks = includeLong,
                        excludedTrackIds = customExcluded,
                        avoidLeadingArtist = track.artist,
                        fallbackToAllIfEmpty = false,
                    )
                    if (!sameTrackIdOrder(retry, remaining)) {
                        shuffledRest = retry
                        break
                    }
                }
                if (sameTrackIdOrder(shuffledRest, remaining)) {
                    shuffledRest = shuffledRest.reversed()
                }
            }
            updateExcludedLongTracks(
                candidatePool = remaining,
                included = shuffledRest,
                includeLong = includeLong,
                customExcludedIds = customExcluded,
            )
            queueToPlay = ArrayList<MediaTrack>(1 + shuffledRest.size).apply {
                add(track)
                addAll(shuffledRest)
            }
            startIndexToPlay = 0
            UniformShuffle.logShuffleResult(action = "manualLibraryPick", tracks = queueToPlay)
        } else {
            queueToPlay = effectiveQueue
            startIndexToPlay = startIndex
        }

        _uiState.update {
            it.copy(
                currentTrack = track,
                queue = queueToPlay,
                shuffleOrder = emptyList(),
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

        AppErrorLog.info(
            tag = "MediaController.playTrack",
            message = "Selected trackId=${track.id} startIndex=$startIndexToPlay queueSize=${queueToPlay.size} resumeMs=$resumeStartPositionMs shuffleOn=$isShuffleOn source=$source uri=${track.contentUri}",
        )
        val initialPlayNextIndices = if (markAllPlayNext) {
            queueToPlay.indices.toSet()
        } else {
            emptySet()
        }
        controllerScope.launch {
            runCatching {
                playbackSessionStore.saveSession(
                    track = track,
                    positionMs = resumeStartPositionMs,
                    queue = queueToPlay,
                    shuffleOrder = emptyList(),
                    playNextIndices = initialPlayNextIndices,
                )
            }
        }

        withControllerOnMain("playTrack(id=${track.id}, idx=$startIndexToPlay, size=${queueToPlay.size})") { controller ->
            // Single source of truth: manual linear queue order, never ExoPlayer's ShuffleOrder.
            if (controller.shuffleModeEnabled) {
                controller.shuffleModeEnabled = false
            }
            sendSetAppShuffleEnabled(controller, _uiState.value.isShuffleEnabled)
            val desiredSpeed = _uiState.value.playbackSpeed
            if (controller.playbackParameters.speed != desiredSpeed) {
                controller.setPlaybackParameters(
                    PlaybackParameters(desiredSpeed, PlaybackTuningMath.DEFAULT_PITCH),
                )
            }
            try {
                sendRegisterPlaybackSource(controller, track.id, source)
                val items = queueToPlay.map { it.toMediaItem(addedByPlayNext = markAllPlayNext) }
                AppErrorLog.info(
                    tag = "MediaController.playTrack",
                    message = "Calling setMediaItems(count=${items.size}, startIndex=$startIndexToPlay, posMs=$resumeStartPositionMs, source=$source) firstRequestUri=${items.firstOrNull()?.requestMetadata?.mediaUri}",
                )
                if (resumeStartPositionMs > 0L) {
                    markAwaitingSeekAck(track.id, resumeStartPositionMs)
                }
                controller.setMediaItems(items, startIndexToPlay, resumeStartPositionMs)
                controller.prepare()
                controller.play()
                AppErrorLog.info(
                    tag = "MediaController.playTrack",
                    message = "Dispatched setMediaItems + prepare + play; controller.mediaItemCount=${controller.mediaItemCount} state=${controller.playbackState}",
                )
            } catch (t: Throwable) {
                AppErrorLog.record(
                    tag = "MediaController.playTrack",
                    message = "setMediaItems failed for queueSize=${queueToPlay.size} startIndex=$startIndexToPlay; retrying windowed queue",
                    throwable = t,
                )
                // Guard against TransactionTooLargeException on very large libraries over Binder.
                val halfWindow = FALLBACK_QUEUE_WINDOW_SIZE / 2
                val from = (startIndexToPlay - halfWindow).coerceAtLeast(0)
                val to = (from + FALLBACK_QUEUE_WINDOW_SIZE).coerceAtMost(queueToPlay.size)
                val windowed = queueToPlay.subList(from, to)
                val adjustedStart = (startIndexToPlay - from).coerceIn(0, windowed.lastIndex)
                _uiState.update { it.copy(queue = windowed) }
                sendRegisterPlaybackSource(controller, track.id, source)
                controller.setMediaItems(
                    windowed.map { it.toMediaItem() },
                    adjustedStart,
                    resumeStartPositionMs,
                )
                controller.prepare()
                controller.play()
                AppErrorLog.info(
                    tag = "MediaController.playTrack",
                    message = "Dispatched windowed setMediaItems(count=${windowed.size}, start=$adjustedStart); controller.mediaItemCount=${controller.mediaItemCount}",
                )
            }
        }
    }

    override fun togglePlayPause() {
        withControllerOnMain("togglePlayPause") { controller ->
            val gapPending = isAutoTransitionGapActive(controller)
            if (controller.isPlaying || gapPending) {
                isAutoTransitionGapObserved = false
                val posMs = controller.currentPosition.coerceAtLeast(0L)
                val trackId = _uiState.value.currentTrack?.id
                controller.pause()
                syncFromController()
                if (trackId != null) {
                    controllerScope.launch {
                        runCatching { playbackSessionStore.updatePosition(trackId, posMs) }
                    }
                }
            } else {
                when (controller.playbackState) {
                    Player.STATE_IDLE -> {
                        if (controller.mediaItemCount == 0) {
                            val fallbackTrack = _uiState.value.currentTrack
                            val fallbackQueue = _uiState.value.queue
                            if (fallbackTrack != null && fallbackQueue.size > 1) {
                                val startIdx = fallbackQueue.indexOfFirst { it.id == fallbackTrack.id }.coerceAtLeast(0)
                                AppErrorLog.info(
                                    tag = "MediaController.togglePlayPause",
                                    message = "Restoring ${fallbackQueue.size} items from IDLE state at startIdx=$startIdx posMs=${_uiState.value.positionMs}",
                                )
                                restoreControllerQueueAndSeek(
                                    controller = controller,
                                    queue = fallbackQueue,
                                    startIndex = startIdx,
                                    startPositionMs = _uiState.value.positionMs.coerceAtLeast(0L),
                                )
                                controller.prepare()
                            } else {
                                AppErrorLog.info(
                                    tag = "MediaController.togglePlayPause",
                                    message = "Empty queue on controller (uiQueue=${fallbackQueue.size}); delegating play() to PlaybackService to restore saved session",
                                )
                            }
                        } else {
                            controller.prepare()
                        }
                        controller.play()
                    }
                    Player.STATE_ENDED -> {
                        controller.seekTo(0L)
                        controller.prepare()
                        controller.play()
                    }
                    else -> controller.play()
                }
            }
        }
    }

    override fun pauseForExternalVideo() {
        val current = mediaController
        if (current == null || !current.isConnected) {
            if (!_uiState.value.isPlaying) {
                return
            }
        }
        withControllerOnMain("pauseForExternalVideo") { controller ->
            val gapPending = isAutoTransitionGapActive(controller)
            if (controller.isPlaying || gapPending) {
                isAutoTransitionGapObserved = false
                val posMs = controller.currentPosition.coerceAtLeast(0L)
                val trackId = _uiState.value.currentTrack?.id
                controller.pause()
                syncFromController()
                if (trackId != null) {
                    controllerScope.launch {
                        runCatching { playbackSessionStore.updatePosition(trackId, posMs) }
                    }
                }
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        val activeInFlightSeq = inFlightPlayRequestSeq
        if (activeInFlightSeq != null && activeInFlightSeq == pendingPlayRequestSeq) {
            val safePos = positionMs.coerceAtLeast(0L)
            deferredPlayStartPositionMs = safePos
            _uiState.update { it.copy(positionMs = safePos) }
            AppErrorLog.info(
                tag = "MediaController.seekTo",
                message = "Captured seekTo($safePos) for in-flight playTrack seq=$activeInFlightSeq",
            )
            return
        }
        val currentState = _uiState.value
        val activeController = mediaController
        val maxDuration = activeController?.duration?.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: currentState.durationMs
        val safeMax = if (maxDuration > 1_000L) maxDuration - 1_000L else maxDuration
        val clampedInitial = if (safeMax > 0L) {
            positionMs.coerceIn(0L, safeMax)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        _uiState.update { it.copy(positionMs = clampedInitial) }
        currentState.currentTrack?.id?.let { trackId ->
            controllerScope.launch {
                runCatching { playbackSessionStore.updatePosition(trackId, clampedInitial, maxDuration) }
            }
        }

        withControllerOnMain("seekTo($positionMs)") { controller ->
            val ctrlMaxDuration = controller.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                ?: _uiState.value.durationMs
            val ctrlSafeMax = if (ctrlMaxDuration > 1_000L) ctrlMaxDuration - 1_000L else ctrlMaxDuration
            val clamped = if (ctrlSafeMax > 0L) {
                positionMs.coerceIn(0L, ctrlSafeMax)
            } else {
                positionMs.coerceAtLeast(0L)
            }
            if (controller.mediaItemCount == 0) {
                clearPendingSeek()
                val fallbackTrack = _uiState.value.currentTrack
                if (fallbackTrack != null) {
                    val effectiveQueue = _uiState.value.queue.ifEmpty { listOf(fallbackTrack) }
                    val startIdx = effectiveQueue.indexOfFirst { it.id == fallbackTrack.id }.coerceAtLeast(0)
                    restoreControllerQueueAndSeek(
                        controller = controller,
                        queue = effectiveQueue,
                        startIndex = startIdx,
                        startPositionMs = clamped,
                    )
                    controller.prepare()
                    syncFromController()
                }
            } else if (controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
                val activeId = controller.currentMediaItem?.mediaId?.toLongOrNull()
                    ?: _uiState.value.currentTrack?.id
                clearPendingSeek()
                markAwaitingSeekAck(activeId, clamped)
                controller.seekTo(clamped)
                syncFromController()
            } else {
                val activeId = controller.currentMediaItem?.mediaId?.toLongOrNull()
                    ?: _uiState.value.currentTrack?.id
                pendingSeekTrackId = activeId
                pendingSeekPositionMs = clamped
                if (controller.playbackState == Player.STATE_IDLE) {
                    controller.prepare()
                }
                AppErrorLog.info(
                    tag = "MediaController.seekTo",
                    message = "Deferred seekTo($clamped) for trackId=$activeId while COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM unavailable (state=${controller.playbackState}, seekable=${controller.isCurrentMediaItemSeekable})",
                )
                syncFromController()
            }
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
        cancelInFlightPlayRequest()
        clearPendingSeek()
        withControllerOnMain("skipToNext") { controller ->
            if (controller.mediaItemCount == 0) {
                val fallbackTrack = _uiState.value.currentTrack
                val fallbackQueue = _uiState.value.queue
                if (fallbackTrack != null && fallbackQueue.size > 1) {
                    val startIdx = fallbackQueue.indexOfFirst { it.id == fallbackTrack.id }.coerceAtLeast(0)
                    restoreControllerQueueAndSeek(
                        controller = controller,
                        queue = fallbackQueue,
                        startIndex = startIdx,
                        startPositionMs = 0L,
                    )
                    controller.prepare()
                } else {
                    AppErrorLog.info(
                        tag = "MediaController.skipToNext",
                        message = "Empty queue on controller (uiQueue=${fallbackQueue.size}); delegating COMMAND_SKIP_NEXT to PlaybackService to restore saved session",
                    )
                }
            }
            val command = SessionCommand(PlaybackService.COMMAND_SKIP_NEXT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                AppErrorLog.info(
                    tag = "MediaController.skipToNext",
                    message = "Dispatching COMMAND_SKIP_NEXT (count=${controller.mediaItemCount}, index=${controller.currentMediaItemIndex}, shuffle=${controller.shuffleModeEnabled})",
                )
                sendCustomCommandChecked(controller, command, Bundle.EMPTY) {
                    fallbackSkipNext(controller)
                }
                return@withControllerOnMain
            }
            if (controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) {
                AppErrorLog.info(
                    tag = "MediaController.skipToNext",
                    message = "Dispatching seekToNextMediaItem (count=${controller.mediaItemCount}, index=${controller.currentMediaItemIndex})",
                )
                controller.seekToNextMediaItem()
                if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                if (!controller.isPlaying) controller.play()
                syncFromController()
                return@withControllerOnMain
            }
            fallbackSkipNext(controller)
        }
    }

    private fun fallbackSkipNext(controller: MediaController) {
        val queueSize = controller.mediaItemCount
        if (queueSize == 0) return
        if (controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) {
            controller.seekToNextMediaItem()
            if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
            if (!controller.isPlaying) controller.play()
            syncFromController()
            return
        }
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
            if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
            if (!controller.isPlaying) controller.play()
            syncFromController()
        }
    }

    override fun skipToPrevious() {
        cancelInFlightPlayRequest()
        clearPendingSeek()
        withControllerOnMain("skipToPrevious") { controller ->
            if (controller.mediaItemCount == 0) {
                val fallbackTrack = _uiState.value.currentTrack
                val fallbackQueue = _uiState.value.queue
                if (fallbackTrack != null && fallbackQueue.size > 1) {
                    val startIdx = fallbackQueue.indexOfFirst { it.id == fallbackTrack.id }.coerceAtLeast(0)
                    restoreControllerQueueAndSeek(
                        controller = controller,
                        queue = fallbackQueue,
                        startIndex = startIdx,
                        startPositionMs = 0L,
                    )
                    controller.prepare()
                } else {
                    AppErrorLog.info(
                        tag = "MediaController.skipToPrevious",
                        message = "Empty queue on controller (uiQueue=${fallbackQueue.size}); delegating COMMAND_SKIP_PREVIOUS to PlaybackService to restore saved session",
                    )
                }
            }
            val command = SessionCommand(PlaybackService.COMMAND_SKIP_PREVIOUS, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                AppErrorLog.info(
                    tag = "MediaController.skipToPrevious",
                    message = "Dispatching COMMAND_SKIP_PREVIOUS (count=${controller.mediaItemCount}, index=${controller.currentMediaItemIndex}, shuffle=${controller.shuffleModeEnabled})",
                )
                sendCustomCommandChecked(controller, command, Bundle.EMPTY) {
                    fallbackSkipPrevious(controller)
                }
                return@withControllerOnMain
            }
            if (controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) {
                AppErrorLog.info(
                    tag = "MediaController.skipToPrevious",
                    message = "Dispatching seekToPreviousMediaItem (count=${controller.mediaItemCount}, index=${controller.currentMediaItemIndex})",
                )
                controller.seekToPreviousMediaItem()
                if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                if (!controller.isPlaying) controller.play()
                syncFromController()
                return@withControllerOnMain
            }
            fallbackSkipPrevious(controller)
        }
    }

    private fun fallbackSkipPrevious(controller: MediaController) {
        val queueSize = controller.mediaItemCount
        if (queueSize == 0) return
        if (controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)) {
            controller.seekToPreviousMediaItem()
            if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
            if (!controller.isPlaying) controller.play()
            syncFromController()
            return
        }
        val currentIndex = controller.currentMediaItemIndex
        when (
            val decision = TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = currentIndex,
                queueSize = queueSize,
                positionMs = 0L,
                repeatMode = controller.repeatMode.toRepeatModeState(),
                previousIndexInOrder = (currentIndex - 1).takeIf { it >= 0 },
                lastIndexInOrder = queueSize - 1,
            )
        ) {
            is TransportNavigationAction.SeekToIndex -> {
                controller.seekToDefaultPosition(decision.index)
                if (controller.playbackState == Player.STATE_IDLE) controller.prepare()
                if (!controller.isPlaying) controller.play()
            }
            TransportNavigationAction.RestartCurrent -> {
                controller.seekTo(0L)
                if (!controller.isPlaying) controller.play()
            }
            TransportNavigationAction.None -> return
        }
        syncFromController()
    }

    override fun setRepeatMode(mode: RepeatModeState) {
        _uiState.update { it.copy(repeatMode = mode) }
        withControllerOnMain("setRepeatMode($mode)") { controller ->
            controller.repeatMode = mode.toMedia3RepeatMode()
            syncFromController()
        }
    }

    override fun setTrackRepeatCount(count: Int) {
        val normalized = TrackRepeatController.normalize(count)
        _uiState.update { it.copy(trackRepeatCount = normalized) }
        withControllerOnMain("setTrackRepeatCount($normalized)") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_SET_REPEAT_COUNT, Bundle.EMPTY)
            val args = Bundle().apply { putInt(PlaybackService.EXTRA_REPEAT_COUNT, normalized) }
            if (controller.isSessionCommandAvailable(command)) {
                sendCustomCommandChecked(controller, command, args)
            } else {
                controller.repeatMode = if (normalized == TrackRepeatController.INFINITE_COUNT ||
                    normalized > TrackRepeatController.DEFAULT_COUNT
                ) {
                    Player.REPEAT_MODE_ONE
                } else {
                    Player.REPEAT_MODE_ALL
                }
                syncFromController()
            }
        }
    }

    override fun incrementTrackRepeatCount() {
        val temp = TrackRepeatController(_uiState.value.trackRepeatCount)
        val next = temp.increment()
        _uiState.update { it.copy(trackRepeatCount = next) }
        withControllerOnMain("incrementTrackRepeatCount") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_INCREMENT_REPEAT_COUNT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                sendCustomCommandChecked(controller, command, Bundle.EMPTY)
            } else {
                AppErrorLog.warn("MediaController.repeat", "COMMAND_INCREMENT_REPEAT_COUNT unavailable")
            }
        }
    }

    override fun decrementTrackRepeatCount() {
        val temp = TrackRepeatController(_uiState.value.trackRepeatCount)
        val next = temp.decrement()
        _uiState.update { it.copy(trackRepeatCount = next) }
        withControllerOnMain("decrementTrackRepeatCount") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_DECREMENT_REPEAT_COUNT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                sendCustomCommandChecked(controller, command, Bundle.EMPTY)
            } else {
                AppErrorLog.warn("MediaController.repeat", "COMMAND_DECREMENT_REPEAT_COUNT unavailable")
            }
        }
    }

    override fun cycleTrackRepeatCount() {
        val temp = TrackRepeatController(_uiState.value.trackRepeatCount)
        val next = temp.cycleNotificationRepeat()
        _uiState.update { it.copy(trackRepeatCount = next) }
        withControllerOnMain("cycleTrackRepeatCount") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_CYCLE_NOTIFICATION_REPEAT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                sendCustomCommandChecked(controller, command, Bundle.EMPTY)
            } else {
                AppErrorLog.warn("MediaController.repeat", "COMMAND_CYCLE_NOTIFICATION_REPEAT unavailable")
            }
        }
    }

    override fun toggleShuffle() {
        val next = !_uiState.value.isShuffleEnabled
        setShuffleEnabled(next)
    }

    override fun shufflePlay(tracks: List<MediaTrack>) {
        if (tracks.isEmpty()) return
        cancelInFlightPlayRequest()
        val localTracks = resolveRemappedQueue(tracks)
        val includeLong = includeLongTracksInShuffle
        val customExcluded = appPreferencesStore.currentExcludedShuffleTrackIdsOrNull()
            ?: customExcludedShuffleTrackIds
        val shuffled = UniformShuffle.weightedShuffleTracks(
            tracks = localTracks,
            includeLongTracks = includeLong,
            excludedTrackIds = customExcluded,
            fallbackToAllIfEmpty = true,
        )
        if (shuffled.isEmpty()) {
            return
        }
        originalQueueSnapshot = ArrayList(localTracks)
        excludedLongTracksById.clear()
        updateExcludedLongTracks(
            candidatePool = localTracks,
            included = shuffled,
            includeLong = includeLong,
            customExcludedIds = customExcluded,
        )
        UniformShuffle.logShuffleResult(action = "shufflePlay", tracks = shuffled)
        userToggledShuffleBeforeRestore = true
        appliedSavedShuffleToController = true
        _uiState.update { it.copy(isShuffleEnabled = true, shuffleOrder = emptyList()) }
        controllerScope.launch(ioDispatcher) {
            appPreferencesStore.setShuffleEnabled(true)
        }
        val first = shuffled.first()
        dispatchPlayTrack(
            track = first,
            effectiveQueue = shuffled,
            startIndex = 0,
            source = PlaybackSource.SHUFFLE,
            startPositionMs = 0L,
        )
    }

    override fun enableOrReshuffle() {
        userToggledShuffleBeforeRestore = true
        appliedSavedShuffleToController = true
        val state = _uiState.value
        val currentQueue = state.queue
        if (currentQueue.isEmpty()) {
            _uiState.update { it.copy(isShuffleEnabled = true, shuffleOrder = emptyList()) }
            controllerScope.launch(ioDispatcher) {
                appPreferencesStore.setShuffleEnabled(true)
            }
            withControllerOnMain("enableOrReshuffle(empty)") { controller ->
                if (controller.shuffleModeEnabled) controller.shuffleModeEnabled = false
                sendSetAppShuffleEnabled(controller, true)
                syncFromController()
            }
            return
        }

        val currentTrack = state.currentTrack
        val currentIdx = currentTrack
            ?.let { active -> currentQueue.indexOfFirst { it.id == active.id } }
            ?.takeIf { it >= 0 }
            ?: 0
        val activeTrack = currentQueue[currentIdx]
        val wasAlreadyShuffled = state.isShuffleEnabled
        // Always move the current song to position 0 and shuffle ALL other songs (above and below,
        // including already played ones) after it — both when turning shuffle ON and on reshuffle.
        val historyAndCurrent = listOf(activeTrack)
        val existingUpcoming = ArrayList<MediaTrack>((currentQueue.size - 1).coerceAtLeast(0)).apply {
            for (i in currentQueue.indices) {
                if (i != currentIdx) add(currentQueue[i])
            }
        }
        if (!wasAlreadyShuffled || originalQueueSnapshot.isEmpty()) {
            originalQueueSnapshot = ArrayList(currentQueue)
        }

        val candidatePool = mergeWithExcludedLongTracks(historyAndCurrent, existingUpcoming)
        val includeLong = includeLongTracksInShuffle
        val customExcluded = appPreferencesStore.currentExcludedShuffleTrackIdsOrNull()
            ?: customExcludedShuffleTrackIds
        var newUpcoming = UniformShuffle.weightedShuffleTracks(
            tracks = candidatePool,
            includeLongTracks = includeLong,
            excludedTrackIds = customExcluded,
            avoidLeadingArtist = activeTrack.artist,
            fallbackToAllIfEmpty = false,
        )
        if (wasAlreadyShuffled && newUpcoming.size >= 2 && sameTrackIdOrder(newUpcoming, existingUpcoming)) {
            for (attempt in 0 until 4) {
                val retry = UniformShuffle.weightedShuffleTracks(
                    tracks = candidatePool,
                    includeLongTracks = includeLong,
                    excludedTrackIds = customExcluded,
                    avoidLeadingArtist = activeTrack.artist,
                    fallbackToAllIfEmpty = false,
                )
                if (!sameTrackIdOrder(retry, existingUpcoming)) {
                    newUpcoming = retry
                    break
                }
            }
            if (sameTrackIdOrder(newUpcoming, existingUpcoming)) {
                newUpcoming = newUpcoming.reversed()
            }
        }
        updateExcludedLongTracks(
            candidatePool = candidatePool,
            included = newUpcoming,
            includeLong = includeLong,
            customExcludedIds = customExcluded,
        )
        UniformShuffle.logShuffleResult(action = "reshuffle", tracks = newUpcoming)

        val newQueue = ArrayList<MediaTrack>(1 + newUpcoming.size).apply {
            add(activeTrack)
            addAll(newUpcoming)
        }

        // Preserve current track, position, and playing/paused state untouched.
        _uiState.update {
            it.copy(
                isShuffleEnabled = true,
                shuffleOrder = emptyList(),
                queue = newQueue,
            )
        }
        controllerScope.launch(ioDispatcher) {
            appPreferencesStore.setShuffleEnabled(true)
        }
        controllerScope.launch {
            runCatching {
                playbackSessionStore.updateQueue(
                    queueTrackIds = newQueue.map { it.id },
                    activeTrackId = activeTrack.id,
                    shuffleOrder = emptyList(),
                )
            }
        }
        withControllerOnMain("enableOrReshuffle(upcoming=${newUpcoming.size})") { controller ->
            isMutatingControllerQueue = true
            try {
                if (controller.shuffleModeEnabled) {
                    controller.shuffleModeEnabled = false
                }
                if (controller.mediaItemCount > 0) {
                    val safeCtrlIdx = findControllerIndexForTrack(controller, activeTrack.id)
                    applySequentialOrderSafely(
                        controller = controller,
                        activeIndex = safeCtrlIdx,
                        beforeTracks = emptyList(),
                        afterTracks = newUpcoming,
                    )
                }
                sendSetAppShuffleEnabled(controller, true)
            } finally {
                isMutatingControllerQueue = false
            }
            syncFromController()
        }
    }

    override fun setShuffleEnabled(enabled: Boolean) {
        if (enabled) {
            enableOrReshuffle()
            return
        }
        userToggledShuffleBeforeRestore = true
        appliedSavedShuffleToController = true
        controllerScope.launch(ioDispatcher) {
            appPreferencesStore.setShuffleEnabled(false)
        }

        val state = _uiState.value
        val currentQueue = state.queue
        if (currentQueue.isEmpty()) {
            excludedLongTracksById.clear()
            _uiState.update { it.copy(isShuffleEnabled = false, shuffleOrder = emptyList()) }
            withControllerOnMain("setShuffleEnabled(false, empty)") { controller ->
                if (controller.shuffleModeEnabled) controller.shuffleModeEnabled = false
                sendSetAppShuffleEnabled(controller, false)
                syncFromController()
            }
            return
        }

        val currentTrack = state.currentTrack
        val currentIdx = currentTrack
            ?.let { active -> currentQueue.indexOfFirst { it.id == active.id } }
            ?.takeIf { it >= 0 }
            ?: 0
        val activeTrack = currentQueue[currentIdx]
        val combinedPool = mergeAllQueueTracksUnique(currentQueue, activeTrack)
        excludedLongTracksById.clear()

        val restoredQueue = restoreQueueFromSnapshot(originalQueueSnapshot, combinedPool)
        val targetActiveIdx = restoredQueue.indexOfFirst { it.id == activeTrack.id }.coerceAtLeast(0)
        val beforeTracks = if (targetActiveIdx > 0) restoredQueue.subList(0, targetActiveIdx) else emptyList()
        val afterTracks = if (targetActiveIdx + 1 < restoredQueue.size) {
            restoredQueue.subList(targetActiveIdx + 1, restoredQueue.size)
        } else {
            emptyList()
        }
        val queueChanged = !sameTrackIdOrder(currentQueue, restoredQueue)

        _uiState.update {
            it.copy(
                isShuffleEnabled = false,
                shuffleOrder = emptyList(),
                queue = restoredQueue,
            )
        }
        if (queueChanged) {
            controllerScope.launch {
                runCatching {
                    playbackSessionStore.updateQueue(
                        queueTrackIds = restoredQueue.map { it.id },
                        activeTrackId = activeTrack.id,
                        shuffleOrder = emptyList(),
                    )
                }
            }
        }
        withControllerOnMain("setShuffleEnabled(false)") { controller ->
            isMutatingControllerQueue = true
            try {
                if (controller.shuffleModeEnabled) controller.shuffleModeEnabled = false
                if (queueChanged && controller.mediaItemCount > 0) {
                    val safeCtrlIdx = findControllerIndexForTrack(controller, activeTrack.id)
                    applySequentialOrderSafely(
                        controller = controller,
                        activeIndex = safeCtrlIdx,
                        beforeTracks = beforeTracks,
                        afterTracks = afterTracks,
                    )
                }
                sendSetAppShuffleEnabled(controller, false)
            } finally {
                isMutatingControllerQueue = false
            }
            syncFromController()
        }
    }

    private fun restoreQueueFromSnapshot(
        snapshot: List<MediaTrack>,
        combinedPool: List<MediaTrack>,
    ): List<MediaTrack> {
        if (snapshot.isEmpty()) {
            return resolveEffectiveTrackSortOption().sortTracks(combinedPool)
        }
        val poolById = HashMap<Long, ArrayDeque<MediaTrack>>(combinedPool.size)
        for (track in combinedPool) {
            poolById.getOrPut(track.id) { ArrayDeque() }.addLast(track)
        }
        val restored = ArrayList<MediaTrack>(combinedPool.size)
        var matchedAny = false
        for (snapTrack in snapshot) {
            val queueForId = poolById[snapTrack.id]
            if (queueForId != null && queueForId.isNotEmpty()) {
                restored.add(queueForId.removeFirst())
                matchedAny = true
            }
        }
        if (!matchedAny) {
            return resolveEffectiveTrackSortOption().sortTracks(combinedPool)
        }
        for (track in combinedPool) {
            val queueForId = poolById[track.id]
            if (queueForId != null && queueForId.isNotEmpty()) {
                restored.add(queueForId.removeFirst())
            }
        }
        return restored
    }

    private fun resolveEffectiveTrackSortOption(): TrackSortOption =
        appPreferencesStore.currentSortOptionOrNull() ?: currentTrackSortOption

    private fun mergeAllQueueTracksUnique(
        currentQueue: List<MediaTrack>,
        activeTrack: MediaTrack,
    ): List<MediaTrack> {
        val seenIds = HashSet<Long>(currentQueue.size + excludedLongTracksById.size + 1)
        val merged = ArrayList<MediaTrack>(currentQueue.size + excludedLongTracksById.size + 1)
        // Ensure activeTrack itself is always present once.
        seenIds.add(activeTrack.id)
        merged.add(activeTrack)
        for (track in currentQueue) {
            if (seenIds.add(track.id)) {
                merged.add(track)
            }
        }
        for ((_, track) in excludedLongTracksById) {
            if (seenIds.add(track.id)) {
                merged.add(track)
            }
        }
        return merged
    }

    private fun applySequentialOrderSafely(
        controller: MediaController,
        activeIndex: Int,
        beforeTracks: List<MediaTrack>,
        afterTracks: List<MediaTrack>,
    ) {
        // 1. Replace items AFTER the active index first so activeIndex itself does not shift yet.
        replaceUpcomingItemsSafely(
            controller = controller,
            activeIndex = activeIndex,
            newUpcoming = afterTracks,
        )
        // 2. Replace items BEFORE activeIndex without touching activeIndex, calling prepare(), or calling seek().
        if (activeIndex <= 0) {
            if (beforeTracks.isEmpty()) return
            addMediaItemsChunkedSafely(controller, insertIndex = 0, tracks = beforeTracks)
            return
        }
        if (beforeTracks.isEmpty()) {
            controller.removeMediaItems(0, activeIndex)
            return
        }
        val mediaItems = beforeTracks.map { it.toMediaItem() }
        try {
            controller.replaceMediaItems(0, activeIndex, mediaItems)
        } catch (t: Throwable) {
            AppErrorLog.record(
                tag = "MediaController.sequential",
                message = "replaceMediaItems(0, $activeIndex, ${mediaItems.size}) failed; retrying chunked insert",
                throwable = t,
            )
            controller.removeMediaItems(0, activeIndex)
            addMediaItemsChunkedSafely(controller, insertIndex = 0, tracks = beforeTracks)
        }
    }

    private fun addMediaItemsChunkedSafely(
        controller: MediaController,
        insertIndex: Int,
        tracks: List<MediaTrack>,
    ) {
        if (tracks.isEmpty()) return
        val mediaItems = tracks.map { it.toMediaItem() }
        try {
            controller.addMediaItems(insertIndex, mediaItems)
        } catch (t: Throwable) {
            AppErrorLog.record(
                tag = "MediaController.sequential",
                message = "addMediaItems($insertIndex, ${mediaItems.size}) failed; retrying chunked insert",
                throwable = t,
            )
            val chunkSize = 100
            var insertAt = insertIndex
            var offset = 0
            while (offset < mediaItems.size) {
                val end = (offset + chunkSize).coerceAtMost(mediaItems.size)
                val chunk = mediaItems.subList(offset, end)
                controller.addMediaItems(insertAt, chunk)
                insertAt += chunk.size
                offset = end
            }
        }
    }

    private fun mergeWithExcludedLongTracks(
        historyAndCurrent: List<MediaTrack>,
        existingUpcoming: List<MediaTrack>,
    ): List<MediaTrack> {
        if (excludedLongTracksById.isEmpty()) return ArrayList(existingUpcoming)
        val seenIds = HashSet<Long>(historyAndCurrent.size + existingUpcoming.size)
        historyAndCurrent.forEach { seenIds.add(it.id) }
        existingUpcoming.forEach { seenIds.add(it.id) }
        val merged = ArrayList<MediaTrack>(existingUpcoming.size + excludedLongTracksById.size)
        merged.addAll(existingUpcoming)
        for ((id, track) in excludedLongTracksById) {
            if (seenIds.add(id)) {
                merged.add(track)
            }
        }
        return merged
    }

    private fun updateExcludedLongTracks(
        candidatePool: List<MediaTrack>,
        included: List<MediaTrack>,
        includeLong: Boolean,
        customExcludedIds: Set<Long> = customExcludedShuffleTrackIds,
    ) {
        val includedIds = included.mapTo(HashSet(included.size)) { it.id }
        for (t in candidatePool) {
            val shouldTrackAsExcluded =
                t.id !in includedIds && (
                    t.id in customExcludedIds ||
                        (!includeLong && UniformShuffle.isLongTrack(t.durationMs))
                    )
            if (shouldTrackAsExcluded) {
                excludedLongTracksById[t.id] = t
            } else {
                excludedLongTracksById.remove(t.id)
            }
        }
    }

    private fun orderUpcomingBySnapshot(
        upcoming: List<MediaTrack>,
        snapshot: List<MediaTrack>,
    ): List<MediaTrack> {
        if (upcoming.size <= 1 || snapshot.isEmpty()) return ArrayList(upcoming)
        val indexById = HashMap<Long, Int>(snapshot.size)
        for (i in snapshot.indices) {
            indexById.putIfAbsent(snapshot[i].id, i)
        }
        return upcoming.withIndex()
            .sortedWith(
                compareBy<IndexedValue<MediaTrack>>(
                    { indexById[it.value.id] ?: Int.MAX_VALUE },
                    { it.index },
                ),
            )
            .map { it.value }
    }

    private fun findControllerIndexForTrack(controller: MediaController, activeTrackId: Long): Int {
        val reportedIdx = controller.currentMediaItemIndex
        val reportedId = controller.currentMediaItem?.mediaId?.toLongOrNull()
        if (reportedId == activeTrackId && reportedIdx in 0 until controller.mediaItemCount) {
            return reportedIdx
        }
        for (i in 0 until controller.mediaItemCount) {
            if (controller.getMediaItemAt(i).mediaId.toLongOrNull() == activeTrackId) {
                return i
            }
        }
        return reportedIdx.coerceIn(0, (controller.mediaItemCount - 1).coerceAtLeast(0))
    }

    private fun replaceUpcomingItemsSafely(
        controller: MediaController,
        activeIndex: Int,
        newUpcoming: List<MediaTrack>,
    ) {
        val replaceFrom = (activeIndex + 1).coerceAtMost(controller.mediaItemCount)
        val replaceTo = controller.mediaItemCount
        if (newUpcoming.isEmpty()) {
            if (replaceFrom < replaceTo) {
                controller.removeMediaItems(replaceFrom, replaceTo)
            }
            return
        }
        val mediaItems = newUpcoming.map { it.toMediaItem() }
        try {
            if (replaceFrom >= replaceTo) {
                controller.addMediaItems(replaceFrom, mediaItems)
            } else {
                controller.replaceMediaItems(replaceFrom, replaceTo, mediaItems)
            }
        } catch (t: Throwable) {
            AppErrorLog.record(
                tag = "MediaController.reshuffle",
                message = "replaceMediaItems failed for upcoming=${mediaItems.size}; retrying chunked insert",
                throwable = t,
            )
            if (replaceFrom < replaceTo) {
                controller.removeMediaItems(replaceFrom, replaceTo)
            }
            val chunkSize = 100
            var insertAt = replaceFrom
            var offset = 0
            while (offset < mediaItems.size) {
                val end = (offset + chunkSize).coerceAtMost(mediaItems.size)
                val chunk = mediaItems.subList(offset, end)
                controller.addMediaItems(insertAt, chunk)
                insertAt += chunk.size
                offset = end
            }
        }
    }

    private fun sameTrackIdSet(a: List<MediaTrack>, b: List<MediaTrack>): Boolean {
        if (a.size != b.size) return false
        val counts = HashMap<Long, Int>(a.size)
        for (item in a) {
            counts[item.id] = (counts[item.id] ?: 0) + 1
        }
        for (item in b) {
            val remaining = counts[item.id] ?: return false
            if (remaining <= 1) counts.remove(item.id) else counts[item.id] = remaining - 1
        }
        return counts.isEmpty()
    }

    private fun sameTrackIdOrder(a: List<MediaTrack>, b: List<MediaTrack>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].id != b[i].id) return false
        }
        return true
    }

    private fun resolveActiveAwaitingShuffleAck(extras: Bundle): Boolean? {
        val target = awaitingShuffleAckValue ?: return null
        val hasExtra = extras.containsKey(PlaybackService.EXTRA_SHUFFLE_ENABLED)
        if (hasExtra && extras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED) == target) {
            awaitingShuffleAckValue = null
            awaitingShuffleAckAtMs = 0L
            return null
        }
        val elapsedMs = (SystemClock.elapsedRealtime() - awaitingShuffleAckAtMs).coerceAtLeast(0L)
        if (elapsedMs > SHUFFLE_ACK_TIMEOUT_MS) {
            awaitingShuffleAckValue = null
            awaitingShuffleAckAtMs = 0L
            return null
        }
        return target
    }

    private fun sendSetAppShuffleEnabled(controller: MediaController, enabled: Boolean) {
        val command = SessionCommand(PlaybackService.COMMAND_SET_SHUFFLE_ENABLED, Bundle.EMPTY)
        if (!controller.isSessionCommandAvailable(command)) return
        awaitingShuffleAckValue = enabled
        awaitingShuffleAckAtMs = SystemClock.elapsedRealtime()
        val args = Bundle().apply {
            putBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, enabled)
        }
        sendCustomCommandChecked(
            controller = controller,
            command = command,
            args = args,
            onFailure = {
                if (awaitingShuffleAckValue == enabled) {
                    awaitingShuffleAckValue = null
                    awaitingShuffleAckAtMs = 0L
                }
            },
        )
    }

    override fun setPlaybackSpeed(speed: Float) {
        val normalizedSpeed = PlaybackTuningMath.normalizePlaybackSpeed(speed)
        _uiState.update { it.copy(playbackSpeed = normalizedSpeed) }
        controllerScope.launch(ioDispatcher) {
            preferencesStore.savePlaybackSpeed(normalizedSpeed)
        }
        withControllerOnMain("setPlaybackSpeed($normalizedSpeed)") { controller ->
            // Explicitly keep pitch = 1.0f so voice timbre remains natural at every speed.
            controller.setPlaybackParameters(
                PlaybackParameters(normalizedSpeed, PlaybackTuningMath.DEFAULT_PITCH),
            )
            syncFromController()
        }
    }

    override fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        moveQueueItemInEffectiveOrder(
            fromDisplayPos = fromIndex,
            toDisplayPos = toIndex,
            rotateFromCurrent = false,
        )
    }

    override fun moveQueueItemInEffectiveOrder(
        fromDisplayPos: Int,
        toDisplayPos: Int,
        rotateFromCurrent: Boolean,
    ) {
        val state = _uiState.value
        val currentQueue = state.queue
        if (fromDisplayPos == toDisplayPos ||
            fromDisplayPos !in currentQueue.indices ||
            toDisplayPos !in currentQueue.indices
        ) {
            return
        }

        val currentIdx = state.currentTrack?.let { active ->
            currentQueue.indexOfFirst { it.id == active.id }
        } ?: -1
        val mutated = QueueOrderOperations.moveInEffectiveOrder(
            items = currentQueue,
            currentIndex = currentIdx,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            fromDisplayPos = fromDisplayPos,
            toDisplayPos = toDisplayPos,
            rotateFromCurrent = rotateFromCurrent,
        )
        _uiState.update {
            it.copy(
                queue = mutated.items,
                shuffleOrder = emptyList(),
            )
        }

        withControllerOnMain("moveQueueItem($fromDisplayPos->$toDisplayPos, rotate=$rotateFromCurrent)") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_MOVE_QUEUE_ITEM, Bundle.EMPTY)
            if (controller.mediaItemCount == 0) {
                controllerScope.launch {
                    runCatching {
                        playbackSessionStore.updateQueue(
                            queueTrackIds = mutated.items.map { it.id },
                            activeTrackId = state.currentTrack?.id,
                            shuffleOrder = emptyList(),
                        )
                    }
                }
            } else if (controller.isSessionCommandAvailable(command)) {
                val args = Bundle().apply {
                    putInt(PlaybackService.EXTRA_MOVE_FROM, fromDisplayPos)
                    putInt(PlaybackService.EXTRA_MOVE_TO, toDisplayPos)
                    putBoolean(PlaybackService.EXTRA_ROTATE_FROM_CURRENT, rotateFromCurrent)
                }
                sendCustomCommandChecked(controller, command, args)
            } else if (fromDisplayPos < controller.mediaItemCount &&
                toDisplayPos < controller.mediaItemCount
            ) {
                controller.moveMediaItem(fromDisplayPos, toDisplayPos)
                syncFromController()
            }
        }
    }

    override fun playNext(tracks: List<MediaTrack>) {
        if (tracks.isEmpty()) return
        val remappedTracks = resolveRemappedQueue(tracks)
        val state = _uiState.value
        val currentQueue = state.queue
        val activeTrack = state.currentTrack

        // If nothing is currently loaded, start playing the selected tracks in their chosen order
        // while keeping the "added by user via Play next" flag so each counts once after threshold.
        if (activeTrack == null || currentQueue.isEmpty()) {
            dispatchPlayTrack(
                track = remappedTracks.first(),
                effectiveQueue = remappedTracks,
                startIndex = 0,
                source = PlaybackSource.PLAY_ALL,
                startPositionMs = 0L,
                markAllPlayNext = true,
            )
            return
        }

        val currentIndex = currentQueue.indexOfFirst { it.id == activeTrack.id }.coerceAtLeast(0)
        val mutated = QueueOrderOperations.playNextTracks(
            queue = currentQueue,
            currentIndex = currentIndex,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            toInsert = remappedTracks,
        )
        _uiState.update {
            it.copy(
                queue = mutated.items,
                shuffleOrder = emptyList(),
            )
        }

        withControllerOnMain("playNext(count=${tracks.size})") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_PLAY_NEXT, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                val trackBundles = ArrayList<Bundle>(tracks.size)
                for (track in tracks) {
                    trackBundles.add(
                        Bundle().apply {
                            putLong(PlaybackService.EXTRA_TRACK_ID, track.id)
                            putString(PlaybackService.EXTRA_TRACK_TITLE, track.title)
                            putString(PlaybackService.EXTRA_TRACK_ARTIST, track.artist)
                            putString(PlaybackService.EXTRA_TRACK_ALBUM, track.album)
                            putString(PlaybackService.EXTRA_CONTENT_URI, track.contentUri)
                            putLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, track.dateModifiedSec)
                            putLong(PlaybackService.EXTRA_DURATION_MS, track.durationMs)
                            putString(PlaybackService.EXTRA_ALBUM_ART_URI, track.albumArtUri)
                            putString(PlaybackService.EXTRA_MEDIA_TYPE, track.mediaType.name)
                        },
                    )
                }
                val args = Bundle().apply {
                    putParcelableArrayList(PlaybackService.EXTRA_PLAY_NEXT_ITEMS, trackBundles)
                }
                sendCustomCommandChecked(controller, command, args)
            } else {
                // Fallback if connected to an older session without COMMAND_PLAY_NEXT
                val safeCurrentIdx = controller.currentMediaItemIndex.coerceAtLeast(0)
                val insertAt = (safeCurrentIdx + 1).coerceAtMost(controller.mediaItemCount)
                controller.addMediaItems(insertAt, tracks.map { it.toMediaItem(addedByPlayNext = true) })
                syncFromController()
            }
        }
    }

    override fun playQueueIndex(index: Int) {
        val rawQueue = _uiState.value.queue
        if (index !in rawQueue.indices) return
        val currentQueue = resolveRemappedQueue(rawQueue)
        val target = currentQueue[index]
        val requestSeq = ++pendingPlayRequestSeq
        val repo = mediaLibraryRepository
        if (repo != null) {
            controllerScope.launch {
                val freshQueue = withContext(ioDispatcher) {
                    runCatching { repo.resolveLatestQueue(currentQueue) }.getOrDefault(currentQueue)
                }
                val freshTarget = freshQueue.getOrNull(index) ?: target
                val savedBookmarkMs = if (freshTarget.mediaType == MediaType.AUDIO) {
                    withContext(ioDispatcher) {
                        runCatching { repo.getBookmarks(freshTarget.id).lastOrNull()?.positionMs }.getOrNull()
                    }
                } else {
                    null
                }
                if (requestSeq != pendingPlayRequestSeq) return@launch
                if (freshQueue !== rawQueue) {
                    _uiState.update { it.copy(queue = freshQueue) }
                }
                val manualStartMs = if (freshTarget.mediaType == MediaType.AUDIO) {
                    PlaybackResumePolicy.resolveManualBookmarkStartPosition(
                        durationMs = freshTarget.durationMs,
                        savedBookmarkPositionMs = savedBookmarkMs,
                    )
                } else {
                    0L
                }
                dispatchPlayQueueIndex(
                    index = index,
                    target = freshTarget,
                    currentQueue = freshQueue,
                    startPositionMs = manualStartMs,
                )
            }
        } else {
            dispatchPlayQueueIndex(
                index = index,
                target = target,
                currentQueue = currentQueue,
                startPositionMs = 0L,
            )
        }
    }

    private fun dispatchPlayQueueIndex(
        index: Int,
        target: MediaTrack,
        currentQueue: List<MediaTrack>,
        startPositionMs: Long,
    ) {
        val safeStartMs = startPositionMs.coerceAtLeast(0L)
        cancelInFlightPlayRequest()
        clearPendingSeek()
        val isDifferentTrack = _uiState.value.currentTrack?.id != target.id
        _uiState.update {
            it.copy(
                currentTrack = target,
                positionMs = safeStartMs,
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
        controllerScope.launch {
            runCatching {
                playbackSessionStore.saveSession(
                    track = target,
                    positionMs = safeStartMs,
                    queue = currentQueue,
                )
            }
        }
        withControllerOnMain("playQueueIndex($index, id=${target.id}, posMs=$safeStartMs)") { controller ->
            sendRegisterPlaybackSource(controller, target.id, PlaybackSource.QUEUE)
            if (controller.mediaItemCount == 0 && currentQueue.isNotEmpty()) {
                restoreControllerQueueAndSeek(
                    controller = controller,
                    queue = currentQueue,
                    startIndex = index,
                    startPositionMs = safeStartMs,
                )
                controller.prepare()
                controller.play()
                syncFromController()
            } else if (index < controller.mediaItemCount) {
                if (safeStartMs > 0L) {
                    controller.seekTo(index, safeStartMs)
                } else {
                    controller.seekToDefaultPosition(index)
                }
                controller.prepare()
                controller.play()
                syncFromController()
            }
        }
    }

    private fun sendRegisterPlaybackSource(
        controller: MediaController,
        trackId: Long,
        source: PlaybackSource,
        shuffleOrder: IntArray? = null,
    ) {
        val command = SessionCommand(PlaybackService.COMMAND_REGISTER_PLAYBACK_SOURCE, Bundle.EMPTY)
        if (!controller.isSessionCommandAvailable(command)) return
        val args = Bundle().apply {
            putLong(PlaybackService.EXTRA_TRACK_ID, trackId)
            putString(PlaybackService.EXTRA_PLAYBACK_SOURCE, source.name)
            if (shuffleOrder != null && shuffleOrder.isNotEmpty()) {
                putIntArray(PlaybackService.EXTRA_SHUFFLE_ORDER, shuffleOrder)
            }
        }
        sendCustomCommandChecked(controller, command, args)
    }

    override fun updateTrackMetadata(
        trackId: Long,
        displayTitle: String,
        fontKey: String?,
    ) {
        updateTrackAppearance(
            trackId = trackId,
            displayTitle = displayTitle,
            fontKey = fontKey,
            coverPath = null,
            edgeSoftness = null,
            clearCover = false,
        )
    }

    override fun updateTrackAppearance(
        trackId: Long,
        displayTitle: String,
        fontKey: String?,
        coverPath: String?,
        edgeSoftness: Float?,
        clearCover: Boolean,
        preserveEdgeSoftness: Boolean,
    ) {
        val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedTitle = displayTitle.trim()
        if (normalizedTitle.isEmpty()) return
        val normalizedCoverPath = coverPath?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedSoftness = if (clearCover && !preserveEdgeSoftness) null else edgeSoftness?.coerceIn(0f, 1f)
        var resolvedNotificationArtUri: String? = null

        fun MediaTrack.withUpdatedAppearance(): MediaTrack {
            val nextCoverPath = when {
                clearCover -> null
                normalizedCoverPath != null -> normalizedCoverPath
                else -> this.coverPath
            }
            val nextArtUri = when {
                clearCover -> if (mediaType == com.vplayer.core.data.model.MediaType.AUDIO) {
                    com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.buildUri(
                        trackId = id,
                        dateModifiedSec = dateModifiedSec,
                        contentUri = contentUri,
                        sizeBytes = sizeBytes,
                    )
                } else {
                    albumArtUri
                }
                normalizedCoverPath != null ->
                    android.net.Uri.fromFile(java.io.File(normalizedCoverPath)).toString()
                else -> albumArtUri
            }
            val nextSoftness = when {
                clearCover && !preserveEdgeSoftness -> null
                normalizedSoftness != null -> normalizedSoftness
                else -> this.edgeSoftness
            }
            if (resolvedNotificationArtUri == null && (clearCover || normalizedCoverPath != null)) {
                resolvedNotificationArtUri = nextArtUri
            }
            return copy(
                title = normalizedTitle,
                originalTitle = originalTitle.ifBlank { title },
                fontKey = normalizedFontKey,
                albumArtUri = nextArtUri,
                coverPath = nextCoverPath,
                edgeSoftness = nextSoftness,
            )
        }

        _uiState.update { state ->
            val updatedCurrent = state.currentTrack?.let { current ->
                if (current.id == trackId) current.withUpdatedAppearance() else current
            }
            val updatedQueue = if (state.queue.any { it.id == trackId }) {
                state.queue.map { item ->
                    if (item.id == trackId) item.withUpdatedAppearance() else item
                }
            } else {
                state.queue
            }
            state.copy(currentTrack = updatedCurrent, queue = updatedQueue)
        }

        val currentSnapshotTrack = _uiState.value.currentTrack
        if (currentSnapshotTrack?.id == trackId) {
            val queueSnapshot = _uiState.value.queue
            val posMs = _uiState.value.positionMs.coerceAtLeast(0L)
            controllerScope.launch {
                runCatching {
                    playbackSessionStore.saveSession(
                        track = currentSnapshotTrack,
                        positionMs = posMs,
                        queue = queueSnapshot,
                    )
                }
            }
        }

        withControllerOnMain("updateTrackAppearance($trackId)") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_UPDATE_TRACK_METADATA, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                val args = Bundle().apply {
                    putLong(PlaybackService.EXTRA_TRACK_ID, trackId)
                    putString(PlaybackService.EXTRA_TRACK_TITLE, normalizedTitle)
                    if (clearCover || normalizedCoverPath != null) {
                        putString(PlaybackService.EXTRA_ALBUM_ART_URI, resolvedNotificationArtUri.orEmpty())
                        putBoolean(PlaybackService.EXTRA_CLEAR_COVER, clearCover)
                    }
                }
                sendCustomCommandChecked(controller, command, args)
            }
        }
    }

    override suspend fun pauseAndPrepareForFileEdit(trackId: Long): ActiveTrackPlaybackSnapshot =
        withContext(Dispatchers.Main.immediate) {
            val currentState = _uiState.value
            if (currentState.currentTrack?.id != trackId) {
                return@withContext ActiveTrackPlaybackSnapshot(isActiveTrack = false)
            }
            reloadingTrackId = trackId
            val controller = mediaController
            if (controller == null || !controller.isConnected) {
                return@withContext ActiveTrackPlaybackSnapshot(
                    isActiveTrack = true,
                    positionMs = currentState.positionMs.coerceAtLeast(0L),
                    wasPlaying = false,
                )
            }
            val fallbackPos = controller.currentPosition.coerceAtLeast(0L)
            val fallbackPlaying = controller.isPlaying ||
                (controller.playWhenReady && controller.playbackState != Player.STATE_IDLE && controller.playbackState != Player.STATE_ENDED)

            val command = SessionCommand(PlaybackService.COMMAND_PREPARE_FILE_REPLACEMENT, Bundle.EMPTY)
            if (!controller.isSessionCommandAvailable(command)) {
                if (controller.isPlaying) {
                    controller.pause()
                }
                return@withContext ActiveTrackPlaybackSnapshot(
                    isActiveTrack = true,
                    positionMs = fallbackPos,
                    wasPlaying = fallbackPlaying,
                )
            }
            val args = Bundle().apply { putLong(PlaybackService.EXTRA_TRACK_ID, trackId) }
            val result = awaitCustomCommand(controller, command, args)
            val posMs = result?.extras?.getLong(PlaybackService.EXTRA_POSITION_MS, fallbackPos) ?: fallbackPos
            val wasPlaying = result?.extras?.getBoolean(PlaybackService.EXTRA_WAS_PLAYING, fallbackPlaying) ?: fallbackPlaying
            ActiveTrackPlaybackSnapshot(
                isActiveTrack = true,
                positionMs = posMs.coerceAtLeast(0L),
                wasPlaying = wasPlaying,
            )
        }

    override suspend fun reloadTrackAfterFileEdit(
        trackId: Long,
        displayTitle: String,
        fontKey: String?,
        contentUri: String,
        dateModifiedSec: Long,
        positionMs: Long,
        wasPlaying: Boolean,
        newTrackId: Long,
        sizeBytes: Long,
    ) {
        withContext(Dispatchers.Main.immediate) {
            val resolvedTrackId = newTrackId.takeIf { it > 0L } ?: trackId
            if (reloadingTrackId == trackId || reloadingTrackId == resolvedTrackId) {
                reloadingTrackId = null
            }
            val normalizedFontKey = fontKey?.trim()?.takeIf { it.isNotEmpty() }
            val normalizedTitle = displayTitle.trim()
            val safePosMs = positionMs.coerceAtLeast(0L)

            _uiState.update { state ->
                val updatedCurrent = state.currentTrack?.let { current ->
                    if (current.id == trackId) {
                        val resolvedUri = contentUri.ifBlank { current.contentUri }
                        val refreshedModifiedSec = if (dateModifiedSec > 0L) dateModifiedSec else current.dateModifiedSec
                        val refreshedSizeBytes = if (sizeBytes > 0L) sizeBytes else current.sizeBytes
                        val refreshedArtUri = if (current.mediaType == MediaType.AUDIO) {
                            EmbeddedTrackArtwork.resolveArtUri(
                                trackId = resolvedTrackId,
                                dateModifiedSec = refreshedModifiedSec,
                                contentUri = resolvedUri,
                                albumArtUri = if (EmbeddedTrackArtwork.isEmbeddedArtUri(current.albumArtUri)) null else current.albumArtUri,
                                coverPath = current.coverPath,
                                isAudio = true,
                                sizeBytes = refreshedSizeBytes,
                            )
                        } else {
                            current.albumArtUri
                        }
                        current.copy(
                            id = resolvedTrackId,
                            title = normalizedTitle.ifBlank { current.title },
                            originalTitle = normalizedTitle.ifBlank { current.originalTitle.ifBlank { current.title } },
                            fontKey = normalizedFontKey,
                            contentUri = resolvedUri,
                            dateModifiedSec = refreshedModifiedSec,
                            sizeBytes = refreshedSizeBytes,
                            albumArtUri = refreshedArtUri,
                        )
                    } else {
                        current
                    }
                }
                val updatedQueue = if (state.queue.any { it.id == trackId }) {
                    state.queue.map { item ->
                        if (item.id == trackId) {
                            val resolvedUri = contentUri.ifBlank { item.contentUri }
                            val refreshedModifiedSec = if (dateModifiedSec > 0L) dateModifiedSec else item.dateModifiedSec
                            val refreshedSizeBytes = if (sizeBytes > 0L) sizeBytes else item.sizeBytes
                            val refreshedArtUri = if (item.mediaType == MediaType.AUDIO) {
                                EmbeddedTrackArtwork.resolveArtUri(
                                    trackId = resolvedTrackId,
                                    dateModifiedSec = refreshedModifiedSec,
                                    contentUri = resolvedUri,
                                    albumArtUri = if (EmbeddedTrackArtwork.isEmbeddedArtUri(item.albumArtUri)) null else item.albumArtUri,
                                    coverPath = item.coverPath,
                                    isAudio = true,
                                    sizeBytes = refreshedSizeBytes,
                                )
                            } else {
                                item.albumArtUri
                            }
                            item.copy(
                                id = resolvedTrackId,
                                title = normalizedTitle.ifBlank { item.title },
                                originalTitle = normalizedTitle.ifBlank { item.originalTitle.ifBlank { item.title } },
                                fontKey = normalizedFontKey,
                                contentUri = resolvedUri,
                                dateModifiedSec = refreshedModifiedSec,
                                sizeBytes = refreshedSizeBytes,
                                albumArtUri = refreshedArtUri,
                            )
                        } else {
                            item
                        }
                    }
                } else {
                    state.queue
                }
                val isCurrent = state.currentTrack?.id == trackId
                state.copy(
                    currentTrack = updatedCurrent,
                    queue = updatedQueue,
                    positionMs = if (isCurrent) safePosMs else state.positionMs,
                    isPlaying = if (isCurrent) wasPlaying else state.isPlaying,
                    errorMessage = null,
                    errorCode = null,
                )
            }

            val updatedCurrentTrack = _uiState.value.currentTrack
            val updatedQueueSnapshot = _uiState.value.queue
            val remappedSnapshot = updatedQueueSnapshot.firstOrNull { it.id == resolvedTrackId }
                ?: updatedCurrentTrack?.takeIf { it.id == resolvedTrackId }
            if (resolvedTrackId != trackId && remappedSnapshot != null) {
                renamedTracksByOldId[trackId] = remappedSnapshot
                // Ensure any older aliases pointing to trackId also resolve straight to the latest snapshot.
                for ((aliasId, target) in renamedTracksByOldId.entries) {
                    if (target.id == trackId) {
                        renamedTracksByOldId[aliasId] = remappedSnapshot
                    }
                }
            }
            if (updatedCurrentTrack?.id == resolvedTrackId) {
                controllerScope.launch {
                    runCatching {
                        playbackSessionStore.saveSession(
                            track = updatedCurrentTrack,
                            positionMs = safePosMs,
                            queue = updatedQueueSnapshot,
                        )
                    }
                }
            } else if (updatedQueueSnapshot.any { it.id == resolvedTrackId }) {
                controllerScope.launch {
                    runCatching {
                        playbackSessionStore.updateQueue(
                            queueTrackIds = updatedQueueSnapshot.map { it.id },
                            activeTrackId = updatedCurrentTrack?.id,
                            shuffleOrder = emptyList(),
                        )
                    }
                }
            }

            val shouldSendReload = normalizedTitle.isNotEmpty() ||
                contentUri.isNotBlank() ||
                resolvedTrackId != trackId ||
                dateModifiedSec > 0L ||
                sizeBytes > 0L
            if (shouldSendReload) {
                val controller = mediaController
                val args = Bundle().apply {
                    putLong(PlaybackService.EXTRA_TRACK_ID, trackId)
                    putLong(PlaybackService.EXTRA_NEW_TRACK_ID, resolvedTrackId)
                    putString(PlaybackService.EXTRA_TRACK_TITLE, normalizedTitle)
                    putString(PlaybackService.EXTRA_CONTENT_URI, contentUri)
                    putLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, dateModifiedSec)
                    putLong(PlaybackService.EXTRA_SIZE_BYTES, sizeBytes)
                    putLong(PlaybackService.EXTRA_POSITION_MS, safePosMs)
                    putBoolean(PlaybackService.EXTRA_WAS_PLAYING, wasPlaying)
                }
                val cmd = SessionCommand(PlaybackService.COMMAND_RELOAD_TRACK_AFTER_FILE_EDIT, Bundle.EMPTY)
                if (controller != null && controller.isConnected) {
                    if (controller.isSessionCommandAvailable(cmd)) {
                        awaitCustomCommand(controller, cmd, args)
                        syncFromController()
                        updatePositionTicker()
                    } else if (normalizedTitle.isNotEmpty()) {
                        updateTrackMetadata(trackId = resolvedTrackId, displayTitle = normalizedTitle, fontKey = normalizedFontKey)
                    }
                } else {
                    // Queue reload so PlaybackService updates its timeline immediately upon connecting.
                    withControllerOnMain("reloadTrackAfterFileEdit($trackId->$resolvedTrackId)") { connected ->
                        if (connected.isSessionCommandAvailable(cmd)) {
                            sendCustomCommandChecked(connected, cmd, args)
                        }
                    }
                }
            }
        }
    }

    private suspend fun awaitCustomCommand(
        controller: MediaController,
        command: SessionCommand,
        args: Bundle,
    ): SessionResult? = suspendCancellableCoroutine { continuation ->
        val future = controller.sendCustomCommand(command, args)
        future.addListener(
            {
                val result = runCatching { future.get() }.getOrNull()
                if (continuation.isActive) {
                    continuation.resume(result)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    override fun removeQueueItem(index: Int) {
        val state = _uiState.value
        val currentQueue = state.queue
        if (index !in currentQueue.indices) return
        excludedLongTracksById.remove(currentQueue[index].id)
        val currentIdx = state.currentTrack?.let { active ->
            currentQueue.indexOfFirst { it.id == active.id }
        } ?: -1
        val nextActiveIdx = QueueOrderOperations.resolveNextActiveAfterRemoval(
            size = currentQueue.size,
            currentIndex = currentIdx,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            removeIndex = index,
        )
        val mutated = QueueOrderOperations.removeAtQueueIndex(
            items = currentQueue,
            currentIndex = currentIdx,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            removeIndex = index,
        )
        val nextActiveTrack = mutated.items.getOrNull(nextActiveIdx)
        _uiState.update {
            it.copy(
                queue = mutated.items,
                shuffleOrder = emptyList(),
                currentTrack = nextActiveTrack,
                durationMs = if (index == currentIdx) nextActiveTrack?.durationMs ?: 0L else it.durationMs,
                positionMs = if (index == currentIdx) 0L else it.positionMs,
            )
        }

        withControllerOnMain("removeQueueItem($index)") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_REMOVE_QUEUE_ITEM, Bundle.EMPTY)
            if (controller.mediaItemCount == 0) {
                controllerScope.launch {
                    runCatching {
                        playbackSessionStore.updateQueue(
                            queueTrackIds = mutated.items.map { it.id },
                            activeTrackId = nextActiveTrack?.id,
                            shuffleOrder = emptyList(),
                        )
                    }
                }
            } else if (controller.isSessionCommandAvailable(command)) {
                val args = Bundle().apply {
                    putInt(PlaybackService.EXTRA_REMOVE_INDEX, index)
                }
                sendCustomCommandChecked(controller, command, args)
            } else if (index < controller.mediaItemCount) {
                controller.removeMediaItem(index)
                syncFromController()
            }
        }
    }

    override fun restoreQueueItem(track: MediaTrack, rawIndex: Int, shuffleDisplayPos: Int) {
        val state = _uiState.value
        val currentQueue = state.queue
        val currentIdx = state.currentTrack?.let { active ->
            currentQueue.indexOfFirst { it.id == active.id }
        } ?: -1
        val restored = QueueOrderOperations.restoreItemAtPosition(
            items = currentQueue,
            currentIndex = currentIdx,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            item = track,
            rawIndex = rawIndex,
            shuffleDisplayPos = shuffleDisplayPos,
        )
        val restoredCurrentTrack = state.currentTrack ?: restored.items.getOrNull(restored.currentIndex)
        _uiState.update {
            it.copy(
                queue = restored.items,
                shuffleOrder = emptyList(),
                currentTrack = restoredCurrentTrack,
                durationMs = if (state.currentTrack == null) restoredCurrentTrack?.durationMs ?: 0L else it.durationMs,
            )
        }

        withControllerOnMain("restoreQueueItem(id=${track.id}, raw=$rawIndex, shufflePos=$shuffleDisplayPos)") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_RESTORE_QUEUE_ITEM, Bundle.EMPTY)
            if (controller.mediaItemCount == 0 && currentQueue.isNotEmpty()) {
                controllerScope.launch {
                    runCatching {
                        playbackSessionStore.updateQueue(
                            queueTrackIds = restored.items.map { it.id },
                            activeTrackId = restoredCurrentTrack?.id,
                            shuffleOrder = emptyList(),
                        )
                    }
                }
            } else if (controller.isSessionCommandAvailable(command)) {
                val args = Bundle().apply {
                    putLong(PlaybackService.EXTRA_TRACK_ID, track.id)
                    putString(PlaybackService.EXTRA_TRACK_TITLE, track.title)
                    putString(PlaybackService.EXTRA_TRACK_ARTIST, track.artist)
                    putString(PlaybackService.EXTRA_TRACK_ALBUM, track.album)
                    putString(PlaybackService.EXTRA_CONTENT_URI, track.contentUri)
                    putLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, track.dateModifiedSec)
                    putString(PlaybackService.EXTRA_ALBUM_ART_URI, track.albumArtUri)
                    putString(PlaybackService.EXTRA_MEDIA_TYPE, track.mediaType.name)
                    putInt(PlaybackService.EXTRA_RESTORE_RAW_INDEX, rawIndex)
                    putInt(PlaybackService.EXTRA_RESTORE_SHUFFLE_POS, shuffleDisplayPos)
                }
                sendCustomCommandChecked(controller, command, args)
            } else {
                val insertAt = rawIndex.coerceIn(0, controller.mediaItemCount)
                controller.addMediaItem(insertAt, track.toMediaItem())
                syncFromController()
            }
        }
    }

    override fun removeTracksFromQueue(trackIds: Set<Long>) {
        if (trackIds.isEmpty()) return
        trackIds.forEach { excludedLongTracksById.remove(it) }
        val state = _uiState.value
        val currentQueue = state.queue
        val currentIdx = state.currentTrack?.let { active ->
            currentQueue.indexOfFirst { it.id == active.id }
        } ?: -1
        val result = QueueOrderOperations.removeByIds(
            items = currentQueue,
            currentIndex = currentIdx,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            removeIds = trackIds,
            idSelector = { it.id },
        )
        val activeWasRemoved = result.removedActive ||
            (state.currentTrack?.id != null && state.currentTrack.id in trackIds)

        if (result.removedIndices.isNotEmpty() || activeWasRemoved) {
            val nextTrack = result.state.items.getOrNull(result.nextActiveIndex)
            if (activeWasRemoved || nextTrack == null) {
                clearPendingSeek()
            }
            _uiState.update { prev ->
                prev.copy(
                    queue = result.state.items,
                    shuffleOrder = emptyList(),
                    currentTrack = nextTrack,
                    positionMs = if (activeWasRemoved || nextTrack == null) 0L else prev.positionMs,
                    durationMs = if (nextTrack == null) 0L else if (activeWasRemoved) nextTrack.durationMs else prev.durationMs,
                    isPlaying = if (nextTrack == null) false else prev.isPlaying,
                )
            }
        }

        val idsArray = trackIds.toLongArray()
        withControllerOnMain("removeTracksFromQueue(${trackIds.size})") { controller ->
            val command = SessionCommand(PlaybackService.COMMAND_REMOVE_TRACKS_BY_ID, Bundle.EMPTY)
            if (controller.isSessionCommandAvailable(command)) {
                val args = Bundle().apply {
                    putLongArray(PlaybackService.EXTRA_REMOVE_TRACK_IDS, idsArray)
                }
                sendCustomCommandChecked(controller, command, args)
            } else {
                val indicesDesc = buildList {
                    for (i in 0 until controller.mediaItemCount) {
                        val id = controller.getMediaItemAt(i).mediaId.toLongOrNull()
                        if (id != null && id in trackIds) add(i)
                    }
                }.sortedDescending()
                if (indicesDesc.isNotEmpty()) {
                    val activeId = controller.currentMediaItem?.mediaId?.toLongOrNull()
                    val removingActive = activeId != null && activeId in trackIds
                    val wasPlaying = controller.isPlaying || controller.playWhenReady
                    if (indicesDesc.size >= controller.mediaItemCount) {
                        controller.stop()
                        controller.clearMediaItems()
                    } else {
                        indicesDesc.forEach { controller.removeMediaItem(it) }
                        if (removingActive) {
                            controller.seekToDefaultPosition(controller.currentMediaItemIndex.coerceAtLeast(0))
                            controller.prepare()
                            if (wasPlaying) controller.play() else controller.pause()
                        }
                    }
                    syncFromController()
                }
            }
        }
    }

    override fun setUiVisible(visible: Boolean) = setUiVisible(visible, source = "default")

    override fun setUiVisible(visible: Boolean, source: String) {
        val wasVisible = isUiVisible
        val changed = if (visible) {
            visibleUiSources.add(source)
        } else {
            visibleUiSources.remove(source)
        }
        if (!changed) return
        val nowVisible = isUiVisible
        if (nowVisible && !wasVisible) {
            syncFromController()
        }
        updatePositionTicker()
    }

    override fun attachVideoPlayerSink(onPlayerReady: (Player?) -> Unit) {
        val existing = mediaController
        if (existing != null && existing.isConnected) {
            onPlayerReady(existing)
        } else {
            withControllerOnMain("attachVideoPlayerSink") { controller ->
                onPlayerReady(controller)
            }
        }
    }

    override fun clearError() {
        _uiState.update { it.copy(errorMessage = null, errorCode = null) }
    }

    override fun release() {
        cancelInFlightPlayRequest()
        clearPendingSeek()
        awaitingShuffleAckValue = null
        awaitingShuffleAckAtMs = 0L
        stopPositionTicker()
        visibleUiSources.clear()
        pendingActions.clear()
        mediaController?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        mediaController = null
        controllerScope.cancel()
        _uiState.value = PlayerUiState()
    }

    private fun sendCustomCommandChecked(
        controller: MediaController,
        command: SessionCommand,
        args: Bundle,
        onFailure: (() -> Unit)? = null,
    ) {
        val future = try {
            controller.sendCustomCommand(command, args)
        } catch (t: Throwable) {
            AppErrorLog.record(
                tag = "MediaController.sendCustomCommand",
                message = "Threw executing ${command.customAction}",
                throwable = t,
            )
            onFailure?.invoke()
            return
        }
        future.addListener(
            {
                val result = runCatching { future.get() }
                result.onSuccess { sessionResult ->
                    if (sessionResult.resultCode != SessionResult.RESULT_SUCCESS) {
                        AppErrorLog.warn(
                            tag = "MediaController.sendCustomCommand",
                            message = "${command.customAction} returned resultCode=${sessionResult.resultCode}",
                        )
                        onFailure?.invoke()
                    } else {
                        syncFromController()
                    }
                }.onFailure { throwable ->
                    AppErrorLog.record(
                        tag = "MediaController.sendCustomCommand",
                        message = "${command.customAction} failed asynchronously",
                        throwable = throwable,
                    )
                    onFailure?.invoke()
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private fun withControllerOnMain(
        actionLabel: String,
        action: (MediaController) -> Unit,
    ) {
        controllerScope.launch {
            val existing = mediaController
            if (existing != null) {
                if (!existing.isConnected) {
                    AppErrorLog.warn("MediaController.connect", "Existing controller disconnected before '$actionLabel'; reconnecting")
                    existing.removeListener(playerListener)
                    mediaController = null
                    controllerFuture?.let { MediaController.releaseFuture(it) }
                    controllerFuture = null
                } else {
                    flushPendingActions(existing)
                    runActionSafely(existing, actionLabel, action)
                    return@launch
                }
            }

            pendingActions.addLast(PendingControllerAction(actionLabel, action))
            AppErrorLog.info(
                tag = "MediaController.queue",
                message = "Queued '$actionLabel' while connecting (pending=${pendingActions.size})",
            )

            if (controllerFuture == null) {
                val future = try {
                    AppErrorLog.info(
                        tag = "MediaController.connect",
                        message = "Building MediaController for PlaybackService",
                    )
                    val token = SessionToken(
                        context,
                        ComponentName(context, PlaybackService::class.java),
                    )
                    MediaController.Builder(context, token)
                        .setListener(mediaControllerListener)
                        .buildAsync()
                        .also { controllerFuture = it }
                } catch (t: Throwable) {
                    AppErrorLog.record(
                        tag = "MediaController.buildAsync",
                        message = "Failed to initiate SessionToken/MediaController connection; dropped ${pendingActions.size} pending action(s)",
                        throwable = t,
                    )
                    controllerFuture = null
                    pendingActions.clear()
                    _uiState.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            errorMessage = t.localizedMessage ?: t.javaClass.simpleName,
                            errorCode = PlaybackErrorCode.CONNECTION_FAILED,
                        )
                    }
                    return@launch
                }

                future.addListener(
                    {
                        runCatching { future.get() }.onSuccess { controller ->
                            AppErrorLog.info(
                                tag = "MediaController.connect",
                                message = "Connected to PlaybackService (isConnected=${controller.isConnected}, itemCount=${controller.mediaItemCount}, pending=${pendingActions.size})",
                            )
                            if (mediaController !== controller) {
                                mediaController?.removeListener(playerListener)
                                mediaController = controller
                                controller.addListener(playerListener)
                            }
                            applySavedShuffleIfNeeded(controller)
                            flushPendingActions(controller)
                            syncFromController()
                            updatePositionTicker()
                        }.onFailure { throwable ->
                            val droppedLabels = pendingActions.joinToString { it.label }
                            pendingActions.clear()
                            controllerFuture = null
                            mediaController = null
                            AppErrorLog.record(
                                tag = "MediaController.connect",
                                message = "MediaController failed to connect to PlaybackService; dropped=[$droppedLabels]",
                                throwable = throwable,
                            )
                            _uiState.update {
                                it.copy(
                                    isPlaying = false,
                                    isBuffering = false,
                                    errorMessage = throwable.localizedMessage ?: throwable.javaClass.simpleName,
                                    errorCode = PlaybackErrorCode.CONNECTION_FAILED,
                                )
                            }
                        }
                    },
                    ContextCompat.getMainExecutor(context),
                )
            }
        }
    }

    private fun flushPendingActions(controller: MediaController) {
        if (pendingActions.isEmpty()) return
        AppErrorLog.info(
            tag = "MediaController.queue",
            message = "Flushing ${pendingActions.size} queued action(s) in FIFO order",
        )
        while (pendingActions.isNotEmpty()) {
            val next = pendingActions.removeFirst()
            runActionSafely(controller, next.label, next.action)
        }
    }

    private fun runActionSafely(
        controller: MediaController,
        actionLabel: String,
        action: (MediaController) -> Unit,
    ) {
        try {
            action(controller)
        } catch (t: Throwable) {
            AppErrorLog.record(
                tag = "MediaController.action",
                message = "Exception executing '$actionLabel'",
                throwable = t,
            )
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = t.localizedMessage ?: t.javaClass.simpleName,
                    errorCode = PlaybackErrorCode.GENERIC,
                )
            }
        }
    }

    private fun applySavedShuffleIfNeeded(controller: MediaController) {
        if (!savedShufflePreferenceLoaded || userToggledShuffleBeforeRestore || appliedSavedShuffleToController) {
            return
        }
        appliedSavedShuffleToController = true
        if (controller.shuffleModeEnabled) {
            controller.shuffleModeEnabled = false
        }
        sendSetAppShuffleEnabled(controller, savedShuffleValue)
    }

    private fun restoreControllerQueueAndSeek(
        controller: MediaController,
        queue: List<MediaTrack>,
        startIndex: Int,
        startPositionMs: Long,
    ) {
        val desiredShuffle = if (userToggledShuffleBeforeRestore) {
            _uiState.value.isShuffleEnabled
        } else if (savedShufflePreferenceLoaded) {
            savedShuffleValue
        } else {
            _uiState.value.isShuffleEnabled
        }
        appliedSavedShuffleToController = true
        val desiredSpeed = _uiState.value.playbackSpeed
        if (controller.playbackParameters.speed != desiredSpeed) {
            controller.setPlaybackParameters(
                PlaybackParameters(desiredSpeed, PlaybackTuningMath.DEFAULT_PITCH),
            )
        }
        val safeStartIndex = startIndex.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        val targetTrackId = queue.getOrNull(safeStartIndex)?.id ?: -1L
        if (controller.shuffleModeEnabled) {
            controller.shuffleModeEnabled = false
        }
        sendSetAppShuffleEnabled(controller, desiredShuffle)
        sendRegisterPlaybackSource(
            controller = controller,
            trackId = targetTrackId,
            source = PlaybackSource.RESTORE,
            shuffleOrder = null,
        )
        try {
            controller.setMediaItems(
                queue.map { it.toMediaItem() },
                safeStartIndex,
                startPositionMs.coerceAtLeast(0L),
            )
        } catch (t: Throwable) {
            AppErrorLog.record(
                tag = "MediaController.restoreQueue",
                message = "setMediaItems failed for queueSize=${queue.size}; retrying windowed queue",
                throwable = t,
            )
            val halfWindow = FALLBACK_QUEUE_WINDOW_SIZE / 2
            val from = (safeStartIndex - halfWindow).coerceAtLeast(0)
            val to = (from + FALLBACK_QUEUE_WINDOW_SIZE).coerceAtMost(queue.size)
            val windowed = queue.subList(from, to)
            val adjustedStart = (safeStartIndex - from).coerceIn(0, windowed.lastIndex)
            _uiState.update { it.copy(queue = windowed) }
            controller.setMediaItems(
                windowed.map { it.toMediaItem() },
                adjustedStart,
                startPositionMs.coerceAtLeast(0L),
            )
        }
        if (controller.shuffleModeEnabled) {
            controller.shuffleModeEnabled = false
        }
        syncFromController()
    }

    private fun applyPendingSeekIfReady(controller: MediaController) {
        if (isApplyingPendingSeek) return
        val targetPos = pendingSeekPositionMs ?: return
        if (controller.mediaItemCount == 0) return
        val currentMediaId = controller.currentMediaItem?.mediaId?.toLongOrNull()
        val targetTrackId = pendingSeekTrackId
        if (targetTrackId != null && currentMediaId != null && currentMediaId != targetTrackId) {
            clearPendingSeek()
            return
        }
        if (!controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            return
        }
        val ctrlMaxDuration = controller.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: _uiState.value.durationMs
        val ctrlSafeMax = if (ctrlMaxDuration > 1_000L) ctrlMaxDuration - 1_000L else ctrlMaxDuration
        val clamped = if (ctrlSafeMax > 0L) {
            targetPos.coerceIn(0L, ctrlSafeMax)
        } else {
            targetPos.coerceAtLeast(0L)
        }
        clearPendingSeek()
        markAwaitingSeekAck(currentMediaId ?: targetTrackId, clamped)
        isApplyingPendingSeek = true
        try {
            AppErrorLog.info(
                tag = "MediaController.seekTo",
                message = "Applying deferred seekTo($clamped) for trackId=$currentMediaId (state=${controller.playbackState})",
            )
            controller.seekTo(clamped)
        } finally {
            isApplyingPendingSeek = false
        }
    }

    private fun syncFromController() {
        if (isMutatingControllerQueue) return
        val controller = mediaController ?: return
        applyPendingSeekIfReady(controller)
        if (!appliedSavedShuffleToController && savedShufflePreferenceLoaded) {
            applySavedShuffleIfNeeded(controller)
        }
        val existingState = _uiState.value
        val extras = controller.sessionExtras
        val activeShuffleAck = resolveActiveAwaitingShuffleAck(extras)
        val resolvedShuffleEnabled = when {
            activeShuffleAck != null -> activeShuffleAck
            !savedShufflePreferenceLoaded && !userToggledShuffleBeforeRestore ->
                existingState.isShuffleEnabled
            userToggledShuffleBeforeRestore && !extras.containsKey(PlaybackService.EXTRA_SHUFFLE_ENABLED) ->
                existingState.isShuffleEnabled
            extras.containsKey(PlaybackService.EXTRA_SHUFFLE_ENABLED) ->
                extras.getBoolean(PlaybackService.EXTRA_SHUFFLE_ENABLED, existingState.isShuffleEnabled)
            else -> existingState.isShuffleEnabled
        }

        // On cold start PlaybackService connects idle with mediaItemCount == 0 while _uiState
        // already holds the restored session track & timestamp for the Mini Player. Preserve it.
        if (controller.mediaItemCount == 0 &&
            controller.playbackState == Player.STATE_IDLE &&
            existingState.currentTrack != null
        ) {
            _uiState.update { state ->
                state.copy(
                    isPlaying = false,
                    isBuffering = false,
                    playbackSpeed = PlaybackTuningMath.normalizePlaybackSpeed(
                        controller.playbackParameters.speed,
                    ),
                    repeatMode = controller.repeatMode.toRepeatModeState(),
                    isShuffleEnabled = resolvedShuffleEnabled,
                    shuffleOrder = emptyList(),
                )
            }
            return
        }

        var currentQueue = existingState.queue
        if (controller.mediaItemCount > 0) {
            val matchesExistingOrder = controller.mediaItemCount == currentQueue.size && run {
                var same = true
                for (i in 0 until controller.mediaItemCount) {
                    val controllerId = controller.getMediaItemAt(i).mediaId.toLongOrNull()
                    if (controllerId != currentQueue[i].id) {
                        same = false
                        break
                    }
                }
                same
            }
            if (!matchesExistingOrder) {
                val existingById = if (currentQueue.isNotEmpty()) {
                    currentQueue.associateBy { it.id }
                } else {
                    emptyMap()
                }
                val rebuilt = ArrayList<MediaTrack>(controller.mediaItemCount)
                for (i in 0 until controller.mediaItemCount) {
                    val item = controller.getMediaItemAt(i)
                    val id = item.mediaId.toLongOrNull()
                    val matched = if (id != null) existingById[id] else null
                    rebuilt.add(matched ?: item.toFallbackMediaTrack(fallbackId = -1L - i))
                }
                currentQueue = rebuilt
            }
        }

        val currentMediaId = controller.currentMediaItem?.mediaId?.toLongOrNull()
        val resolvedTrack = currentQueue.firstOrNull { it.id == currentMediaId }
            ?: currentQueue.getOrNull(controller.currentMediaItemIndex)
            ?: controller.currentMediaItem?.toFallbackMediaTrack(fallbackId = currentMediaId ?: -1L)
        val durationMs = controller.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: resolvedTrack?.durationMs
            ?: existingState.durationMs

        val controllerPosMs = controller.currentPosition.coerceAtLeast(0L)
        val activePendingSeek = pendingSeekPositionMs?.takeIf {
            pendingSeekTrackId == null || resolvedTrack?.id == null || pendingSeekTrackId == resolvedTrack.id
        }
        val activeAwaitingAck = resolveActiveAwaitingSeekAck(
            controller = controller,
            resolvedTrackId = resolvedTrack?.id,
            controllerPosMs = controllerPosMs,
        )
        val resolvedPositionMs = when {
            activePendingSeek != null -> activePendingSeek
            activeAwaitingAck != null -> activeAwaitingAck
            controller.playbackState == Player.STATE_IDLE &&
                !controller.isPlaying &&
                controllerPosMs == 0L &&
                existingState.positionMs > 0L &&
                resolvedTrack?.id == existingState.currentTrack?.id -> existingState.positionMs
            else -> controllerPosMs
        }

        val reportedRepeatCount = extras.getInt(
            PlaybackService.EXTRA_REPEAT_COUNT,
            TrackRepeatController.DEFAULT_COUNT,
        )

        val isReloadingActive = reloadingTrackId != null && reloadingTrackId == resolvedTrack?.id
        val isInAutoTransitionGap = !controller.isPlaying &&
            isAutoTransitionGapActive(controller) &&
            controller.playbackState != Player.STATE_ENDED &&
            controller.playbackState != Player.STATE_IDLE &&
            resolvedTrack?.id == existingState.currentTrack?.id
        _uiState.update { state ->
            state.copy(
                currentTrack = resolvedTrack,
                queue = if (currentQueue.isNotEmpty()) currentQueue else state.queue,
                isPlaying = when {
                    isReloadingActive -> state.isPlaying
                    isInAutoTransitionGap -> true
                    else -> controller.isPlaying
                },
                isBuffering = if (isReloadingActive || isInAutoTransitionGap) {
                    false
                } else {
                    controller.playbackState == Player.STATE_BUFFERING
                },
                positionMs = if (isReloadingActive) state.positionMs else resolvedPositionMs,
                durationMs = durationMs,
                playbackSpeed = PlaybackTuningMath.normalizePlaybackSpeed(
                    controller.playbackParameters.speed,
                ),
                repeatMode = controller.repeatMode.toRepeatModeState(),
                isShuffleEnabled = resolvedShuffleEnabled,
                shuffleOrder = emptyList(),
                trackRepeatCount = TrackRepeatController.normalize(reportedRepeatCount),
                errorMessage = state.errorMessage,
                errorCode = state.errorCode,
            )
        }
    }

    private fun isAutoTransitionGapActive(controller: MediaController): Boolean {
        val extrasPending = controller.sessionExtras.getBoolean(
            PlaybackService.EXTRA_AUTO_TRANSITION_GAP_PENDING,
            false,
        )
        return extrasPending || isAutoTransitionGapObserved
    }

    private fun updatePositionTicker() {
        val shouldTick = isUiVisible && mediaController?.isPlaying == true
        if (shouldTick) {
            if (positionTickerJob?.isActive == true) return
            positionTickerJob = controllerScope.launch {
                while (isActive) {
                    val controller = mediaController ?: break
                    if (!controller.isPlaying || !isUiVisible) break
                    val currentMediaId = controller.currentMediaItem?.mediaId?.toLongOrNull()
                        ?: _uiState.value.currentTrack?.id
                    val controllerPosMs = controller.currentPosition.coerceAtLeast(0L)
                    val activeAwaitingAck = resolveActiveAwaitingSeekAck(
                        controller = controller,
                        resolvedTrackId = currentMediaId,
                        controllerPosMs = controllerPosMs,
                    )
                    if (pendingSeekPositionMs == null && activeAwaitingAck == null) {
                        _uiState.update { state ->
                            val durationMs = controller.duration
                                .takeIf { it > 0L && it != C.TIME_UNSET }
                                ?: state.durationMs
                            state.copy(
                                positionMs = controllerPosMs,
                                durationMs = durationMs,
                            )
                        }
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

    private fun MediaTrack.toMediaItem(addedByPlayNext: Boolean = false): MediaItem {
        if (contentUri.isBlank()) {
            AppErrorLog.record(
                tag = "MediaController.toMediaItem",
                message = "Blank contentUri for trackId=$id title=$title",
            )
        }
        val uri = runCatching { Uri.parse(contentUri) }.getOrDefault(Uri.EMPTY)
        val extras = Bundle().apply {
            putLong(PlaybackService.EXTRA_TRACK_ID, id)
            putString(PlaybackService.EXTRA_CONTENT_URI, contentUri)
            putLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, dateModifiedSec)
            putLong(PlaybackService.EXTRA_DATE_ADDED_SEC, dateAddedSec)
            putLong(PlaybackService.EXTRA_DURATION_MS, durationMs)
            putLong(PlaybackService.EXTRA_SIZE_BYTES, sizeBytes)
            if (mediaType != MediaType.AUDIO) {
                putString(PlaybackService.EXTRA_MEDIA_TYPE, mediaType.name)
            }
            if (addedByPlayNext) {
                putBoolean(PlaybackService.EXTRA_ADDED_BY_PLAY_NEXT, true)
                putString(
                    PlaybackService.EXTRA_PLAY_NEXT_TOKEN,
                    "pn_${System.nanoTime()}_$id",
                )
            }
        }
        val safeArtUri = albumArtUri
            ?.takeIf { !it.startsWith("content://media/external/audio/albumart") }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setArtworkUri(safeArtUri)
            .setExtras(extras)
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(uri)
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setMediaUri(uri)
                    .build(),
            )
            .setMediaMetadata(metadataBuilder.build())
            .build()
    }

    private fun MediaItem.toFallbackMediaTrack(fallbackId: Long): MediaTrack {
        val extras = mediaMetadata.extras
        val resolvedId = mediaId.toLongOrNull() ?: extras?.getLong(PlaybackService.EXTRA_TRACK_ID, fallbackId) ?: fallbackId
        val contentUri = localConfiguration?.uri?.toString()
            ?: requestMetadata.mediaUri?.toString()
            ?: extras?.getString(PlaybackService.EXTRA_CONTENT_URI).orEmpty()
        val rawMediaType = extras?.getString(PlaybackService.EXTRA_MEDIA_TYPE)
        val mediaType = runCatching {
            if (rawMediaType != null) MediaType.valueOf(rawMediaType) else MediaType.AUDIO
        }.getOrDefault(MediaType.AUDIO)
        return MediaTrack(
            id = resolvedId,
            title = mediaMetadata.title?.toString().orEmpty(),
            artist = mediaMetadata.artist?.toString().orEmpty(),
            album = mediaMetadata.albumTitle?.toString().orEmpty(),
            folderName = "",
            folderPath = "",
            durationMs = extras?.getLong(PlaybackService.EXTRA_DURATION_MS, 0L) ?: 0L,
            sizeBytes = extras?.getLong(PlaybackService.EXTRA_SIZE_BYTES, 0L) ?: 0L,
            mimeType = localConfiguration?.mimeType.orEmpty(),
            dateAddedSec = extras?.getLong(PlaybackService.EXTRA_DATE_ADDED_SEC, 0L) ?: 0L,
            dateModifiedSec = extras?.getLong(PlaybackService.EXTRA_DATE_MODIFIED_SEC, 0L) ?: 0L,
            contentUri = contentUri,
            albumArtUri = mediaMetadata.artworkUri?.toString()
                ?.takeIf { !it.startsWith("content://media/external/audio/albumart") },
            mediaType = mediaType,
        )
    }

    companion object {
        private const val UI_POSITION_POLL_INTERVAL_MS: Long = 500L
        private const val FALLBACK_QUEUE_WINDOW_SIZE: Int = 250
        private const val SEEK_ACK_TOLERANCE_MS: Long = 2_000L
        private const val SEEK_ACK_TIMEOUT_MS: Long = 15_000L
        private const val MAX_SEEK_ACK_TIMEOUT_MS: Long = 30_000L
        private const val SHUFFLE_ACK_TIMEOUT_MS: Long = 2_000L
    }
}
