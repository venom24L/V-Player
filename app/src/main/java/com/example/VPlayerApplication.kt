package com.example

import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import coil3.request.crossfade
import com.vplayer.core.data.logging.AppErrorLog
import dagger.hilt.android.HiltAndroidApp
import okio.Path.Companion.toOkioPath
import java.io.File

/**
 * Application entry point initializing Hilt, local persistent error/crash logging,
 * and a memory-bounded Coil 3 ImageLoader tuned for 4GB RAM devices (e.g. Galaxy A06).
 */
@HiltAndroidApp
class VPlayerApplication : Application(), SingletonImageLoader.Factory {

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
        super.onCreate()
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
    }
}
