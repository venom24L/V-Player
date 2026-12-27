package com.example

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.service.PlaybackService
import com.vplayer.core.player.util.BatteryOptimizationHelper
import com.vplayer.feature.library.BackgroundPlaybackDialog
import com.vplayer.feature.library.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class BackgroundPlaybackTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `manifest declares mediaPlayback foreground service and background permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES,
        )
        val permissions = pkgInfo.requestedPermissions.orEmpty().toSet()
        assertTrue(permissions.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(permissions.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"))
        assertTrue(permissions.contains("android.permission.WAKE_LOCK"))
        assertTrue(permissions.contains("android.permission.POST_NOTIFICATIONS"))
        assertTrue(permissions.contains("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))

        val serviceInfo = pkgInfo.services.orEmpty().firstOrNull {
            it.name == PlaybackService::class.java.name
        }
        assertTrue("PlaybackService must be registered in manifest", serviceInfo != null)
        assertTrue(
            "PlaybackService must declare foregroundServiceType=mediaPlayback",
            (serviceInfo!!.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) != 0,
        )
    }

    @Test
    fun `battery optimization helper builds valid package-scoped intents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val requestIntent = BatteryOptimizationHelper.createRequestExemptionIntent(context)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, requestIntent.action)
        assertEquals("package:${context.packageName}", requestIntent.dataString)

        val listIntent = BatteryOptimizationHelper.createBatteryOptimizationListIntent()
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, listIntent.action)

        val detailsIntent = BatteryOptimizationHelper.createAppDetailsIntent(context)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, detailsIntent.action)
        assertEquals("package:${context.packageName}", detailsIntent.dataString)
    }

    @Test
    fun `background playback dialog renders in Arabic RTL with 48dp targets and invokes callbacks`() {
        var allowed = 0
        var dismissed = 0

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                BackgroundPlaybackDialog(
                    onAllowExemption = { allowed++ },
                    onDismiss = { dismissed++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("battery_opt_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("تشغيل مستمر في الخلفية").assertIsDisplayed()

        val allowNode = composeRule.onNodeWithTag("battery_opt_allow_button")
        val laterNode = composeRule.onNodeWithTag("battery_opt_later_button")
        allowNode.assertIsDisplayed()
        laterNode.assertIsDisplayed()

        val allowBounds = allowNode.getUnclippedBoundsInRoot()
        val laterBounds = laterNode.getUnclippedBoundsInRoot()
        assertTrue("Allow button >= 48dp", (allowBounds.bottom - allowBounds.top).value >= 48f)
        assertTrue("Later button >= 48dp", (laterBounds.bottom - laterBounds.top).value >= 48f)

        allowNode.performClick()
        laterNode.performClick()
        assertEquals(1, allowed)
        assertEquals(1, dismissed)
    }

    @Test
    fun `settings playback page shows restricted status request button and samsung guide in Arabic RTL`() {
        var requestBatteryClicks = 0
        var openBatteryClicks = 0
        var requestNotifClicks = 0

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
                    hasNotificationPermission = false,
                    isIgnoringBatteryOptimizations = false,
                    onRequestNotificationPermission = { requestNotifClicks++ },
                    onRequestBatteryOptimization = { requestBatteryClicks++ },
                    onOpenBatterySettings = { openBatteryClicks++ },
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_playback_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_subpage_playback").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_battery_opt_status_badge").assertIsDisplayed()
        composeRule.onNodeWithText("مقيّد").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_battery_opt_request_button").performClick()
        composeRule.onNodeWithTag("settings_bg_notif_request_button").performClick()
        composeRule.onNodeWithTag("settings_open_battery_settings_button").performClick()
        assertEquals(1, requestBatteryClicks)
        assertEquals(1, requestNotifClicks)
        assertEquals(1, openBatteryClicks)

        composeRule.onNodeWithTag("settings_subpage_playback").performScrollToIndex(2)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_group_samsung_guide").assertIsDisplayed()
        composeRule.onNodeWithText("إرشادات Samsung (Galaxy A06)").assertIsDisplayed()
    }

    @Test
    fun `settings playback page shows unrestricted status and hides request button in English LTR`() {
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = false, language = AppLanguage.ENGLISH),
                    hasNotificationPermission = true,
                    isIgnoringBatteryOptimizations = true,
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_playback_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Unrestricted").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_battery_opt_request_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_bg_notif_request_button").assertDoesNotExist()

        composeRule.onNodeWithTag("settings_subpage_playback").performScrollToIndex(2)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Samsung guide (Galaxy A06)").assertIsDisplayed()
    }

    @Test
    fun `settings files permissions card shows battery status and action buttons when restricted in Arabic RTL`() {
        var requestBatteryClicks = 0
        var openBatteryClicks = 0

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
                    hasAudioPermission = true,
                    hasVideoPermission = true,
                    hasNotificationPermission = true,
                    isIgnoringBatteryOptimizations = false,
                    onRequestBatteryOptimization = { requestBatteryClicks++ },
                    onOpenBatterySettings = { openBatteryClicks++ },
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_files_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_subpage_files").performScrollToIndex(4)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_group_permissions").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_permissions_battery_row").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_permissions_battery_badge").assertIsDisplayed()
        composeRule.onNodeWithText("مقيّد").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_permissions_retry_button").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_permissions_battery_request_button").performClick()
        composeRule.onNodeWithTag("settings_permissions_open_battery_settings").performClick()
        assertEquals(1, requestBatteryClicks)
        assertEquals(1, openBatteryClicks)
    }

    @Test
    fun `settings files permissions card shows unrestricted battery status and all granted in English LTR`() {
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = false, language = AppLanguage.ENGLISH),
                    hasAudioPermission = true,
                    hasVideoPermission = true,
                    hasNotificationPermission = true,
                    isIgnoringBatteryOptimizations = true,
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_files_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_subpage_files").performScrollToIndex(4)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_permissions_battery_row").assertIsDisplayed()
        composeRule.onNodeWithText("Unrestricted").assertIsDisplayed()
        composeRule.onNodeWithText("All permissions granted").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_permissions_battery_request_button").assertDoesNotExist()
    }
}
