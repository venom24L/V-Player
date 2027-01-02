package com.vplayer.core.player.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.os.SystemClock
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.vplayer.core.player.R as PlayerR
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.model.TrackSortOption
import com.vplayer.core.data.repository.MediaLibraryRepository
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.AutoTransitionGapCoordinator
import com.vplayer.core.player.engine.EqualizerManager
import com.vplayer.core.player.engine.ManualPlayCountEvent
import com.vplayer.core.player.engine.ManualPlayCountTracker
import com.vplayer.core.player.engine.PlayTimeDelta
import com.vplayer.core.player.engine.PlayTimeTracker
import com.vplayer.core.player.engine.PlaybackResumePolicy
import com.vplayer.core.player.engine.PlaybackSessionSnapshot
import com.vplayer.core.player.engine.PlaybackSessionStore
import com.vplayer.core.player.engine.PlaybackSkipExecutor
import com.vplayer.core.player.engine.PlaybackTuningMath
import com.vplayer.core.player.engine.QueueOrderOperations
import kotlinx.coroutines.runBlocking
import com.vplayer.core.player.engine.SkipPlayerAdapter
import com.vplayer.core.player.engine.SleepTimerManager
import com.vplayer.core.player.engine.SmartShuffle
import com.vplayer.core.player.engine.TrackRepeatController
import com.vplayer.core.player.engine.TransportNavigationAction
import com.vplayer.core.player.engine.TransportNavigationResolver
import com.vplayer.core.player.engine.UniformShuffle
import com.vplayer.core.player.model.RepeatModeState
import com.vplayer.core.player.widget.PlaybackWidgetUpdater
import com.vplayer.core.player.widget.WidgetColdStartResolver
import com.vplayer.core.player.widget.WidgetPlaybackSnapshot
import com.vplayer.core.player.widget.WidgetPlaybackStore
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * Foreground MediaSessionService hosting a single ExoPlayer instance for audio (and future video).
 *
 * Responsibilities:
 * - Automatic AudioAttributes & AudioFocus (pauses on calls/other media, ducks on notifications).
 * - System MediaStyle notification, lock screen controls, and Bluetooth headset buttons via MediaSession.
 * - Headset unplug handling via setHandleAudioBecomingNoisy(true).
 * - Hardware Equalizer & BassBoost attachment/re-attachment on audioSessionId changes + release.
 * - Playback speed persistence (pitch = 1.0f) restored on startup.
 * - Sleep timer volume Fade Out and End-of-Track pause integration on Main thread.
 * - Periodic (every 5s while playing) and lifecycle auto-save of lastPlayedPosition on Dispatchers.IO.
 * - Auto-resume for long tracks (> 5 min) unless saved position is inside the final 30 seconds.
 */
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    @Inject
    lateinit var mediaLibraryRepository: MediaLibraryRepository

    @Inject
    lateinit var equalizerManager: EqualizerManager

    @Inject
    lateinit var sleepTimerManager: SleepTimerManager

    @Inject
    lateinit var preferencesStore: AudioEffectsPreferencesStore

    @Inject
    lateinit var appPreferencesStore: AppPreferencesStore

    @Inject
    lateinit var widgetPlaybackStore: WidgetPlaybackStore

    @Inject
    lateinit var playbackWidgetUpdater: PlaybackWidgetUpdater

    @Inject
    lateinit var playbackSessionStore: PlaybackSessionStore

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private var mediaSession: MediaSession? = null
    private var exoPlayerInstance: ExoPlayer? = null
    private var notificationBitmapLoader: NotificationArtworkBitmapLoader? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessionPersistMutex = Mutex()
    private val queuePersistSeq = AtomicLong(0L)
    private val sessionPersistSeq = AtomicLong(0L)
    private lateinit var shutdownPersister: PlaybackShutdownPersister
    private val playTimeTracker = PlayTimeTracker(clockMs = SystemClock::elapsedRealtime)
    private var autoSaveJob: Job? = null
    private var playCountThresholdJob: Job? = null
    private var shuffleJob: Job? = null
    private var pendingColdStartRestoreJob: Job? = null

    private var activeTrackId: Long? = null
    private var activeTrackDurationMs: Long = 0L
    private var activeTrackMediaType: MediaType = MediaType.AUDIO
    private var lastKnownPositionMs: Long = 0L
    private var consecutivePlaybackErrors: Int = 0
    private var lastPublishedSnapshot: WidgetPlaybackSnapshot? = null
    private val trackRepeatController = TrackRepeatController()
    private val manualPlayCountTracker = ManualPlayCountTracker(clockMs = SystemClock::elapsedRealtime)
    private val clearedPlayNextTokens = LinkedHashSet<String>()
    private val playNextTokenSeq = AtomicLong(0L)
    private val autoTransitionGapCoordinator = AutoTransitionGapCoordinator()
    private var appShuffleEnabled: Boolean = false
    private var originalQueueMediaItems: List<MediaItem> = emptyList()
    private val excludedLongMediaItemsById = LinkedHashMap<String, MediaItem>()
    private var lastQueueSignature: List<Long> = emptyList()
    private var lastRequestedPlaybackSource: PlaybackSource? = null

    @Volatile
    private var currentSeekIntervalSeconds: Int = AppPreferences.DEFAULT_SEEK_INTERVAL_SECONDS
    @Volatile
    private var includeLongTracksInShuffle: Boolean = false
    @Volatile
    private var customExcludedShuffleTrackIds: Set<Long> = emptySet()
    @Volatile
    private var currentTrackSortOption: TrackSortOption = TrackSortOption()
    @Volatile
    private var currentAccentArgb: Int = DefaultVinylArtwork.DEFAULT_ACCENT_ARGB
    private var currentLanguage: AppLanguage = AppLanguage.ENGLISH
    private var isApplyingRestoredPrefs: Boolean = false
    private var speedSetExternallyBeforeRestore: Boolean = false
    private var shuffleSetExternallyBeforeRestore: Boolean = false
    @Volatile
    private var hasResolvedSavedShuffle: Boolean = false
    private var isMutatingQueueInPlace: Boolean = false
    private var lastPublishedRepeatCount: Int? = null
    private var lastCustomLayoutState: Triple<Int, Boolean, AppLanguage>? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        shutdownPersister = PlaybackShutdownPersister(ioDispatcher)
        appPreferencesStore.currentShuffleEnabledOrNull()?.let { cachedShuffle ->
            appShuffleEnabled = cachedShuffle
            hasResolvedSavedShuffle = true
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setPauseAtEndOfMediaItems(!trackRepeatController.shouldRepeatCurrentTrack)
            .setSeekBackIncrementMs(currentSeekIntervalSeconds * 1_000L)
            .setSeekForwardIncrementMs(currentSeekIntervalSeconds * 1_000L)
            .build()
            .also { player ->
                // Default to REPEAT_MODE_ALL so Sequential and Shuffle queues wrap seamlessly from start.
                player.repeatMode = Player.REPEAT_MODE_ALL
                player.addListener(playbackListener)
                exoPlayerInstance = player
            }

        val forwardingPlayer = SeekIntervalForwardingPlayer(
            player = exoPlayer,
            seekIntervalMsProvider = { currentSeekIntervalSeconds * 1_000L },
            onSkipNext = {
                executeOrderAwareSkipNext(
                    player = exoPlayer,
                    overrideRepeatMode = RepeatModeState.ALL,
                    ensurePlay = true,
                )
            },
            onSkipPrevious = {
                executeOrderAwareSkipPrevious(
                    player = exoPlayer,
                    overrideRepeatMode = RepeatModeState.ALL,
                    forcePreviousTrack = true,
                    ensurePlay = true,
                )
            },
            onBeforePause = {
                cancelAutoTransitionGap(clearBoundary = false)
            },
            onInterceptPlay = {
                handleResumeFromMediaItemEnd(exoPlayer)
            },
            onBeforeSeekOrQueueMutation = {
                if (!autoTransitionGapCoordinator.isExecutingTransition) {
                    cancelAutoTransitionGap(clearBoundary = true)
                }
            },
        )

        val initialCustomLayout = runCatching {
            buildNotificationCustomLayout(
                repeatCount = trackRepeatController.count,
                isShuffleEnabled = appShuffleEnabled,
                language = currentLanguage,
            )
        }.onFailure { t ->
            AppErrorLog.record(
                tag = "PlaybackService.onCreate",
                message = "Failed to build notification custom layout; starting session without custom buttons",
                throwable = t,
            )
        }.getOrDefault(emptyList())

        val bitmapLoader = NotificationArtworkBitmapLoader(
            context = this,
            accentArgbProvider = { currentAccentArgb },
        ).also {
            notificationBitmapLoader = it
        }
        val sessionActivityIntent = createSessionActivityPendingIntent()

        val notificationProvider = object : DefaultMediaNotificationProvider(
            this,
            NotificationIdProvider { DEFAULT_NOTIFICATION_ID },
            PLAYBACK_CHANNEL_ID,
            PlayerR.string.notif_channel_name,
        ) {
            override fun getNotificationContentTitle(metadata: MediaMetadata): CharSequence {
                val raw: CharSequence? = super.getNotificationContentTitle(metadata)
                return raw?.takeIf { it.isNotBlank() } ?: applicationInfo.loadLabel(packageManager)
            }

            override fun getNotificationContentText(metadata: MediaMetadata): CharSequence {
                val raw: CharSequence? = super.getNotificationContentText(metadata)
                return if (raw.isNullOrBlank() || raw.toString() == "<unknown>") "" else raw
            }
        }.apply {
            setSmallIcon(PlayerR.drawable.ic_notif_music)
        }
        setMediaNotificationProvider(notificationProvider)

        val sessionBuilder = MediaSession.Builder(this, forwardingPlayer)
            .setCallback(mediaSessionCallback)
            .setBitmapLoader(bitmapLoader)
            .setCustomLayout(initialCustomLayout)
        if (sessionActivityIntent != null) {
            sessionBuilder.setSessionActivity(sessionActivityIntent)
        }
        mediaSession = sessionBuilder.build()
        if (initialCustomLayout.isNotEmpty()) {
            lastCustomLayoutState = Triple(
                trackRepeatController.count,
                appShuffleEnabled,
                currentLanguage,
            )
        }
        publishRepeatCountToSession()

        // Bind sleep timer callbacks strictly on the Main thread.
        sleepTimerManager.bindPlayerCallbacks(
            onSetVolume = { volume ->
                mediaSession?.player?.volume = volume.coerceIn(0f, 1f)
            },
            onPausePlayback = {
                mediaSession?.player?.pause()
            },
        )

        // Attach audio effects safely (Samsung/MediaTek firmware can throw on invalid session init).
        val initialSessionId = exoPlayer.audioSessionId
        if (initialSessionId != C.AUDIO_SESSION_ID_UNSET && initialSessionId > 0) {
            runCatching { equalizerManager.attachAudioSession(initialSessionId) }
                .onFailure { t ->
                    AppErrorLog.warn(
                        tag = "PlaybackService.equalizer",
                        message = "Failed to attach initial audioSessionId=$initialSessionId",
                        throwable = t,
                    )
                }
        }

        // Restore persisted shuffle preference immediately alongside playback speed (pitch = 1.0f).
        serviceScope.launch {
            val shuffleDeferred = async(ioDispatcher) {
                appPreferencesStore.currentShuffleEnabledOrNull()
                    ?: runCatching { appPreferencesStore.preferencesFlow.first().isShuffleEnabled }
                        .onFailure { AppErrorLog.warn("PlaybackService.prefs", "Failed to load saved shuffle", it) }
                        .getOrDefault(false)
            }
            val speedDeferred = async(ioDispatcher) {
                runCatching { preferencesStore.getSavedPreferences().playbackSpeed }
                    .onFailure { AppErrorLog.warn("PlaybackService.prefs", "Failed to load saved speed", it) }
                    .getOrDefault(1.0f)
            }
            val savedShuffle = shuffleDeferred.await()
            hasResolvedSavedShuffle = true
            isApplyingRestoredPrefs = true
            try {
                if (!shuffleSetExternallyBeforeRestore) {
                    appShuffleEnabled = savedShuffle
                    val exo = exoPlayerInstance
                    if (exo != null && exo.shuffleModeEnabled) {
                        exo.shuffleModeEnabled = false
                    }
                    publishShuffleStateToSession(appShuffleEnabled)
                    updateNotificationCustomLayout()
                }
                val savedSpeed = speedDeferred.await()
                if (!speedSetExternallyBeforeRestore) {
                    mediaSession?.player?.setPlaybackParameters(
                        PlaybackParameters(savedSpeed, PlaybackTuningMath.DEFAULT_PITCH),
                    )
                }
            } finally {
                isApplyingRestoredPrefs = false
            }
        }

        // Keep seek interval, theme accent color, and localized notification labels synchronized live.
        serviceScope.launch {
            appPreferencesStore.preferencesFlow
                .map { prefs -> Triple(prefs.seekIntervalSeconds, prefs.language, prefs.theme) }
                .distinctUntilChanged()
                .collect { (seconds, language, theme) ->
                    val clamped = AppPreferences.clampSeekIntervalSeconds(seconds)
                    val intervalChanged = currentSeekIntervalSeconds != clamped
                    currentSeekIntervalSeconds = clamped
                    currentLanguage = language
                    currentAccentArgb = DefaultVinylArtwork.resolveAccentArgb(theme)
                    updateNotificationCustomLayout()
                    if (intervalChanged) {
                        val updatedSnapshot = withContext(ioDispatcher) {
                            runCatching { widgetPlaybackStore.saveSeekIntervalSeconds(clamped) }.getOrNull()
                        }
                        if (updatedSnapshot != null) {
                            lastPublishedSnapshot = updatedSnapshot
                            serviceScope.launch(ioDispatcher) {
                                runCatching { playbackWidgetUpdater.onPlaybackSnapshotChanged(updatedSnapshot) }
                            }
                        }
                    }
                }
        }
        serviceScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.includeLongTracksInShuffle }
                .distinctUntilChanged()
                .collect { include ->
                    includeLongTracksInShuffle = include
                }
        }
        serviceScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.excludedShuffleTrackIds }
                .distinctUntilChanged()
                .collect { ids ->
                    customExcludedShuffleTrackIds = ids
                }
        }
        serviceScope.launch {
            appPreferencesStore.preferencesFlow
                .map { it.toTrackSortOption() }
                .distinctUntilChanged()
                .collect { option ->
                    currentTrackSortOption = option
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == WidgetColdStartResolver.ACTION_PLAY_PAUSE ||
            action == WidgetColdStartResolver.ACTION_NEXT ||
            action == WidgetColdStartResolver.ACTION_PREVIOUS ||
            action == WidgetColdStartResolver.ACTION_SEEK_BACK ||
            action == WidgetColdStartResolver.ACTION_SEEK_FORWARD
        ) {
            handleWidgetCommand(action)
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    private fun createSessionActivityPendingIntent(): PendingIntent? {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PLAYER, true)
        } ?: return null
        return runCatching {
            PendingIntent.getActivity(
                this,
                SESSION_ACTIVITY_REQUEST_CODE,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }.onFailure { t ->
            AppErrorLog.warn(
                tag = "PlaybackService.sessionActivity",
                message = "Failed creating session activity PendingIntent",
                throwable = t,
            )
        }.getOrNull()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AppErrorLog.info("PlaybackService", "onTaskRemoved: app swiped from recents (activeTrackId=$activeTrackId)")
        flushActivePlaybackState(markWidgetPaused = false)
        super.onTaskRemoved(rootIntent)
    }

    override fun onTrimMemory(level: Int) {
        notificationBitmapLoader?.clearCache()
        DefaultVinylArtwork.clearCache()
        super.onTrimMemory(level)
    }

    override fun onLowMemory() {
        notificationBitmapLoader?.clearCache()
        DefaultVinylArtwork.clearCache()
        super.onLowMemory()
    }

    override fun onDestroy() {
        AppErrorLog.info("PlaybackService", "onDestroy: service destroyed (activeTrackId=$activeTrackId)")
        autoTransitionGapCoordinator.clearAll()
        stopAutoSaveLoop()
        cancelPlayCountThresholdCheck()
        flushActivePlaybackState(markWidgetPaused = true)

        sleepTimerManager.unbindPlayerCallbacks()
        equalizerManager.release()
        shuffleJob?.cancel()
        shuffleJob = null
        pendingColdStartRestoreJob?.cancel()
        pendingColdStartRestoreJob = null
        notificationBitmapLoader?.release()
        notificationBitmapLoader = null
        exoPlayerInstance = null
        mediaSession?.run {
            this.player.removeListener(playbackListener)
            this.player.release()
            release()
            mediaSession = null
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun flushActivePlaybackState(markWidgetPaused: Boolean) {
        // Supersede any in-flight persistSessionAsync / persistQueueOrderAsync launched before this flush.
        val flushSessionSeq = sessionPersistSeq.incrementAndGet()
        queuePersistSeq.incrementAndGet()
        val player = mediaSession?.player
        val finalTrackId = activeTrackId ?: player?.currentMediaItem?.mediaId?.toLongOrNull()
        val finalDurationMs = player?.duration?.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: activeTrackDurationMs
        val rawCurrentPosMs = player?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        val finalCurrentPosMs = if (
            player != null &&
            player.playbackState != Player.STATE_READY &&
            player.playbackState != Player.STATE_ENDED &&
            rawCurrentPosMs == 0L &&
            lastKnownPositionMs > 0L
        ) {
            lastKnownPositionMs
        } else {
            rawCurrentPosMs
        }
        val isVideoTrack = player?.let(::resolveMediaType) == MediaType.VIDEO
        val finalPositionToSave = if (isVideoTrack) {
            PlaybackResumePolicy.resolvePositionToPersist(
                durationMs = finalDurationMs,
                currentPositionMs = finalCurrentPosMs,
            )
        } else {
            0L
        }
        val exactSessionPosMs = if (player?.playbackState == Player.STATE_ENDED) 0L else finalCurrentPosMs
        val sessionSnapshot = player?.let { captureSessionSnapshot(it, overridePosMs = exactSessionPosMs) }

        if (markWidgetPaused) {
            playTimeTracker.onPlaybackStateChanged(mediaType = null, isPlaying = false)
        }
        val finalPlayTimeDelta = playTimeTracker.flushDeltas()

        val pausedWidgetAction: (suspend () -> Unit)? = if (markWidgetPaused) {
            lastPublishedSnapshot?.let { prev ->
                if (prev.isPlaying) {
                    val paused = prev.copy(isPlaying = false)
                    lastPublishedSnapshot = paused
                    suspend {
                        widgetPlaybackStore.saveSnapshot(paused)
                        playbackWidgetUpdater.onPlaybackSnapshotChanged(paused)
                    }
                } else {
                    null
                }
            }
        } else {
            null
        }

        val persistSessionAction: (suspend () -> Unit)? = if (sessionSnapshot != null &&
            sessionSnapshot.hasRestorableTrack &&
            this::playbackSessionStore.isInitialized
        ) {
            val isUnpreparedZero = player.playbackState != Player.STATE_READY &&
                player.playbackState != Player.STATE_ENDED &&
                sessionSnapshot.positionMs == 0L
            suspend {
                val effectivePosMs = if (isUnpreparedZero) {
                    val existing = playbackSessionStore.getSnapshot()
                    if (existing.trackId == sessionSnapshot.trackId && existing.positionMs > 0L) {
                        existing.positionMs
                    } else {
                        sessionSnapshot.positionMs
                    }
                } else {
                    sessionSnapshot.positionMs
                }
                playbackSessionStore.saveSession(
                    trackId = sessionSnapshot.trackId!!,
                    title = sessionSnapshot.title,
                    artist = sessionSnapshot.artist,
                    album = sessionSnapshot.album,
                    contentUri = sessionSnapshot.contentUri,
                    albumArtUri = sessionSnapshot.albumArtUri,
                    durationMs = sessionSnapshot.durationMs,
                    dateModifiedSec = sessionSnapshot.dateModifiedSec,
                    mediaType = sessionSnapshot.mediaType,
                    positionMs = effectivePosMs,
                    queueTrackIds = sessionSnapshot.queueTrackIds,
                    shuffleOrder = sessionSnapshot.shuffleOrder,
                    playNextIndices = sessionSnapshot.playNextIndices,
                    shouldSkipWrite = { flushSessionSeq < sessionPersistSeq.get() },
                )
            }
        } else {
            null
        }

        if (::shutdownPersister.isInitialized) {
            shutdownPersister.persistAsync(
                payload = ShutdownPersistPayload(
                    trackId = if (isVideoTrack) finalTrackId else null,
                    positionMs = finalPositionToSave,
                    playTimeDelta = finalPlayTimeDelta,
                    pausedWidgetAction = pausedWidgetAction,
                    persistSessionAction = persistSessionAction,
                ),
                onPersistPosition = { id, pos ->
                    if (isVideoTrack && this::mediaLibraryRepository.isInitialized) {
                        mediaLibraryRepository.updateLastPlayedPosition(id, pos)
                    }
                },
                onPersistPlayTime = { delta ->
                    if (this::appPreferencesStore.isInitialized) {
                        appPreferencesStore.addPlayTime(delta.musicDeltaMs, delta.videoDeltaMs)
                    }
                },
            )
        }
    }

    @androidx.annotation.VisibleForTesting
    fun awaitShutdownPersistenceForTesting() {
        if (::shutdownPersister.isInitialized) {
            runBlocking {
                shutdownPersister.awaitPendingPersistence()
            }
        }
    }

    private val playbackListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                runCatching { equalizerManager.attachAudioSession(audioSessionId) }
                    .onFailure { t ->
                        AppErrorLog.warn(
                            tag = "PlaybackService.equalizer",
                            message = "Failed to attach audioSessionId=$audioSessionId",
                            throwable = t,
                        )
                    }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val player = mediaSession?.player
            val currentUri = player?.currentMediaItem?.localConfiguration?.uri
            AppErrorLog.record(
                tag = "PlaybackService.onPlayerError",
                message = "code=${error.errorCodeName}(${error.errorCode}) trackId=$activeTrackId uri=$currentUri msg=${error.message}",
                throwable = error,
            )
            cancelAutoTransitionGap(clearBoundary = true)
            cancelPlayCountThresholdCheck()
            manualPlayCountTracker.onCancelledOrSkipped()?.let { token ->
                markPlayNextTokenCleared(token, player)
            }
            if (player != null && player.mediaItemCount > 1 && player.playWhenReady) {
                val maxAutoSkips = (player.mediaItemCount - 1).coerceAtMost(MAX_CONSECUTIVE_ERROR_SKIPS)
                if (consecutivePlaybackErrors < maxAutoSkips) {
                    consecutivePlaybackErrors++
                    executeOrderAwareSkipNext(
                        player = player,
                        overrideRepeatMode = RepeatModeState.ALL,
                        ensurePlay = true,
                    )
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val exo = exoPlayerInstance ?: return
            if (!playWhenReady &&
                reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                !autoTransitionGapCoordinator.isExecutingTransition &&
                !isMutatingQueueInPlace
            ) {
                handleEndOfMediaItemReached(exo)
            } else if (playWhenReady &&
                !autoTransitionGapCoordinator.isExecutingTransition &&
                autoTransitionGapCoordinator.isGapPending
            ) {
                cancelAutoTransitionGap(clearBoundary = true)
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val exo = exoPlayerInstance ?: return
            val shouldPauseAtEnd = repeatMode != Player.REPEAT_MODE_ONE
            if (exo.pauseAtEndOfMediaItems != shouldPauseAtEnd) {
                exo.pauseAtEndOfMediaItems = shouldPauseAtEnd
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = mediaSession?.player ?: return
            val reportedPosMs = player.currentPosition.coerceAtLeast(0L)
            if (reportedPosMs > 0L || player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) {
                lastKnownPositionMs = reportedPosMs
            }
            playTimeTracker.onPlaybackStateChanged(
                mediaType = resolveMediaType(player),
                isPlaying = isPlaying,
            )
            if (isPlaying) {
                consecutivePlaybackErrors = 0
                syncActiveTrackMetadata(player)
                val currentItem = player.currentMediaItem
                val durationMs = resolveActiveTrackDurationMs(player)
                activeTrackId?.let { id ->
                    manualPlayCountTracker.onPlayingStateChanged(
                        trackId = id,
                        isPlaying = true,
                        durationMs = durationMs,
                        isPlayNextItem = isPlayNextFlagged(currentItem),
                        playNextToken = extractPlayNextToken(currentItem),
                    )?.let { event ->
                        handleManualPlayCountEvent(event, player)
                    }
                }
                schedulePlayCountThresholdCheck(player)
                persistSessionAsync(player)
                startAutoSaveLoop()
            } else {
                stopAutoSaveLoop()
                cancelPlayCountThresholdCheck()
                manualPlayCountTracker.onPlayingStateChanged(
                    trackId = activeTrackId,
                    isPlaying = false,
                    durationMs = resolveActiveTrackDurationMs(player),
                )?.let { event ->
                    handleManualPlayCountEvent(event, player)
                }
                if (autoTransitionGapCoordinator.isGapPending) {
                    flushAndPersistPlayTimeAsync()
                    return
                }
                persistCurrentPositionNow(resetToZeroIfNearEnd = true)
                persistSessionAsync(player)
                flushAndPersistPlayTimeAsync()
            }
            publishWidgetSnapshotIfChanged(player)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val player = mediaSession?.player ?: return
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                AppErrorLog.info(
                    tag = "PlaybackService.ExoPlayer",
                    message = "Playlist updated: mediaItemCount=${player.mediaItemCount} currentIndex=${player.currentMediaItemIndex} uri=${player.currentMediaItem?.localConfiguration?.uri}",
                )
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = mediaSession?.player ?: return
            val stateName = when (playbackState) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> playbackState.toString()
            }
            if (playbackState != Player.STATE_BUFFERING) {
                AppErrorLog.info(
                    tag = "PlaybackService.ExoPlayer",
                    message = "State=$stateName playWhenReady=${player.playWhenReady} mediaItemCount=${player.mediaItemCount} index=${player.currentMediaItemIndex}",
                )
            }
            if (playbackState == Player.STATE_ENDED) {
                cancelAutoTransitionGap(clearBoundary = true)
                stopAutoSaveLoop()
                cancelPlayCountThresholdCheck()
                playTimeTracker.onPlaybackStateChanged(mediaType = null, isPlaying = false)
                flushAndPersistPlayTimeAsync()
                val finishedId = activeTrackId
                if (finishedId != null && activeTrackMediaType == MediaType.VIDEO) {
                    persistPositionAsync(finishedId, 0L)
                }
                manualPlayCountTracker.onTrackEndedEvents(finishedId).forEach { event ->
                    handleManualPlayCountEvent(event, player)
                }
                manualPlayCountTracker.consumePendingUnconsumedPlayNextToken()?.let { token ->
                    markPlayNextTokenCleared(token, player)
                }
                lastKnownPositionMs = 0L
                persistSessionAsync(player, overridePosMs = 0L)
                sleepTimerManager.onTrackEnded()
                publishWidgetSnapshotIfChanged(player)
            } else if (playbackState == Player.STATE_READY) {
                consecutivePlaybackErrors = 0
                syncActiveTrackMetadata(player)
                manualPlayCountTracker.onDurationUpdated(resolveActiveTrackDurationMs(player))?.let { event ->
                    handleManualPlayCountEvent(event, player)
                }
                if (player.isPlaying) {
                    schedulePlayCountThresholdCheck(player)
                }
                lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                persistSessionAsync(player, overridePosMs = lastKnownPositionMs)
                publishWidgetSnapshotIfChanged(player)
                prefetchAdjacentNotificationArtwork(player)
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            if (!isApplyingRestoredPrefs) {
                speedSetExternallyBeforeRestore = true
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            // Single source of truth: ExoPlayer's internal ShuffleOrder is always kept disabled.
            // If an external controller (Bluetooth/Auto) turns it on, intercept and run one
            // uniform Fisher-Yates shuffle over the full queue instead.
            if (!shuffleModeEnabled) return
            val exo = exoPlayerInstance ?: return
            isApplyingRestoredPrefs = true
            try {
                exo.shuffleModeEnabled = false
            } finally {
                isApplyingRestoredPrefs = false
            }
            shuffleSetExternallyBeforeRestore = true
            applyManualWeightedShuffle(exo, action = "externalToggle")
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val isDelayedAuto = autoTransitionGapCoordinator.isExecutingTransition
            if (!isDelayedAuto &&
                (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)
            ) {
                cancelAutoTransitionGap(clearBoundary = true)
            }
            val oldTrackId = oldPosition.mediaItem?.mediaId?.toLongOrNull()
            if (oldTrackId != null && oldTrackId == activeTrackId && !isDelayedAuto) {
                lastKnownPositionMs = oldPosition.positionMs.coerceAtLeast(0L)
            }
            val player = mediaSession?.player
            if (player != null) {
                playTimeTracker.onSeekOrDiscontinuity(resolveMediaType(player))
                if ((reason == Player.DISCONTINUITY_REASON_SEEK ||
                        reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) &&
                    !isDelayedAuto
                ) {
                    manualPlayCountTracker.onPositionDiscontinuity(
                        durationMs = resolveActiveTrackDurationMs(player),
                    )?.let { event ->
                        handleManualPlayCountEvent(event, player)
                    }
                    if (player.isPlaying) {
                        schedulePlayCountThresholdCheck(player)
                    }
                    val seekPos = newPosition.positionMs.coerceAtLeast(0L)
                    lastKnownPositionMs = seekPos
                    persistSessionAsync(player, overridePosMs = seekPos)
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = mediaSession?.player ?: return
            val isDelayedAuto = autoTransitionGapCoordinator.isExecutingTransition
            if (!isDelayedAuto &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            ) {
                cancelAutoTransitionGap(clearBoundary = true)
            }
            val previousTrackId = if (isDelayedAuto) {
                autoTransitionGapCoordinator.pendingFromTrackId ?: activeTrackId
            } else {
                activeTrackId
            }
            val previousDuration = activeTrackDurationMs
            val previousPosition = lastKnownPositionMs

            playTimeTracker.onPlaybackStateChanged(
                mediaType = resolveMediaType(player),
                isPlaying = player.isPlaying,
            )
            flushAndPersistPlayTimeAsync()

            val completedNaturally = isDelayedAuto ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT

            val previousMediaType = activeTrackMediaType
            if (!isDelayedAuto && previousTrackId != null && previousMediaType == MediaType.VIDEO) {
                val positionToSave = if (completedNaturally) {
                    0L
                } else {
                    PlaybackResumePolicy.resolvePositionToPersist(
                        durationMs = previousDuration,
                        currentPositionMs = previousPosition,
                    )
                }
                persistPositionAsync(previousTrackId, positionToSave)
            }

            syncActiveTrackMetadata(player)
            lastKnownPositionMs = if (isDelayedAuto) 0L else player.currentPosition.coerceAtLeast(0L)

            val newTrackId = mediaItem?.mediaId?.toLongOrNull()
            val switchedToDifferentTrack = newTrackId != null &&
                previousTrackId != null &&
                newTrackId != previousTrackId
            val isNaturalRepeatSameTrack = completedNaturally &&
                newTrackId != null &&
                previousTrackId != null &&
                newTrackId == previousTrackId
            val isSameTrackPlaylistChange = !completedNaturally &&
                !switchedToDifferentTrack &&
                previousTrackId != null &&
                newTrackId == previousTrackId &&
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                (isMutatingQueueInPlace || !manualPlayCountTracker.hasPendingManualRequestFor(newTrackId))

            if (isDelayedAuto) {
                // End accounting (repeat decrement, manual play count, sleep timer, video reset)
                // already completed cleanly when the previous track finished before the 400ms gap.
                applyTrackRepeatMode(player)
                publishRepeatCountToSession()
            } else {
                // Respect End-of-Track sleep timer before advancing or repeating.
                val blockedBySleepTimer = completedNaturally && sleepTimerManager.onTrackEnded()

                // Per-track repeat counter runs strictly inside PlaybackService so it works with screen off.
                when (reason) {
                    Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                    Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                    -> {
                        val remainingAfter = trackRepeatController.onTrackCompletedNaturally()
                        manualPlayCountTracker.onNaturalTransitionEvents(
                            previousTrackId = previousTrackId,
                            newTrackId = newTrackId,
                            isRepeatTransition = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                            remainingRepeatCountAfter = remainingAfter,
                            blockedBySleepTimer = blockedBySleepTimer,
                        ).forEach { event ->
                            handleManualPlayCountEvent(event, player)
                        }
                        manualPlayCountTracker.consumePendingUnconsumedPlayNextToken()?.let { token ->
                            markPlayNextTokenCleared(token, player)
                        }
                        if (blockedBySleepTimer) {
                            return
                        }
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                    }

                    Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                    Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                    -> {
                        if (blockedBySleepTimer) {
                            return
                        }
                        if (switchedToDifferentTrack) {
                            trackRepeatController.onManualTrackSelected()
                            applyTrackRepeatMode(player)
                            publishRepeatCountToSession()
                        }
                    }
                }
            }

            if (!isNaturalRepeatSameTrack &&
                !isSameTrackPlaylistChange &&
                (switchedToDifferentTrack || previousTrackId == null || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            ) {
                manualPlayCountTracker.onActiveItemChanged(
                    trackId = newTrackId,
                    durationMs = resolveActiveTrackDurationMs(player),
                    isPlayNextItem = isPlayNextFlagged(mediaItem),
                    playNextToken = extractPlayNextToken(mediaItem),
                    isPlaying = player.isPlaying,
                )?.let { skippedToken ->
                    markPlayNextTokenCleared(skippedToken, player)
                }
                if (player.isPlaying) {
                    schedulePlayCountThresholdCheck(player)
                } else {
                    cancelPlayCountThresholdCheck()
                }
            }

            // Single source of truth: queue order inside ExoPlayer is always linear (no ShuffleOrder).
            val exo = exoPlayerInstance
            if (exo != null && !isMutatingQueueInPlace && reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                val requestedSource = lastRequestedPlaybackSource
                lastRequestedPlaybackSource = null
                if (requestedSource != PlaybackSource.SHUFFLE &&
                    requestedSource != PlaybackSource.RESTORE &&
                    requestedSource != PlaybackSource.QUEUE
                ) {
                    if (appShuffleEnabled && requestedSource != PlaybackSource.PLAY_ALL) {
                        originalQueueMediaItems = emptyList()
                    } else {
                        originalQueueMediaItems = snapshotMediaItems(exo)
                    }
                    excludedLongMediaItemsById.clear()
                }
                if (exo.shuffleModeEnabled) {
                    exo.shuffleModeEnabled = false
                }
                lastQueueSignature = snapshotMediaIds(exo)
                publishShuffleStateToSession(appShuffleEnabled)
            }

            if (switchedToDifferentTrack) {
                triggerNotificationUpdate()
            }
            prefetchAdjacentNotificationArtwork(player)
            persistSessionAsync(player, overridePosMs = lastKnownPositionMs)
            publishWidgetSnapshotIfChanged(player)
        }
    }

    private fun handleEndOfMediaItemReached(exo: ExoPlayer) {
        val nextIndex = AutoTransitionGapCoordinator.resolveNextWindowIndex(exo)
            ?: return // No next item (e.g. REPEAT_MODE_OFF at queue end); STATE_ENDED listener handles final stop.

        stopAutoSaveLoop()
        playTimeTracker.onPlaybackStateChanged(mediaType = null, isPlaying = false)
        flushAndPersistPlayTimeAsync()

        val finishedTrackId = activeTrackId ?: exo.currentMediaItem?.mediaId?.toLongOrNull()
        val finishedMediaType = activeTrackMediaType
        if (finishedTrackId != null && finishedMediaType == MediaType.VIDEO) {
            persistPositionAsync(finishedTrackId, 0L)
        }
        lastKnownPositionMs = 0L

        val blockedBySleepTimer = sleepTimerManager.onTrackEnded()
        val remainingAfter = trackRepeatController.onTrackCompletedNaturally()
        val nextTrackId = exo.getMediaItemAt(nextIndex).mediaId.toLongOrNull()
        val isCustomRepeatTransition = !blockedBySleepTimer &&
            nextTrackId != null &&
            nextTrackId == finishedTrackId &&
            nextIndex == exo.currentMediaItemIndex
        cancelPlayCountThresholdCheck()
        manualPlayCountTracker.onNaturalTransitionEvents(
            previousTrackId = finishedTrackId,
            newTrackId = if (blockedBySleepTimer) null else nextTrackId,
            isRepeatTransition = isCustomRepeatTransition,
            remainingRepeatCountAfter = remainingAfter,
            blockedBySleepTimer = blockedBySleepTimer,
        ).forEach { event ->
            handleManualPlayCountEvent(event, exo)
        }
        manualPlayCountTracker.consumePendingUnconsumedPlayNextToken()?.let { token ->
            markPlayNextTokenCleared(token, exo)
        }
        applyTrackRepeatMode(exo)
        publishRepeatCountToSession()

        if (blockedBySleepTimer) {
            autoTransitionGapCoordinator.markPausedAtBoundary(finishedTrackId)
            publishAutoTransitionGapState(false)
            publishWidgetSnapshotIfChanged(exo)
            return
        }

        autoTransitionGapCoordinator.scheduleGap(
            scope = serviceScope,
            fromTrackId = finishedTrackId,
            onStateChanged = ::publishAutoTransitionGapState,
            onComplete = {
                val activeExo = exoPlayerInstance ?: return@scheduleGap
                if (sleepTimerManager.onTrackEnded()) {
                    autoTransitionGapCoordinator.markPausedAtBoundary(finishedTrackId)
                    publishAutoTransitionGapState(false)
                    publishWidgetSnapshotIfChanged(activeExo)
                    return@scheduleGap
                }
                executeDelayedAutoTransition(
                    exo = activeExo,
                    finishedTrackId = finishedTrackId,
                )
            },
        )
    }

    private fun executeDelayedAutoTransition(
        exo: ExoPlayer,
        finishedTrackId: Long?,
    ) {
        val nextIndex = AutoTransitionGapCoordinator.resolveNextWindowIndex(exo)
        if (nextIndex == null) {
            autoTransitionGapCoordinator.clearAll()
            publishAutoTransitionGapState(false)
            publishWidgetSnapshotIfChanged(exo)
            return
        }
        val currentIndex = exo.currentMediaItemIndex
        autoTransitionGapCoordinator.isExecutingTransition = true
        try {
            if (nextIndex == currentIndex) {
                exo.seekTo(nextIndex, 0L)
                if (exo.playbackState == Player.STATE_IDLE) {
                    exo.prepare()
                }
                lastKnownPositionMs = 0L
                exo.play()
                persistSessionAsync(exo, overridePosMs = 0L)
                publishWidgetSnapshotIfChanged(exo)
            } else {
                exo.seekTo(nextIndex, 0L)
                if (exo.playbackState == Player.STATE_IDLE) {
                    exo.prepare()
                }
                exo.play()
            }
        } finally {
            autoTransitionGapCoordinator.isExecutingTransition = false
        }
    }

    private fun handleResumeFromMediaItemEnd(exo: ExoPlayer): Boolean {
        if (exo.mediaItemCount == 0) {
            restoreSessionQueueAndRun(action = "play") { restored ->
                restored.play()
                publishWidgetSnapshotIfChanged(restored)
            }
            return true
        }
        if (!autoTransitionGapCoordinator.consumeBoundaryOnResume(::publishAutoTransitionGapState)) {
            return false
        }
        val finishedTrackId = activeTrackId ?: exo.currentMediaItem?.mediaId?.toLongOrNull()
        executeDelayedAutoTransition(exo, finishedTrackId)
        return true
    }

    private fun cancelAutoTransitionGap(clearBoundary: Boolean) {
        autoTransitionGapCoordinator.cancelGap(
            clearBoundary = clearBoundary,
            onStateChanged = ::publishAutoTransitionGapState,
        )
    }

    private fun publishAutoTransitionGapState(isPending: Boolean) {
        val session = mediaSession ?: return
        val currentFlag = session.sessionExtras.getBoolean(EXTRA_AUTO_TRANSITION_GAP_PENDING, false)
        if (currentFlag == isPending) return
        val updatedExtras = Bundle(session.sessionExtras).apply {
            putBoolean(EXTRA_AUTO_TRANSITION_GAP_PENDING, isPending)
        }
        session.setSessionExtras(updatedExtras)
    }

    private fun applyTrackRepeatMode(player: Player) {
        val shouldRepeatCurrent = trackRepeatController.shouldRepeatCurrentTrack
        val targetMode = if (shouldRepeatCurrent) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_ALL
        }
        if (player.repeatMode != targetMode) {
            player.repeatMode = targetMode
        }
        (player as? ExoPlayer ?: exoPlayerInstance)?.let { exo ->
            val shouldPauseAtEnd = !shouldRepeatCurrent
            if (exo.pauseAtEndOfMediaItems != shouldPauseAtEnd) {
                exo.pauseAtEndOfMediaItems = shouldPauseAtEnd
            }
        }
    }

    private fun publishRepeatCountToSession() {
        val session = mediaSession ?: return
        val count = trackRepeatController.count
        if (lastPublishedRepeatCount != count ||
            session.sessionExtras.getInt(EXTRA_REPEAT_COUNT, Int.MIN_VALUE) != count
        ) {
            lastPublishedRepeatCount = count
            val updatedExtras = Bundle(session.sessionExtras).apply {
                putInt(EXTRA_REPEAT_COUNT, count)
            }
            session.setSessionExtras(updatedExtras)
        }
        updateNotificationCustomLayout()
    }

    private fun updateNotificationCustomLayout(force: Boolean = false) {
        val session = mediaSession ?: return
        val state = Triple(
            trackRepeatController.count,
            appShuffleEnabled,
            currentLanguage,
        )
        if (!force && lastCustomLayoutState == state) {
            return
        }
        runCatching {
            session.setCustomLayout(
                buildNotificationCustomLayout(
                    repeatCount = state.first,
                    isShuffleEnabled = state.second,
                    language = state.third,
                ),
            )
            lastCustomLayoutState = state
        }.onFailure { t ->
            AppErrorLog.warn(
                tag = "PlaybackService.customLayout",
                message = "Failed to update notification custom layout",
                throwable = t,
            )
        }
    }

    private fun resetTrackRepeatAndSync(player: Player) {
        val previousCount = trackRepeatController.count
        trackRepeatController.onManualTrackSelected()
        applyTrackRepeatMode(player)
        if (previousCount != trackRepeatController.count || lastPublishedRepeatCount != trackRepeatController.count) {
            publishRepeatCountToSession()
        }
    }

    /**
     * Pre-warms notification artwork for `next`, `previous`, and `next + 1` in the real
     * playback order (including active [ShuffleOrder] when shuffle is enabled) so tapping
     * Next/Previous in the notification or Now Bar resolves immediately from memory.
     */
    private fun prefetchAdjacentNotificationArtwork(player: Player) {
        val loader = notificationBitmapLoader ?: return
        val count = player.mediaItemCount
        if (count <= 1) return
        val currentIdx = player.currentMediaItemIndex
        if (currentIdx !in 0 until count) return
        val tl = player.currentTimeline
        if (tl.isEmpty) return
        val shuffled = false

        val candidates = ArrayList<MediaMetadata>(3)
        val seenIndices = HashSet<Int>(4).apply { add(currentIdx) }

        val next1 = tl.getNextWindowIndex(currentIdx, Player.REPEAT_MODE_ALL, shuffled)
            .takeIf { it != C.INDEX_UNSET && it in 0 until count }
        if (next1 != null && seenIndices.add(next1)) {
            candidates.add(player.getMediaItemAt(next1).mediaMetadata)
        }

        val prev1 = tl.getPreviousWindowIndex(currentIdx, Player.REPEAT_MODE_ALL, shuffled)
            .takeIf { it != C.INDEX_UNSET && it in 0 until count }
        if (prev1 != null && seenIndices.add(prev1)) {
            candidates.add(player.getMediaItemAt(prev1).mediaMetadata)
        }

        if (next1 != null && count > 2) {
            val next2 = tl.getNextWindowIndex(next1, Player.REPEAT_MODE_ALL, shuffled)
                .takeIf { it != C.INDEX_UNSET && it in 0 until count }
            if (next2 != null && seenIndices.add(next2)) {
                candidates.add(player.getMediaItemAt(next2).mediaMetadata)
            }
        }

        if (candidates.isNotEmpty()) {
            loader.prefetch(candidates)
        }
    }

    private fun publishShuffleStateToSession(enabled: Boolean) {
        if (!hasResolvedSavedShuffle && !shuffleSetExternallyBeforeRestore) return
        val session = mediaSession ?: return
        val updatedExtras = Bundle(session.sessionExtras).apply {
            putBoolean(EXTRA_SHUFFLE_ENABLED, enabled)
            remove(EXTRA_SHUFFLE_ORDER)
        }
        session.setSessionExtras(updatedExtras)
    }

    private fun snapshotMediaIds(player: Player): List<Long> {
        val count = player.mediaItemCount
        if (count == 0) return emptyList()
        val ids = ArrayList<Long>(count)
        for (i in 0 until count) {
            ids.add(player.getMediaItemAt(i).mediaId.toLongOrNull() ?: (-1L - i))
        }
        return ids
    }

    private fun snapshotMediaItems(player: Player): List<MediaItem> {
        val count = player.mediaItemCount
        if (count == 0) return emptyList()
        val items = ArrayList<MediaItem>(count)
        for (i in 0 until count) {
            items.add(player.getMediaItemAt(i))
        }
        return items
    }

    private fun sameMediaIdSet(a: List<MediaItem>, b: List<MediaItem>): Boolean {
        if (a.size != b.size) return false
        val counts = HashMap<String, Int>(a.size)
        for (item in a) {
            counts[item.mediaId] = (counts[item.mediaId] ?: 0) + 1
        }
        for (item in b) {
            val remaining = counts[item.mediaId] ?: return false
            if (remaining <= 1) counts.remove(item.mediaId) else counts[item.mediaId] = remaining - 1
        }
        return counts.isEmpty()
    }

    /**
     * Single source of truth for service-side shuffle: leaves history and the currently playing
     * item (0..currentIndex) completely untouched, shuffles only upcoming items with weighted
     * random sampling + artist separation + optional >15m exclusion, logs the first 10 upcoming
     * tracks, keeps `exoPlayer.shuffleModeEnabled = false`, and updates upcoming items in place
     * with `replaceMediaItems` (never calling `setMediaItems`, `prepare`, or `seekTo`).
     */
    private fun applyManualWeightedShuffle(exo: ExoPlayer, action: String) {
        shuffleJob?.cancel()
        if (exo.shuffleModeEnabled) {
            isApplyingRestoredPrefs = true
            try {
                exo.shuffleModeEnabled = false
            } finally {
                isApplyingRestoredPrefs = false
            }
        }
        val count = exo.mediaItemCount
        if (count == 0) {
            hasResolvedSavedShuffle = true
            appShuffleEnabled = true
            publishShuffleStateToSession(true)
            updateNotificationCustomLayout()
            serviceScope.launch(ioDispatcher) {
                runCatching { appPreferencesStore.setShuffleEnabled(true) }
            }
            return
        }

        // Always move the active item to index 0 and shuffle ALL other items (above and below,
        // including already played ones) after it — both when turning shuffle ON and on reshuffle.
        val wasAlreadyShuffled = appShuffleEnabled
        val currentIdx = exo.currentMediaItemIndex.coerceIn(0, count - 1)
        val currentItems = snapshotMediaItems(exo)
        val activeItem = currentItems[currentIdx]
        val activeMediaId = activeItem.mediaId
        val activeArtist = activeItem.mediaMetadata.artist?.toString()
        val historyAndCurrent = listOf(activeItem)
        val existingUpcoming = ArrayList<MediaItem>((currentItems.size - 1).coerceAtLeast(0)).apply {
            for (i in currentItems.indices) {
                if (i != currentIdx) add(currentItems[i])
            }
        }
        if (!wasAlreadyShuffled || originalQueueMediaItems.isEmpty()) {
            originalQueueMediaItems = ArrayList(currentItems)
        }
        val candidatePool = mergeExcludedLongMediaItems(historyAndCurrent, existingUpcoming)
        val includeLong = includeLongTracksInShuffle
        val realIds = candidatePool.mapNotNull { it.mediaId.toLongOrNull() }

        shuffleJob = serviceScope.launch {
            val statsAndDurations = if (realIds.isNotEmpty() && this@PlaybackService::mediaLibraryRepository.isInitialized) {
                withContext(ioDispatcher) {
                    val stats = runCatching { mediaLibraryRepository.getTrackShuffleStats(realIds) }
                        .getOrDefault(emptyMap())
                    val durations = runCatching {
                        mediaLibraryRepository.getTracksByIds(realIds).associate { it.id to it.durationMs }
                    }.getOrDefault(emptyMap())
                    stats to durations
                }
            } else {
                emptyMap<Long, com.vplayer.core.data.model.TrackShuffleStats>() to emptyMap()
            }
            val (statsById, durationsById) = statsAndDurations
            val customExcluded = appPreferencesStore.currentExcludedShuffleTrackIdsOrNull()
                ?: customExcludedShuffleTrackIds
            var newUpcoming = UniformShuffle.weightedShuffleMediaItems(
                items = candidatePool,
                statsById = statsById,
                durationsById = durationsById,
                includeLongTracks = includeLong,
                excludedTrackIds = customExcluded,
                avoidLeadingArtist = activeArtist,
                fallbackToAllIfEmpty = false,
            )
            if (wasAlreadyShuffled && newUpcoming.size >= 2 && sameMediaIdOrder(newUpcoming, existingUpcoming)) {
                for (attempt in 0 until 4) {
                    val retry = UniformShuffle.weightedShuffleMediaItems(
                        items = candidatePool,
                        statsById = statsById,
                        durationsById = durationsById,
                        includeLongTracks = includeLong,
                        excludedTrackIds = customExcluded,
                        avoidLeadingArtist = activeArtist,
                        fallbackToAllIfEmpty = false,
                    )
                    if (!sameMediaIdOrder(retry, existingUpcoming)) {
                        newUpcoming = retry
                        break
                    }
                }
                if (sameMediaIdOrder(newUpcoming, existingUpcoming)) {
                    newUpcoming = newUpcoming.reversed()
                }
            }
            updateExcludedLongMediaItems(
                candidatePool = candidatePool,
                included = newUpcoming,
                durationsById = durationsById,
                includeLong = includeLong,
                customExcludedIds = customExcluded,
            )
            UniformShuffle.logMediaItemShuffleResult(action = action, items = newUpcoming)

            val activeExo = exoPlayerInstance ?: return@launch
            val safeIdx = findExoIndexForMediaId(activeExo, activeMediaId)
            isMutatingQueueInPlace = true
            try {
                if (activeExo.shuffleModeEnabled) {
                    activeExo.shuffleModeEnabled = false
                }
                hasResolvedSavedShuffle = true
                appShuffleEnabled = true
                replaceItemsAroundActiveInPlace(
                    exo = activeExo,
                    activeIndex = safeIdx,
                    beforeItems = emptyList(),
                    afterItems = newUpcoming,
                )
                lastQueueSignature = snapshotMediaIds(activeExo)
                publishShuffleStateToSession(true)
                prefetchAdjacentNotificationArtwork(activeExo)
                persistQueueOrderAsync(activeExo)
            } finally {
                isMutatingQueueInPlace = false
            }
            updateNotificationCustomLayout()
            serviceScope.launch(ioDispatcher) {
                runCatching { appPreferencesStore.setShuffleEnabled(true) }
            }
        }
    }

    private fun sameMediaIdOrder(a: List<MediaItem>, b: List<MediaItem>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].mediaId != b[i].mediaId) return false
        }
        return true
    }

    private fun restoreMediaItemsFromSnapshot(
        snapshot: List<MediaItem>,
        merged: List<MediaItem>,
        sortOption: TrackSortOption,
    ): List<MediaItem> {
        if (snapshot.isEmpty()) {
            return sortMediaItemsByOption(merged, sortOption)
        }
        val poolById = HashMap<String, ArrayDeque<MediaItem>>(merged.size)
        for (item in merged) {
            poolById.getOrPut(item.mediaId) { ArrayDeque() }.addLast(item)
        }
        val restored = ArrayList<MediaItem>(merged.size)
        var matchedAny = false
        for (snapItem in snapshot) {
            val queueForId = poolById[snapItem.mediaId]
            if (queueForId != null && queueForId.isNotEmpty()) {
                restored.add(queueForId.removeFirst())
                matchedAny = true
            }
        }
        if (!matchedAny) {
            return sortMediaItemsByOption(merged, sortOption)
        }
        for (item in merged) {
            val queueForId = poolById[item.mediaId]
            if (queueForId != null && queueForId.isNotEmpty()) {
                restored.add(queueForId.removeFirst())
            }
        }
        return restored
    }

    private fun disableManualShuffle(exo: ExoPlayer) {
        shuffleJob?.cancel()
        hasResolvedSavedShuffle = true
        appShuffleEnabled = false
        if (exo.shuffleModeEnabled) {
            isApplyingRestoredPrefs = true
            try {
                exo.shuffleModeEnabled = false
            } finally {
                isApplyingRestoredPrefs = false
            }
        }
        val count = exo.mediaItemCount
        if (count > 0) {
            val currentIdx = exo.currentMediaItemIndex.coerceIn(0, count - 1)
            val currentItems = snapshotMediaItems(exo)
            val activeItem = currentItems[currentIdx]
            val merged = mergeAllMediaItemsUnique(currentItems, activeItem)
            val sortOption = appPreferencesStore.currentSortOptionOrNull() ?: currentTrackSortOption
            val restoredItems = restoreMediaItemsFromSnapshot(originalQueueMediaItems, merged, sortOption)
            val targetIdx = restoredItems.indexOfFirst { it.mediaId == activeItem.mediaId }.coerceAtLeast(0)
            val beforeItems = if (targetIdx > 0) restoredItems.subList(0, targetIdx) else emptyList()
            val afterItems = if (targetIdx + 1 < restoredItems.size) {
                restoredItems.subList(targetIdx + 1, restoredItems.size)
            } else {
                emptyList()
            }
            excludedLongMediaItemsById.clear()
            val changed = !sameMediaIdOrder(currentItems, restoredItems)
            if (changed) {
                isMutatingQueueInPlace = true
                try {
                    replaceItemsAroundActiveInPlace(
                        exo = exo,
                        activeIndex = currentIdx,
                        beforeItems = beforeItems,
                        afterItems = afterItems,
                    )
                    lastQueueSignature = snapshotMediaIds(exo)
                } finally {
                    isMutatingQueueInPlace = false
                }
            }
        } else {
            excludedLongMediaItemsById.clear()
        }
        publishShuffleStateToSession(false)
        prefetchAdjacentNotificationArtwork(exo)
        persistQueueOrderAsync(exo)
        updateNotificationCustomLayout()
        serviceScope.launch(ioDispatcher) {
            runCatching { appPreferencesStore.setShuffleEnabled(false) }
        }
    }

    private fun mergeAllMediaItemsUnique(
        currentItems: List<MediaItem>,
        activeItem: MediaItem,
    ): List<MediaItem> {
        val seenIds = HashSet<String>(currentItems.size + excludedLongMediaItemsById.size + 1)
        val merged = ArrayList<MediaItem>(currentItems.size + excludedLongMediaItemsById.size + 1)
        seenIds.add(activeItem.mediaId)
        merged.add(activeItem)
        for (item in currentItems) {
            if (seenIds.add(item.mediaId)) {
                merged.add(item)
            }
        }
        for ((_, item) in excludedLongMediaItemsById) {
            if (seenIds.add(item.mediaId)) {
                merged.add(item)
            }
        }
        return merged
    }

    private fun sortMediaItemsByOption(
        items: List<MediaItem>,
        sortOption: TrackSortOption,
    ): List<MediaItem> {
        if (items.size <= 1) return items.toList()
        val itemByIndex = HashMap<Int, MediaItem>(items.size)
        val proxyTracks = items.mapIndexed { idx, item ->
            itemByIndex[idx] = item
            val extras = item.mediaMetadata.extras
            val trackId = item.mediaId.toLongOrNull() ?: (-1L - idx)
            MediaTrack(
                id = trackId,
                title = item.mediaMetadata.title?.toString().orEmpty(),
                artist = item.mediaMetadata.artist?.toString().orEmpty(),
                album = item.mediaMetadata.albumTitle?.toString().orEmpty(),
                folderName = "",
                folderPath = "",
                durationMs = extras?.getLong(EXTRA_DURATION_MS, 0L) ?: 0L,
                sizeBytes = extras?.getLong(EXTRA_SIZE_BYTES, 0L) ?: 0L,
                mimeType = "",
                dateAddedSec = extras?.getLong(EXTRA_DATE_ADDED_SEC, 0L) ?: 0L,
                contentUri = "",
                albumArtUri = null,
                dateModifiedSec = extras?.getLong(EXTRA_DATE_MODIFIED_SEC, 0L) ?: 0L,
                playCount = idx, // preserve fallback index lookup cleanly via id map below
            )
        }
        val itemByMediaId = items.associateBy { it.mediaId }
        val sortedTracks = sortOption.sortTracks(proxyTracks)
        return sortedTracks.mapNotNull { track ->
            itemByMediaId[track.id.toString()] ?: itemByIndex[track.playCount]
        }
    }

    private fun replaceItemsAroundActiveInPlace(
        exo: ExoPlayer,
        activeIndex: Int,
        beforeItems: List<MediaItem>,
        afterItems: List<MediaItem>,
    ) {
        // 1. Replace upcoming items AFTER activeIndex first so activeIndex does not shift.
        replaceUpcomingItemsInPlace(exo, activeIndex, afterItems)
        // 2. Replace items BEFORE activeIndex without calling setMediaItems/prepare/seek on the active item.
        if (activeIndex <= 0) {
            if (beforeItems.isNotEmpty()) {
                exo.addMediaItems(0, beforeItems)
            }
            return
        }
        if (beforeItems.isEmpty()) {
            exo.removeMediaItems(0, activeIndex)
        } else {
            exo.replaceMediaItems(0, activeIndex, beforeItems)
        }
    }

    private fun mergeExcludedLongMediaItems(
        historyAndCurrent: List<MediaItem>,
        existingUpcoming: List<MediaItem>,
    ): List<MediaItem> {
        if (excludedLongMediaItemsById.isEmpty()) return ArrayList(existingUpcoming)
        val seenIds = HashSet<String>(historyAndCurrent.size + existingUpcoming.size)
        historyAndCurrent.forEach { seenIds.add(it.mediaId) }
        existingUpcoming.forEach { seenIds.add(it.mediaId) }
        val merged = ArrayList<MediaItem>(existingUpcoming.size + excludedLongMediaItemsById.size)
        merged.addAll(existingUpcoming)
        for ((id, item) in excludedLongMediaItemsById) {
            if (seenIds.add(id)) {
                merged.add(item)
            }
        }
        return merged
    }

    private fun updateExcludedLongMediaItems(
        candidatePool: List<MediaItem>,
        included: List<MediaItem>,
        durationsById: Map<Long, Long>,
        includeLong: Boolean,
        customExcludedIds: Set<Long> = customExcludedShuffleTrackIds,
    ) {
        val includedIds = included.mapTo(HashSet(included.size)) { it.mediaId }
        for (item in candidatePool) {
            val id = item.mediaId.toLongOrNull()
            val durationMs = (if (id != null) durationsById[id] else null) ?: 0L
            val shouldTrackAsExcluded =
                item.mediaId !in includedIds && (
                    (id != null && id in customExcludedIds) ||
                        (!includeLong && UniformShuffle.isLongTrack(durationMs))
                    )
            if (shouldTrackAsExcluded) {
                excludedLongMediaItemsById[item.mediaId] = item
            } else {
                excludedLongMediaItemsById.remove(item.mediaId)
            }
        }
    }

    private fun orderMediaItemsBySnapshot(
        upcoming: List<MediaItem>,
        snapshot: List<MediaItem>,
    ): List<MediaItem> {
        if (upcoming.size <= 1 || snapshot.isEmpty()) return ArrayList(upcoming)
        val indexById = HashMap<String, Int>(snapshot.size)
        for (i in snapshot.indices) {
            indexById.putIfAbsent(snapshot[i].mediaId, i)
        }
        return upcoming.withIndex()
            .sortedWith(
                compareBy<IndexedValue<MediaItem>>(
                    { indexById[it.value.mediaId] ?: Int.MAX_VALUE },
                    { it.index },
                ),
            )
            .map { it.value }
    }

    private fun findExoIndexForMediaId(exo: ExoPlayer, mediaId: String): Int {
        val currentIdx = exo.currentMediaItemIndex
        if (currentIdx in 0 until exo.mediaItemCount && exo.getMediaItemAt(currentIdx).mediaId == mediaId) {
            return currentIdx
        }
        for (i in 0 until exo.mediaItemCount) {
            if (exo.getMediaItemAt(i).mediaId == mediaId) {
                return i
            }
        }
        return currentIdx.coerceIn(0, (exo.mediaItemCount - 1).coerceAtLeast(0))
    }

    private fun replaceUpcomingItemsInPlace(
        exo: ExoPlayer,
        activeIndex: Int,
        newUpcoming: List<MediaItem>,
    ) {
        val replaceFrom = (activeIndex + 1).coerceAtMost(exo.mediaItemCount)
        val replaceTo = exo.mediaItemCount
        if (newUpcoming.isEmpty()) {
            if (replaceFrom < replaceTo) {
                exo.removeMediaItems(replaceFrom, replaceTo)
            }
        } else if (replaceFrom >= replaceTo) {
            exo.addMediaItems(replaceFrom, newUpcoming)
        } else {
            exo.replaceMediaItems(replaceFrom, replaceTo, newUpcoming)
        }
    }

    private fun recordSkipIfEarly(trackId: Long?, positionMs: Long) {
        if (trackId != null && positionMs in 0L until SmartShuffle.EARLY_SKIP_THRESHOLD_MS) {
            serviceScope.launch(ioDispatcher) {
                runCatching {
                    mediaLibraryRepository.incrementSkipCount(trackId)
                }
            }
        }
    }

    private fun syncActiveTrackMetadata(player: Player) {
        activeTrackId = player.currentMediaItem?.mediaId?.toLongOrNull()
        activeTrackMediaType = resolveMediaType(player) ?: MediaType.AUDIO
        val reportedDuration = player.duration
        activeTrackDurationMs = if (reportedDuration > 0L && reportedDuration != C.TIME_UNSET) {
            reportedDuration
        } else {
            0L
        }
    }

    private fun startAutoSaveLoop() {
        if (autoSaveJob?.isActive == true) return
        autoSaveJob = serviceScope.launch {
            while (isActive) {
                delay(AUTO_SAVE_INTERVAL_MS)
                val player = mediaSession?.player ?: break
                if (!player.isPlaying) break
                val trackId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: continue
                val currentPos = player.currentPosition.coerceAtLeast(0L)
                lastKnownPositionMs = currentPos
                val durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                if (resolveMediaType(player) == MediaType.VIDEO) {
                    val positionToSave = PlaybackResumePolicy.resolvePositionToPersist(
                        durationMs = durationMs,
                        currentPositionMs = currentPos,
                    )
                    persistPositionAsync(trackId, positionToSave)
                }
                if (this@PlaybackService::playbackSessionStore.isInitialized) {
                    serviceScope.launch {
                        runCatching {
                            playbackSessionStore.updatePosition(trackId, currentPos, durationMs)
                        }
                    }
                }
                flushAndPersistPlayTimeAsync()
            }
        }
    }

    private fun stopAutoSaveLoop() {
        autoSaveJob?.cancel()
        autoSaveJob = null
    }

    private fun resolveMediaType(player: Player): MediaType? {
        val current = player.currentMediaItem ?: return null
        val typeName = current.mediaMetadata.extras?.getString(EXTRA_MEDIA_TYPE)
        return if (typeName == MediaType.VIDEO.name) MediaType.VIDEO else MediaType.AUDIO
    }

    private fun flushAndPersistPlayTimeAsync() {
        val delta: PlayTimeDelta = playTimeTracker.flushDeltas()
        if (delta.isEmpty) return
        // Use the detached shutdownPersister scope so a pause/stop right before onDestroy cannot lose play time.
        shutdownPersister.persistAsync(
            payload = ShutdownPersistPayload(
                trackId = null,
                positionMs = 0L,
                playTimeDelta = delta,
            ),
            onPersistPosition = { _, _ -> },
            onPersistPlayTime = { d ->
                appPreferencesStore.addPlayTime(d.musicDeltaMs, d.videoDeltaMs)
            },
        )
    }

    private fun persistCurrentPositionNow(resetToZeroIfNearEnd: Boolean) {
        val player = mediaSession?.player ?: return
        val trackId = activeTrackId ?: player.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        val currentPos = player.currentPosition.coerceAtLeast(0L)
        lastKnownPositionMs = currentPos
        if (resolveMediaType(player) != MediaType.VIDEO) return
        val durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: activeTrackDurationMs
        val positionToSave = if (resetToZeroIfNearEnd) {
            PlaybackResumePolicy.resolvePositionToPersist(durationMs, currentPos)
        } else {
            currentPos
        }
        persistPositionAsync(trackId, positionToSave)
    }

    private fun persistPositionAsync(trackId: Long, positionMs: Long) {
        serviceScope.launch(ioDispatcher) {
            runCatching {
                mediaLibraryRepository.updateLastPlayedPosition(trackId, positionMs)
            }
        }
    }

    private fun captureSessionSnapshot(
        player: Player,
        overridePosMs: Long? = null,
    ): PlaybackSessionSnapshot? {
        val currentItem = player.currentMediaItem ?: return null
        val trackId = currentItem.mediaId.toLongOrNull() ?: return null
        val metadata = currentItem.mediaMetadata
        val extras = metadata.extras
        val contentUri = currentItem.localConfiguration?.uri?.toString()
            ?: currentItem.requestMetadata.mediaUri?.toString()
            ?: extras?.getString(EXTRA_CONTENT_URI)
            ?: return null
        if (contentUri.isBlank()) return null

        val durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: activeTrackDurationMs
        val posMs = (overridePosMs ?: player.currentPosition).coerceAtLeast(0L)
        val queueIds = snapshotMediaIds(player).filter { it >= 0L }
        return PlaybackSessionSnapshot(
            trackId = trackId,
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            album = metadata.albumTitle?.toString().orEmpty(),
            contentUri = contentUri,
            albumArtUri = metadata.artworkUri?.toString()
                ?.takeIf { !it.startsWith("content://media/external/audio/albumart") },
            durationMs = durationMs,
            dateModifiedSec = extras?.getLong(EXTRA_DATE_MODIFIED_SEC, 0L) ?: 0L,
            mediaType = resolveMediaType(player) ?: MediaType.AUDIO,
            positionMs = posMs,
            queueTrackIds = queueIds,
            shuffleOrder = emptyList(),
            playNextIndices = snapshotPlayNextIndices(player),
        )
    }

    private fun persistSessionAsync(
        player: Player,
        overridePosMs: Long? = null,
    ) {
        if (!this::playbackSessionStore.isInitialized) return
        val snapshot = captureSessionSnapshot(player, overridePosMs) ?: return
        val trackId = snapshot.trackId ?: return
        val isUnpreparedZero = player.playbackState != Player.STATE_READY &&
            player.playbackState != Player.STATE_ENDED &&
            snapshot.positionMs == 0L
        val capturedSessionSeq = sessionPersistSeq.incrementAndGet()
        val capturedQueueSeq = queuePersistSeq.incrementAndGet()
        serviceScope.launch {
            sessionPersistMutex.withLock {
                if (capturedSessionSeq < sessionPersistSeq.get()) return@withLock
                runCatching {
                    val isStaleQueue = capturedQueueSeq < queuePersistSeq.get()
                    val existing = if (isUnpreparedZero || isStaleQueue) {
                        playbackSessionStore.getSnapshot()
                    } else {
                        null
                    }
                    if (capturedSessionSeq < sessionPersistSeq.get()) return@withLock
                    val effectivePosMs = if (isUnpreparedZero && existing != null) {
                        if (existing.trackId == trackId && existing.positionMs > 0L) {
                            existing.positionMs
                        } else {
                            snapshot.positionMs
                        }
                    } else {
                        snapshot.positionMs
                    }
                    val effectiveQueueIds = if (isStaleQueue && existing != null) {
                        existing.queueTrackIds
                    } else {
                        snapshot.queueTrackIds
                    }
                    val effectiveShuffleOrder = if (isStaleQueue && existing != null) {
                        existing.shuffleOrder
                    } else {
                        snapshot.shuffleOrder
                    }
                    val effectivePlayNextIndices = if (isStaleQueue && existing != null) {
                        existing.playNextIndices
                    } else {
                        snapshot.playNextIndices
                    }
                    playbackSessionStore.saveSession(
                        trackId = trackId,
                        title = snapshot.title,
                        artist = snapshot.artist,
                        album = snapshot.album,
                        contentUri = snapshot.contentUri,
                        albumArtUri = snapshot.albumArtUri,
                        durationMs = snapshot.durationMs,
                        dateModifiedSec = snapshot.dateModifiedSec,
                        mediaType = snapshot.mediaType,
                        positionMs = effectivePosMs,
                        queueTrackIds = effectiveQueueIds,
                        shuffleOrder = effectiveShuffleOrder,
                        playNextIndices = effectivePlayNextIndices,
                        shouldSkipWrite = { capturedSessionSeq < sessionPersistSeq.get() },
                    )
                }
            }
        }
    }

    private fun persistQueueOrderAsync(player: Player) {
        if (!this::playbackSessionStore.isInitialized) return
        val queueIds = snapshotMediaIds(player).filter { it >= 0L }
        val playNextIndices = snapshotPlayNextIndices(player)
        val activeId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: activeTrackId
        val capturedQueueSeq = queuePersistSeq.incrementAndGet()
        serviceScope.launch {
            sessionPersistMutex.withLock {
                if (capturedQueueSeq < queuePersistSeq.get()) return@withLock
                runCatching {
                    playbackSessionStore.updateQueue(
                        queueTrackIds = queueIds,
                        activeTrackId = activeId,
                        shuffleOrder = emptyList(),
                        playNextIndices = playNextIndices,
                    )
                }
            }
        }
    }

    private fun persistManualPlayAsync(trackId: Long) {
        val playedAtMs = System.currentTimeMillis()
        serviceScope.launch(ioDispatcher) {
            runCatching {
                mediaLibraryRepository.recordManualPlay(trackId, playedAtMs)
            }
            runCatching {
                mediaLibraryRepository.recordTrackPlayed(trackId, playedAtMs)
            }
        }
    }

    /**
     * Single shared handler for every manual song selection dispatched from UI/controller layers.
     *
     * - Ignores taps on the song that is already playing (or already counted in the current active
     *   session) so tapping it adds nothing and never disturbs its active threshold timer.
     * - Clears any unconsumed Play Next token from the previous active item before arming the new
     *   eligible selection.
     */
    private fun registerUserPlayed(trackId: Long, source: PlaybackSource, player: Player) {
        cancelAutoTransitionGap(clearBoundary = true)
        lastRequestedPlaybackSource = source
        if (trackId < 0L) {
            manualPlayCountTracker.onCancelledOrSkipped()?.let { token ->
                markPlayNextTokenCleared(token, player)
            }
            cancelPlayCountThresholdCheck()
            return
        }
        val currentItemTrackId = activeTrackId ?: player.currentMediaItem?.mediaId?.toLongOrNull()
        val isAlreadyPlaying = source.isManualCountEligible &&
            currentItemTrackId == trackId &&
            (player.isPlaying || manualPlayCountTracker.hasCountedActiveTrack(trackId))
        if (isAlreadyPlaying) {
            return
        }
        manualPlayCountTracker.onUserPlayed(
            trackId = trackId,
            source = source,
            isAlreadyPlaying = false,
        )?.let { token ->
            markPlayNextTokenCleared(token, player)
        }
        cancelPlayCountThresholdCheck()
    }

    private fun handleManualPlayCountEvent(event: ManualPlayCountEvent, player: Player?) {
        persistManualPlayAsync(event.trackId)
        val token = event.playNextToken?.takeIf { it.isNotBlank() }
        if (token != null) {
            markPlayNextTokenCleared(token, player)
        } else if (event.reason == ManualPlayCountEvent.Reason.PLAY_NEXT && player != null) {
            persistQueueOrderAsync(player)
        }
    }

    private fun schedulePlayCountThresholdCheck(player: Player?) {
        cancelPlayCountThresholdCheck()
        val activePlayer = player ?: return
        if (!activePlayer.isPlaying) return
        val remainingMs = manualPlayCountTracker.remainingThresholdMs(
            durationMs = resolveActiveTrackDurationMs(activePlayer),
        ) ?: return
        playCountThresholdJob = serviceScope.launch {
            delay(remainingMs.coerceAtLeast(1L))
            val current = mediaSession?.player ?: return@launch
            if (!current.isPlaying) return@launch
            val event = manualPlayCountTracker.onAdvanceClock(
                durationMs = resolveActiveTrackDurationMs(current),
            )
            if (event != null) {
                handleManualPlayCountEvent(event, current)
            } else {
                schedulePlayCountThresholdCheck(current)
            }
        }
    }

    private fun cancelPlayCountThresholdCheck() {
        playCountThresholdJob?.cancel()
        playCountThresholdJob = null
    }

    private fun resolveActiveTrackDurationMs(player: Player): Long {
        val reported = player.duration
        if (reported > 0L && reported != C.TIME_UNSET) return reported
        if (activeTrackDurationMs > 0L) return activeTrackDurationMs
        val extraDuration = player.currentMediaItem?.mediaMetadata?.extras
            ?.getLong(EXTRA_DURATION_MS, 0L) ?: 0L
        return extraDuration.coerceAtLeast(0L)
    }

    private fun nextPlayNextToken(): String =
        "pn_${System.currentTimeMillis()}_${playNextTokenSeq.incrementAndGet()}"

    private fun extractPlayNextToken(item: MediaItem?): String? =
        item?.mediaMetadata?.extras?.getString(EXTRA_PLAY_NEXT_TOKEN)?.takeIf { it.isNotBlank() }

    private fun isPlayNextFlagged(item: MediaItem?): Boolean {
        val extras = item?.mediaMetadata?.extras ?: return false
        if (!extras.getBoolean(EXTRA_ADDED_BY_PLAY_NEXT, false)) return false
        val token = extras.getString(EXTRA_PLAY_NEXT_TOKEN)?.takeIf { it.isNotBlank() }
        return token != null && token !in clearedPlayNextTokens
    }

    private fun markPlayNextTokenCleared(token: String, player: Player?) {
        if (token.isBlank()) return
        if (!clearedPlayNextTokens.add(token)) return
        if (clearedPlayNextTokens.size > 500) {
            val iterator = clearedPlayNextTokens.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
        if (player != null) {
            persistQueueOrderAsync(player)
        }
    }

    private fun snapshotPlayNextIndices(player: Player): Set<Int> {
        val count = player.mediaItemCount
        if (count <= 0) return emptySet()
        val indices = LinkedHashSet<Int>()
        for (i in 0 until count) {
            if (isPlayNextFlagged(player.getMediaItemAt(i))) {
                indices.add(i)
            }
        }
        return indices
    }

    private fun applyRestoredPlayNextFlags(
        queueTracks: List<MediaTrack>,
        snapshot: PlaybackSessionSnapshot,
    ): List<MediaItem> {
        if (snapshot.playNextIndices.isEmpty() || snapshot.queueTrackIds.isEmpty()) {
            return queueTracks.map { it.toServiceMediaItem() }
        }
        val flagsById = HashMap<Long, ArrayDeque<Boolean>>()
        for (i in snapshot.queueTrackIds.indices) {
            val id = snapshot.queueTrackIds[i]
            flagsById.getOrPut(id) { ArrayDeque() }.addLast(i in snapshot.playNextIndices)
        }
        return queueTracks.map { track ->
            val isPlayNext = flagsById[track.id]?.let { queue ->
                if (queue.isNotEmpty()) queue.removeFirst() else false
            } ?: false
            track.toServiceMediaItem(addedByPlayNext = isPlayNext)
        }
    }

    private fun handleWidgetCommand(action: String) {
        val player = mediaSession?.player ?: return
        if (player.mediaItemCount > 0) {
            when (action) {
                WidgetColdStartResolver.ACTION_PLAY_PAUSE -> {
                    if (player.isPlaying || autoTransitionGapCoordinator.isGapPending) {
                        cancelAutoTransitionGap(clearBoundary = false)
                        player.pause()
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.seekTo(0L)
                        }
                        player.play()
                    }
                }

                WidgetColdStartResolver.ACTION_NEXT -> {
                    executeOrderAwareSkipNext(
                        player = player,
                        overrideRepeatMode = RepeatModeState.ALL,
                        ensurePlay = true,
                    )
                }

                WidgetColdStartResolver.ACTION_PREVIOUS -> {
                    executeOrderAwareSkipPrevious(
                        player = player,
                        overrideRepeatMode = RepeatModeState.ALL,
                        forcePreviousTrack = true,
                        ensurePlay = true,
                    )
                }

                WidgetColdStartResolver.ACTION_SEEK_BACK -> {
                    player.seekBack()
                    lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                }

                WidgetColdStartResolver.ACTION_SEEK_FORWARD -> {
                    player.seekForward()
                    lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                }
            }
            publishWidgetSnapshotIfChanged(player)
            return
        }

        // Cold start after LOW_MEMORY_KILL or device reboot: restore saved queue & position first, then run action.
        restoreSessionQueueAndRun(
            action = action,
            stopIfEmpty = true,
        ) { restoredPlayer ->
            when (action) {
                WidgetColdStartResolver.ACTION_PLAY_PAUSE -> {
                    restoredPlayer.play()
                }

                WidgetColdStartResolver.ACTION_NEXT -> {
                    executeOrderAwareSkipNext(
                        player = restoredPlayer,
                        overrideRepeatMode = RepeatModeState.ALL,
                        ensurePlay = true,
                        allowRestore = false,
                    )
                }

                WidgetColdStartResolver.ACTION_PREVIOUS -> {
                    executeOrderAwareSkipPrevious(
                        player = restoredPlayer,
                        overrideRepeatMode = RepeatModeState.ALL,
                        forcePreviousTrack = true,
                        ensurePlay = true,
                        allowRestore = false,
                    )
                }

                WidgetColdStartResolver.ACTION_SEEK_BACK -> {
                    restoredPlayer.seekBack()
                    lastKnownPositionMs = restoredPlayer.currentPosition.coerceAtLeast(0L)
                }

                WidgetColdStartResolver.ACTION_SEEK_FORWARD -> {
                    restoredPlayer.seekForward()
                    lastKnownPositionMs = restoredPlayer.currentPosition.coerceAtLeast(0L)
                }
            }
            publishWidgetSnapshotIfChanged(restoredPlayer)
        }
    }

    private suspend fun loadSavedQueueAndPositionForRestore(): Triple<List<MediaItem>, Int, Long>? =
        withContext(ioDispatcher) {
            if (this@PlaybackService::playbackSessionStore.isInitialized) {
                val snapshot = runCatching { playbackSessionStore.getSnapshot() }.getOrNull()
                if (snapshot != null && snapshot.hasRestorableTrack) {
                    val fallback = snapshot.toFallbackMediaTrack()
                    if (fallback != null) {
                        val idsToLoad = if (snapshot.queueTrackIds.isNotEmpty()) {
                            if (fallback.id in snapshot.queueTrackIds) snapshot.queueTrackIds
                            else listOf(fallback.id) + snapshot.queueTrackIds
                        } else {
                            listOf(fallback.id)
                        }
                        val dbTracks = if (this@PlaybackService::mediaLibraryRepository.isInitialized) {
                            runCatching { mediaLibraryRepository.getTracksByIds(idsToLoad) }
                                .getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }
                        val queueTracks = if (dbTracks.isNotEmpty()) {
                            if (dbTracks.any { it.id == fallback.id }) dbTracks else listOf(fallback) + dbTracks
                        } else {
                            listOf(fallback)
                        }
                        val startIndex = queueTracks.indexOfFirst { it.id == fallback.id }.coerceAtLeast(0)
                        val startPosMs = snapshot.resolveRestoredPositionMs()
                        return@withContext Triple(
                            applyRestoredPlayNextFlags(queueTracks, snapshot),
                            startIndex,
                            startPosMs,
                        )
                    }
                }
            }

            if (this@PlaybackService::widgetPlaybackStore.isInitialized &&
                this@PlaybackService::mediaLibraryRepository.isInitialized
            ) {
                val snapshot = runCatching { widgetPlaybackStore.getSnapshot() }.getOrNull()
                if (snapshot != null) {
                    val dbQueue = runCatching { mediaLibraryRepository.observeAudioTracks().first() }
                        .getOrDefault(emptyList())
                    val savedPosMs = snapshot.trackId?.let { id ->
                        runCatching { mediaLibraryRepository.getLastPlayedPosition(id) }.getOrDefault(0L)
                    } ?: 0L
                    // Always resolve at the saved track & position first so afterRestore executes the command once.
                    val plan = WidgetColdStartResolver.resolvePlan(
                        action = WidgetColdStartResolver.ACTION_PLAY_PAUSE,
                        snapshot = snapshot,
                        dbQueue = dbQueue,
                        savedPositionForCurrentMs = savedPosMs,
                    )
                    if (plan != null) {
                        return@withContext Triple(
                            plan.queue.map { it.toServiceMediaItem() },
                            plan.targetIndex,
                            plan.startPositionMs,
                        )
                    }
                }
            }

            null
        }

    private fun restoreSessionQueueAndRun(
        action: String,
        stopIfEmpty: Boolean = false,
        onComplete: ((Boolean) -> Unit)? = null,
        afterRestore: (Player) -> Unit,
    ) {
        pendingColdStartRestoreJob?.cancel()
        pendingColdStartRestoreJob = serviceScope.launch {
            val restored = loadSavedQueueAndPositionForRestore()
            if (restored == null) {
                AppErrorLog.warn(
                    tag = "PlaybackService.coldRestore",
                    message = "No saved queue/track available to restore before $action",
                )
                if (stopIfEmpty) {
                    // Prevent Android 14/15 ForegroundServiceDidNotStartInTimeException when DB is empty.
                    ensureIdleForegroundNotificationAndStop()
                }
                onComplete?.invoke(false)
                return@launch
            }

            val (items, startIndex, startPosMs) = restored
            val activePlayer = mediaSession?.player ?: exoPlayerInstance ?: run {
                onComplete?.invoke(false)
                return@launch
            }

            if (activePlayer.mediaItemCount == 0) {
                if (!hasResolvedSavedShuffle && !shuffleSetExternallyBeforeRestore) {
                    val savedShuffle = withContext(ioDispatcher) {
                        appPreferencesStore.currentShuffleEnabledOrNull()
                            ?: runCatching { appPreferencesStore.preferencesFlow.first().isShuffleEnabled }
                                .getOrDefault(false)
                    }
                    if (!shuffleSetExternallyBeforeRestore) {
                        appShuffleEnabled = savedShuffle
                        hasResolvedSavedShuffle = true
                    }
                }
                isMutatingQueueInPlace = true
                try {
                    originalQueueMediaItems = ArrayList(items)
                    activePlayer.setMediaItems(items, startIndex, startPosMs)
                    activePlayer.prepare()
                    lastQueueSignature = snapshotMediaIds(activePlayer)
                    lastKnownPositionMs = startPosMs
                    syncActiveTrackMetadata(activePlayer)
                    publishShuffleStateToSession(appShuffleEnabled)
                    updateNotificationCustomLayout()
                    publishWidgetSnapshotIfChanged(activePlayer)
                } finally {
                    isMutatingQueueInPlace = false
                }
                AppErrorLog.info(
                    tag = "PlaybackService.coldRestore",
                    message = "Restored ${items.size} items at index=$startIndex posMs=$startPosMs before $action",
                )
            }

            afterRestore(activePlayer)
            onComplete?.invoke(true)
        }
    }

    private fun ensureIdleForegroundNotificationAndStop() {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(this, PLAYBACK_CHANNEL_ID)
            .setSmallIcon(PlayerR.drawable.ic_notif_music)
            .setContentTitle(applicationInfo.loadLabel(packageManager))
            .setSilent(true)
            .build()
        runCatching {
            startForeground(IDLE_NOTIFICATION_ID, notification)
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(PLAYBACK_CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        PLAYBACK_CHANNEL_ID,
                        applicationInfo.loadLabel(packageManager),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
        }
    }

    /**
     * Event-driven widget updater: skips redundant DataStore/Glance writes if neither the
     * active track nor `isPlaying` changed.
     */
    private fun publishWidgetSnapshotIfChanged(player: Player) {
        val currentItem = player.currentMediaItem ?: return
        val trackId = currentItem.mediaId.toLongOrNull()
        val metadata = currentItem.mediaMetadata
        val extras = metadata.extras
        val snapshot = WidgetPlaybackSnapshot(
            trackId = trackId,
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            contentUri = currentItem.localConfiguration?.uri?.toString()
                ?: extras?.getString(EXTRA_CONTENT_URI).orEmpty(),
            albumArtUri = metadata.artworkUri?.toString()
                ?.takeIf { !it.startsWith("content://media/external/audio/albumart") },
            durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                ?: activeTrackDurationMs,
            mimeType = currentItem.localConfiguration?.mimeType.orEmpty(),
            isPlaying = player.isPlaying,
            seekIntervalSeconds = currentSeekIntervalSeconds,
            dateModifiedSec = extras?.getLong(EXTRA_DATE_MODIFIED_SEC, 0L) ?: 0L,
            sizeBytes = extras?.getLong(EXTRA_SIZE_BYTES, 0L) ?: 0L,
        )

        if (snapshot.trackId == lastPublishedSnapshot?.trackId &&
            snapshot.title == lastPublishedSnapshot?.title &&
            snapshot.artist == lastPublishedSnapshot?.artist &&
            snapshot.albumArtUri == lastPublishedSnapshot?.albumArtUri &&
            snapshot.isPlaying == lastPublishedSnapshot?.isPlaying &&
            snapshot.seekIntervalSeconds == lastPublishedSnapshot?.seekIntervalSeconds &&
            snapshot.dateModifiedSec == lastPublishedSnapshot?.dateModifiedSec &&
            snapshot.sizeBytes == lastPublishedSnapshot?.sizeBytes
        ) {
            return
        }

        lastPublishedSnapshot = snapshot
        serviceScope.launch(ioDispatcher) {
            runCatching {
                widgetPlaybackStore.saveSnapshot(snapshot)
                playbackWidgetUpdater.onPlaybackSnapshotChanged(snapshot)
            }
        }
    }

    private fun MediaTrack.toServiceMediaItem(addedByPlayNext: Boolean = false): MediaItem {
        val extras = Bundle().apply {
            putLong(EXTRA_TRACK_ID, id)
            putString(EXTRA_CONTENT_URI, contentUri)
            putLong(EXTRA_DATE_MODIFIED_SEC, dateModifiedSec)
            putLong(EXTRA_DATE_ADDED_SEC, dateAddedSec)
            putLong(EXTRA_DURATION_MS, durationMs)
            putLong(EXTRA_SIZE_BYTES, sizeBytes)
            putString(EXTRA_MEDIA_TYPE, mediaType.name)
            if (addedByPlayNext) {
                putBoolean(EXTRA_ADDED_BY_PLAY_NEXT, true)
                putString(EXTRA_PLAY_NEXT_TOKEN, nextPlayNextToken())
            }
        }
        val safeArtUri = albumArtUri
            ?.takeIf { !it.startsWith("content://media/external/audio/albumart") }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(Uri.parse(contentUri))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(artist)
                    .setAlbumTitle(album)
                    .setArtworkUri(safeArtUri)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private val mediaSessionCallback = object : MediaSession.Callback {
        @OptIn(UnstableApi::class)
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val isTrustedOrSelf = controller.isTrusted || controller.packageName == packageName
            val baseSessionCommands = if (isTrustedOrSelf) {
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
            } else {
                MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS
            }
            val basePlayerCommands = if (isTrustedOrSelf) {
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            } else {
                MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_PLAYER_COMMANDS
            }
            val sessionCommands = baseSessionCommands.buildUpon()
                .add(SessionCommand(COMMAND_SKIP_NEXT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SKIP_PREVIOUS, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SEEK_BACK, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SEEK_FORWARD, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SET_REPEAT_COUNT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_INCREMENT_REPEAT_COUNT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_DECREMENT_REPEAT_COUNT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_CYCLE_NOTIFICATION_REPEAT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_TOGGLE_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_RESHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SET_SHUFFLE_ENABLED, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_PLAY_NEXT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_REMOVE_QUEUE_ITEM, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_RESTORE_QUEUE_ITEM, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_REMOVE_TRACKS_BY_ID, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_MOVE_QUEUE_ITEM, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_REGISTER_PLAYBACK_SOURCE, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_UPDATE_TRACK_METADATA, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_PREPARE_FILE_REPLACEMENT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_RELOAD_TRACK_AFTER_FILE_EDIT, Bundle.EMPTY))
                .build()
            AppErrorLog.info(
                tag = "PlaybackService.onConnect",
                message = "Controller connected: pkg=${controller.packageName} uid=${controller.uid} trusted=$isTrustedOrSelf canSetMedia=${basePlayerCommands.contains(Player.COMMAND_SET_MEDIA_ITEM)} canPlay=${basePlayerCommands.contains(Player.COMMAND_PLAY_PAUSE)}",
            )
            return MediaSession.ConnectionResult.accept(
                sessionCommands,
                basePlayerCommands,
            )
        }

        @OptIn(UnstableApi::class)
        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            val event: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            }
            if (event == null) {
                AppErrorLog.info(
                    tag = "PlaybackService.mediaKey",
                    message = "intent=${intent.action} from=${controllerInfo.packageName} keyEvent=null",
                )
                return super.onMediaButtonEvent(session, controllerInfo, intent)
            }

            val player = session.player
            val actionName = when (event.action) {
                KeyEvent.ACTION_DOWN -> "DOWN"
                KeyEvent.ACTION_UP -> "UP"
                KeyEvent.ACTION_MULTIPLE -> "MULTIPLE"
                else -> event.action.toString()
            }
            val keyName = KeyEvent.keyCodeToString(event.keyCode)
            AppErrorLog.info(
                tag = "PlaybackService.mediaKey",
                message = "action=$actionName key=$keyName(${event.keyCode}) repeat=${event.repeatCount} from=${controllerInfo.packageName} isPlaying=${player.isPlaying} state=${player.playbackState}",
            )

            val isHandledKey = when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_MEDIA_STOP,
                -> true
                else -> false
            }
            if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) {
                // Consume ACTION_UP / repeats for handled transport keys so Media3 never double-handles
                // or overrides our play() command after ACTION_DOWN.
                return if (isHandledKey) true else super.onMediaButtonEvent(session, controllerInfo, intent)
            }

            return when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (player.mediaItemCount == 0) {
                        restoreSessionQueueAndRun(action = "KEYCODE_MEDIA_PREVIOUS") { restored ->
                            executeOrderAwareSkipPrevious(
                                player = restored,
                                overrideRepeatMode = RepeatModeState.ALL,
                                forcePreviousTrack = true,
                                ensurePlay = true,
                                allowRestore = false,
                            )
                            publishWidgetSnapshotIfChanged(restored)
                        }
                    } else {
                        executeOrderAwareSkipPrevious(
                            player = player,
                            overrideRepeatMode = RepeatModeState.ALL,
                            forcePreviousTrack = true,
                            ensurePlay = true,
                        )
                    }
                    true
                }

                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (player.mediaItemCount == 0) {
                        restoreSessionQueueAndRun(action = "KEYCODE_MEDIA_NEXT") { restored ->
                            executeOrderAwareSkipNext(
                                player = restored,
                                overrideRepeatMode = RepeatModeState.ALL,
                                ensurePlay = true,
                                allowRestore = false,
                            )
                            publishWidgetSnapshotIfChanged(restored)
                        }
                    } else {
                        executeOrderAwareSkipNext(
                            player = player,
                            overrideRepeatMode = RepeatModeState.ALL,
                            ensurePlay = true,
                        )
                    }
                    true
                }

                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK,
                -> {
                    if (player.mediaItemCount == 0) {
                        restoreSessionQueueAndRun(action = "KEYCODE_MEDIA_PLAY_PAUSE") { restored ->
                            restored.play()
                            publishWidgetSnapshotIfChanged(restored)
                        }
                    } else if (player.isPlaying || autoTransitionGapCoordinator.isGapPending) {
                        cancelAutoTransitionGap(clearBoundary = false)
                        player.pause()
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.seekTo(0L)
                        }
                        if (player.playbackState == Player.STATE_IDLE) {
                            player.prepare()
                        }
                        player.play()
                    }
                    true
                }

                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    if (player.mediaItemCount == 0) {
                        restoreSessionQueueAndRun(action = "KEYCODE_MEDIA_PLAY") { restored ->
                            restored.play()
                            publishWidgetSnapshotIfChanged(restored)
                        }
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.seekTo(0L)
                        }
                        if (player.playbackState == Player.STATE_IDLE) {
                            player.prepare()
                        }
                        player.play()
                    }
                    true
                }

                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_MEDIA_STOP,
                -> {
                    cancelAutoTransitionGap(clearBoundary = false)
                    player.pause()
                    true
                }

                else -> super.onMediaButtonEvent(session, controllerInfo, intent)
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            return try {
                val restored = restoreMediaItemsWithUri(mediaItems, caller = "onAddMediaItems")
                val validCount = restored.count { it.localConfiguration?.uri != null }
                AppErrorLog.info(
                    tag = "PlaybackService.onAddMediaItems",
                    message = "input=${mediaItems.size} validUri=$validCount from=${controller.packageName} firstUri=${restored.firstOrNull()?.localConfiguration?.uri}",
                )
                Futures.immediateFuture(restored)
            } catch (t: Throwable) {
                AppErrorLog.record(
                    tag = "PlaybackService.onAddMediaItems",
                    message = "Failed restoring URIs for ${mediaItems.size} items",
                    throwable = t,
                )
                Futures.immediateFailedFuture(t)
            }
        }

        @OptIn(UnstableApi::class)
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            return try {
                val restored = restoreMediaItemsWithUri(mediaItems, caller = "onSetMediaItems")
                val validCount = restored.count { it.localConfiguration?.uri != null }
                val safeStartIndex = when {
                    restored.isEmpty() -> C.INDEX_UNSET
                    startIndex == C.INDEX_UNSET -> C.INDEX_UNSET
                    else -> startIndex.coerceIn(0, restored.lastIndex)
                }
                AppErrorLog.info(
                    tag = "PlaybackService.onSetMediaItems",
                    message = "input=${mediaItems.size} validUri=$validCount startIndex=$safeStartIndex posMs=$startPositionMs from=${controller.packageName} targetUri=${restored.getOrNull(safeStartIndex.coerceAtLeast(0))?.localConfiguration?.uri}",
                )
                Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(restored, safeStartIndex, startPositionMs),
                )
            } catch (t: Throwable) {
                AppErrorLog.record(
                    tag = "PlaybackService.onSetMediaItems",
                    message = "Failed setting ${mediaItems.size} items at startIndex=$startIndex",
                    throwable = t,
                )
                Futures.immediateFailedFuture(t)
            }
        }

        @OptIn(UnstableApi::class)
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                try {
                    val result = withContext(ioDispatcher) {
                        val snapshot = if (this@PlaybackService::playbackSessionStore.isInitialized) {
                            runCatching { playbackSessionStore.getSnapshot() }.getOrNull()
                        } else {
                            null
                        } ?: return@withContext null
                        val fallback = snapshot.toFallbackMediaTrack() ?: return@withContext null
                        val idsToLoad = if (snapshot.queueTrackIds.isNotEmpty()) {
                            if (fallback.id in snapshot.queueTrackIds) snapshot.queueTrackIds
                            else listOf(fallback.id) + snapshot.queueTrackIds
                        } else {
                            listOf(fallback.id)
                        }
                        val dbTracks = if (this@PlaybackService::mediaLibraryRepository.isInitialized) {
                            runCatching { mediaLibraryRepository.getTracksByIds(idsToLoad) }
                                .getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }
                        val queueTracks = if (dbTracks.isNotEmpty()) {
                            if (dbTracks.any { it.id == fallback.id }) dbTracks else listOf(fallback) + dbTracks
                        } else {
                            listOf(fallback)
                        }
                        val startIndex = queueTracks.indexOfFirst { it.id == fallback.id }.coerceAtLeast(0)
                        val startPosMs = snapshot.resolveRestoredPositionMs()
                        Triple(queueTracks, startIndex to startPosMs, snapshot)
                    }
                    if (result == null) {
                        future.setException(IllegalStateException("No saved playback session to resume"))
                        return@launch
                    }
                    val (queueTracks, startPair, snapshot) = result
                    val (startIndex, startPosMs) = startPair
                    val items = applyRestoredPlayNextFlags(queueTracks, snapshot)
                    originalQueueMediaItems = ArrayList(items)
                    if (!shuffleSetExternallyBeforeRestore) {
                        val savedShuffle = withContext(ioDispatcher) {
                            appPreferencesStore.currentShuffleEnabledOrNull()
                                ?: runCatching { appPreferencesStore.preferencesFlow.first().isShuffleEnabled }
                                    .getOrDefault(false)
                        }
                        if (!shuffleSetExternallyBeforeRestore) {
                            appShuffleEnabled = savedShuffle
                            hasResolvedSavedShuffle = true
                            isApplyingRestoredPrefs = true
                            try {
                                exoPlayerInstance?.shuffleModeEnabled = false
                            } finally {
                                isApplyingRestoredPrefs = false
                            }
                            publishShuffleStateToSession(appShuffleEnabled)
                            updateNotificationCustomLayout()
                        }
                    }
                    AppErrorLog.info(
                        tag = "PlaybackService.onPlaybackResumption",
                        message = "Resuming saved session: items=${items.size} startIndex=$startIndex posMs=$startPosMs appShuffle=$appShuffleEnabled exoShuffle=${exoPlayerInstance?.shuffleModeEnabled}",
                    )
                    future.set(MediaSession.MediaItemsWithStartPosition(items, startIndex, startPosMs))
                } catch (t: Throwable) {
                    AppErrorLog.record(
                        tag = "PlaybackService.onPlaybackResumption",
                        message = "Failed restoring saved playback session",
                        throwable = t,
                    )
                    future.setException(t)
                }
            }
            return future
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val player = session.player
            return try {
                when (customCommand.customAction) {
                    COMMAND_SKIP_NEXT -> {
                        if (player.mediaItemCount == 0) {
                            val future = SettableFuture.create<SessionResult>()
                            executeOrderAwareSkipNext(
                                player = player,
                                overrideRepeatMode = RepeatModeState.ALL,
                                ensurePlay = true,
                                onRestoreComplete = {
                                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                                },
                            )
                            future
                        } else {
                            executeOrderAwareSkipNext(
                                player = player,
                                overrideRepeatMode = RepeatModeState.ALL,
                                ensurePlay = true,
                            )
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }

                    COMMAND_SKIP_PREVIOUS -> {
                        if (player.mediaItemCount == 0) {
                            val future = SettableFuture.create<SessionResult>()
                            executeOrderAwareSkipPrevious(
                                player = player,
                                overrideRepeatMode = RepeatModeState.ALL,
                                forcePreviousTrack = true,
                                ensurePlay = true,
                                onRestoreComplete = {
                                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                                },
                            )
                            future
                        } else {
                            executeOrderAwareSkipPrevious(
                                player = player,
                                overrideRepeatMode = RepeatModeState.ALL,
                                forcePreviousTrack = true,
                                ensurePlay = true,
                            )
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }

                    COMMAND_SEEK_BACK -> {
                        if (player.mediaItemCount == 0) {
                            val future = SettableFuture.create<SessionResult>()
                            restoreSessionQueueAndRun(
                                action = COMMAND_SEEK_BACK,
                                onComplete = {
                                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                                },
                            ) { restored ->
                                restored.seekBack()
                                lastKnownPositionMs = restored.currentPosition.coerceAtLeast(0L)
                                persistSessionAsync(restored, overridePosMs = lastKnownPositionMs)
                            }
                            future
                        } else {
                            player.seekBack()
                            lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                            persistSessionAsync(player, overridePosMs = lastKnownPositionMs)
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }

                    COMMAND_SEEK_FORWARD -> {
                        if (player.mediaItemCount == 0) {
                            val future = SettableFuture.create<SessionResult>()
                            restoreSessionQueueAndRun(
                                action = COMMAND_SEEK_FORWARD,
                                onComplete = {
                                    future.set(SessionResult(SessionResult.RESULT_SUCCESS))
                                },
                            ) { restored ->
                                restored.seekForward()
                                lastKnownPositionMs = restored.currentPosition.coerceAtLeast(0L)
                                persistSessionAsync(restored, overridePosMs = lastKnownPositionMs)
                            }
                            future
                        } else {
                            player.seekForward()
                            lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                            persistSessionAsync(player, overridePosMs = lastKnownPositionMs)
                            Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }

                    COMMAND_SET_REPEAT_COUNT -> {
                        val requested = args.getInt(EXTRA_REPEAT_COUNT, TrackRepeatController.DEFAULT_COUNT)
                        val updated = trackRepeatController.setCount(requested)
                        manualPlayCountTracker.onUserRepeatCountChanged(
                            trackId = activeTrackId ?: player.currentMediaItem?.mediaId?.toLongOrNull(),
                            count = updated,
                            fromUserUi = true,
                        )
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_INCREMENT_REPEAT_COUNT -> {
                        val updated = trackRepeatController.increment()
                        manualPlayCountTracker.onUserRepeatCountChanged(
                            trackId = activeTrackId ?: player.currentMediaItem?.mediaId?.toLongOrNull(),
                            count = updated,
                            fromUserUi = true,
                        )
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_DECREMENT_REPEAT_COUNT -> {
                        val updated = trackRepeatController.decrement()
                        manualPlayCountTracker.onUserRepeatCountChanged(
                            trackId = activeTrackId ?: player.currentMediaItem?.mediaId?.toLongOrNull(),
                            count = updated,
                            fromUserUi = true,
                        )
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_CYCLE_NOTIFICATION_REPEAT -> {
                        val updated = trackRepeatController.cycleNotificationRepeat()
                        manualPlayCountTracker.onUserRepeatCountChanged(
                            trackId = activeTrackId ?: player.currentMediaItem?.mediaId?.toLongOrNull(),
                            count = updated,
                            fromUserUi = false,
                        )
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_REGISTER_PLAYBACK_SOURCE -> {
                        val trackId = args.getLong(EXTRA_TRACK_ID, -1L)
                        val rawSource = args.getString(EXTRA_PLAYBACK_SOURCE)
                        val source = runCatching {
                            if (rawSource != null) PlaybackSource.valueOf(rawSource) else PlaybackSource.UNKNOWN
                        }.getOrDefault(PlaybackSource.UNKNOWN)
                        registerUserPlayed(trackId = trackId, source = source, player = player)
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_SET_SHUFFLE_ENABLED -> {
                        val enabled = args.getBoolean(EXTRA_SHUFFLE_ENABLED, false)
                        shuffleSetExternallyBeforeRestore = true
                        hasResolvedSavedShuffle = true
                        appShuffleEnabled = enabled
                        val exo = exoPlayerInstance
                        if (exo != null) {
                            if (exo.shuffleModeEnabled) {
                                isApplyingRestoredPrefs = true
                                try {
                                    exo.shuffleModeEnabled = false
                                } finally {
                                    isApplyingRestoredPrefs = false
                                }
                            }
                            if (!enabled) {
                                excludedLongMediaItemsById.clear()
                                if (exo.mediaItemCount > 0) {
                                    lastQueueSignature = snapshotMediaIds(exo)
                                    persistQueueOrderAsync(exo)
                                }
                            }
                        }
                        publishShuffleStateToSession(enabled)
                        updateNotificationCustomLayout()
                        serviceScope.launch(ioDispatcher) {
                            runCatching { appPreferencesStore.setShuffleEnabled(enabled) }
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_TOGGLE_SHUFFLE -> {
                        shuffleSetExternallyBeforeRestore = true
                        hasResolvedSavedShuffle = true
                        val exo = exoPlayerInstance
                        if (exo != null) {
                            if (appShuffleEnabled) {
                                disableManualShuffle(exo)
                            } else {
                                applyManualWeightedShuffle(exo, action = "notificationToggle")
                            }
                        } else {
                            appShuffleEnabled = !appShuffleEnabled
                            publishShuffleStateToSession(appShuffleEnabled)
                            updateNotificationCustomLayout()
                            serviceScope.launch(ioDispatcher) {
                                runCatching { appPreferencesStore.setShuffleEnabled(appShuffleEnabled) }
                            }
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_RESHUFFLE -> {
                        shuffleSetExternallyBeforeRestore = true
                        hasResolvedSavedShuffle = true
                        val exo = exoPlayerInstance
                        if (exo != null) {
                            applyManualWeightedShuffle(exo, action = "commandReshuffle")
                        } else {
                            appShuffleEnabled = true
                            publishShuffleStateToSession(true)
                            updateNotificationCustomLayout()
                            serviceScope.launch(ioDispatcher) {
                                runCatching { appPreferencesStore.setShuffleEnabled(true) }
                            }
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_PLAY_NEXT -> {
                        val exo = exoPlayerInstance
                        if (exo != null) {
                            applyPlayNextCommand(exo, args)
                            persistQueueOrderAsync(exo)
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_REMOVE_QUEUE_ITEM -> {
                        val exo = exoPlayerInstance
                        val removeIndex = args.getInt(EXTRA_REMOVE_INDEX, -1)
                        if (exo != null) {
                            applyRemoveQueueItemCommand(exo, removeIndex)
                            persistQueueOrderAsync(exo)
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_RESTORE_QUEUE_ITEM -> {
                        val exo = exoPlayerInstance
                        if (exo != null) {
                            applyRestoreQueueItemCommand(exo, args)
                            persistQueueOrderAsync(exo)
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_REMOVE_TRACKS_BY_ID -> {
                        val exo = exoPlayerInstance
                        val rawIds = args.getLongArray(EXTRA_REMOVE_TRACK_IDS)
                        if (exo != null && rawIds != null && rawIds.isNotEmpty()) {
                            applyRemoveTracksByIdCommand(exo, rawIds.toSet())
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_MOVE_QUEUE_ITEM -> {
                        val exo = exoPlayerInstance
                        if (exo != null) {
                            val fromPos = args.getInt(EXTRA_MOVE_FROM, -1)
                            val toPos = args.getInt(EXTRA_MOVE_TO, -1)
                            val rotateFromCurrent = args.getBoolean(EXTRA_ROTATE_FROM_CURRENT, false)
                            applyMoveQueueItemCommand(
                                exo = exo,
                                fromPos = fromPos,
                                toPos = toPos,
                                rotateFromCurrent = rotateFromCurrent,
                            )
                            persistQueueOrderAsync(exo)
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_UPDATE_TRACK_METADATA -> {
                        val trackId = args.getLong(EXTRA_TRACK_ID, -1L)
                        val newTitle = args.getString(EXTRA_TRACK_TITLE).orEmpty()
                        val hasArtUpdate = args.containsKey(EXTRA_ALBUM_ART_URI)
                        val newArtUri = if (hasArtUpdate) args.getString(EXTRA_ALBUM_ART_URI) else null
                        val clearCover = args.getBoolean(EXTRA_CLEAR_COVER, false)
                        val exo = exoPlayerInstance
                        if (exo != null && trackId >= 0L && newTitle.isNotBlank()) {
                            applyUpdateTrackTitleCommand(
                                exo = exo,
                                trackId = trackId,
                                newTitle = newTitle,
                                hasArtUpdate = hasArtUpdate,
                                newArtUri = newArtUri,
                                clearCover = clearCover,
                            )
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_PREPARE_FILE_REPLACEMENT -> {
                        val trackId = args.getLong(EXTRA_TRACK_ID, -1L)
                        val exo = exoPlayerInstance
                        val resultBundle = Bundle()
                        if (exo != null && trackId >= 0L && exo.currentMediaItem?.mediaId?.toLongOrNull() == trackId) {
                            val currentPosMs = exo.currentPosition.coerceAtLeast(0L)
                            val wasPlaying = exo.isPlaying ||
                                (exo.playWhenReady && exo.playbackState != Player.STATE_IDLE && exo.playbackState != Player.STATE_ENDED)
                            resultBundle.putLong(EXTRA_POSITION_MS, currentPosMs)
                            resultBundle.putBoolean(EXTRA_WAS_PLAYING, wasPlaying)
                            if (exo.playbackState != Player.STATE_IDLE) {
                                exo.stop()
                            }
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_RELOAD_TRACK_AFTER_FILE_EDIT -> {
                        val trackId = args.getLong(EXTRA_TRACK_ID, -1L)
                        val newTrackId = args.getLong(EXTRA_NEW_TRACK_ID, trackId).takeIf { it > 0L } ?: trackId
                        val newTitle = args.getString(EXTRA_TRACK_TITLE).orEmpty()
                        val newContentUri = args.getString(EXTRA_CONTENT_URI).orEmpty()
                        val newDateModifiedSec = args.getLong(EXTRA_DATE_MODIFIED_SEC, 0L)
                        val newSizeBytes = args.getLong(EXTRA_SIZE_BYTES, 0L)
                        val positionMs = args.getLong(EXTRA_POSITION_MS, 0L).coerceAtLeast(0L)
                        val wasPlaying = args.getBoolean(EXTRA_WAS_PLAYING, false)
                        val exo = exoPlayerInstance
                        if (exo != null && trackId >= 0L && (
                                newTitle.isNotBlank() ||
                                    newContentUri.isNotBlank() ||
                                    newTrackId != trackId ||
                                    newDateModifiedSec > 0L ||
                                    newSizeBytes > 0L
                                )
                        ) {
                            applyReloadTrackAfterFileEditCommand(
                                exo = exo,
                                trackId = trackId,
                                newTrackId = newTrackId,
                                newTitle = newTitle,
                                newContentUri = newContentUri,
                                newDateModifiedSec = newDateModifiedSec,
                                newSizeBytes = newSizeBytes,
                                positionMs = positionMs,
                                wasPlaying = wasPlaying,
                            )
                        }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    else -> super.onCustomCommand(session, controller, customCommand, args)
                }
            } catch (t: Throwable) {
                AppErrorLog.record(
                    tag = "PlaybackService.onCustomCommand",
                    message = "Command ${customCommand.customAction} failed",
                    throwable = t,
                )
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_UNKNOWN))
            }
        }
    }

    private fun applyUpdateTrackTitleCommand(
        exo: ExoPlayer,
        trackId: Long,
        newTitle: String,
        hasArtUpdate: Boolean = false,
        newArtUri: String? = null,
        clearCover: Boolean = false,
    ) {
        val targetId = trackId.toString()
        val count = exo.mediaItemCount
        for (index in 0 until count) {
            val item = exo.getMediaItemAt(index)
            if (item.mediaId == targetId) {
                val metadataBuilder = item.mediaMetadata.buildUpon()
                    .setTitle(newTitle)
                if (hasArtUpdate) {
                    val resolvedUri = when {
                        !newArtUri.isNullOrBlank() -> runCatching { Uri.parse(newArtUri) }.getOrNull()
                        clearCover -> null
                        else -> item.mediaMetadata.artworkUri
                    }
                    metadataBuilder.setArtworkUri(resolvedUri)
                }
                val updatedItem = item.buildUpon()
                    .setMediaMetadata(metadataBuilder.build())
                    .build()
                exo.replaceMediaItem(index, updatedItem)
            }
        }
        if (hasArtUpdate) {
            syncActiveTrackMetadata(exo)
            publishWidgetSnapshotIfChanged(exo)
        }
    }

    private fun applyReloadTrackAfterFileEditCommand(
        exo: ExoPlayer,
        trackId: Long,
        newTrackId: Long = trackId,
        newTitle: String,
        newContentUri: String,
        newDateModifiedSec: Long,
        newSizeBytes: Long = 0L,
        positionMs: Long,
        wasPlaying: Boolean,
    ) {
        val targetId = trackId.toString()
        val resolvedId = newTrackId.takeIf { it > 0L } ?: trackId
        val resolvedIdStr = resolvedId.toString()
        notificationBitmapLoader?.invalidateTrack(trackId)
        if (resolvedId != trackId) {
            notificationBitmapLoader?.invalidateTrack(resolvedId)
        }
        val parsedUri = newContentUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val count = exo.mediaItemCount
        var activeUpdatedIndex = -1
        var anyItemUpdated = false
        val currentIdx = exo.currentMediaItemIndex
        for (index in 0 until count) {
            val item = exo.getMediaItemAt(index)
            if (item.mediaId == targetId) {
                anyItemUpdated = true
                val baseExtras = item.mediaMetadata.extras ?: Bundle.EMPTY
                val resolvedContentUriStr = newContentUri.ifBlank {
                    item.localConfiguration?.uri?.toString()
                        ?: baseExtras.getString(EXTRA_CONTENT_URI).orEmpty()
                }
                val resolvedDateModifiedSec = if (newDateModifiedSec > 0L) {
                    newDateModifiedSec
                } else {
                    baseExtras.getLong(EXTRA_DATE_MODIFIED_SEC, 0L)
                }
                val resolvedSizeBytes = if (newSizeBytes > 0L) {
                    newSizeBytes
                } else {
                    baseExtras.getLong(EXTRA_SIZE_BYTES, 0L)
                }
                val extras = Bundle(baseExtras).apply {
                    putLong(EXTRA_TRACK_ID, resolvedId)
                    if (resolvedContentUriStr.isNotBlank()) {
                        putString(EXTRA_CONTENT_URI, resolvedContentUriStr)
                    }
                    if (resolvedDateModifiedSec > 0L) {
                        putLong(EXTRA_DATE_MODIFIED_SEC, resolvedDateModifiedSec)
                    }
                    if (resolvedSizeBytes > 0L) {
                        putLong(EXTRA_SIZE_BYTES, resolvedSizeBytes)
                    }
                }
                val existingArt = item.mediaMetadata.artworkUri?.toString()
                val isAudioItem = baseExtras.getString(EXTRA_MEDIA_TYPE) != MediaType.VIDEO.name
                val refreshedArtUri = if (isAudioItem) {
                    EmbeddedTrackArtwork.resolveArtUri(
                        trackId = resolvedId,
                        dateModifiedSec = resolvedDateModifiedSec,
                        contentUri = resolvedContentUriStr,
                        albumArtUri = if (EmbeddedTrackArtwork.isEmbeddedArtUri(existingArt)) null else existingArt,
                        coverPath = null,
                        isAudio = true,
                        sizeBytes = resolvedSizeBytes,
                    )?.let { runCatching { Uri.parse(it) }.getOrNull() }
                } else {
                    item.mediaMetadata.artworkUri
                }
                val metadataBuilder = item.mediaMetadata.buildUpon()
                    .setExtras(extras)
                    .setArtworkUri(refreshedArtUri)
                if (newTitle.isNotBlank()) {
                    metadataBuilder.setTitle(newTitle)
                }
                val updatedMetadata = metadataBuilder.build()
                val builder = item.buildUpon()
                    .setMediaId(resolvedIdStr)
                    .setMediaMetadata(updatedMetadata)
                if (parsedUri != null && parsedUri != Uri.EMPTY) {
                    builder.setUri(parsedUri)
                    builder.setRequestMetadata(
                        item.requestMetadata.buildUpon()
                            .setMediaUri(parsedUri)
                            .build(),
                    )
                }
                exo.replaceMediaItem(index, builder.build())
                if (index == currentIdx) {
                    activeUpdatedIndex = index
                    activeTrackId = resolvedId
                }
            }
        }
        if (activeUpdatedIndex >= 0) {
            exo.seekTo(activeUpdatedIndex, positionMs)
            exo.prepare()
            if (wasPlaying) {
                exo.play()
            } else {
                exo.pause()
            }
            syncActiveTrackMetadata(exo)
            publishWidgetSnapshotIfChanged(exo)
            persistSessionAsync(exo, overridePosMs = positionMs)
        } else if (anyItemUpdated) {
            persistSessionAsync(exo)
        }
    }

    private fun buildNotificationCustomLayout(
        repeatCount: Int,
        isShuffleEnabled: Boolean,
        language: AppLanguage,
    ): List<CommandButton> {
        val localizedContext = createLocalizedContext(this, language)
        val repeatIconRes = when {
            repeatCount < TrackRepeatController.DEFAULT_COUNT -> PlayerR.drawable.ic_notif_repeat_infinite
            repeatCount == 1 -> PlayerR.drawable.ic_notif_repeat_1
            repeatCount == 2 -> PlayerR.drawable.ic_notif_repeat_2
            repeatCount == 3 -> PlayerR.drawable.ic_notif_repeat_3
            else -> PlayerR.drawable.ic_notif_repeat
        }
        val repeatDisplay = TrackRepeatController.formatDisplay(repeatCount)
        val repeatLabel = localizedContext.getString(PlayerR.string.notif_repeat_label_fmt, repeatDisplay)
        val repeatButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(repeatIconRes)
            .setDisplayName(repeatLabel)
            .setSessionCommand(SessionCommand(COMMAND_CYCLE_NOTIFICATION_REPEAT, Bundle.EMPTY))
            .build()

        val shuffleIconRes = if (isShuffleEnabled) {
            PlayerR.drawable.ic_notif_shuffle_on
        } else {
            PlayerR.drawable.ic_notif_shuffle_off
        }
        val shuffleLabel = localizedContext.getString(
            if (isShuffleEnabled) PlayerR.string.notif_shuffle_on else PlayerR.string.notif_shuffle_off,
        )
        val shuffleButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(shuffleIconRes)
            .setDisplayName(shuffleLabel)
            .setSessionCommand(SessionCommand(COMMAND_TOGGLE_SHUFFLE, Bundle.EMPTY))
            .build()

        return listOf(repeatButton, shuffleButton)
    }

    private fun createLocalizedContext(base: Context, language: AppLanguage): Context {
        val tag = language.languageTag ?: return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration).apply {
            setLocales(LocaleList(locale))
        }
        return base.createConfigurationContext(config)
    }

    @OptIn(UnstableApi::class)
    private fun applyPlayNextCommand(exo: ExoPlayer, args: Bundle) {
        val bundles: ArrayList<Bundle>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            args.getParcelableArrayList(EXTRA_PLAY_NEXT_ITEMS, Bundle::class.java)
        } else {
            @Suppress("DEPRECATION")
            args.getParcelableArrayList(EXTRA_PLAY_NEXT_ITEMS)
        }
        if (bundles.isNullOrEmpty()) return

        val insertItems = bundles.mapNotNull { b ->
            val id = b.getLong(EXTRA_TRACK_ID, -1L)
            val contentUri = b.getString(EXTRA_CONTENT_URI).orEmpty()
            if (id < 0L || contentUri.isBlank()) return@mapNotNull null
            val uri = runCatching { Uri.parse(contentUri) }.getOrNull() ?: return@mapNotNull null
            val extras = Bundle().apply {
                putLong(EXTRA_TRACK_ID, id)
                putString(EXTRA_CONTENT_URI, contentUri)
                putLong(EXTRA_DATE_MODIFIED_SEC, b.getLong(EXTRA_DATE_MODIFIED_SEC, 0L))
                putLong(EXTRA_DURATION_MS, b.getLong(EXTRA_DURATION_MS, 0L))
                putString(EXTRA_MEDIA_TYPE, b.getString(EXTRA_MEDIA_TYPE) ?: MediaType.AUDIO.name)
                putBoolean(EXTRA_ADDED_BY_PLAY_NEXT, true)
                putString(EXTRA_PLAY_NEXT_TOKEN, nextPlayNextToken())
            }
            val safeArtUri = b.getString(EXTRA_ALBUM_ART_URI)
                ?.takeIf { !it.startsWith("content://media/external/audio/albumart") }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            MediaItem.Builder()
                .setMediaId(id.toString())
                .setUri(uri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(b.getString(EXTRA_TRACK_TITLE).orEmpty())
                        .setArtist(b.getString(EXTRA_TRACK_ARTIST).orEmpty())
                        .setAlbumTitle(b.getString(EXTRA_TRACK_ALBUM).orEmpty())
                        .setArtworkUri(safeArtUri)
                        .setExtras(extras)
                        .build(),
                )
                .build()
        }
        if (insertItems.isEmpty()) return

        if (exo.mediaItemCount == 0) {
            exo.setMediaItems(insertItems, 0, 0L)
            exo.prepare()
            exo.play()
            lastQueueSignature = snapshotMediaIds(exo)
            return
        }

        val currentItems = ArrayList<MediaItem>(exo.mediaItemCount)
        for (i in 0 until exo.mediaItemCount) {
            currentItems.add(exo.getMediaItemAt(i))
        }
        val currentIdx = exo.currentMediaItemIndex.coerceIn(0, currentItems.lastIndex)
        val currentPosMs = exo.currentPosition
        val wasPlaying = exo.isPlaying

        shuffleJob?.cancel()
        isMutatingQueueInPlace = true
        try {
            val currentId = currentItems[currentIdx].mediaId
            val insertIds = insertItems.mapTo(HashSet()) { it.mediaId }
            for (i in currentItems.lastIndex downTo 0) {
                if (i != currentIdx && currentItems[i].mediaId in insertIds) {
                    exo.removeMediaItem(i)
                }
            }
            val newCurrentIdx = exo.currentMediaItemIndex.coerceAtLeast(0)
            val insertAt = (newCurrentIdx + 1).coerceAtMost(exo.mediaItemCount)
            val filtered = insertItems.filter { it.mediaId != currentId }
            if (filtered.isNotEmpty()) {
                exo.addMediaItems(insertAt, filtered)
            }
            lastQueueSignature = snapshotMediaIds(exo)
            publishShuffleStateToSession(appShuffleEnabled)
            prefetchAdjacentNotificationArtwork(exo)
            // Guarantee currently playing track stays active and untouched.
            if (wasPlaying && !exo.isPlaying) {
                exo.play()
            } else if (currentPosMs > 0L && exo.currentPosition == 0L) {
                exo.seekTo(currentPosMs)
            }
        } finally {
            isMutatingQueueInPlace = false
        }
    }

    @OptIn(UnstableApi::class)
    private fun applyRemoveQueueItemCommand(exo: ExoPlayer, removeIndex: Int) {
        val count = exo.mediaItemCount
        if (removeIndex !in 0 until count) return

        val currentIdx = exo.currentMediaItemIndex
        val removedActive = removeIndex == currentIdx
        val wasPlaying = exo.isPlaying || exo.playWhenReady
        val nextActiveIndex = QueueOrderOperations.resolveNextActiveAfterRemoval(
            size = count,
            currentIndex = currentIdx,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            removeIndex = removeIndex,
        )

        shuffleJob?.cancel()
        isMutatingQueueInPlace = true
        try {
            if (removedActive) {
                cancelAutoTransitionGap(clearBoundary = true)
                cancelPlayCountThresholdCheck()
                manualPlayCountTracker.onCancelledOrSkipped()?.let { token ->
                    markPlayNextTokenCleared(token, null)
                }
            }
            excludedLongMediaItemsById.remove(exo.getMediaItemAt(removeIndex).mediaId)
            exo.removeMediaItem(removeIndex)
            val newIds = snapshotMediaIds(exo)
            lastQueueSignature = newIds
            publishShuffleStateToSession(appShuffleEnabled)
            prefetchAdjacentNotificationArtwork(exo)
            if (removedActive) {
                if (newIds.isNotEmpty() && nextActiveIndex in newIds.indices) {
                    resetTrackRepeatAndSync(exo)
                    if (exo.currentMediaItemIndex != nextActiveIndex) {
                        exo.seekToDefaultPosition(nextActiveIndex)
                    }
                    if (wasPlaying) {
                        if (exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED) {
                            exo.prepare()
                        }
                        exo.playWhenReady = true
                        exo.play()
                    }
                } else {
                    activeTrackId = null
                    lastKnownPositionMs = 0L
                }
            }
        } finally {
            isMutatingQueueInPlace = false
        }
    }

    @OptIn(UnstableApi::class)
    private fun applyRestoreQueueItemCommand(exo: ExoPlayer, args: Bundle) {
        val id = args.getLong(EXTRA_TRACK_ID, -1L)
        val contentUri = args.getString(EXTRA_CONTENT_URI).orEmpty()
        if (id < 0L || contentUri.isBlank()) return
        val uri = runCatching { Uri.parse(contentUri) }.getOrNull() ?: return
        val extras = Bundle().apply {
            putLong(EXTRA_TRACK_ID, id)
            putString(EXTRA_CONTENT_URI, contentUri)
            putLong(EXTRA_DATE_MODIFIED_SEC, args.getLong(EXTRA_DATE_MODIFIED_SEC, 0L))
            putString(EXTRA_MEDIA_TYPE, args.getString(EXTRA_MEDIA_TYPE) ?: MediaType.AUDIO.name)
        }
        val safeArtUri = args.getString(EXTRA_ALBUM_ART_URI)
            ?.takeIf { !it.startsWith("content://media/external/audio/albumart") }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val mediaItem = MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(args.getString(EXTRA_TRACK_TITLE).orEmpty())
                    .setArtist(args.getString(EXTRA_TRACK_ARTIST).orEmpty())
                    .setAlbumTitle(args.getString(EXTRA_TRACK_ALBUM).orEmpty())
                    .setArtworkUri(safeArtUri)
                    .setExtras(extras)
                    .build(),
            )
            .build()

        val oldCount = exo.mediaItemCount
        val rawIndex = args.getInt(EXTRA_RESTORE_RAW_INDEX, oldCount).coerceIn(0, oldCount)

        shuffleJob?.cancel()
        isMutatingQueueInPlace = true
        try {
            exo.addMediaItem(rawIndex, mediaItem)
            lastQueueSignature = snapshotMediaIds(exo)
            publishShuffleStateToSession(appShuffleEnabled)
            prefetchAdjacentNotificationArtwork(exo)
            if (oldCount == 0 && exo.playbackState == Player.STATE_IDLE) {
                exo.prepare()
            }
        } finally {
            isMutatingQueueInPlace = false
        }
    }

    @OptIn(UnstableApi::class)
    private fun applyRemoveTracksByIdCommand(exo: ExoPlayer, removeIds: Set<Long>) {
        val count = exo.mediaItemCount
        if (count == 0 || removeIds.isEmpty()) return

        val itemIds = List(count) { idx ->
            exo.getMediaItemAt(idx).mediaId.toLongOrNull() ?: Long.MIN_VALUE
        }
        val currentIdx = exo.currentMediaItemIndex
        val result = QueueOrderOperations.removeByIds(
            items = itemIds,
            currentIndex = currentIdx,
            isShuffleEnabled = false,
            shuffleOrder = IntArray(0),
            removeIds = removeIds,
            idSelector = { it },
        )
        if (result.removedIndices.isEmpty()) return

        val wasPlaying = exo.isPlaying || exo.playWhenReady

        shuffleJob?.cancel()
        isMutatingQueueInPlace = true
        try {
            if (result.state.items.isEmpty()) {
                cancelAutoTransitionGap(clearBoundary = true)
                stopAutoSaveLoop()
                cancelPlayCountThresholdCheck()
                manualPlayCountTracker.onCancelledOrSkipped()?.let { token ->
                    markPlayNextTokenCleared(token, null)
                }
                exo.stop()
                exo.clearMediaItems()
                activeTrackId = null
                activeTrackDurationMs = 0L
                lastKnownPositionMs = 0L
                originalQueueMediaItems = emptyList()
                excludedLongMediaItemsById.clear()
                lastQueueSignature = emptyList()
                lastPublishedSnapshot = null
                publishShuffleStateToSession(appShuffleEnabled)
                if (this::playbackSessionStore.isInitialized) {
                    serviceScope.launch {
                        runCatching { playbackSessionStore.clear() }
                    }
                }
                triggerNotificationUpdate()
                return
            }

            removeIds.forEach { excludedLongMediaItemsById.remove(it.toString()) }
            for (removeIdx in result.removedIndices.sortedDescending()) {
                if (removeIdx in 0 until exo.mediaItemCount) {
                    exo.removeMediaItem(removeIdx)
                }
            }
            val newIds = snapshotMediaIds(exo)
            lastQueueSignature = newIds
            publishShuffleStateToSession(appShuffleEnabled)
            prefetchAdjacentNotificationArtwork(exo)

            if (result.removedActive) {
                cancelPlayCountThresholdCheck()
                manualPlayCountTracker.onCancelledOrSkipped()?.let { token ->
                    markPlayNextTokenCleared(token, null)
                }
                val nextIndex = result.nextActiveIndex.coerceIn(0, exo.mediaItemCount - 1)
                exo.seekTo(nextIndex, 0L)
                exo.prepare()
                if (wasPlaying) exo.play() else exo.pause()
                syncActiveTrackMetadata(exo)
                lastKnownPositionMs = 0L
                persistSessionAsync(exo, overridePosMs = 0L)
                publishWidgetSnapshotIfChanged(exo)
                triggerNotificationUpdate()
            } else {
                persistQueueOrderAsync(exo)
            }
        } finally {
            isMutatingQueueInPlace = false
        }
    }

    @OptIn(UnstableApi::class)
    private fun applyMoveQueueItemCommand(
        exo: ExoPlayer,
        fromPos: Int,
        toPos: Int,
        rotateFromCurrent: Boolean,
    ) {
        val count = exo.mediaItemCount
        if (count <= 1 || fromPos == toPos || fromPos !in 0 until count || toPos !in 0 until count) return

        val currentIdx = exo.currentMediaItemIndex
        shuffleJob?.cancel()
        isMutatingQueueInPlace = true
        try {
            val effective = QueueOrderOperations.buildEffectiveQueueIndices(
                size = count,
                currentIndex = currentIdx,
                isShuffleEnabled = false,
                shuffleOrder = IntArray(0),
                rotateFromCurrent = rotateFromCurrent,
            )
            val fromReal = effective[fromPos]
            val toReal = effective[toPos]
            exo.moveMediaItem(fromReal, toReal)
            lastQueueSignature = snapshotMediaIds(exo)
            publishShuffleStateToSession(appShuffleEnabled)
            prefetchAdjacentNotificationArtwork(exo)
        } finally {
            isMutatingQueueInPlace = false
        }
    }

    /**
     * Runs directly on ExoPlayer inside the service so `currentTimeline` always reflects the
     * real `ShuffleOrder` (avoiding Binder timeline stripping in remote MediaControllers).
     */
    private fun executeOrderAwareSkipNext(
        player: Player,
        overrideRepeatMode: RepeatModeState? = null,
        ensurePlay: Boolean = true,
        allowRestore: Boolean = true,
        onRestoreComplete: ((Boolean) -> Unit)? = null,
    ) {
        cancelAutoTransitionGap(clearBoundary = true)
        val queueSize = player.mediaItemCount
        if (queueSize == 0) {
            if (allowRestore) {
                AppErrorLog.info(
                    tag = "PlaybackService.skipNext",
                    message = "ExoPlayer mediaItemCount == 0; restoring saved queue/position before skipping next",
                )
                restoreSessionQueueAndRun(
                    action = "skipNext",
                    onComplete = onRestoreComplete,
                ) { restored ->
                    executeOrderAwareSkipNext(
                        player = restored,
                        overrideRepeatMode = overrideRepeatMode,
                        ensurePlay = ensurePlay,
                        allowRestore = false,
                    )
                    publishWidgetSnapshotIfChanged(restored)
                }
            } else {
                AppErrorLog.warn("PlaybackService.skipNext", "Ignored: ExoPlayer mediaItemCount == 0 after restore")
                onRestoreComplete?.invoke(false)
            }
            return
        }
        val result = PlaybackSkipExecutor.executeSkipNext(
            adapter = player.toSkipAdapter(),
            overrideRepeatMode = overrideRepeatMode,
            ensurePlay = ensurePlay,
            onBeforeSeek = {
                recordSkipIfEarly(activeTrackId, player.currentPosition)
                cancelPlayCountThresholdCheck()
                manualPlayCountTracker.onCancelledOrSkipped()?.let { token ->
                    markPlayNextTokenCleared(token, player)
                }
                resetTrackRepeatAndSync(player)
            },
        )
        if (result?.action is TransportNavigationAction.SeekToIndex) {
            AppErrorLog.info(
                tag = "PlaybackService.skipNext",
                message = "Advancing from index=${result.fromIndex} to index=${result.action.index} (count=$queueSize, appShuffle=$appShuffleEnabled, exoShuffle=${player.shuffleModeEnabled}, ensurePlay=$ensurePlay, didPrepare=${result.didPrepare}, didPlay=${result.didPlay}, playWhenReady=${player.playWhenReady})",
            )
        }
        onRestoreComplete?.invoke(true)
    }

    private fun executeOrderAwareSkipPrevious(
        player: Player,
        overrideRepeatMode: RepeatModeState? = null,
        forcePreviousTrack: Boolean = true,
        ensurePlay: Boolean = true,
        allowRestore: Boolean = true,
        onRestoreComplete: ((Boolean) -> Unit)? = null,
    ) {
        cancelAutoTransitionGap(clearBoundary = true)
        val queueSize = player.mediaItemCount
        if (queueSize == 0) {
            if (allowRestore) {
                AppErrorLog.info(
                    tag = "PlaybackService.skipPrevious",
                    message = "ExoPlayer mediaItemCount == 0; restoring saved queue/position before skipping previous",
                )
                restoreSessionQueueAndRun(
                    action = "skipPrevious",
                    onComplete = onRestoreComplete,
                ) { restored ->
                    executeOrderAwareSkipPrevious(
                        player = restored,
                        overrideRepeatMode = overrideRepeatMode,
                        forcePreviousTrack = forcePreviousTrack,
                        ensurePlay = ensurePlay,
                        allowRestore = false,
                    )
                    publishWidgetSnapshotIfChanged(restored)
                }
            } else {
                AppErrorLog.warn("PlaybackService.skipPrevious", "Ignored: ExoPlayer mediaItemCount == 0 after restore")
                onRestoreComplete?.invoke(false)
            }
            return
        }
        val result = PlaybackSkipExecutor.executeSkipPrevious(
            adapter = player.toSkipAdapter(),
            overrideRepeatMode = overrideRepeatMode,
            forcePreviousTrack = forcePreviousTrack,
            ensurePlay = ensurePlay,
            onBeforeSeek = {
                recordSkipIfEarly(activeTrackId, player.currentPosition)
                cancelPlayCountThresholdCheck()
                manualPlayCountTracker.onCancelledOrSkipped()?.let { token ->
                    markPlayNextTokenCleared(token, player)
                }
                resetTrackRepeatAndSync(player)
            },
        )
        when (val action = result?.action) {
            is TransportNavigationAction.SeekToIndex -> {
                AppErrorLog.info(
                    tag = "PlaybackService.skipPrevious",
                    message = "Moving from index=${result.fromIndex} to index=${action.index} (count=$queueSize, appShuffle=$appShuffleEnabled, exoShuffle=${player.shuffleModeEnabled}, forcePrev=$forcePreviousTrack, ensurePlay=$ensurePlay, didPrepare=${result.didPrepare}, didPlay=${result.didPlay}, playWhenReady=${player.playWhenReady})",
                )
            }
            TransportNavigationAction.RestartCurrent -> {
                AppErrorLog.info(
                    tag = "PlaybackService.skipPrevious",
                    message = "Restarting current track index=${result.fromIndex} (posMs=${player.currentPosition}, ensurePlay=$ensurePlay, didPlay=${result.didPlay})",
                )
            }
            else -> {
                onRestoreComplete?.invoke(true)
                return
            }
        }
        onRestoreComplete?.invoke(true)
    }

    private fun Player.toSkipAdapter(): SkipPlayerAdapter = object : SkipPlayerAdapter {
        override val mediaItemCount: Int get() = this@toSkipAdapter.mediaItemCount
        override val currentMediaItemIndex: Int get() = this@toSkipAdapter.currentMediaItemIndex
        override val currentPositionMs: Long get() = this@toSkipAdapter.currentPosition
        override val playbackState: Int get() = this@toSkipAdapter.playbackState
        override val isPlaying: Boolean get() = this@toSkipAdapter.isPlaying
        override val playWhenReady: Boolean get() = this@toSkipAdapter.playWhenReady
        override val repeatMode: RepeatModeState
            get() = when (this@toSkipAdapter.repeatMode) {
                Player.REPEAT_MODE_ONE -> RepeatModeState.ONE
                Player.REPEAT_MODE_ALL -> RepeatModeState.ALL
                else -> RepeatModeState.OFF
            }
        override val isShuffleEnabled: Boolean get() = false

        override fun nextWindowIndex(currentIndex: Int, shuffled: Boolean): Int? {
            val tl = this@toSkipAdapter.currentTimeline
            if (tl.isEmpty) return null
            // Pass REPEAT_MODE_OFF so REPEAT_MODE_ONE still advances on explicit user Next.
            return tl.getNextWindowIndex(currentIndex, Player.REPEAT_MODE_OFF, shuffled)
                .takeIf { it != C.INDEX_UNSET }
        }

        override fun firstWindowIndex(shuffled: Boolean): Int? {
            val tl = this@toSkipAdapter.currentTimeline
            if (tl.isEmpty) return null
            return tl.getFirstWindowIndex(shuffled).takeIf { it != C.INDEX_UNSET }
        }

        override fun previousWindowIndex(currentIndex: Int, shuffled: Boolean): Int? {
            val tl = this@toSkipAdapter.currentTimeline
            if (tl.isEmpty) return null
            return tl.getPreviousWindowIndex(currentIndex, Player.REPEAT_MODE_OFF, shuffled)
                .takeIf { it != C.INDEX_UNSET }
        }

        override fun lastWindowIndex(shuffled: Boolean): Int? {
            val tl = this@toSkipAdapter.currentTimeline
            if (tl.isEmpty) return null
            return tl.getLastWindowIndex(shuffled).takeIf { it != C.INDEX_UNSET }
        }

        override fun seekToDefaultPosition(index: Int) = this@toSkipAdapter.seekToDefaultPosition(index)
        override fun seekTo(positionMs: Long) = this@toSkipAdapter.seekTo(positionMs)
        override fun setPlayWhenReady(playWhenReady: Boolean) {
            this@toSkipAdapter.playWhenReady = playWhenReady
        }
        override fun prepare() = this@toSkipAdapter.prepare()
        override fun play() = this@toSkipAdapter.play()
    }

    companion object {
        const val AUTO_SAVE_INTERVAL_MS: Long = 3_000L
        private const val MAX_CONSECUTIVE_ERROR_SKIPS: Int = 5
        const val EXTRA_MEDIA_TYPE: String = "com.vplayer.extra.MEDIA_TYPE"
        const val EXTRA_CONTENT_URI: String = "com.vplayer.extra.CONTENT_URI"
        const val EXTRA_DATE_MODIFIED_SEC: String = "com.vplayer.extra.DATE_MODIFIED_SEC"
        const val EXTRA_DATE_ADDED_SEC: String = "com.vplayer.extra.DATE_ADDED_SEC"
        const val EXTRA_DURATION_MS: String = "com.vplayer.extra.DURATION_MS"
        const val EXTRA_SIZE_BYTES: String = "com.vplayer.extra.SIZE_BYTES"
        const val EXTRA_REPEAT_COUNT: String = "com.vplayer.extra.REPEAT_COUNT"
        const val EXTRA_SHUFFLE_ENABLED: String = "com.vplayer.extra.SHUFFLE_ENABLED"
        const val EXTRA_SHUFFLE_ORDER: String = "com.vplayer.extra.SHUFFLE_ORDER"
        const val EXTRA_REMOVE_INDEX: String = "com.vplayer.extra.REMOVE_INDEX"
        const val EXTRA_RESTORE_RAW_INDEX: String = "com.vplayer.extra.RESTORE_RAW_INDEX"
        const val EXTRA_RESTORE_SHUFFLE_POS: String = "com.vplayer.extra.RESTORE_SHUFFLE_POS"
        const val EXTRA_REMOVE_TRACK_IDS: String = "com.vplayer.extra.REMOVE_TRACK_IDS"
        const val EXTRA_MOVE_FROM: String = "com.vplayer.extra.MOVE_FROM"
        const val EXTRA_MOVE_TO: String = "com.vplayer.extra.MOVE_TO"
        const val EXTRA_ROTATE_FROM_CURRENT: String = "com.vplayer.extra.ROTATE_FROM_CURRENT"
        const val EXTRA_PLAY_NEXT_ITEMS: String = "com.vplayer.extra.PLAY_NEXT_ITEMS"
        const val EXTRA_TRACK_ID: String = "com.vplayer.extra.TRACK_ID"
        const val EXTRA_NEW_TRACK_ID: String = "com.vplayer.extra.NEW_TRACK_ID"
        const val EXTRA_TRACK_TITLE: String = "com.vplayer.extra.TRACK_TITLE"
        const val EXTRA_TRACK_ARTIST: String = "com.vplayer.extra.TRACK_ARTIST"
        const val EXTRA_TRACK_ALBUM: String = "com.vplayer.extra.TRACK_ALBUM"
        const val EXTRA_ALBUM_ART_URI: String = "com.vplayer.extra.ALBUM_ART_URI"
        const val EXTRA_CLEAR_COVER: String = "com.vplayer.extra.CLEAR_COVER"
        const val COMMAND_SKIP_NEXT: String = "com.vplayer.command.SKIP_NEXT"
        const val COMMAND_SKIP_PREVIOUS: String = "com.vplayer.command.SKIP_PREVIOUS"
        const val COMMAND_SEEK_BACK: String = "com.vplayer.command.SEEK_BACK"
        const val COMMAND_SEEK_FORWARD: String = "com.vplayer.command.SEEK_FORWARD"
        const val COMMAND_SET_REPEAT_COUNT: String = "com.vplayer.command.SET_REPEAT_COUNT"
        const val COMMAND_INCREMENT_REPEAT_COUNT: String = "com.vplayer.command.INCREMENT_REPEAT_COUNT"
        const val COMMAND_DECREMENT_REPEAT_COUNT: String = "com.vplayer.command.DECREMENT_REPEAT_COUNT"
        const val COMMAND_CYCLE_NOTIFICATION_REPEAT: String = "com.vplayer.command.CYCLE_NOTIFICATION_REPEAT"
        const val COMMAND_TOGGLE_SHUFFLE: String = "com.vplayer.command.TOGGLE_SHUFFLE"
        const val COMMAND_RESHUFFLE: String = "com.vplayer.command.RESHUFFLE"
        const val COMMAND_SET_SHUFFLE_ENABLED: String = "com.vplayer.command.SET_SHUFFLE_ENABLED"
        const val COMMAND_PLAY_NEXT: String = "com.vplayer.command.PLAY_NEXT"
        const val COMMAND_REMOVE_QUEUE_ITEM: String = "com.vplayer.command.REMOVE_QUEUE_ITEM"
        const val COMMAND_RESTORE_QUEUE_ITEM: String = "com.vplayer.command.RESTORE_QUEUE_ITEM"
        const val COMMAND_REMOVE_TRACKS_BY_ID: String = "com.vplayer.command.REMOVE_TRACKS_BY_ID"
        const val COMMAND_MOVE_QUEUE_ITEM: String = "com.vplayer.command.MOVE_QUEUE_ITEM"
        const val COMMAND_REGISTER_PLAYBACK_SOURCE: String = "com.vplayer.command.REGISTER_PLAYBACK_SOURCE"
        const val COMMAND_UPDATE_TRACK_METADATA: String = "com.vplayer.command.UPDATE_TRACK_METADATA"
        const val COMMAND_PREPARE_FILE_REPLACEMENT: String = "com.vplayer.command.PREPARE_FILE_REPLACEMENT"
        const val COMMAND_RELOAD_TRACK_AFTER_FILE_EDIT: String = "com.vplayer.command.RELOAD_TRACK_AFTER_FILE_EDIT"
        const val EXTRA_POSITION_MS: String = "com.vplayer.extra.POSITION_MS"
        const val EXTRA_WAS_PLAYING: String = "com.vplayer.extra.WAS_PLAYING"
        const val EXTRA_PLAYBACK_SOURCE: String = "com.vplayer.extra.PLAYBACK_SOURCE"
        const val EXTRA_OPEN_PLAYER: String = "com.vplayer.extra.OPEN_PLAYER"
        const val EXTRA_AUTO_TRANSITION_GAP_PENDING: String = "com.vplayer.extra.AUTO_TRANSITION_GAP_PENDING"
        const val EXTRA_ADDED_BY_PLAY_NEXT: String = "com.vplayer.extra.ADDED_BY_PLAY_NEXT"
        const val EXTRA_PLAY_NEXT_TOKEN: String = "com.vplayer.extra.PLAY_NEXT_TOKEN"
        private const val PLAYBACK_CHANNEL_ID: String = "vplayer_playback_channel"
        private const val IDLE_NOTIFICATION_ID: Int = 9_401
        private const val SESSION_ACTIVITY_REQUEST_CODE: Int = 9_402

        /**
         * MediaController strips [MediaItem.localConfiguration] when sending items across Binder IPC.
         * Restores `localConfiguration.uri` from [MediaItem.RequestMetadata.mediaUri] or
         * [EXTRA_CONTENT_URI] before handing items to ExoPlayer.
         */
        fun restoreMediaItemsWithUri(
            mediaItems: List<MediaItem>,
            caller: String = "PlaybackService",
        ): List<MediaItem> = mediaItems.map { item ->
            val resolvedUri = item.localConfiguration?.uri
                ?: item.requestMetadata.mediaUri
                ?: item.mediaMetadata.extras
                    ?.getString(EXTRA_CONTENT_URI)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }

            if (resolvedUri == null || resolvedUri == Uri.EMPTY) {
                AppErrorLog.record(
                    tag = "PlaybackService.$caller",
                    message = "Missing URI for mediaId=${item.mediaId} title=${item.mediaMetadata.title}",
                )
                item
            } else if (item.localConfiguration?.uri == resolvedUri) {
                item
            } else {
                val updatedRequestMeta = if (item.requestMetadata.mediaUri == resolvedUri) {
                    item.requestMetadata
                } else {
                    item.requestMetadata.buildUpon().setMediaUri(resolvedUri).build()
                }
                item.buildUpon()
                    .setUri(resolvedUri)
                    .setRequestMetadata(updatedRequestMeta)
                    .build()
            }
        }
    }
}

/**
 * Lightweight [ForwardingPlayer] applying the user's live configurable seek interval (`1..600s`)
 * to Media3 notification controls, Bluetooth/system seek commands, and widget actions without
 * recreating ExoPlayer or interrupting playback.
 */
@OptIn(UnstableApi::class)
private class SeekIntervalForwardingPlayer(
    player: Player,
    private val seekIntervalMsProvider: () -> Long,
    private val onSkipNext: () -> Unit,
    private val onSkipPrevious: () -> Unit,
    private val onBeforePause: () -> Unit,
    private val onInterceptPlay: () -> Boolean,
    private val onBeforeSeekOrQueueMutation: () -> Unit,
) : ForwardingPlayer(player) {

    override fun getSeekBackIncrement(): Long = seekIntervalMsProvider().coerceAtLeast(1_000L)

    override fun getSeekForwardIncrement(): Long = seekIntervalMsProvider().coerceAtLeast(1_000L)

    override fun pause() {
        onBeforePause()
        super.pause()
    }

    override fun stop() {
        onBeforeSeekOrQueueMutation()
        super.stop()
    }

    override fun play() {
        if (onInterceptPlay()) return
        super.play()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady) {
            onBeforePause()
            super.setPlayWhenReady(false)
        } else {
            if (onInterceptPlay()) return
            super.setPlayWhenReady(true)
        }
    }

    override fun seekTo(positionMs: Long) {
        onBeforeSeekOrQueueMutation()
        super.seekTo(positionMs)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        onBeforeSeekOrQueueMutation()
        super.seekTo(mediaItemIndex, positionMs)
    }

    override fun seekToDefaultPosition() {
        onBeforeSeekOrQueueMutation()
        super.seekToDefaultPosition()
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        onBeforeSeekOrQueueMutation()
        super.seekToDefaultPosition(mediaItemIndex)
    }

    override fun setMediaItem(mediaItem: MediaItem) {
        onBeforeSeekOrQueueMutation()
        super.setMediaItem(mediaItem)
    }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        onBeforeSeekOrQueueMutation()
        super.setMediaItem(mediaItem, startPositionMs)
    }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        onBeforeSeekOrQueueMutation()
        super.setMediaItem(mediaItem, resetPosition)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>) {
        onBeforeSeekOrQueueMutation()
        super.setMediaItems(mediaItems)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        onBeforeSeekOrQueueMutation()
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        onBeforeSeekOrQueueMutation()
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun clearMediaItems() {
        onBeforeSeekOrQueueMutation()
        super.clearMediaItems()
    }

    override fun seekBack() {
        onBeforeSeekOrQueueMutation()
        val target = (currentPosition - seekBackIncrement).coerceAtLeast(0L)
        super.seekTo(target)
    }

    override fun seekForward() {
        onBeforeSeekOrQueueMutation()
        val maxDuration = duration.takeIf { it > 0L && it != C.TIME_UNSET }
        val raw = currentPosition + seekForwardIncrement
        val target = if (maxDuration != null) raw.coerceIn(0L, maxDuration) else raw.coerceAtLeast(0L)
        super.seekTo(target)
    }

    override fun seekToNext() = onSkipNext()

    override fun seekToNextMediaItem() = onSkipNext()

    override fun seekToPrevious() = onSkipPrevious()

    override fun seekToPreviousMediaItem() = onSkipPrevious()
}
