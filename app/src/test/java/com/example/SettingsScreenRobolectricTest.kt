package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import com.vplayer.core.data.local.mediastore.RecoveryCandidate
import com.vplayer.core.data.local.mediastore.RecoveryCandidateSource
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.MiniPlayerBar
import com.vplayer.feature.library.RecoveryUiState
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
class SettingsScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `settings displays compact six row hub and opens language and playtime subpages`() {
        var dismissed = false
        var lastLanguage: AppLanguage? = null

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = true,
                        language = AppLanguage.ARABIC,
                        musicPlayTimeMs = 3_600_000L,
                        videoPlayTimeMs = 1_800_000L,
                    ),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = { lastLanguage = it },
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule.onNodeWithText("الإعدادات").assertIsDisplayed()

        // All 7 compact hub cards are displayed simultaneously without scrolling on A06 (360x800dp)
        val rowTags = listOf(
            "settings_theme_row",
            "settings_language_row",
            "settings_files_row",
            "settings_recently_deleted_row",
            "settings_playback_row",
            "settings_playtime_row",
            "settings_error_log_row",
        )
        rowTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node.assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            val height = bounds.bottom - bounds.top
            assertTrue("$tag height $height should be >= 48dp", height.value >= 48f)
            assertTrue("$tag bottom $bounds.bottom should fit inside 800dp viewport", bounds.bottom.value <= 800f)
        }
        // Verify 2-column grid alignment in RTL: Theme (start/right) sits to the right of Language (end/left)
        val themeBounds = composeRule.onNodeWithTag("settings_theme_row").getUnclippedBoundsInRoot()
        val langBounds = composeRule.onNodeWithTag("settings_language_row").getUnclippedBoundsInRoot()
        assertTrue("RTL: Theme should sit right of Language", themeBounds.left > langBounds.left)
        val errorBounds = composeRule.onNodeWithTag("settings_error_log_row").getUnclippedBoundsInRoot()
        assertTrue(
            "Error Log wide card should span full grid width",
            (errorBounds.right - errorBounds.left).value > (themeBounds.right - themeBounds.left).value * 1.8f,
        )

        // Open Language sub-page and change language options
        composeRule.onNodeWithTag("settings_language_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_subpage_language").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_language_arabic").assertIsSelected()
        composeRule.onNodeWithTag("settings_language_english").performClick()
        assertEquals(AppLanguage.ENGLISH, lastLanguage)
        composeRule.onNodeWithTag("settings_language_system").performClick()
        assertEquals(AppLanguage.SYSTEM, lastLanguage)

        // First back returns to hub, not dismissing Settings
        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        assertTrue(!dismissed)
        composeRule.onNodeWithTag("settings_playtime_row").assertIsDisplayed()

        // Open Play Time sub-page
        composeRule.onNodeWithTag("settings_playtime_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_subpage_playtime").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_playtime_total").assertIsDisplayed()
        composeRule.onNodeWithText("1h 30m 0s").assertIsDisplayed()
        composeRule.onNodeWithText("01:00:00").assertIsDisplayed()
        composeRule.onNodeWithText("00:30:00").assertIsDisplayed()

        // Back to hub, open Error Log sub-page, verify share & clear controls
        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_error_log_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_subpage_error_log").assertIsDisplayed()
        composeRule.onNodeWithTag("error_log_share_button").assertIsDisplayed()
        composeRule.onNodeWithTag("error_log_clear_button").assertIsDisplayed()

        // Back to hub then dismiss
        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_back_button").performClick()
        assertTrue("Back button from hub should invoke onDismiss", dismissed)
    }

    @Test
    fun `switching language live updates strings while keeping independent layout direction`() {
        var prefs by mutableStateOf(AppPreferences(isRtl = true, language = AppLanguage.ARABIC))
        var observedDirection: LayoutDirection? = null

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = if (prefs.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                languageTag = prefs.language.languageTag,
            ) {
                observedDirection = LocalLayoutDirection.current
                SettingsScreen(
                    appPreferences = prefs,
                    onSelectLayoutDirection = { prefs = prefs.copy(isRtl = it) },
                    onSelectLanguage = { prefs = prefs.copy(language = it) },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Arabic + RTL
        composeRule.onNodeWithText("الإعدادات").assertIsDisplayed()
        assertEquals(LayoutDirection.Rtl, observedDirection)

        // Open Language sub-page and switch to English while keeping RTL independent
        composeRule.onNodeWithTag("settings_language_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_language_english").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_subpage_language").assertIsDisplayed()
        composeRule.onNodeWithText("System default").assertIsDisplayed()
        assertEquals(LayoutDirection.Rtl, observedDirection)

        // Switch back to Arabic and confirm LTR independence
        composeRule.onNodeWithTag("settings_language_arabic").performClick()
        prefs = prefs.copy(isRtl = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("لغة الجهاز").assertIsDisplayed()
        assertEquals(LayoutDirection.Ltr, observedDirection)
    }

    @Test
    fun `mini player transport buttons remain LTR inside RTL layout`() {
        val sampleTrack = MediaTrack(
            id = 1L,
            title = "Test Track",
            artist = "Test Artist",
            album = "Test Album",
            folderName = "Music",
            folderPath = "Music",
            durationMs = 180_000L,
            sizeBytes = 4_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 100L,
            contentUri = "",
            albumArtUri = null,
        )

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                MiniPlayerBar(
                    playerState = PlayerUiState(
                        currentTrack = sampleTrack,
                        isPlaying = true,
                        positionMs = 30_000L,
                        durationMs = 180_000L,
                    ),
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                )
            }
        }
        composeRule.waitForIdle()

        val playLeft = composeRule.onNodeWithTag("mini_player_play_pause").getUnclippedBoundsInRoot().left
        val nextLeft = composeRule.onNodeWithTag("mini_player_next").getUnclippedBoundsInRoot().left
        assertTrue("Play/Pause should stay left of Next even in RTL mode", playLeft < nextLeft)
    }

    @Test
    fun `settings compact grid fits all seven cards without scrolling in English LTR with live badges`() {
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = false,
                        language = AppLanguage.ENGLISH,
                        seekIntervalSeconds = 15,
                        musicPlayTimeMs = 3_600_000L,
                        videoPlayTimeMs = 1_800_000L,
                    ),
                    hiddenTracksCount = 3,
                    trashedTracksCount = 2,
                    hasAudioPermission = false,
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        val rowTags = listOf(
            "settings_theme_row",
            "settings_language_row",
            "settings_files_row",
            "settings_recently_deleted_row",
            "settings_playback_row",
            "settings_playtime_row",
            "settings_error_log_row",
        )
        rowTags.forEach { tag ->
            val node = composeRule.onNodeWithTag(tag)
            node.assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("$tag height should be >= 48dp", (bounds.bottom - bounds.top).value >= 48f)
            assertTrue("$tag bottom $bounds.bottom should fit inside 800dp viewport", bounds.bottom.value <= 800f)
        }

        // Verify 2-column grid alignment in LTR: Theme (start/left) sits to the left of Language (end/right)
        val themeBounds = composeRule.onNodeWithTag("settings_theme_row").getUnclippedBoundsInRoot()
        val langBounds = composeRule.onNodeWithTag("settings_language_row").getUnclippedBoundsInRoot()
        assertTrue("LTR: Theme should sit left of Language", themeBounds.left < langBounds.left)

        // Verify live badges are displayed cleanly on the cards
        composeRule.onNodeWithText("LTR").assertIsDisplayed()
        composeRule.onNodeWithText("EN").assertIsDisplayed()
        composeRule.onNodeWithText("3").assertIsDisplayed()
        composeRule.onNodeWithText("2").assertIsDisplayed()
        composeRule.onNodeWithText("15s").assertIsDisplayed()
        composeRule.onNodeWithText("01:30:00").assertIsDisplayed()
    }

    @Test
    fun `settings files recovery tool opens scans displays candidates and triggers recovery cleanly`() {
        var scanCalls = 0
        var recoverAllCalled = false
        val candidate = RecoveryCandidate(
            id = "file:/data/user/0/bak_1000117573.mp3",
            displayName = "lost_song.mp3",
            source = RecoveryCandidateSource.FILES_DIR_BACKUP,
            sourceUriOrPath = "/data/user/0/bak_1000117573.mp3",
            sizeBytes = 2_400_000L,
            modifiedAtMs = 1_700_000_000L,
            mimeType = "audio/mpeg",
            durationMs = 185_000L,
        )

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
                    recoveryState = RecoveryUiState(
                        hasScanned = true,
                        candidates = listOf(candidate),
                    ),
                    onScanRecoverableAudio = { scanCalls++ },
                    onRecoverAll = { recoverAllCalled = true },
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_files_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_subpage_files").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_recovery_open_button").performClick()
        composeRule.waitForIdle()

        assertTrue("Opening recovery tool should trigger an immediate background scan", scanCalls >= 1)
        composeRule.onNodeWithTag("settings_subpage_recovery").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_recovery_item_0").assertIsDisplayed()
        composeRule.onNodeWithText("lost_song.mp3").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_recovery_recover_all_button").performClick()
        assertTrue(recoverAllCalled)

        // Back from recovery returns to Files subpage (not jumping past Files)
        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_subpage_files").assertIsDisplayed()
    }
}
