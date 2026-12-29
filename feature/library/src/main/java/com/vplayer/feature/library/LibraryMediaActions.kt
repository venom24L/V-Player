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
import com.vplayer.core.data.local.mediastore.AudioFileTitleUpdater
import com.vplayer.core.data.local.mediastore.AudioWriteRequestHelper
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.designsystem.R as DsR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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

    private const val TAG = "LibraryMediaActions"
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
     * Returns true when [track] points to a local file inside the app's `filesDir`
     * (such as `filesDir/vplayer_edit_backups`).
     */
    fun isAppBackupTrack(context: Context, track: MediaTrack): Boolean {
        val raw = track.contentUri.trim()
        if (raw.isBlank()) return false
        val path = when {
            raw.startsWith("file://", ignoreCase = true) -> runCatching { Uri.parse(raw).path }.getOrNull()
            raw.startsWith("content://", ignoreCase = true) -> null
            raw.startsWith("/") -> raw
            else -> null
        } ?: return false
        val file = File(path)
        return runCatching {
            val filesDirCanonical = context.filesDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
            val fileCanonical = file.canonicalPath
            fileCanonical.startsWith(filesDirCanonical) ||
                fileCanonical.contains("${File.separatorChar}${AudioFileTitleUpdater.BACKUP_DIR_NAME}${File.separatorChar}")
        }.getOrDefault(false)
    }

    /**
     * Deletes an app backup file located inside `filesDir` on Dispatchers.IO with detailed logging.
     */
    suspend fun deleteAppBackupFile(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val raw = track.contentUri.trim()
            val path = when {
                raw.startsWith("file://", ignoreCase = true) -> runCatching { Uri.parse(raw).path }.getOrNull()
                raw.startsWith("/") -> raw
                else -> null
            }
            if (path.isNullOrBlank()) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteAppBackupFile failed: invalid path for id=${track.id} uri='${track.contentUri}'",
                )
                return@withContext false
            }
            val file = File(path)
            val isAllowed = runCatching {
                val filesDirCanonical = context.filesDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
                file.canonicalPath.startsWith(filesDirCanonical)
            }.getOrDefault(false)
            if (!isAllowed) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteAppBackupFile refused: path outside filesDir id=${track.id} path='${file.absolutePath}'",
                )
                return@withContext false
            }
            val existsBefore = runCatching { file.exists() }.getOrDefault(false)
            if (!existsBefore) {
                AppErrorLog.info(
                    tag = TAG,
                    message = "deleteAppBackupFile: file already absent id=${track.id} path='${file.absolutePath}'",
                )
                return@withContext true
            }
            var error: Throwable? = null
            val deleted = try {
                file.delete()
            } catch (t: Throwable) {
                error = t
                false
            }
            val existsAfter = runCatching { file.exists() }.getOrDefault(false)
            AppErrorLog.info(
                tag = TAG,
                message = "deleteAppBackupFile id=${track.id} path='${file.absolutePath}' " +
                    "existsBefore=$existsBefore deleted=$deleted existsAfter=$existsAfter" +
                    (error?.let { " error=${it.javaClass.simpleName}: ${it.message}" } ?: ""),
            )
            if (error != null) {
                AppErrorLog.warn(TAG, "deleteAppBackupFile threw for '${file.absolutePath}'", error)
            }
            deleted && !existsAfter
        }

    /**
     * Builds a system permanent delete confirmation request using MediaStore.createDeleteRequest on Android 11+ (API 30+).
     */
    fun createDeleteRequest(context: Context, track: MediaTrack): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            AppErrorLog.info(
                tag = TAG,
                message = "createDeleteRequest skipped: sdk=${Build.VERSION.SDK_INT} < 30 id=${track.id} uri='${track.contentUri}'",
            )
            return null
        }
        if (!isMediaStoreUri(track.contentUri)) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequest skipped: non-MediaStore URI id=${track.id} uri='${track.contentUri}'",
            )
            return null
        }
        val rawUri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: run {
            AppErrorLog.warn(TAG, "createDeleteRequest failed: unparseable URI id=${track.id} raw='${track.contentUri}'")
            return null
        }
        val canonicalUri = AudioWriteRequestHelper.toCanonicalAudioUri(rawUri)
        AppErrorLog.info(
            tag = TAG,
            message = "createDeleteRequest sdk=${Build.VERSION.SDK_INT} id=${track.id} rawUri=$rawUri canonicalUri=$canonicalUri",
        )
        return try {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, listOf(canonicalUri))
            AppErrorLog.info(TAG, "createDeleteRequest succeeded for canonicalUri=$canonicalUri")
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        } catch (t: IllegalArgumentException) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequest IllegalArgumentException for canonicalUri=$canonicalUri; retrying with rawUri=$rawUri",
                throwable = t,
            )
            if (canonicalUri != rawUri) {
                try {
                    val fallbackPi = MediaStore.createDeleteRequest(context.contentResolver, listOf(rawUri))
                    AppErrorLog.info(TAG, "createDeleteRequest fallback succeeded for rawUri=$rawUri")
                    IntentSenderRequest.Builder(fallbackPi.intentSender).build()
                } catch (fallbackErr: Throwable) {
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "createDeleteRequest fallback FAILED for rawUri=$rawUri: ${fallbackErr.javaClass.simpleName}: ${fallbackErr.message}",
                        throwable = fallbackErr,
                    )
                    null
                }
            } else {
                null
            }
        } catch (t: Throwable) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequest FAILED for canonicalUri=$canonicalUri: ${t.javaClass.simpleName}: ${t.message}",
                throwable = t,
            )
            null
        }
    }

    /**
     * Builds a system permanent delete confirmation request for multiple MediaStore items on Android 11+ (API 30+).
     */
    fun createDeleteRequestForTracks(
        context: Context,
        tracks: List<MediaTrack>,
    ): IntentSenderRequest? {
        if (tracks.isEmpty()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            AppErrorLog.info(
                tag = TAG,
                message = "createDeleteRequestForTracks skipped: sdk=${Build.VERSION.SDK_INT} < 30 count=${tracks.size}",
            )
            return null
        }
        val rawUris = tracks
            .filter { isMediaStoreUri(it.contentUri) }
            .mapNotNull { runCatching { Uri.parse(it.contentUri) }.getOrNull() }
        if (rawUris.isEmpty()) {
            AppErrorLog.warn(TAG, "createDeleteRequestForTracks skipped: no MediaStore URIs in count=${tracks.size}")
            return null
        }
        val canonicalUris = rawUris.map(AudioWriteRequestHelper::toCanonicalAudioUri)
        AppErrorLog.info(
            tag = TAG,
            message = "createDeleteRequestForTracks sdk=${Build.VERSION.SDK_INT} count=${canonicalUris.size} " +
                "rawUris=$rawUris canonicalUris=$canonicalUris",
        )
        return try {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, canonicalUris)
            AppErrorLog.info(TAG, "createDeleteRequestForTracks succeeded for count=${canonicalUris.size}")
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        } catch (t: IllegalArgumentException) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequestForTracks IllegalArgumentException for canonicalUris=$canonicalUris; retrying with rawUris=$rawUris",
                throwable = t,
            )
            if (canonicalUris != rawUris) {
                try {
                    val fallbackPi = MediaStore.createDeleteRequest(context.contentResolver, rawUris)
                    AppErrorLog.info(TAG, "createDeleteRequestForTracks fallback succeeded for count=${rawUris.size}")
                    IntentSenderRequest.Builder(fallbackPi.intentSender).build()
                } catch (fallbackErr: Throwable) {
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "createDeleteRequestForTracks fallback FAILED for rawUris=$rawUris: ${fallbackErr.javaClass.simpleName}: ${fallbackErr.message}",
                        throwable = fallbackErr,
                    )
                    null
                }
            } else {
                null
            }
        } catch (t: Throwable) {
            AppErrorLog.warn(
                tag = TAG,
                message = "createDeleteRequestForTracks FAILED for canonicalUris=$canonicalUris: ${t.javaClass.simpleName}: ${t.message}",
                throwable = t,
            )
            null
        }
    }

    /**
     * Permanently deletes a SAF-selected document via [DocumentsContract.deleteDocument] on Dispatchers.IO.
     */
    suspend fun deleteSafDocument(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: run {
                AppErrorLog.warn(TAG, "deleteSafDocument failed: unparseable URI id=${track.id} raw='${track.contentUri}'")
                return@withContext false
            }
            AppErrorLog.info(TAG, "deleteSafDocument start id=${track.id} uri=$uri")
            try {
                val deleted = DocumentsContract.deleteDocument(context.contentResolver, uri)
                AppErrorLog.info(TAG, "deleteSafDocument result id=${track.id} uri=$uri deleted=$deleted")
                deleted
            } catch (t: Throwable) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteSafDocument FAILED id=${track.id} uri=$uri: ${t.javaClass.simpleName}: ${t.message}",
                    throwable = t,
                )
                false
            }
        }

    /**
     * Legacy fallback permanent delete for Android 10 and below (API <= 29) executed strictly on Dispatchers.IO.
     */
    suspend fun deleteTrackLegacy(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val rawUri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: run {
                AppErrorLog.warn(TAG, "deleteTrackLegacy failed: unparseable URI id=${track.id} raw='${track.contentUri}'")
                return@withContext false
            }
            val uri = AudioWriteRequestHelper.toCanonicalAudioUri(rawUri)
            AppErrorLog.info(TAG, "deleteTrackLegacy start id=${track.id} rawUri=$rawUri canonicalUri=$uri")
            try {
                val rows = context.contentResolver.delete(uri, null, null)
                AppErrorLog.info(TAG, "deleteTrackLegacy result id=${track.id} uri=$uri rows=$rows")
                rows > 0
            } catch (t: Throwable) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "deleteTrackLegacy FAILED id=${track.id} uri=$uri: ${t.javaClass.simpleName}: ${t.message}",
                    throwable = t,
                )
                false
            }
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
