package com.vplayer.core.player.service

import com.vplayer.core.player.engine.PlayTimeDelta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class PlaybackShutdownPersisterTest {

    @Test
    fun `final persistence completes after serviceScope cancel without blocking caller thread`() {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val serviceScope = CoroutineScope(SupervisorJob() + dispatcher)
        val persister = PlaybackShutdownPersister(dispatcher)

        val positionGate = CountDownLatch(1)
        val allFinished = CountDownLatch(1)

        val savedTrackId = AtomicLong(-1L)
        val savedPosition = AtomicLong(-1L)
        val savedMusicMs = AtomicLong(-1L)
        val savedVideoMs = AtomicLong(-1L)
        val widgetSaved = AtomicBoolean(false)

        try {
            val payload = ShutdownPersistPayload(
                trackId = 42L,
                positionMs = 123_456L,
                playTimeDelta = PlayTimeDelta(musicDeltaMs = 4_200L, videoDeltaMs = 800L),
                pausedWidgetAction = {
                    widgetSaved.set(true)
                    allFinished.countDown()
                },
            )

            // Dispatch final writes and immediately cancel serviceScope (simulating PlaybackService.onDestroy).
            val startNanos = System.nanoTime()
            persister.persistAsync(
                payload = payload,
                onPersistPosition = { trackId, pos ->
                    positionGate.await(2, TimeUnit.SECONDS)
                    savedTrackId.set(trackId)
                    savedPosition.set(pos)
                },
                onPersistPlayTime = { delta ->
                    delay(10)
                    savedMusicMs.set(delta.musicDeltaMs)
                    savedVideoMs.set(delta.videoDeltaMs)
                },
            )
            serviceScope.cancel()
            val callerElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

            // Caller thread must return immediately without blocking on disk I/O.
            assertTrue("Expected non-blocking return, took ${callerElapsedMs}ms", callerElapsedMs < 200L)

            // Release gate AFTER serviceScope is already cancelled.
            positionGate.countDown()
            assertTrue("Expected detached persistence to finish", allFinished.await(3, TimeUnit.SECONDS))

            assertEquals(42L, savedTrackId.get())
            assertEquals(123_456L, savedPosition.get())
            assertEquals(4_200L, savedMusicMs.get())
            assertEquals(800L, savedVideoMs.get())
            assertTrue(widgetSaved.get())
        } finally {
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `failure in position save does not prevent play time or widget paused update from finishing`() {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val persister = PlaybackShutdownPersister(dispatcher)
        val finished = CountDownLatch(1)
        val savedMusicMs = AtomicLong(0L)
        val widgetSaved = AtomicBoolean(false)

        try {
            persister.persistAsync(
                payload = ShutdownPersistPayload(
                    trackId = 7L,
                    positionMs = 5_000L,
                    playTimeDelta = PlayTimeDelta(musicDeltaMs = 3_000L, videoDeltaMs = 0L),
                    pausedWidgetAction = {
                        widgetSaved.set(true)
                        finished.countDown()
                    },
                ),
                onPersistPosition = { _, _ ->
                    throw IllegalStateException("Simulated DB write error")
                },
                onPersistPlayTime = { delta ->
                    savedMusicMs.set(delta.musicDeltaMs)
                },
            )

            assertTrue(finished.await(2, TimeUnit.SECONDS))
            assertEquals(3_000L, savedMusicMs.get())
            assertTrue(widgetSaved.get())
        } finally {
            dispatcher.close()
            executor.shutdownNow()
        }
    }
}
