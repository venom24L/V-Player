package com.vplayer.feature.library

import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.os.Bundle
import androidx.activity.result.IntentSenderRequest
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.designsystem.R as DsR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil

sealed interface RingtoneActionResult {
    data object Success : RingtoneActionResult
    data object PermissionRequired : RingtoneActionResult
    data class Failure(val message: String) : RingtoneActionResult
}

/**
 * Result of checking whether a specific [MediaTrack] supports moving to the system Trash.
 */
enum class TrashSupport {
    SUPPORTED,
    UNSUPPORTED_SAF,
    UNSUPPORTED_LEGACY_ANDROID,
}

/**
 * Result of inspecting a SAF document provider's delete capability.
 */
data class SafDeleteCapability(
    val supportsTrash: Boolean = false,
    val supportsDelete: Boolean = true,
)

/**
 * Platform helpers for track context menu actions: share, Trash/Restore/Permanent Delete
 * (MediaStore API 30+), SAF document inspection & deletion, ringtone assignment, and formatting.
 */
object LibraryMediaActions {

    const val DAY_MS = 24L * 60L * 60L * 1_000L
    const val DEFAULT_TRASH_RETENTION_DAYS = 30
    const val DEFAULT_TRASH_RETENTION_MS = DEFAULT_TRASH_RETENTION_DAYS * DAY_MS

    fun shareTrack(context: Context, track: MediaTrack): Boolean {
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return false
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = track.mimeType.ifBlank { "audio/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, track.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            val chooser = Intent.createChooser(
                shareIntent,
                context.getString(DsR.string.lib_chooser_share_title),
            )
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun shareTracks(context: Context, tracks: List<MediaTrack>): Boolean {
        if (tracks.isEmpty()) return false
        if (tracks.size == 1) return shareTrack(context, tracks.first())
        val uris = ArrayList(tracks.mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() })
        if (uris.isEmpty()) return false
        val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "audio/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            val chooser = Intent.createChooser(
                shareIntent,
                context.getString(DsR.string.lib_chooser_share_title),
            )
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    /**
     * Checks whether [track] can be moved to the system Trash using MediaStore.createTrashRequest.
     * - SAF-selected files (or non-MediaStore URIs) are handled separately and reported as [TrashSupport.UNSUPPORTED_SAF].
     * - Android 10 and below (API <= 29) do not provide Trash API and return [TrashSupport.UNSUPPORTED_LEGACY_ANDROID].
     */
    fun checkTrashSupport(
        track: MediaTrack,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): TrashSupport {
        if (track.source == MediaTrackSource.SAF_HIDDEN || !isMediaStoreUri(track.contentUri)) {
            return TrashSupport.UNSUPPORTED_SAF
        }
        if (sdkInt < Build.VERSION_CODES.R) {
            return TrashSupport.UNSUPPORTED_LEGACY_ANDROID
        }
        return TrashSupport.SUPPORTED
    }

    fun isMediaStoreUri(uriString: String): Boolean {
        val parsed = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return parsed.scheme == "content" && parsed.authority == MediaStore.AUTHORITY
    }

    /**
     * Inspects a SAF document URI's flags on Dispatchers.IO.
     * Standard Android SAF [DocumentsContract.Document] does not expose a cross-provider Trash API,
     * so [SafDeleteCapability.supportsTrash] is always false; [supportsDelete] reflects [DocumentsContract.Document.FLAG_SUPPORTS_DELETE].
     */
    suspend fun inspectSafDeleteCapability(
        context: Context,
        track: MediaTrack,
    ): SafDeleteCapability = withContext(Dispatchers.IO) {
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
            ?: return@withContext SafDeleteCapability(supportsTrash = false, supportsDelete = false)
        val flags = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getInt(idx) else 0
                } else {
                    0
                }
            } ?: 0
        }.getOrDefault(0)
        val canDelete = flags == 0 || (flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
        SafDeleteCapability(supportsTrash = false, supportsDelete = canDelete)
    }

    /**
     * Builds a system confirmation request using MediaStore.createTrashRequest on Android 11+ (API 30+).
     * Pass [moveToTrash] = true to move to Trash, or false to restore from Trash.
     */
    fun createTrashRequest(
        context: Context,
        track: MediaTrack,
        moveToTrash: Boolean,
    ): IntentSenderRequest? {
        if (checkTrashSupport(track) != TrashSupport.SUPPORTED) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return null
        return runCatching {
            val pendingIntent = MediaStore.createTrashRequest(
                context.contentResolver,
                listOf(uri),
                moveToTrash,
            )
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    fun createTrashRequestForTracks(
        context: Context,
        tracks: List<MediaTrack>,
        moveToTrash: Boolean,
    ): IntentSenderRequest? {
        if (tracks.isEmpty()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uris = tracks
            .filter { checkTrashSupport(it) == TrashSupport.SUPPORTED }
            .mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() }
        if (uris.isEmpty()) return null
        return runCatching {
            val pendingIntent = MediaStore.createTrashRequest(
                context.contentResolver,
                uris,
                moveToTrash,
            )
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    /**
     * Builds a system permanent delete confirmation request using MediaStore.createDeleteRequest on Android 11+ (API 30+).
     */
    fun createDeleteRequest(context: Context, track: MediaTrack): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (!isMediaStoreUri(track.contentUri)) return null
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return null
        return runCatching {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    /**
     * Builds a system permanent delete confirmation request for multiple MediaStore items on Android 11+ (API 30+).
     */
    fun createDeleteRequestForTracks(
        context: Context,
        tracks: List<MediaTrack>,
    ): IntentSenderRequest? {
        if (tracks.isEmpty()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uris = tracks
            .filter { isMediaStoreUri(it.contentUri) }
            .mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() }
        if (uris.isEmpty()) return null
        return runCatching {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, uris)
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    /**
     * Permanently deletes a SAF-selected document via [DocumentsContract.deleteDocument] on Dispatchers.IO.
     */
    suspend fun deleteSafDocument(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return@withContext false
            runCatching {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            }.getOrDefault(false)
        }

    /**
     * Legacy fallback permanent delete for Android 10 and below (API <= 29) executed strictly on Dispatchers.IO.
     */
    suspend fun deleteTrackLegacy(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return@withContext false
            runCatching {
                context.contentResolver.delete(uri, null, null) > 0
            }.getOrDefault(false)
        }

    /**
     * Reads [MediaStore.Audio.Media.DATE_EXPIRES] (converted from seconds to ms) for a trashed
     * MediaStore audio item on Android 11+. Returns null if unavailable.
     */
    suspend fun queryTrashExpiresAtMs(context: Context, track: MediaTrack): Long? =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@withContext null
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return@withContext null
            val queryArgs = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            }
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.Audio.Media.DATE_EXPIRES),
                    queryArgs,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_EXPIRES)
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            val seconds = cursor.getLong(idx)
                            if (seconds > 0L) seconds * 1_000L else null
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }

    /**
     * Computes whole days remaining before a trashed item expires, clamped to >= 0.
     * Uses [expiresAtMs] when available, falling back to [trashedAtMs] + 30 days.
     */
    fun calculateRemainingDays(
        expiresAtMs: Long?,
        trashedAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val targetExpiresMs = when {
            expiresAtMs != null && expiresAtMs > 0L -> expiresAtMs
            trashedAtMs != null && trashedAtMs > 0L -> trashedAtMs + DEFAULT_TRASH_RETENTION_MS
            else -> return DEFAULT_TRASH_RETENTION_DAYS
        }
        val remainingMs = targetExpiresMs - nowMs
        if (remainingMs <= 0L) return 0
        return ceil(remainingMs.toDouble() / DAY_MS.toDouble()).toInt().coerceAtLeast(0)
    }

    /**
     * Assigns the given track as default ringtone after verifying WRITE_SETTINGS permission.
     */
    fun setAsRingtone(context: Context, track: MediaTrack): RingtoneActionResult {
        if (!Settings.System.canWrite(context)) {
            return RingtoneActionResult.PermissionRequired
        }
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
            ?: return RingtoneActionResult.Failure(
                context.getString(DsR.string.lib_msg_ringtone_invalid_uri),
            )
        return runCatching {
            RingtoneManager.setActualDefaultRingtoneUri(
                context,
                RingtoneManager.TYPE_RINGTONE,
                uri,
            )
            RingtoneActionResult.Success
        }.getOrElse { error ->
            RingtoneActionResult.Failure(
                error.localizedMessage ?: context.getString(DsR.string.lib_msg_ringtone_failed),
            )
        }
    }

    fun openWriteSettingsScreen(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun formatFileSize(context: Context, bytes: Long): String {
        if (bytes <= 0L) return context.getString(DsR.string.ui_unit_kb, 0.0)
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) {
            context.getString(DsR.string.ui_unit_mb, mb)
        } else {
            context.getString(DsR.string.ui_unit_kb, kb)
        }
    }
}
