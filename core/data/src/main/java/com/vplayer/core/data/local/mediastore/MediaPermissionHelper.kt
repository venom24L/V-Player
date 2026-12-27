package com.vplayer.core.data.local.mediastore

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Resolves and verifies the least-privilege audio read permission for the running Android version:
 * - Android 13+ (API 33+): READ_MEDIA_AUDIO
 * - Android 12 and below (API <= 32): READ_EXTERNAL_STORAGE
 */
object MediaPermissionHelper {

    fun requiredAudioReadPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun requiredVideoReadPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun requiredNotificationPermission(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.POST_NOTIFICATIONS
        } else {
            null
        }

    /**
     * All runtime permissions requested together on the first-launch welcome screen.
     * Special permissions (SAF document trees, WRITE_SETTINGS) are strictly requested on demand.
     */
    fun requiredRuntimePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun hasAudioReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            requiredAudioReadPermission(),
        ) == PackageManager.PERMISSION_GRANTED

    fun hasVideoReadPermission(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                requiredVideoReadPermission(),
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            return true
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasNotificationPermission(context: Context): Boolean {
        val perm = requiredNotificationPermission() ?: return true
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun missingRuntimePermissions(context: Context): Array<String> =
        requiredRuntimePermissions().filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()

    fun hasAllRuntimePermissions(context: Context): Boolean =
        missingRuntimePermissions(context).isEmpty()
}
