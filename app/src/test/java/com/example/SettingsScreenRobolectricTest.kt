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
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.MiniPlayerBar
import com.vplayer.feature.library.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsScreenRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `settings displays direction then language then playtime and back closes it`() {
        var dismissed = false
        var lastDirection: Boolean? = null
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
                    onSelectLayoutDirection = { lastDirection = it },
                    onSelectLanguage = { lastLanguage = it },
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule.onNodeWithText("الإعدادات").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_direction_rtl").assertIsSelected()
        composeRule.onNodeWithTag("settings_language_arabic").assertIsSelected()

        val directionTop = composeRule.onNodeWithTag("settings_group_direction").getUnclippedBoundsInRoot().top
        val languageTop = composeRule.onNodeWithTag("settings_group_language").getUnclippedBoundsInRoot().top
        assertTrue("Direction should appear before Language", directionTop < languageTop)

        composeRule.onNodeWithTag("settings_direction_ltr").performClick()
        assertEquals(false, lastDirection)

        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_language_english"))
        composeRule.onNodeWithTag("settings_language_english").performClick()
        assertEquals(AppLanguage.ENGLISH, lastLanguage)

        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_language_system"))
        composeRule.onNodeWithTag("settings_language_system").performClick()
        assertEquals(AppLanguage.SYSTEM, lastLanguage)

        // Scroll to Statistics section and confirm Play Time appears below Interface section
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_section_stats"))
        composeRule.onNodeWithTag("settings_playtime_total").assertIsDisplayed()
        composeRule.onNodeWithText("01:30:00").assertIsDisplayed()
        composeRule.onNodeWithText("01:00:00").assertIsDisplayed()
        composeRule.onNodeWithText("00:30:00").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_back_button").performClick()
        assertTrue("Back button should invoke onDismiss", dismissed)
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

        // Switch to English while keeping RTL layout direction independent
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_language_english"))
        composeRule.onNodeWithTag("settings_language_english").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_language_system"))
        composeRule.onNodeWithText("System default").assertIsDisplayed()
        assertEquals(LayoutDirection.Rtl, observedDirection)

        // Switch to LTR while keeping Arabic language independent
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_language_arabic"))
        composeRule.onNodeWithTag("settings_language_arabic").performClick()
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_direction_ltr"))
        composeRule.onNodeWithTag("settings_direction_ltr").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("الإعدادات").assertIsDisplayed()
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
}
