package com.vplayer.feature.library

import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.result.IntentSenderRequest
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.R as DsR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface RingtoneActionResult {
    data object Success : RingtoneActionResult
    data object PermissionRequired : RingtoneActionResult
    data class Failure(val message: String) : RingtoneActionResult
}

/**
 * Platform helpers for track context menu actions: share, delete (MediaStore API 30+),
 * ringtone assignment (WRITE_SETTINGS check), and localized file size formatting.
 */
object LibraryMediaActions {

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

    /**
     * Builds a system delete confirmation request using MediaStore.createDeleteRequest on Android 11+ (API 30+).
     */
    fun createDeleteRequest(context: Context, track: MediaTrack): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return null
        return runCatching {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))
            IntentSenderRequest.Builder(pendingIntent.intentSender).build()
        }.getOrNull()
    }

    /**
     * Legacy fallback delete for Android 10 and below (API <= 29) executed strictly on Dispatchers.IO.
     */
    suspend fun deleteTrackLegacy(context: Context, track: MediaTrack): Boolean =
        withContext(Dispatchers.IO) {
            val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull() ?: return@withContext false
            runCatching {
                context.contentResolver.delete(uri, null, null) > 0
            }.getOrDefault(false)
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
