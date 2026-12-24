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
}
