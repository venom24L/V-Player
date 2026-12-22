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

    fun hasAudioReadPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            requiredAudioReadPermission(),
        ) == PackageManager.PERMISSION_GRANTED
}
