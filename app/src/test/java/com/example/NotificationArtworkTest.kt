package com.example

import android.content.Context
import android.graphics.Color
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.player.service.DefaultVinylArtwork
import com.vplayer.core.player.service.NotificationArtworkBitmapLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationArtworkTest {

    @Test
    fun `notification fallback uses dark Nothing vinyl asset instead of blue accent`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val loader = NotificationArtworkBitmapLoader(
            context = context,
            accentArgbProvider = { 0xFF4E9FFF.toInt() }, // Navy blue accent must NOT tint notification vinyl
        )

        val bitmap = loader.loadBitmapFromMetadata(MediaMetadata.EMPTY).get()
        assertEquals(DefaultVinylArtwork.DEFAULT_NOTIFICATION_PX, bitmap.width)
        assertEquals(DefaultVinylArtwork.DEFAULT_NOTIFICATION_PX, bitmap.height)
        assertFalse(bitmap.isRecycled)

        // Verify dark monochrome pixels across center and outer corners (no blue tint or bright colored center)
        val sampleCoords = listOf(
            bitmap.width / 2 to bitmap.height / 2,
            bitmap.width / 4 to bitmap.height / 2,
            (bitmap.width * 3) / 4 to bitmap.height / 2,
            16 to 16,
            bitmap.width - 16 to bitmap.height - 16,
        )
        sampleCoords.forEach { (x, y) ->
            val px = bitmap.getPixel(x, y)
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            // Dark Nothing palette: low luminance and essentially neutral (no saturated blue)
            assertTrue("Expected dark pixel at ($x,$y), got rgb($r,$g,$b)", maxOf(r, g, b) < 120)
            assertTrue("Expected monochrome pixel at ($x,$y), got rgb($r,$g,$b)", b - r < 25 && abs(r - b) < 25)
        }

        // Subsequent calls reuse cached instance
        val cached = DefaultVinylArtwork.getOrCreateNotificationBitmap(context)
        assertSame(bitmap, cached)

        // Broken URI and empty byte array also fall back cleanly to the same dark Nothing vinyl
        val uriFallback = loader.loadBitmap(Uri.parse("content://invalid/missing")).get()
        assertSame(bitmap, uriFallback)
        val bytesFallback = loader.decodeBitmap(ByteArray(0)).get()
        assertSame(bitmap, bytesFallback)

        loader.release()
    }

    @Test
    fun `rapid track switches cancel and skip stale artwork requests so latest track wins immediately`() {
        val fallback = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val bitmapD = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }

        // Part 1: Queued stale tracks (A, B, C) are cancelled and never invoke artworkLoader when D replaces them.
        val queued = mutableListOf<Runnable>()
        val loadedOnQueue = mutableListOf<Long>()
        val queuedLoader = NotificationArtworkBitmapLoader.createForTest(
            executor = java.util.concurrent.Executor { r -> queued.add(r) },
            artworkLoader = { req, _ ->
                loadedOnQueue.add(req.trackId)
                bitmapD
            },
            fallbackBitmapProvider = { fallback },
            removeQueuedTask = { r -> queued.remove(r) },
        )

        val qA = queuedLoader.loadBitmapFromMetadata(metadataForTrack(1L))
        val qB = queuedLoader.loadBitmapFromMetadata(metadataForTrack(2L))
        val qC = queuedLoader.loadBitmapFromMetadata(metadataForTrack(3L))
        val qD = queuedLoader.loadBitmapFromMetadata(metadataForTrack(4L))

        assertTrue(qA.isCancelled)
        assertTrue(qB.isCancelled)
        assertTrue(qC.isCancelled)
        assertEquals(1, queued.size)

        queued.forEach { it.run() }
        assertEquals(listOf(4L), loadedOnQueue)
        assertSame(bitmapD, qD.get())
        queuedLoader.release()

        // Part 2: Even when track A is already blocked inside slow extraction, track D finishes immediately on the second worker thread.
        val startedA = java.util.concurrent.CountDownLatch(1)
        val releaseA = java.util.concurrent.CountDownLatch(1)
        val bitmapA = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)

        val poolLoader = NotificationArtworkBitmapLoader.createForTest(
            executor = pool,
            managedExecutor = pool,
            artworkLoader = { req, _ ->
                when (req.trackId) {
                    1L -> {
                        startedA.countDown()
                        releaseA.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        bitmapA
                    }
                    4L -> bitmapD
                    else -> null
                }
            },
            fallbackBitmapProvider = { fallback },
            removeQueuedTask = { runnable ->
                (pool as java.util.concurrent.ThreadPoolExecutor).queue.remove(runnable)
            },
        )

        val futureA = poolLoader.loadBitmapFromMetadata(metadataForTrack(1L))
        assertTrue(startedA.await(5, java.util.concurrent.TimeUnit.SECONDS))

        val futureD = poolLoader.loadBitmapFromMetadata(metadataForTrack(4L))
        assertTrue(futureA.isCancelled)
        assertSame(bitmapD, futureD.get(5, java.util.concurrent.TimeUnit.SECONDS))

        releaseA.countDown()
        assertTrue(futureA.isCancelled)
        poolLoader.release()
    }

    @Test
    fun `concurrent requests for the same active track coalesce into one decode`() {
        val fallback = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val bitmapD = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        val queued = mutableListOf<Runnable>()

        val loader = NotificationArtworkBitmapLoader.createForTest(
            executor = java.util.concurrent.Executor { r -> queued.add(r) },
            artworkLoader = { _, _ ->
                calls.incrementAndGet()
                bitmapD
            },
            fallbackBitmapProvider = { fallback },
        )

        val meta = metadataForTrack(42L)
        val first = loader.loadBitmapFromMetadata(meta)
        val second = loader.loadBitmapFromMetadata(meta)

        assertSame(first, second)
        assertEquals(1, queued.size)

        queued.single().run()
        assertEquals(1, calls.get())
        assertSame(bitmapD, first.get())
        assertSame(bitmapD, second.get())

        loader.release()
    }

    @Test
    fun `cache hit cancels older pending request and missing art returns fallback synchronously next time`() {
        val fallback = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val bitmapCached = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val calls = mutableListOf<Long>()
        val queued = mutableListOf<Runnable>()

        val loader = NotificationArtworkBitmapLoader.createForTest(
            executor = java.util.concurrent.Executor { r -> queued.add(r) },
            artworkLoader = { req, _ ->
                calls.add(req.trackId)
                when (req.trackId) {
                    10L -> bitmapCached
                    20L -> null
                    else -> null
                }
            },
            fallbackBitmapProvider = { fallback },
        )

        // Warm cache with track 10.
        val warm = loader.loadBitmapFromMetadata(metadataForTrack(10L))
        queued.removeAt(0).run()
        assertSame(bitmapCached, warm.get())

        // Queue track 20 (still pending), then switch back to cached track 10 -> must cancel track 20.
        val pending20 = loader.loadBitmapFromMetadata(metadataForTrack(20L))
        val instant10 = loader.loadBitmapFromMetadata(metadataForTrack(10L))
        assertTrue(pending20.isCancelled)
        assertTrue(instant10.isDone)
        assertSame(bitmapCached, instant10.get())

        // Now request track 20 and finish it as missing art; next request must return fallback synchronously.
        val miss20 = loader.loadBitmapFromMetadata(metadataForTrack(20L))
        queued.last().run()
        assertSame(fallback, miss20.get())
        val callsBeforeRepeat = calls.size

        val repeatMiss20 = loader.loadBitmapFromMetadata(metadataForTrack(20L))
        assertTrue(repeatMiss20.isDone)
        assertSame(fallback, repeatMiss20.get())
        assertEquals(callsBeforeRepeat, calls.size)

        loader.release()
    }

    @Test
    fun `prefetch warms cache for instant hit without cancelling active track request`() {
        val fallback = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val artActive = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.RGB_565).apply { eraseColor(Color.BLUE) }
        val artNext = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.RGB_565).apply { eraseColor(Color.YELLOW) }
        val activeQueue = mutableListOf<Runnable>()
        val prefetchQueue = mutableListOf<Runnable>()
        val decodedIds = mutableListOf<Long>()

        val loader = NotificationArtworkBitmapLoader.createForTest(
            executor = java.util.concurrent.Executor { r -> activeQueue.add(r) },
            prefetchExecutor = java.util.concurrent.Executor { r -> prefetchQueue.add(r) },
            artworkLoader = { req, _ ->
                decodedIds.add(req.trackId)
                when (req.trackId) {
                    1L -> artActive
                    2L -> artNext
                    else -> null
                }
            },
            fallbackBitmapProvider = { fallback },
            removeQueuedTask = { r -> activeQueue.remove(r) },
            removeQueuedPrefetchTask = { r -> prefetchQueue.remove(r) },
        )

        val activeFuture = loader.loadBitmapFromMetadata(metadataForTrack(1L))
        loader.prefetch(listOf(metadataForTrack(2L), metadataForTrack(3L)))

        // Prefetch must NOT cancel the active track request and must stay on its own executor queue.
        assertFalse(activeFuture.isCancelled)
        assertEquals(1, activeQueue.size)
        assertEquals(2, prefetchQueue.size)

        // A newer prefetch batch replaces queued stale prefetch tasks cleanly.
        loader.prefetch(listOf(metadataForTrack(2L)))
        assertEquals(1, prefetchQueue.size)

        // Run prefetch for track 2, then switch to track 2 -> synchronous cache hit (0 extra decode).
        prefetchQueue.removeAt(0).run()
        val callsAfterPrefetch = decodedIds.size
        val nextFuture = loader.loadBitmapFromMetadata(metadataForTrack(2L))
        assertTrue(nextFuture.isDone)
        assertSame(artNext, nextFuture.get())
        assertEquals(callsAfterPrefetch, decodedIds.size)

        loader.release()
    }

    @Test
    fun `jpeg bytes decode as RGB_565 and png bytes preserve ARGB_8888`() {
        val src = android.graphics.Bitmap.createBitmap(600, 600, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(200, 80, 40))
        }
        val jpgStream = java.io.ByteArrayOutputStream()
        src.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, jpgStream)
        val jpgDecoded = NotificationArtworkBitmapLoader.decodeDownsampledBytes(
            jpgStream.toByteArray(),
            NotificationArtworkBitmapLoader.TARGET_ART_PX,
        )
        assertEquals(android.graphics.Bitmap.Config.RGB_565, jpgDecoded!!.config)
        assertTrue(maxOf(jpgDecoded.width, jpgDecoded.height) <= NotificationArtworkBitmapLoader.TARGET_ART_PX)

        val pngStream = java.io.ByteArrayOutputStream()
        src.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, pngStream)
        val pngDecoded = NotificationArtworkBitmapLoader.decodeDownsampledBytes(
            pngStream.toByteArray(),
            NotificationArtworkBitmapLoader.TARGET_ART_PX,
        )
        assertEquals(android.graphics.Bitmap.Config.ARGB_8888, pngDecoded!!.config)

        src.recycle()
        jpgDecoded.recycle()
        pngDecoded.recycle()
    }

    @Test
    fun `cache keys on id dateModified size and invalidateTrack evicts notification cache and negative cache`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val fallback = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val bitmapSmall = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val bitmapLarge = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val calls = mutableListOf<Long>()
        val loader = NotificationArtworkBitmapLoader.createForTest(
            executor = java.util.concurrent.Executor { r -> r.run() },
            artworkLoader = { req, _ ->
                calls.add(req.sizeBytes)
                if (req.sizeBytes <= 1000L) bitmapSmall else bitmapLarge
            },
            fallbackBitmapProvider = { fallback },
        )

        val metaSmall = metadataForTrack(77L, dateModifiedSec = 500L, sizeBytes = 1000L)
        val metaLarge = metadataForTrack(77L, dateModifiedSec = 500L, sizeBytes = 2048L)

        assertSame(bitmapSmall, loader.loadBitmapFromMetadata(metaSmall).get())
        assertSame(bitmapLarge, loader.loadBitmapFromMetadata(metaLarge).get())
        assertEquals(listOf(1000L, 2048L), calls)

        // Invalidate track 77 -> must evict cache so next request decodes again instead of returning stale bitmap.
        com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.invalidateTrack(context, 77L)
        assertSame(bitmapLarge, loader.loadBitmapFromMetadata(metaLarge).get())
        assertEquals(listOf(1000L, 2048L, 2048L), calls)

        loader.release()
    }

    private fun metadataForTrack(
        trackId: Long,
        dateModifiedSec: Long = 100L,
        sizeBytes: Long = 0L,
    ): MediaMetadata {
        val extras = android.os.Bundle().apply {
            putLong(com.vplayer.core.player.service.PlaybackService.EXTRA_TRACK_ID, trackId)
            putLong(com.vplayer.core.player.service.PlaybackService.EXTRA_DATE_MODIFIED_SEC, dateModifiedSec)
            if (sizeBytes > 0L) {
                putLong(com.vplayer.core.player.service.PlaybackService.EXTRA_SIZE_BYTES, sizeBytes)
            }
            putString(
                com.vplayer.core.player.service.PlaybackService.EXTRA_CONTENT_URI,
                "content://media/external/audio/media/$trackId",
            )
        }
        return MediaMetadata.Builder()
            .setTitle("Track $trackId")
            .setArtist("Artist $trackId")
            .setArtworkUri(
                Uri.parse(
                    "vplayer-art://$trackId?v=$dateModifiedSec&s=$sizeBytes&src=content%3A%2F%2Fmedia%2Fexternal%2Faudio%2Fmedia%2F$trackId",
                ),
            )
            .setExtras(extras)
            .build()
    }
}
