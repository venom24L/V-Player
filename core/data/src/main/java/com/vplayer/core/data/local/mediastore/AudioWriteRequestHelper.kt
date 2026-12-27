package com.vplayer.core.data.local.mediastore

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource

/**
 * Shared helper for requesting user write consent via [MediaStore.createWriteRequest]
 * on Android 11+ (API 30+) before modifying or renaming a MediaStore audio file.
 */
object AudioWriteRequestHelper {

    fun isMediaStoreUri(uriString: String): Boolean {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return parsed.scheme == "content" && parsed.authority == MediaStore.AUTHORITY
    }

    fun requiresWriteRequest(
        track: MediaTrack,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.R) return false
        if (track.source == MediaTrackSource.SAF_HIDDEN) return false
        return isMediaStoreUri(track.contentUri)
    }

    fun createWritePendingIntent(
        context: Context,
        track: MediaTrack,
    ): PendingIntent? {
        if (!requiresWriteRequest(track)) return null
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return null
        return createWritePendingIntent(context = context, uri = uri)
    }

    fun createWritePendingIntent(
        context: Context,
        uri: Uri,
    ): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (!isMediaStoreUri(uri.toString())) return null
        return runCatching {
            MediaStore.createWriteRequest(context.contentResolver, listOf(uri))
        }.getOrNull()
    }
}
