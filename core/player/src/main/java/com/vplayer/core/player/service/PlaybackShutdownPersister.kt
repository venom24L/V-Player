package com.vplayer.core.player.service

import com.vplayer.core.player.engine.PlayTimeDelta
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Snapshot of final state captured synchronously on the Main thread right before
 * [PlaybackService.onDestroy] cancels `serviceScope` and releases ExoPlayer.
 */
data class ShutdownPersistPayload(
    val trackId: Long?,
    val positionMs: Long,
    val playTimeDelta: PlayTimeDelta,
    val pausedWidgetAction: (suspend () -> Unit)? = null,
    val persistSessionAction: (suspend () -> Unit)? = null,
)

/**
 * Executes final shutdown persistence on a detached [CoroutineScope] backed by [ioDispatcher]
 * so cancelling `serviceScope` never aborts in-flight Room/DataStore/Glance writes and the
 * Main thread is never blocked.
 */
class PlaybackShutdownPersister(
    ioDispatcher: CoroutineDispatcher,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val cleanupScope = CoroutineScope(SupervisorJob() + ioDispatcher.limitedParallelism(1))

    @Volatile
    private var lastJob: Job? = null

    fun persistAsync(
        payload: ShutdownPersistPayload,
        onPersistPosition: suspend (trackId: Long, positionMs: Long) -> Unit,
        onPersistPlayTime: suspend (PlayTimeDelta) -> Unit,
    ): Job {
        val job = cleanupScope.launch {
            withContext(NonCancellable) {
                val trackId = payload.trackId
                if (trackId != null) {
                    runCatching { onPersistPosition(trackId, payload.positionMs) }
                }
                if (!payload.playTimeDelta.isEmpty) {
                    runCatching { onPersistPlayTime(payload.playTimeDelta) }
                }
                payload.persistSessionAction?.let { action ->
                    runCatching { action() }
                }
                payload.pausedWidgetAction?.let { action ->
                    runCatching { action() }
                }
            }
        }
        lastJob = job
        return job
    }

    suspend fun awaitPendingPersistence() {
        lastJob?.join()
    }
}
