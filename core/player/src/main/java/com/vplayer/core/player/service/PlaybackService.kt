package com.vplayer.core.player.service

import android.app.NotificationChannel
import android.app.NotificationManager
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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.vplayer.core.player.R as PlayerR
import com.vplayer.core.data.di.IoDispatcher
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
import com.vplayer.core.player.engine.SleepTimerManager
import com.vplayer.core.player.engine.TransportNavigationAction
import com.vplayer.core.player.engine.TransportNavigationResolver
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
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var shutdownPersister: PlaybackShutdownPersister
    private val playTimeTracker = PlayTimeTracker(clockMs = SystemClock::elapsedRealtime)
    private var autoSaveJob: Job? = null

    private var activeTrackId: Long? = null
    private var activeTrackDurationMs: Long = 0L
    private var lastKnownPositionMs: Long = 0L
    private var countedPlayForTrackId: Long? = null
    private var lastPublishedSnapshot: WidgetPlaybackSnapshot? = null

    @Volatile
    private var currentSeekIntervalSeconds: Int = AppPreferences.DEFAULT_SEEK_INTERVAL_SECONDS
    private var currentLanguage: AppLanguage = AppLanguage.SYSTEM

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
                player.addListener(playbackListener)
            }

        val forwardingPlayer = SeekIntervalForwardingPlayer(
            player = exoPlayer,
            seekIntervalMsProvider = { currentSeekIntervalSeconds * 1_000L },
        )

        mediaSession = MediaSession.Builder(this, forwardingPlayer)
            .setCallback(mediaSessionCallback)
            .setCustomLayout(buildSeekCustomLayout(currentSeekIntervalSeconds, currentLanguage))
            .build()

        // Bind sleep timer callbacks strictly on the Main thread.
        sleepTimerManager.bindPlayerCallbacks(
            onSetVolume = { volume ->
                mediaSession?.player?.volume = volume.coerceIn(0f, 1f)
            },
            onPausePlayback = {
                mediaSession?.player?.pause()
            },
        )

        // Attach audio effects if session ID is already assigned.
        val initialSessionId = exoPlayer.audioSessionId
        if (initialSessionId != C.AUDIO_SESSION_ID_UNSET && initialSessionId > 0) {
            equalizerManager.attachAudioSession(initialSessionId)
        }

        // Restore persisted playback speed preserving pitch = 1.0f.
        serviceScope.launch {
            val savedSpeed = withContext(ioDispatcher) {
                preferencesStore.getSavedPreferences().playbackSpeed
            }
            mediaSession?.player?.setPlaybackParameters(
                PlaybackParameters(savedSpeed, PlaybackTuningMath.DEFAULT_PITCH),
            )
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
                    mediaSession?.setCustomLayout(buildSeekCustomLayout(clamped, language))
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
                equalizerManager.attachAudioSession(audioSessionId)
            }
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

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = mediaSession?.player ?: return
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

            // Respect End-of-Track sleep timer before advancing to the next queue item.
            if (completedNaturally && sleepTimerManager.onTrackEnded()) {
                return
            }

            val newTrackId = mediaItem?.mediaId?.toLongOrNull()
            if (newTrackId != null &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            ) {
                resolveAndApplyAutoResume(newTrackId)
            }

            if (player.isPlaying) {
                incrementPlayCountOnceForCurrentTrack()
            }
            publishWidgetSnapshotIfChanged(player)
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
        serviceScope.launch(ioDispatcher) {
            runCatching {
                mediaLibraryRepository.incrementPlayCount(trackId)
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
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val baseResult = super.onConnect(session, controller)
            val sessionCommands = baseResult.availableSessionCommands.buildUpon()
                .add(SessionCommand(COMMAND_SKIP_NEXT, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SKIP_PREVIOUS, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SEEK_BACK, Bundle.EMPTY))
                .add(SessionCommand(COMMAND_SEEK_FORWARD, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.accept(
                sessionCommands,
                baseResult.availablePlayerCommands,
            )
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val player = session.player
            return when (customCommand.customAction) {
                COMMAND_SKIP_NEXT -> {
                    executeOrderAwareSkipNext(player)
                    Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                COMMAND_SKIP_PREVIOUS -> {
                    executeOrderAwareSkipPrevious(player)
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

                else -> super.onCustomCommand(session, controller, customCommand, args)
            }
        }
    }

    private fun buildSeekCustomLayout(
        seekSeconds: Int,
        language: AppLanguage,
    ): List<CommandButton> {
        val localizedContext = createLocalizedContext(this, language)
        val backLabel = localizedContext.getString(PlayerR.string.notif_seek_back_label_fmt, seekSeconds)
        val forwardLabel = localizedContext.getString(PlayerR.string.notif_seek_forward_label_fmt, seekSeconds)
        val backButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(PlayerR.drawable.ic_notif_seek_back)
            .setDisplayName(backLabel)
            .setSessionCommand(SessionCommand(COMMAND_SEEK_BACK, Bundle.EMPTY))
            .build()
        val forwardButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(PlayerR.drawable.ic_notif_seek_forward)
            .setDisplayName(forwardLabel)
            .setSessionCommand(SessionCommand(COMMAND_SEEK_FORWARD, Bundle.EMPTY))
            .build()
        return listOf(backButton, forwardButton)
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
        if (queueSize == 0) return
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
        if (queueSize == 0) return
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
            is TransportNavigationAction.SeekToIndex -> player.seekToDefaultPosition(decision.index)
            TransportNavigationAction.RestartCurrent -> player.seekTo(0L)
            TransportNavigationAction.None -> return
        }
    }

    companion object {
        const val AUTO_SAVE_INTERVAL_MS: Long = 5_000L
        const val EXTRA_MEDIA_TYPE: String = "com.vplayer.extra.MEDIA_TYPE"
        const val COMMAND_SKIP_NEXT: String = "com.vplayer.command.SKIP_NEXT"
        const val COMMAND_SKIP_PREVIOUS: String = "com.vplayer.command.SKIP_PREVIOUS"
        const val COMMAND_SEEK_BACK: String = "com.vplayer.command.SEEK_BACK"
        const val COMMAND_SEEK_FORWARD: String = "com.vplayer.command.SEEK_FORWARD"
        private const val PLAYBACK_CHANNEL_ID: String = "vplayer_playback_channel"
        private const val IDLE_NOTIFICATION_ID: Int = 9_401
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
}
