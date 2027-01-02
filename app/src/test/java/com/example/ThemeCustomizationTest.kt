package com.example

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.vplayer.core.designsystem.theme.MarheyFontFamily
import com.vplayer.core.designsystem.theme.TajawalFontFamily
import com.vplayer.core.designsystem.theme.VPlayerCornerStyle
import com.vplayer.core.designsystem.theme.VPlayerOrnamentStyle
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.VPlayerThemePresets
import com.vplayer.core.designsystem.theme.VPlayerThemeSpec
import com.vplayer.core.designsystem.theme.VPlayerThemeStyle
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
import com.vplayer.feature.library.LibraryScreen
import com.vplayer.feature.library.LibraryTab
import com.vplayer.feature.library.LibraryUiState
import com.vplayer.feature.library.PermissionsWelcomeScreen
import com.vplayer.feature.library.BackgroundImageStorage
import com.vplayer.feature.library.SettingsScreen
import com.vplayer.feature.library.ThemeSettingsScreen
import com.vplayer.core.player.model.PlayerUiState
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
        assertTrue(VPlayerThemePresets.accentSwatches.size >= 28)
        assertTrue(VPlayerThemePresets.backgroundSwatches.size >= 40)
        assertTrue(VPlayerThemePresets.cardSwatches.size >= 40)

        // Verify preservation of prior background swatches (OLED black, Moss, Pine, Olive, Cocoa, Warm Paper, Cream Ivory)
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF000000L))
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF12190EL))
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF11211AL))
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF1C1B14L))
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF241812L))
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFFE8E6E1L))
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFFFBF7F0L))

        // Verify newly added curated dark and light background tones
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF130F26L)) // Midnight Violet
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF141B24L)) // Nordic Blue Slate
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF211018L)) // Deep Berry Velvet
        assertTrue(VPlayerThemePresets.backgroundSwatches.contains(0xFF0B191EL)) // Deep Ocean Teal

        // Verify preservation of prior card swatches + new curated card surfaces
        assertTrue(VPlayerThemePresets.cardSwatches.contains(0xFF0D0D0DL))
        assertTrue(VPlayerThemePresets.cardSwatches.contains(0xFF1E2918L))
        assertTrue(VPlayerThemePresets.cardSwatches.contains(0xFF1A3027L))
        assertTrue(VPlayerThemePresets.cardSwatches.contains(0xFF201A38L)) // Royal Indigo Surface
        assertTrue(VPlayerThemePresets.cardSwatches.contains(0xFF1D2734L)) // Nordic Slate Surface
        assertTrue(VPlayerThemePresets.cardSwatches.contains(0xFF321926L)) // Berry Velvet Surface
        assertTrue(VPlayerThemePresets.cardSwatches.contains(0xFF14272EL)) // Ocean Teal Surface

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

        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_group_presets"))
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

    @Test
    fun `velvet dusk template resolves warm dark palette marhey and tajawal fonts and contrast`() {
        val velvet = resolveVPlayerTheme(VPlayerThemeSpec(themeStyle = VPlayerThemeStyle.VELVET_DUSK))
        assertEquals(VPlayerThemeStyle.VELVET_DUSK, velvet.style)
        assertEquals(VPlayerOrnamentStyle.HEARTS, velvet.ornamentStyle)
        assertEquals(Color(0xFF1A1216), velvet.colorScheme.background)
        assertEquals(Color(0xFF261A20), velvet.colorScheme.surface)
        assertEquals(Color(0xFFD48A9E), velvet.colorScheme.primary)
        assertEquals(Color(0xFF9C5A75), velvet.colorScheme.secondary)
        assertEquals(Color(0xFFF3E6EA), velvet.colorScheme.onBackground)
        assertEquals(MarheyFontFamily, velvet.fonts.display)
        assertEquals(TajawalFontFamily, velvet.fonts.body)
        assertEquals(TajawalFontFamily, velvet.fonts.mono)
        assertEquals(MarheyFontFamily, velvet.typography.displayLarge.fontFamily)
        assertEquals(MarheyFontFamily, velvet.typography.headlineLarge.fontFamily)
        assertEquals(MarheyFontFamily, velvet.typography.titleLarge.fontFamily)
        assertEquals(TajawalFontFamily, velvet.typography.titleMedium.fontFamily)
        assertEquals(TajawalFontFamily, velvet.typography.bodyLarge.fontFamily)
        assertEquals(TajawalFontFamily, velvet.typography.labelLarge.fontFamily)
        assertTrue(contrastRatio(velvet.colorScheme.onBackground, velvet.colorScheme.background) > 10f)
        assertTrue(velvet.spacing.screenHorizontal > resolveVPlayerTheme(VPlayerThemeSpec.Default).spacing.screenHorizontal)

        val defaultResolved = resolveVPlayerTheme(VPlayerThemeSpec.Default)
        assertEquals(VPlayerThemeStyle.NOTHING_DOT, defaultResolved.style)
        assertEquals(VPlayerOrnamentStyle.DOTS, defaultResolved.ornamentStyle)
    }

    @Test
    fun `velvet dusk light background resolves solid light card outline and readable inks`() {
        val resolved = resolveVPlayerTheme(
            VPlayerThemeSpec(
                themeStyle = VPlayerThemeStyle.VELVET_DUSK,
                customBackgroundArgb = 0xFFFAF0F4L,
                customCardArgb = null,
            ),
        )
        assertTrue(resolved.isLightBackground)
        assertTrue(resolved.isLightSurface)
        assertEquals(Color(0xFFFFF8F9), resolved.colorScheme.surface)
        assertEquals(Color(0xFFEBCFD6), resolved.colorScheme.outline)
        assertEquals(Color(0xFF2A161C), resolved.colorScheme.onSurface)
        assertEquals(Color(0xFF6E505A), resolved.colorScheme.onSurfaceVariant)
        assertTrue(contrastRatio(resolved.colorScheme.onSurface, resolved.colorScheme.surface) >= 12f)
        assertTrue(contrastRatio(resolved.colorScheme.onSurfaceVariant, resolved.colorScheme.surface) >= 6f)
    }

    @Test
    fun `theme settings screen switches between NothingDot and VelvetDusk templates`() {
        var selectedStyle: VPlayerThemeStyle? = null
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
                themeSpec = VPlayerThemeSpec(themeStyle = VPlayerThemeStyle.NOTHING_DOT),
            ) {
                ThemeSettingsScreen(
                    themeSpec = VPlayerThemeSpec(themeStyle = VPlayerThemeStyle.NOTHING_DOT),
                    onSelectThemeStyle = { selectedStyle = it },
                    onSelectPreset = {},
                    onSelectAccentColor = {},
                    onSelectBackgroundColor = {},
                    onSelectCardColor = {},
                    onSelectCornerStyle = {},
                    onFontScaleChange = {},
                    onPickBackgroundImage = {},
                    onRemoveBackgroundImage = {},
                    onDimPercentChange = {},
                    onResetToDefault = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_style_velvet_dusk").assertIsDisplayed().performClick()
        assertEquals(VPlayerThemeStyle.VELVET_DUSK, selectedStyle)
        composeRule.onNodeWithTag("theme_style_nothing_dot").assertIsDisplayed().performClick()
        assertEquals(VPlayerThemeStyle.NOTHING_DOT, selectedStyle)
    }

    @Test
    fun `velvet dusk custom accent updates secondary and container colors without leftover pink`() {
        val customAccent = 0xFF4E9FFFL
        val resolved = resolveVPlayerTheme(
            VPlayerThemeSpec(
                themeStyle = VPlayerThemeStyle.VELVET_DUSK,
                customAccentArgb = customAccent,
            ),
        )
        assertEquals(Color(customAccent), resolved.colorScheme.primary)
        org.junit.Assert.assertNotEquals(Color(0xFF9C5A75), resolved.colorScheme.secondary)
        org.junit.Assert.assertNotEquals(Color(0xFF351F29), resolved.colorScheme.secondaryContainer)
        org.junit.Assert.assertNotEquals(Color(0xFF3D2430), resolved.colorScheme.primaryContainer)
        assertTrue(resolved.colorScheme.secondary.blue > resolved.colorScheme.secondary.red)
    }

    @Test
    fun `theme settings screen edits home title inside velvet dusk theme menu`() {
        var savedTitle: String? = "UNCHANGED"
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
                themeSpec = VPlayerThemeSpec(themeStyle = VPlayerThemeStyle.VELVET_DUSK),
            ) {
                ThemeSettingsScreen(
                    themeSpec = VPlayerThemeSpec(themeStyle = VPlayerThemeStyle.VELVET_DUSK),
                    customHomeTitle = null,
                    onCustomHomeTitleChange = { savedTitle = it },
                    onSelectPreset = {},
                    onSelectAccentColor = {},
                    onSelectBackgroundColor = {},
                    onSelectCardColor = {},
                    onSelectCornerStyle = {},
                    onFontScaleChange = {},
                    onPickBackgroundImage = {},
                    onRemoveBackgroundImage = {},
                    onDimPercentChange = {},
                    onResetToDefault = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_home_title_input"))
        composeRule.onNodeWithTag("theme_home_title_input").performTextReplacement("My Player")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_home_title_save_button"))
        composeRule.onNodeWithTag("theme_home_title_save_button")
            .assertIsEnabled()
            .performClick()
        assertEquals("My Player", savedTitle)
    }

    @Test
    fun `velvet dusk keeps V-Player title on physical right in both RTL and LTR`() {
        assertHomeTitlePinnedRight(VPlayerThemeStyle.VELVET_DUSK, LayoutDirection.Rtl, "ar")
    }

    @Test
    fun `velvet dusk keeps V-Player title on physical right when switched to LTR`() {
        assertHomeTitlePinnedRight(VPlayerThemeStyle.VELVET_DUSK, LayoutDirection.Ltr, "en")
    }

    @Test
    fun `nothing dot keeps V-Player title on physical right in both RTL and LTR`() {
        assertHomeTitlePinnedRight(VPlayerThemeStyle.NOTHING_DOT, LayoutDirection.Ltr, "en")
    }

    private fun assertHomeTitlePinnedRight(
        style: VPlayerThemeStyle,
        direction: LayoutDirection,
        languageTag: String,
    ) {
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = direction,
                languageTag = languageTag,
                themeSpec = VPlayerThemeSpec(themeStyle = style),
            ) {
                LibraryScreen(
                    uiState = LibraryUiState.Content(selectedTab = LibraryTab.TRACKS),
                    playerState = PlayerUiState(),
                    snackbarHostState = SnackbarHostState(),
                    onRequestPermission = {},
                    onRefresh = {},
                    onSelectTab = {},
                    onSearchQueryChange = {},
                    onSelectSort = {},
                    onPlayTrack = { _, _ -> },
                    onOpenFolder = {},
                    onCloseFolder = {},
                    onCreatePlaylist = {},
                    onAddTrackToPlaylist = { _, _ -> },
                    onDeletePlaylist = {},
                    onShareTrack = {},
                    onSetRingtone = {},
                    onDeleteTrack = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onOpenFullPlayer = {},
                )
            }
        }
        composeRule.waitForIdle()

        val titleBounds = composeRule.onNodeWithTag("library_home_title")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val refreshBounds = composeRule.onNodeWithTag("library_refresh_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val settingsBounds = composeRule.onNodeWithTag("library_settings_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()

        assertTrue(
            "Expected title left (${titleBounds.left}) > refresh right (${refreshBounds.right}) for $style in $direction",
            titleBounds.left > refreshBounds.right,
        )
        assertTrue(
            "Expected settings right (${settingsBounds.right}) <= refresh left (${refreshBounds.left}) for $style in $direction",
            settingsBounds.right <= refreshBounds.left + 1.dp,
        )
    }

    @Test
    fun `velvet dusk theme settings toggles optional mini player heart`() {
        var heartEnabled: Boolean? = null
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
                themeSpec = VPlayerThemeSpec(
                    themeStyle = VPlayerThemeStyle.VELVET_DUSK,
                    showMiniPlayerHeart = true,
                ),
            ) {
                ThemeSettingsScreen(
                    themeSpec = VPlayerThemeSpec(
                        themeStyle = VPlayerThemeStyle.VELVET_DUSK,
                        showMiniPlayerHeart = true,
                    ),
                    onMiniPlayerHeartChange = { heartEnabled = it },
                    onSelectPreset = {},
                    onSelectAccentColor = {},
                    onSelectBackgroundColor = {},
                    onSelectCardColor = {},
                    onSelectCornerStyle = {},
                    onFontScaleChange = {},
                    onPickBackgroundImage = {},
                    onRemoveBackgroundImage = {},
                    onDimPercentChange = {},
                    onResetToDefault = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("theme_settings_list")
            .performScrollToNode(hasTestTag("theme_mini_player_heart_switch"))
        composeRule.onNodeWithTag("theme_mini_player_heart_switch")
            .assertIsDisplayed()
            .performClick()
        assertEquals(false, heartEnabled)
    }

    @Test
    fun `fast scroller and vertical scrollbar are present when containers have overflow`() {
        composeRule.setContent {
            VPlayerTheme(darkTheme = true) {
                androidx.compose.foundation.layout.Box(modifier = androidx.compose.ui.Modifier.size(300.dp, 200.dp)) {
                    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                    androidx.compose.foundation.lazy.LazyColumn(
                        state = listState,
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    ) {
                        items(50) { index ->
                            androidx.compose.material3.Text(
                                text = "Item $index",
                                modifier = androidx.compose.ui.Modifier.padding(16.dp),
                            )
                        }
                    }
                    com.vplayer.core.designsystem.components.VPlayerFastScroller(
                        listState = listState,
                        itemCount = 50,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        // Fast scroller container node exists in hierarchy
        composeRule.onNodeWithTag("fast_scroller").assertExists()
    }
}
