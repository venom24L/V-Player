package com.example

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.theme.VPlayerCornerStyle
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemePresets
import com.vplayer.core.designsystem.theme.VPlayerThemeSpec
import com.vplayer.core.designsystem.theme.VPlayerTypography
import com.vplayer.core.designsystem.theme.computeReadabilityShadow
import com.vplayer.core.designsystem.theme.resolveVPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import androidx.compose.ui.test.performTextReplacement
import com.vplayer.core.designsystem.theme.bestReadableInk
import com.vplayer.core.designsystem.theme.contrastRatio
import com.vplayer.core.designsystem.theme.formatHexColor
import com.vplayer.core.designsystem.theme.parseHexColor
import com.vplayer.feature.library.PermissionsWelcomeScreen
import com.vplayer.feature.library.BackgroundImageStorage
import com.vplayer.feature.library.SettingsScreen
import com.vplayer.feature.library.ThemeSettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeCustomizationTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `default and built in presets resolve accurately with adaptive contrast`() {
        val defaultResolved = resolveVPlayerTheme(VPlayerThemeSpec.Default)
        assertFalse(defaultResolved.isLightBackground)
        assertEquals(Color(0xFF000000), defaultResolved.colorScheme.background)
        assertEquals(Color(0xFFD71921), defaultResolved.colorScheme.primary)
        assertEquals(Color(0xFFFFFFFF), defaultResolved.colorScheme.onBackground)

        assertEquals(5, VPlayerThemePresets.all.size)
        assertTrue(VPlayerThemePresets.accentSwatches.size >= 16)
        assertTrue(VPlayerThemePresets.backgroundSwatches.size >= 16)
        assertTrue(VPlayerThemePresets.cardSwatches.size >= 16)

        val lightResolved = resolveVPlayerTheme(VPlayerThemeSpec(presetId = VPlayerThemePresets.ID_LIGHT))
        assertTrue(lightResolved.isLightBackground)
        assertTrue(lightResolved.isLightSurface)
        assertEquals(Color(0xFF0A0A0A), lightResolved.colorScheme.onBackground)

        val navyResolved = resolveVPlayerTheme(VPlayerThemeSpec(presetId = VPlayerThemePresets.ID_NAVY))
        assertFalse(navyResolved.isLightBackground)
        assertEquals(Color(0xFF0A1220), navyResolved.colorScheme.background)

        // Custom light card on dark background keeps dark ink inside the card
        val mixedResolved = resolveVPlayerTheme(
            VPlayerThemeSpec(
                presetId = VPlayerThemePresets.ID_NOTHING_BLACK,
                customCardArgb = 0xFFFFFFFFL,
            ),
        )
        assertFalse(mixedResolved.isLightBackground)
        assertTrue(mixedResolved.isLightSurface)
        assertEquals(Color(0xFF0A0A0A), mixedResolved.colorScheme.onSurface)
    }

    @Test
    fun `hex parser formatter and wcag contrast helpers ensure readability`() {
        assertEquals(0xFFFF3366L, parseHexColor("#FF3366"))
        assertEquals(0xFFFF3366L, parseHexColor("ff3366"))
        assertEquals(0xFF112233L, parseHexColor("#123"))
        assertNull(parseHexColor("#12345"))
        assertNull(parseHexColor("ZZZZZZ"))

        assertEquals("#D71921", formatHexColor(Color(0xFFD71921)))
        assertEquals(Color(0xFF0A0A0A), bestReadableInk(Color(0xFFFFFF00)))
        assertEquals(Color(0xFFFFFFFF), bestReadableInk(Color(0xFF0A1220)))
        assertTrue(contrastRatio(Color.White, Color.Black) > 20f)
    }

    @Test
    fun `corner styles font scale and readability shadow behave as expected`() {
        val sharp = resolveVPlayerTheme(VPlayerThemeSpec(cornerStyle = VPlayerCornerStyle.SHARP))
        val rounded = resolveVPlayerTheme(VPlayerThemeSpec(cornerStyle = VPlayerCornerStyle.ROUNDED))
        val soft = resolveVPlayerTheme(VPlayerThemeSpec(cornerStyle = VPlayerCornerStyle.SOFT))

        assertTrue(sharp.shapes.medium is RoundedCornerShape)
        assertTrue(rounded.shapes.medium is RoundedCornerShape)
        assertTrue(soft.shapes.medium is RoundedCornerShape)
        assertTrue(sharp.shapes.medium != rounded.shapes.medium)
        assertTrue(rounded.shapes.medium != soft.shapes.medium)

        val scaled = resolveVPlayerTheme(VPlayerThemeSpec(fontScale = 1.25f))
        assertEquals(
            VPlayerTypography.bodyLarge.fontSize.value * 1.25f,
            scaled.typography.bodyLarge.fontSize.value,
            0.01f,
        )

        val clamped = resolveVPlayerTheme(VPlayerThemeSpec(fontScale = 3.0f))
        assertEquals(
            VPlayerTypography.bodyLarge.fontSize.value * VPlayerThemeSpec.MAX_FONT_SCALE,
            clamped.typography.bodyLarge.fontSize.value,
            0.01f,
        )

        // Readability shadow only activates when a photo is set and dim is low (< 55%)
        assertNull(computeReadabilityShadow(hasBackgroundImage = false, dimPercent = 0))
        assertNull(computeReadabilityShadow(hasBackgroundImage = true, dimPercent = 70))
        val lowDimShadow = computeReadabilityShadow(hasBackgroundImage = true, dimPercent = 10)
        assertNotNull(lowDimShadow)
        assertTrue((lowDimShadow?.color?.alpha ?: 0f) > 0.5f)
    }

    @Test
    fun `background image target sizing downscales cleanly without upscaling`() {
        val (w1, h1) = BackgroundImageStorage.computeTargetSize(4000, 3000, 1600)
        assertEquals(1600, w1)
        assertEquals(1200, h1)

        val (w2, h2) = BackgroundImageStorage.computeTargetSize(800, 600, 1600)
        assertEquals(800, w2)
        assertEquals(600, h2)

        assertTrue(BackgroundImageStorage.computeInSampleSize(4000, 3000, 1080) >= 2)
        assertEquals(1, BackgroundImageStorage.computeInSampleSize(800, 600, 1080))
    }

    @Test
    fun `settings screen shows compact theme row directly on hub`() {
        var opened = false
        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                SettingsScreen(
                    appPreferences = AppPreferences(isRtl = true, language = AppLanguage.ARABIC),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onOpenThemeSettings = { opened = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val row = composeRule.onNodeWithTag("settings_theme_row")
        row.assertIsDisplayed()
        row.performClick()
        assertTrue(opened)
    }

    @Test
    fun `theme settings screen renders pinned preview tabs hex picker direction and reset`() {
        var selectedPreset: String? = null
        var selectedCorner: VPlayerCornerStyle? = null
        var selectedAccent: Long? = null
        var lastDirection: Boolean? = null
        var pickPhotoClicked = false
        var resetClicked = false

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
                themeSpec = VPlayerThemeSpec(
                    backgroundImagePath = "/tmp/nonexistent_bg.jpg",
                    backgroundDimPercent = 30,
                ),
            ) {
                ThemeSettingsScreen(
                    themeSpec = VPlayerThemeSpec(
                        backgroundImagePath = "/tmp/nonexistent_bg.jpg",
                        backgroundDimPercent = 30,
                    ),
                    isRtl = true,
                    onSelectLayoutDirection = { lastDirection = it },
                    onSelectPreset = { selectedPreset = it },
                    onSelectAccentColor = { selectedAccent = it },
                    onSelectBackgroundColor = {},
                    onSelectCardColor = {},
                    onSelectCornerStyle = { selectedCorner = it },
                    onFontScaleChange = {},
                    onPickBackgroundImage = { pickPhotoClicked = true },
                    onRemoveBackgroundImage = {},
                    onDimPercentChange = {},
                    onResetToDefault = { resetClicked = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Pinned preview visible on Colors tab
        composeRule.onNodeWithTag("theme_preview_card").assertIsDisplayed()

        composeRule.onNodeWithTag("theme_preset_navy").performClick()
        assertEquals(VPlayerThemePresets.ID_NAVY, selectedPreset)

        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_accent_swatch_15"))
        composeRule.onNodeWithTag("theme_accent_swatch_15").performClick()
        assertEquals(VPlayerThemePresets.accentSwatches[15], selectedAccent)

        // HEX picker validation and apply
        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_hex_input"))
        composeRule.onNodeWithTag("theme_hex_input").performTextReplacement("#12AB34")
        composeRule.onNodeWithTag("theme_hex_apply_button").performClick()
        assertEquals(0xFF12AB34L, selectedAccent)

        // Switch to Shape & Font tab -> layout direction moved inside Theme
        composeRule.onNodeWithTag("theme_tab_shape_font").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_preview_card").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("settings_direction_ltr"))
        composeRule.onNodeWithTag("settings_direction_ltr").performClick()
        assertEquals(false, lastDirection)
        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_corner_soft"))
        composeRule.onNodeWithTag("theme_corner_soft").performClick()
        assertEquals(VPlayerCornerStyle.SOFT, selectedCorner)

        // Switch to Background tab
        composeRule.onNodeWithTag("theme_tab_background").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_pick_bg_button").performClick()
        assertTrue(pickPhotoClicked)
        composeRule.onNodeWithTag("theme_remove_bg_button").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_dim_slider"))
        composeRule.onNodeWithTag("theme_dim_slider").assertIsDisplayed()

        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_reset_default_button"))
        composeRule.onNodeWithTag("theme_reset_default_button").performClick()
        assertTrue(resetClicked)
    }

    @Test
    fun `permissions welcome screen displays single grant button and skip action`() {
        var grantAllClicked = false
        var skipped = false

        composeRule.setContent {
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                PermissionsWelcomeScreen(
                    hasAudioPermission = false,
                    hasVideoPermission = false,
                    hasNotificationPermission = false,
                    onGrantAllClick = { grantAllClicked = true },
                    onContinueForNowClick = { skipped = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("permissions_welcome_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("welcome_grant_all_button").assertIsDisplayed().performClick()
        assertTrue(grantAllClicked)
        composeRule.onNodeWithTag("welcome_skip_button").assertIsDisplayed().performClick()
        assertTrue(skipped)
    }
}
