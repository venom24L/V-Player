package com.vplayer.core.data.local.mediastore

import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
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

    /**
     * Normalizes generic `content://media/external/audio/media/<id>` URIs to the canonical
     * `content://media/external_primary/audio/media/<id>` URI on API 29+ so per-URI grants,
     * writes, and `contentResolver.update` calls never mix `external` and `external_primary`.
     * Specific secondary volume URIs (e.g. SD cards) are preserved unchanged.
     */
    fun toCanonicalAudioUri(uri: Uri): Uri {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return uri
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return uri
        val segments = uri.pathSegments
        val volumeSeg = segments.firstOrNull() ?: return uri
        val isGenericExternal = volumeSeg == MediaStore.VOLUME_EXTERNAL || volumeSeg == "external"
        val isPrimary = volumeSeg == MediaStore.VOLUME_EXTERNAL_PRIMARY
        if (!isGenericExternal && !isPrimary) return uri
        val isAudioMedia = segments.size >= 3 && segments[1] == "audio" && segments[2] == "media"
        if (!isAudioMedia) return uri
        val primaryCollection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }
        return if (id != null) ContentUris.withAppendedId(primaryCollection, id) else primaryCollection
    }

    fun toCanonicalAudioUri(uriString: String): String {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return uriString
        return toCanonicalAudioUri(parsed).toString()
    }

    /**
     * Returns `true` when this process already holds write URI permission for the canonical
     * MediaStore URI (or when running on API < 30 / non-MediaStore URIs).
     */
    fun hasWritePermission(
        context: Context,
        uri: Uri,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Boolean {
        if (sdkInt < Build.VERSION_CODES.R) return true
        if (!isMediaStoreUri(uri.toString())) return true
        val canonicalUri = toCanonicalAudioUri(uri)
        return runCatching {
            context.checkUriPermission(
                canonicalUri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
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
        return createWritePendingIntent(context = context, uri = toCanonicalAudioUri(uri))
    }

    fun createWritePendingIntent(
        context: Context,
        uri: Uri,
    ): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (!isMediaStoreUri(uri.toString())) return null
        val canonicalUri = toCanonicalAudioUri(uri)
        return runCatching {
            MediaStore.createWriteRequest(context.contentResolver, listOf(canonicalUri))
        }.getOrNull()
    }
}
