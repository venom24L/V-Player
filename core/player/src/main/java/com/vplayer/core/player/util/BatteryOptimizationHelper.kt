package com.vplayer.core.player.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Checks and launches Android battery optimization exemption and app battery settings
 * safely across stock Android and OEM skins (including Samsung One UI / Galaxy A06).
 */
object BatteryOptimizationHelper {

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val powerManager = context.getSystemService(PowerManager::class.java) ?: return true
        return runCatching {
            powerManager.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrDefault(false)
    }

    fun isSamsungDevice(): Boolean =
        Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    fun createRequestExemptionIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun createBatteryOptimizationListIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun createAppDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /**
     * Launches the system direct exemption dialog when available, falling back cleanly
     * to the battery optimization list or App Info screen on restricted OEM builds.
     */
    fun launchRequestExemption(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val candidates = listOf(
            createRequestExemptionIntent(context),
            createBatteryOptimizationListIntent(),
            createAppDetailsIntent(context),
        )
        return candidates.any { intent ->
            runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Opens App Info (where Samsung One UI exposes Battery -> Unrestricted) or falls back
     * to the system battery optimization settings list.
     */
    fun launchBatteryUsageSettings(context: Context): Boolean {
        val candidates = if (isSamsungDevice()) {
            listOf(
                createAppDetailsIntent(context),
                createBatteryOptimizationListIntent(),
            )
        } else {
            listOf(
                createBatteryOptimizationListIntent(),
                createAppDetailsIntent(context),
            )
        }
        return candidates.any { intent ->
            runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }
}
