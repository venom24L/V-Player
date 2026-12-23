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
import com.vplayer.core.player.R as PlayerR
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.repository.MediaLibraryRepository
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.AudioEffectsPreferencesStore
import com.vplayer.core.player.engine.EqualizerManager
import com.vplayer.core.player.engine.PlayTimeDelta
import com.vplayer.core.player.engine.PlayTimeTracker
import com.vplayer.core.player.engine.PlaybackResumePolicy
import com.vplayer.core.player.engine.PlaybackTuningMath
import com.vplayer.core.player.engine.ShuffleTrack
import com.vplayer.core.player.engine.SleepTimerManager
import com.vplayer.core.player.engine.SmartShuffle
import com.vplayer.core.player.engine.TrackRepeatController
import com.vplayer.core.player.engine.TransportNavigationAction
import com.vplayer.core.player.engine.TransportNavigationResolver
import com.vplayer.core.player.model.RepeatModeState
import kotlin.random.Random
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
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
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private var mediaSession: MediaSession? = null
    private var exoPlayerInstance: ExoPlayer? = null
    private var notificationBitmapLoader: NotificationArtworkBitmapLoader? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var shutdownPersister: PlaybackShutdownPersister
    private val playTimeTracker = PlayTimeTracker(clockMs = SystemClock::elapsedRealtime)
    private var autoSaveJob: Job? = null
    private var shuffleJob: Job? = null

    private var activeTrackId: Long? = null
    private var activeTrackDurationMs: Long = 0L
    private var lastKnownPositionMs: Long = 0L
    private var countedPlayForTrackId: Long? = null
    private var lastPublishedSnapshot: WidgetPlaybackSnapshot? = null
    private val trackRepeatController = TrackRepeatController()
    private var lastShuffleTrackId: Long? = null
    private var activeShuffleOrder: IntArray = IntArray(0)
    private var lastQueueSignature: List<Long> = emptyList()

    @Volatile
    private var currentSeekIntervalSeconds: Int = AppPreferences.DEFAULT_SEEK_INTERVAL_SECONDS
    private var currentLanguage: AppLanguage = AppLanguage.SYSTEM
    private var isApplyingRestoredPrefs: Boolean = false
    private var speedSetExternallyBeforeRestore: Boolean = false
    private var shuffleSetExternallyBeforeRestore: Boolean = false

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        shutdownPersister = PlaybackShutdownPersister(ioDispatcher)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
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
            onSkipNext = { executeOrderAwareSkipNext(exoPlayer, overrideRepeatMode = RepeatModeState.ALL) },
            onSkipPrevious = { executeOrderAwareSkipPrevious(exoPlayer, overrideRepeatMode = RepeatModeState.ALL) },
        )

        val initialCustomLayout = runCatching {
            buildNotificationCustomLayout(
                repeatCount = trackRepeatController.count,
                isShuffleEnabled = exoPlayer.shuffleModeEnabled,
                language = currentLanguage,
            )
        }.onFailure { t ->
            AppErrorLog.record(
                tag = "PlaybackService.onCreate",
                message = "Failed to build notification custom layout; starting session without custom buttons",
                throwable = t,
            )
        }.getOrDefault(emptyList())

        val bitmapLoader = NotificationArtworkBitmapLoader(this).also {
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

        // Restore persisted playback speed (pitch = 1.0f) and shuffle preference.
        serviceScope.launch {
            val savedSpeed = withContext(ioDispatcher) {
                runCatching { preferencesStore.getSavedPreferences().playbackSpeed }
                    .onFailure { AppErrorLog.warn("PlaybackService.prefs", "Failed to load saved speed", it) }
                    .getOrDefault(1.0f)
            }
            val savedShuffle = withContext(ioDispatcher) {
                runCatching { appPreferencesStore.preferencesFlow.first().isShuffleEnabled }
                    .onFailure { AppErrorLog.warn("PlaybackService.prefs", "Failed to load saved shuffle", it) }
                    .getOrDefault(false)
            }
            isApplyingRestoredPrefs = true
            try {
                if (!speedSetExternallyBeforeRestore) {
                    mediaSession?.player?.setPlaybackParameters(
                        PlaybackParameters(savedSpeed, PlaybackTuningMath.DEFAULT_PITCH),
                    )
                }
                if (!shuffleSetExternallyBeforeRestore) {
                    exoPlayerInstance?.shuffleModeEnabled = savedShuffle
                }
            } finally {
                isApplyingRestoredPrefs = false
            }
        }

        // Keep seek interval and localized notification labels synchronized live without restarting playback.
        serviceScope.launch {
            appPreferencesStore.preferencesFlow
                .map { prefs -> prefs.seekIntervalSeconds to prefs.language }
                .distinctUntilChanged()
                .collect { (seconds, language) ->
                    val clamped = AppPreferences.clampSeekIntervalSeconds(seconds)
                    val intervalChanged = currentSeekIntervalSeconds != clamped
                    currentSeekIntervalSeconds = clamped
                    currentLanguage = language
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

    override fun onDestroy() {
        stopAutoSaveLoop()

        // Capture final state synchronously on Main thread without doing any disk I/O or blocking.
        val player = mediaSession?.player
        val finalTrackId = activeTrackId ?: player?.currentMediaItem?.mediaId?.toLongOrNull()
        val finalDurationMs = player?.duration?.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: activeTrackDurationMs
        val finalCurrentPosMs = player?.currentPosition?.coerceAtLeast(0L) ?: lastKnownPositionMs
        val finalPositionToSave = PlaybackResumePolicy.resolvePositionToPersist(
            durationMs = finalDurationMs,
            currentPositionMs = finalCurrentPosMs,
        )

        playTimeTracker.onPlaybackStateChanged(mediaType = null, isPlaying = false)
        val finalPlayTimeDelta = playTimeTracker.flushDeltas()

        val pausedWidgetAction: (suspend () -> Unit)? = lastPublishedSnapshot?.let { prev ->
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

        // Dispatch on detached IO scope so serviceScope.cancel() NEVER cancels these writes.
        if (::shutdownPersister.isInitialized) {
            shutdownPersister.persistAsync(
                payload = ShutdownPersistPayload(
                    trackId = finalTrackId,
                    positionMs = finalPositionToSave,
                    playTimeDelta = finalPlayTimeDelta,
                    pausedWidgetAction = pausedWidgetAction,
                ),
                onPersistPosition = { id, pos ->
                    mediaLibraryRepository.updateLastPlayedPosition(id, pos)
                },
                onPersistPlayTime = { delta ->
                    appPreferencesStore.addPlayTime(delta.musicDeltaMs, delta.videoDeltaMs)
                },
            )
        }

        sleepTimerManager.unbindPlayerCallbacks()
        equalizerManager.release()
        shuffleJob?.cancel()
        shuffleJob = null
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
            val currentUri = mediaSession?.player?.currentMediaItem?.localConfiguration?.uri
            AppErrorLog.record(
                tag = "PlaybackService.onPlayerError",
                message = "code=${error.errorCodeName}(${error.errorCode}) trackId=$activeTrackId uri=$currentUri msg=${error.message}",
                throwable = error,
            )
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = mediaSession?.player ?: return
            lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
            playTimeTracker.onPlaybackStateChanged(
                mediaType = resolveMediaType(player),
                isPlaying = isPlaying,
            )
            if (isPlaying) {
                syncActiveTrackMetadata(player)
                incrementPlayCountOnceForCurrentTrack()
                startAutoSaveLoop()
            } else {
                stopAutoSaveLoop()
                persistCurrentPositionNow(resetToZeroIfNearEnd = true)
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
                stopAutoSaveLoop()
                playTimeTracker.onPlaybackStateChanged(mediaType = null, isPlaying = false)
                flushAndPersistPlayTimeAsync()
                val finishedId = activeTrackId
                if (finishedId != null) {
                    persistPositionAsync(finishedId, 0L)
                }
                lastKnownPositionMs = 0L
                countedPlayForTrackId = null
                sleepTimerManager.onTrackEnded()
                publishWidgetSnapshotIfChanged(player)
            } else if (playbackState == Player.STATE_READY) {
                syncActiveTrackMetadata(player)
                lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                publishWidgetSnapshotIfChanged(player)
            }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            if (!isApplyingRestoredPrefs) {
                speedSetExternallyBeforeRestore = true
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (!isApplyingRestoredPrefs) {
                shuffleSetExternallyBeforeRestore = true
            }
            updateNotificationCustomLayout()
            val exo = exoPlayerInstance ?: return
            if (shuffleModeEnabled) {
                scheduleSmartShuffle(
                    exoPlayer = exo,
                    currentTrackId = activeTrackId ?: exo.currentMediaItem?.mediaId?.toLongOrNull(),
                    lastPlayedInPreviousCycleId = lastShuffleTrackId,
                )
            } else {
                shuffleJob?.cancel()
                activeShuffleOrder = IntArray(0)
                publishShuffleOrderToSession(IntArray(0))
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val oldTrackId = oldPosition.mediaItem?.mediaId?.toLongOrNull()
            if (oldTrackId != null && oldTrackId == activeTrackId) {
                lastKnownPositionMs = oldPosition.positionMs.coerceAtLeast(0L)
            }
            val player = mediaSession?.player
            if (player != null) {
                playTimeTracker.onSeekOrDiscontinuity(resolveMediaType(player))
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = mediaSession?.player ?: return
            val previousTrackId = activeTrackId
            val previousDuration = activeTrackDurationMs
            val previousPosition = lastKnownPositionMs

            playTimeTracker.onPlaybackStateChanged(
                mediaType = resolveMediaType(player),
                isPlaying = player.isPlaying,
            )
            flushAndPersistPlayTimeAsync()

            val completedNaturally = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT

            if (previousTrackId != null) {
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
            lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
            countedPlayForTrackId = null

            val newTrackId = mediaItem?.mediaId?.toLongOrNull()
            val switchedToDifferentTrack = newTrackId != null &&
                previousTrackId != null &&
                newTrackId != previousTrackId

            // Respect End-of-Track sleep timer before advancing or repeating.
            if (completedNaturally && sleepTimerManager.onTrackEnded()) {
                return
            }

            // Per-track repeat counter runs strictly inside PlaybackService so it works with screen off.
            when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                -> {
                    trackRepeatController.onTrackCompletedNaturally()
                    applyTrackRepeatMode(player)
                    publishRepeatCountToSession()
                }

                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                -> {
                    if (switchedToDifferentTrack) {
                        trackRepeatController.onManualTrackSelected()
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                    }
                }
            }

            if (newTrackId != null &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            ) {
                resolveAndApplyAutoResume(newTrackId)
            }

            // Recompute SmartShuffle on playlist changes or when wrapping into a new shuffle cycle.
            val exo = exoPlayerInstance
            if (exo != null && exo.shuffleModeEnabled) {
                val queueIds = snapshotMediaIds(exo)
                val queueChanged = queueIds != lastQueueSignature
                val wrappedCycle = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                    previousTrackId != null &&
                    previousTrackId == lastShuffleTrackId
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && queueChanged) {
                    scheduleSmartShuffle(
                        exoPlayer = exo,
                        currentTrackId = newTrackId,
                        lastPlayedInPreviousCycleId = lastShuffleTrackId,
                    )
                } else if (wrappedCycle) {
                    scheduleSmartShuffle(
                        exoPlayer = exo,
                        currentTrackId = newTrackId,
                        lastPlayedInPreviousCycleId = previousTrackId,
                    )
                }
            }

            if (player.isPlaying) {
                incrementPlayCountOnceForCurrentTrack()
            }
            publishWidgetSnapshotIfChanged(player)
        }
    }

    private fun applyTrackRepeatMode(player: Player) {
        val targetMode = if (trackRepeatController.shouldRepeatCurrentTrack) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_ALL
        }
        if (player.repeatMode != targetMode) {
            player.repeatMode = targetMode
        }
    }

    private fun publishRepeatCountToSession() {
        val session = mediaSession ?: return
        val updatedExtras = Bundle(session.sessionExtras).apply {
            putInt(EXTRA_REPEAT_COUNT, trackRepeatController.count)
        }
        session.setSessionExtras(updatedExtras)
        updateNotificationCustomLayout()
    }

    private fun updateNotificationCustomLayout() {
        val session = mediaSession ?: return
        runCatching {
            session.setCustomLayout(
                buildNotificationCustomLayout(
                    repeatCount = trackRepeatController.count,
                    isShuffleEnabled = session.player.shuffleModeEnabled,
                    language = currentLanguage,
                ),
            )
        }.onFailure { t ->
            AppErrorLog.warn(
                tag = "PlaybackService.customLayout",
                message = "Failed to update notification custom layout",
                throwable = t,
            )
        }
    }

    private fun resetTrackRepeatAndSync(player: Player) {
        trackRepeatController.onManualTrackSelected()
        applyTrackRepeatMode(player)
        publishRepeatCountToSession()
    }

    private fun publishShuffleOrderToSession(order: IntArray) {
        val session = mediaSession ?: return
        val updatedExtras = Bundle(session.sessionExtras).apply {
            if (order.isEmpty() || order.size > MAX_EXTRAS_SHUFFLE_ORDER_SIZE) {
                remove(EXTRA_SHUFFLE_ORDER)
            } else {
                putIntArray(EXTRA_SHUFFLE_ORDER, order)
            }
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

    /**
     * Computes a complete [SmartShuffle] order on [Dispatchers.Default] using persisted
     * `lastPlayedAtMs` and `skipCount` stats, then applies it on the Main thread via
     * `ExoPlayer.setShuffleOrder(DefaultShuffleOrder(...))`.
     */
    @OptIn(UnstableApi::class)
    private fun scheduleSmartShuffle(
        exoPlayer: ExoPlayer,
        currentTrackId: Long?,
        lastPlayedInPreviousCycleId: Long?,
    ) {
        val count = exoPlayer.mediaItemCount
        if (count == 0) {
            activeShuffleOrder = IntArray(0)
            lastQueueSignature = emptyList()
            publishShuffleOrderToSession(IntArray(0))
            return
        }

        val snapshotIds = ArrayList<Long>(count)
        val snapshotTracks = ArrayList<ShuffleTrack>(count)
        for (i in 0 until count) {
            val item = exoPlayer.getMediaItemAt(i)
            val id = item.mediaId.toLongOrNull() ?: (-1L - i)
            snapshotIds.add(id)
            snapshotTracks.add(
                ShuffleTrack(
                    id = id,
                    artist = item.mediaMetadata.artist?.toString().orEmpty(),
                    album = item.mediaMetadata.albumTitle?.toString().orEmpty(),
                ),
            )
        }
        lastQueueSignature = snapshotIds

        shuffleJob?.cancel()
        shuffleJob = serviceScope.launch {
            val realIds = snapshotIds.filter { it >= 0L }
            val statsById = withContext(ioDispatcher) {
                runCatching { mediaLibraryRepository.getTrackShuffleStats(realIds) }
                    .getOrDefault(emptyMap())
            }
            val seed = Random.nextLong()
            val computedOrder = withContext(Dispatchers.Default) {
                val enrichedTracks = snapshotTracks.map { track ->
                    val stats = statsById[track.id]
                    if (stats != null) {
                        track.copy(
                            lastPlayedAtMs = stats.lastPlayedAtMs,
                            skipCount = stats.skipCount,
                        )
                    } else {
                        track
                    }
                }
                SmartShuffle.computeOrder(
                    tracks = enrichedTracks,
                    currentTrackId = currentTrackId,
                    lastPlayedInPreviousCycleId = lastPlayedInPreviousCycleId,
                    random = Random(seed),
                )
            }

            // Apply strictly on the Main thread only if queue still matches snapshot.
            val currentExo = exoPlayerInstance ?: return@launch
            if (!currentExo.shuffleModeEnabled) return@launch
            if (snapshotMediaIds(currentExo) != snapshotIds) return@launch
            if (computedOrder.size != currentExo.mediaItemCount) return@launch

            currentExo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(computedOrder, seed))
            activeShuffleOrder = computedOrder
            lastShuffleTrackId = snapshotIds.getOrNull(computedOrder.last())
            publishShuffleOrderToSession(computedOrder)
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
                val positionToSave = PlaybackResumePolicy.resolvePositionToPersist(
                    durationMs = durationMs,
                    currentPositionMs = currentPos,
                )
                persistPositionAsync(trackId, positionToSave)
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
        val durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: activeTrackDurationMs
        val currentPos = player.currentPosition.coerceAtLeast(0L)
        lastKnownPositionMs = currentPos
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

    private fun incrementPlayCountOnceForCurrentTrack() {
        val trackId = activeTrackId ?: return
        if (countedPlayForTrackId == trackId) return
        countedPlayForTrackId = trackId
        val playedAtMs = System.currentTimeMillis()
        serviceScope.launch(ioDispatcher) {
            runCatching {
                mediaLibraryRepository.recordTrackPlayed(trackId, playedAtMs)
            }
        }
    }

    private fun resolveAndApplyAutoResume(trackId: Long) {
        serviceScope.launch {
            val savedPositionMs = withContext(ioDispatcher) {
                runCatching { mediaLibraryRepository.getLastPlayedPosition(trackId) }.getOrDefault(0L)
            }
            val player = mediaSession?.player ?: return@launch
            if (player.currentMediaItem?.mediaId?.toLongOrNull() != trackId) return@launch
            val durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                ?: activeTrackDurationMs
            val resumeTarget = PlaybackResumePolicy.resolveStartPosition(
                durationMs = durationMs,
                lastPlayedPositionMs = savedPositionMs,
            )
            if (resumeTarget > 0L && player.currentPosition < 2_000L) {
                player.seekTo(resumeTarget)
                lastKnownPositionMs = resumeTarget
            }
        }
    }

    private fun handleWidgetCommand(action: String) {
        val player = mediaSession?.player ?: return
        if (player.mediaItemCount > 0) {
            when (action) {
                WidgetColdStartResolver.ACTION_PLAY_PAUSE -> {
                    if (player.isPlaying) {
                        player.pause()
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.seekTo(0L)
                        }
                        player.play()
                    }
                }

                WidgetColdStartResolver.ACTION_NEXT -> {
                    executeOrderAwareSkipNext(player, overrideRepeatMode = RepeatModeState.ALL)
                    if (player.mediaItemCount > 0) {
                        player.prepare()
                        player.play()
                    }
                }

                WidgetColdStartResolver.ACTION_PREVIOUS -> {
                    executeOrderAwareSkipPrevious(player, overrideRepeatMode = RepeatModeState.ALL)
                    if (player.mediaItemCount > 0) {
                        player.prepare()
                        player.play()
                    }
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

        // Cold start after app kill or device reboot: restore queue & last track off the Main thread.
        serviceScope.launch {
            val snapshot = widgetPlaybackStore.getSnapshot()
            val dbQueue = withContext(ioDispatcher) {
                runCatching { mediaLibraryRepository.observeAudioTracks().first() }
                    .getOrDefault(emptyList())
            }
            val savedPosMs = snapshot.trackId?.let { id ->
                withContext(ioDispatcher) {
                    runCatching { mediaLibraryRepository.getLastPlayedPosition(id) }.getOrDefault(0L)
                }
            } ?: 0L

            val plan = WidgetColdStartResolver.resolvePlan(
                action = action,
                snapshot = snapshot,
                dbQueue = dbQueue,
                savedPositionForCurrentMs = savedPosMs,
            )

            if (plan == null) {
                // Prevent Android 14/15 ForegroundServiceDidNotStartInTimeException when DB is empty.
                ensureIdleForegroundNotificationAndStop()
                return@launch
            }

            val currentPlayer = mediaSession?.player ?: return@launch
            currentPlayer.setMediaItems(
                plan.queue.map { it.toServiceMediaItem() },
                plan.targetIndex,
                plan.startPositionMs,
            )
            currentPlayer.prepare()
            currentPlayer.play()
            syncActiveTrackMetadata(currentPlayer)
            publishWidgetSnapshotIfChanged(currentPlayer)
        }
    }

    private fun ensureIdleForegroundNotificationAndStop() {
        ensureNotificationChannel()
        val notification = NotificationCompat.Builder(this, PLAYBACK_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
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
        val snapshot = WidgetPlaybackSnapshot(
            trackId = trackId,
            title = metadata.title?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            contentUri = currentItem.localConfiguration?.uri?.toString().orEmpty(),
            albumArtUri = metadata.artworkUri?.toString(),
            durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                ?: activeTrackDurationMs,
            mimeType = currentItem.localConfiguration?.mimeType.orEmpty(),
            isPlaying = player.isPlaying,
            seekIntervalSeconds = currentSeekIntervalSeconds,
        )

        if (snapshot.trackId == lastPublishedSnapshot?.trackId &&
            snapshot.title == lastPublishedSnapshot?.title &&
            snapshot.artist == lastPublishedSnapshot?.artist &&
            snapshot.isPlaying == lastPublishedSnapshot?.isPlaying &&
            snapshot.seekIntervalSeconds == lastPublishedSnapshot?.seekIntervalSeconds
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

    private fun MediaTrack.toServiceMediaItem(): MediaItem {
        val extras = Bundle().apply {
            putString(EXTRA_MEDIA_TYPE, mediaType.name)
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
                        executeOrderAwareSkipNext(player, overrideRepeatMode = RepeatModeState.ALL)
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_SKIP_PREVIOUS -> {
                        executeOrderAwareSkipPrevious(player, overrideRepeatMode = RepeatModeState.ALL)
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_SEEK_BACK -> {
                        player.seekBack()
                        lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_SEEK_FORWARD -> {
                        player.seekForward()
                        lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_SET_REPEAT_COUNT -> {
                        val requested = args.getInt(EXTRA_REPEAT_COUNT, TrackRepeatController.DEFAULT_COUNT)
                        val updated = trackRepeatController.setCount(requested)
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_INCREMENT_REPEAT_COUNT -> {
                        val updated = trackRepeatController.increment()
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_DECREMENT_REPEAT_COUNT -> {
                        val updated = trackRepeatController.decrement()
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_CYCLE_NOTIFICATION_REPEAT -> {
                        val updated = trackRepeatController.cycleNotificationRepeat()
                        applyTrackRepeatMode(player)
                        publishRepeatCountToSession()
                        val resultBundle = Bundle().apply { putInt(EXTRA_REPEAT_COUNT, updated) }
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, resultBundle))
                    }

                    COMMAND_TOGGLE_SHUFFLE -> {
                        val nextShuffle = !player.shuffleModeEnabled
                        player.shuffleModeEnabled = nextShuffle
                        serviceScope.launch(ioDispatcher) {
                            runCatching { appPreferencesStore.setShuffleEnabled(nextShuffle) }
                        }
                        updateNotificationCustomLayout()
                        Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    }

                    COMMAND_RESHUFFLE -> {
                        val wasAlreadyShuffled = player.shuffleModeEnabled
                        serviceScope.launch(ioDispatcher) {
                            runCatching { appPreferencesStore.setShuffleEnabled(true) }
                        }
                        if (!wasAlreadyShuffled) {
                            player.shuffleModeEnabled = true
                        } else {
                            exoPlayerInstance?.let { exo ->
                                // Re-seed SmartShuffle without interrupting the currently playing track.
                                scheduleSmartShuffle(
                                    exoPlayer = exo,
                                    currentTrackId = activeTrackId ?: exo.currentMediaItem?.mediaId?.toLongOrNull(),
                                    lastPlayedInPreviousCycleId = lastShuffleTrackId,
                                )
                            }
                        }
                        updateNotificationCustomLayout()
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

    /**
     * Runs directly on ExoPlayer inside the service so `currentTimeline` always reflects the
     * real `ShuffleOrder` (avoiding Binder timeline stripping in remote MediaControllers).
     */
    private fun executeOrderAwareSkipNext(
        player: Player,
        overrideRepeatMode: RepeatModeState? = null,
    ) {
        val queueSize = player.mediaItemCount
        if (queueSize == 0) {
            AppErrorLog.warn("PlaybackService.skipNext", "Ignored: ExoPlayer mediaItemCount == 0")
            return
        }
        val repeatMode = overrideRepeatMode ?: when (player.repeatMode) {
            Player.REPEAT_MODE_ONE -> RepeatModeState.ONE
            Player.REPEAT_MODE_ALL -> RepeatModeState.ALL
            else -> RepeatModeState.OFF
        }
        val timeline = player.currentTimeline
        val shuffled = player.shuffleModeEnabled
        val nextInOrder = if (timeline.isEmpty) {
            null
        } else {
            // Pass REPEAT_MODE_OFF so REPEAT_MODE_ONE still advances on explicit user Next.
            timeline.getNextWindowIndex(
                player.currentMediaItemIndex,
                Player.REPEAT_MODE_OFF,
                shuffled,
            ).takeIf { it != C.INDEX_UNSET }
        }
        val firstInOrder = if (timeline.isEmpty) {
            null
        } else {
            timeline.getFirstWindowIndex(shuffled).takeIf { it != C.INDEX_UNSET }
        }
        val decision = TransportNavigationResolver.resolveSkipNext(
            currentIndex = player.currentMediaItemIndex,
            queueSize = queueSize,
            repeatMode = repeatMode,
            nextIndexInOrder = nextInOrder,
            firstIndexInOrder = firstInOrder,
        )
        if (decision is TransportNavigationAction.SeekToIndex) {
            AppErrorLog.info(
                tag = "PlaybackService.skipNext",
                message = "Advancing from index=${player.currentMediaItemIndex} to index=${decision.index} (count=$queueSize)",
            )
            recordSkipIfEarly(activeTrackId, player.currentPosition)
            resetTrackRepeatAndSync(player)
            player.seekToDefaultPosition(decision.index)
            if (!player.isPlaying && player.playbackState == Player.STATE_READY) {
                player.play()
            }
        }
    }

    private fun executeOrderAwareSkipPrevious(
        player: Player,
        overrideRepeatMode: RepeatModeState? = null,
    ) {
        val queueSize = player.mediaItemCount
        if (queueSize == 0) {
            AppErrorLog.warn("PlaybackService.skipPrevious", "Ignored: ExoPlayer mediaItemCount == 0")
            return
        }
        val repeatMode = overrideRepeatMode ?: when (player.repeatMode) {
            Player.REPEAT_MODE_ONE -> RepeatModeState.ONE
            Player.REPEAT_MODE_ALL -> RepeatModeState.ALL
            else -> RepeatModeState.OFF
        }
        val timeline = player.currentTimeline
        val shuffled = player.shuffleModeEnabled
        val prevInOrder = if (timeline.isEmpty) {
            null
        } else {
            timeline.getPreviousWindowIndex(
                player.currentMediaItemIndex,
                Player.REPEAT_MODE_OFF,
                shuffled,
            ).takeIf { it != C.INDEX_UNSET }
        }
        val lastInOrder = if (timeline.isEmpty) {
            null
        } else {
            timeline.getLastWindowIndex(shuffled).takeIf { it != C.INDEX_UNSET }
        }
        when (
            val decision = TransportNavigationResolver.resolveSkipPrevious(
                currentIndex = player.currentMediaItemIndex,
                queueSize = queueSize,
                positionMs = player.currentPosition,
                repeatMode = repeatMode,
                previousIndexInOrder = prevInOrder,
                lastIndexInOrder = lastInOrder,
            )
        ) {
            is TransportNavigationAction.SeekToIndex -> {
                AppErrorLog.info(
                    tag = "PlaybackService.skipPrevious",
                    message = "Moving from index=${player.currentMediaItemIndex} to index=${decision.index} (count=$queueSize)",
                )
                recordSkipIfEarly(activeTrackId, player.currentPosition)
                resetTrackRepeatAndSync(player)
                player.seekToDefaultPosition(decision.index)
            }
            TransportNavigationAction.RestartCurrent -> {
                AppErrorLog.info(
                    tag = "PlaybackService.skipPrevious",
                    message = "Restarting current track index=${player.currentMediaItemIndex} (posMs=${player.currentPosition})",
                )
                player.seekTo(0L)
            }
            TransportNavigationAction.None -> return
        }
    }

    companion object {
        const val AUTO_SAVE_INTERVAL_MS: Long = 5_000L
        const val EXTRA_MEDIA_TYPE: String = "com.vplayer.extra.MEDIA_TYPE"
        const val EXTRA_CONTENT_URI: String = "com.vplayer.extra.CONTENT_URI"
        const val EXTRA_REPEAT_COUNT: String = "com.vplayer.extra.REPEAT_COUNT"
        const val EXTRA_SHUFFLE_ORDER: String = "com.vplayer.extra.SHUFFLE_ORDER"
        private const val MAX_EXTRAS_SHUFFLE_ORDER_SIZE: Int = 10_000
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
        const val EXTRA_OPEN_PLAYER: String = "com.vplayer.extra.OPEN_PLAYER"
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
) : ForwardingPlayer(player) {

    override fun getSeekBackIncrement(): Long = seekIntervalMsProvider().coerceAtLeast(1_000L)

    override fun getSeekForwardIncrement(): Long = seekIntervalMsProvider().coerceAtLeast(1_000L)

    override fun seekBack() {
        val target = (currentPosition - seekBackIncrement).coerceAtLeast(0L)
        seekTo(target)
    }

    override fun seekForward() {
        val maxDuration = duration.takeIf { it > 0L && it != C.TIME_UNSET }
        val raw = currentPosition + seekForwardIncrement
        val target = if (maxDuration != null) raw.coerceIn(0L, maxDuration) else raw.coerceAtLeast(0L)
        seekTo(target)
    }

    override fun seekToNext() = onSkipNext()

    override fun seekToNextMediaItem() = onSkipNext()

    override fun seekToPrevious() = onSkipPrevious()

    override fun seekToPreviousMediaItem() = onSkipPrevious()
}
