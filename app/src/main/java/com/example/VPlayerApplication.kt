package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Build
import android.os.Process
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import coil3.request.crossfade
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.video.VideoThumbnailLoader
import com.vplayer.core.player.service.DefaultVinylArtwork
import com.vplayer.feature.player.HalftoneArtworkHelper
import dagger.hilt.android.HiltAndroidApp
import okio.Path.Companion.toOkioPath
import java.io.File

/**
 * Application entry point initializing Hilt, local persistent error/crash logging,
 * and a memory-bounded Coil 3 ImageLoader tuned for 4GB RAM devices (e.g. Galaxy A06).
 */
@HiltAndroidApp
class VPlayerApplication : Application(), SingletonImageLoader.Factory {

    private val artInvalidationListener: (Long) -> Unit = { trackId ->
        invalidateTrackImageCache(trackId)
    }

    override fun onCreate() {
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { packageManager.getPackageInfo(packageName, 0).longVersionCode }.getOrDefault(0L)
        } else {
            @Suppress("DEPRECATION")
            runCatching { packageManager.getPackageInfo(packageName, 0).versionCode.toLong() }.getOrDefault(0L)
        }
        AppErrorLog.init(
            context = this,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = versionCode,
        )
        AppErrorLog.installCrashHandler()
        AppErrorLog.info("AppLifecycle", "Process started (pid=${Process.myPid()})")
        EmbeddedTrackArtwork.registerInvalidationListener(artInvalidationListener)
        super.onCreate()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        clearImageCaches()
        @Suppress("DEPRECATION")
        val levelLabel = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE"
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE"
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE"
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW"
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL"
            else -> "LEVEL_$level"
        }
        // Only persist meaningful memory-pressure warnings so UI_HIDDEN doesn't flood the log.
        if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            AppErrorLog.warn("AppMemory", "onTrimMemory($levelLabel)")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        clearImageCaches()
        AppErrorLog.warn("AppMemory", "onLowMemory() received from Android")
    }

    private fun invalidateTrackImageCache(trackId: Long) {
        if (trackId <= 0L) return
        HalftoneArtworkHelper.invalidateTrack(trackId)
        val prefix = "vplayer_art:${trackId}_"
        runCatching {
            val memCache = activeImageLoader?.memoryCache ?: return@runCatching
            memCache.keys
                .filter { it.key.startsWith(prefix) }
                .forEach { memCache.remove(it) }
        }
    }

    private fun clearImageCaches() {
        runCatching { activeImageLoader?.memoryCache?.clear() }
        VideoThumbnailLoader.clearCache()
        HalftoneArtworkHelper.clearCache()
        DefaultVinylArtwork.clearCache()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(EmbeddedTrackArtworkFetcher.UriKeyer())
                add(EmbeddedTrackArtworkFetcher.Factory(this@VPlayerApplication))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, percent = 0.15)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "album_art_cache").toOkioPath())
                    .maxSizeBytes(32L * 1024L * 1024L) // 32 MB cap
                    .build()
            }
            .allowHardware(true)
            .crossfade(false)
            .build()
            .also { activeImageLoader = it }
    }

    companion object {
        @Volatile
        private var activeImageLoader: ImageLoader? = null
    }
}
