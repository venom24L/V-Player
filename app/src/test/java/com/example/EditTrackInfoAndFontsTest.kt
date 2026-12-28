package com.example

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackOverrideEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.db.toDomainWithOverride
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.designsystem.components.EditTrackInfoDialog
import com.vplayer.core.designsystem.theme.AmiriFontFamily
import com.vplayer.core.designsystem.theme.ArefRuqaaFontFamily
import com.vplayer.core.designsystem.theme.BebasNeueFontFamily
import com.vplayer.core.designsystem.theme.DotMatrixFont
import com.vplayer.core.designsystem.theme.LalezarFontFamily
import com.vplayer.core.designsystem.theme.PacificoFontFamily
import com.vplayer.core.designsystem.theme.PlayfairDisplayFontFamily
import com.vplayer.core.designsystem.theme.ReemKufiFontFamily
import com.vplayer.core.designsystem.theme.TrackTitleFontOption
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.designsystem.theme.resolveTrackTitleFontFamily
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.library.TrackActionsBottomSheet
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class EditTrackInfoAndFontsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    @Test
    fun `search finds track by both customTitle and original title without mutating tracks table`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dbToClose = db

        val track = sampleTrackEntity(id = 42L, title = "Original Track Name")
        db.trackDao().insertNewTracks(listOf(track))
        db.trackOverrideDao().upsert(
            TrackOverrideEntity(
                trackId = 42L,
                fingerprint = TrackFingerprint.fromTrack(track),
                customTitle = "أغنية مخصصة",
                fontKey = TrackTitleFontOption.AMIRI.key,
            ),
        )

        // Original tracks.title remains completely untouched
        val raw = db.trackDao().getTrackById(42L)!!
        assertEquals("Original Track Name", raw.title)

        // Search by NEW custom title matches
        val byNew = db.trackDao().searchTracks(
            escapedQuery = "مخصصة",
            mediaType = MediaType.AUDIO.name,
            includeShort = true,
            includeSystemHidden = true,
        ).first()
        assertEquals(listOf(42L), byNew.map { it.id })

        // Search by OLD original title ALSO matches
        val byOld = db.trackDao().searchTracks(
            escapedQuery = "Original",
            mediaType = MediaType.AUDIO.name,
            includeShort = true,
            includeSystemHidden = true,
        ).first()
        assertEquals(listOf(42L), byOld.map { it.id })

        // Domain mapping displays customTitle + preserves originalTitle + applies fontKey
        val override = db.trackOverrideDao().getByTrackId(42L)
        val mapped = byOld.first().toDomainWithOverride(override)
        assertEquals("أغنية مخصصة", mapped.title)
        assertEquals("Original Track Name", mapped.originalTitle)
        assertEquals("amiri", mapped.fontKey)
    }

    @Test
    fun `custom title and font persist across database reopen cold start`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "vplayer_edit_info_cold_start_${UUID.randomUUID()}.db"

        val db1 = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val track = sampleTrackEntity(id = 77L, title = "Sunset Melody")
        db1.trackDao().insertNewTracks(listOf(track))
        db1.trackOverrideDao().upsert(
            TrackOverrideEntity(
                trackId = 77L,
                fingerprint = TrackFingerprint.fromTrack(track),
                customTitle = "لحن الغروب",
                fontKey = TrackTitleFontOption.LALEZAR.key,
                coverPath = "/data/user/0/custom_cover.jpg",
                edgeSoftness = 0.6f,
            ),
        )
        db1.close()

        // Cold Start: reopen database from disk
        val db2 = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        dbToClose = db2

        val restoredOverride = db2.trackOverrideDao().getByTrackId(77L)
        assertEquals("لحن الغروب", restoredOverride?.customTitle)
        assertEquals("lalezar", restoredOverride?.fontKey)
        assertEquals("/data/user/0/custom_cover.jpg", restoredOverride?.coverPath)
        assertEquals(0.6f, restoredOverride?.edgeSoftness)

        // Original file title is still intact
        assertEquals("Sunset Melody", db2.trackDao().getTrackById(77L)?.title)

        // Clean up temp db file
        db2.close()
        dbToClose = null
        assertTrue(context.deleteDatabase(dbName))
    }

    @Test
    fun `font option resolver maps all 7 distinct bundled fonts and falls back cleanly`() {
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey(null))
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey(""))
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey("unknown_font"))
        // Legacy removed font keys fall back gracefully to DEFAULT
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey("cairo"))
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey("tajawal"))

        assertEquals(AmiriFontFamily, resolveTrackTitleFontFamily("amiri", DotMatrixFont))
        assertEquals(ReemKufiFontFamily, resolveTrackTitleFontFamily("reem_kufi", DotMatrixFont))
        assertEquals(LalezarFontFamily, resolveTrackTitleFontFamily("lalezar", DotMatrixFont))
        assertEquals(ArefRuqaaFontFamily, resolveTrackTitleFontFamily("aref_ruqaa", DotMatrixFont))
        assertEquals(PlayfairDisplayFontFamily, resolveTrackTitleFontFamily("playfair_display", DotMatrixFont))
        assertEquals(BebasNeueFontFamily, resolveTrackTitleFontFamily("bebas_neue", DotMatrixFont))
        assertEquals(PacificoFontFamily, resolveTrackTitleFontFamily("pacifico", DotMatrixFont))
        assertEquals(DotMatrixFont, resolveTrackTitleFontFamily("does_not_exist", DotMatrixFont))

        // Every selectable non-default font must be a distinct FontFamily instance
        val families = listOf(
            AmiriFontFamily,
            ReemKufiFontFamily,
            LalezarFontFamily,
            ArefRuqaaFontFamily,
            PlayfairDisplayFontFamily,
            BebasNeueFontFamily,
            PacificoFontFamily,
        )
        assertEquals(7, families.toSet().size)
    }

    @Test
    fun `full screen edit info displays all controls and 2x4 font preview grid without scrolling on A06`() {
        var savedTitle: String? = null
        var savedFontKey: String? = null
        var wasReset = false

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                EditTrackInfoDialog(
                    currentDisplayTitle = "Original Title",
                    originalTitle = "Original Title",
                    currentFontKey = null,
                    onSave = { title, fontKey, _ ->
                        savedTitle = title
                        savedFontKey = fontKey
                    },
                    onReset = { wasReset = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Full-screen root and every major control must be visible WITHOUT scrolling on 360x800dp
        composeRule.onNodeWithTag("edit_info_fullscreen_root").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_dialog_title").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_title_input").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_preview_card").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_grid").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_default").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_amiri").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_reem_kufi").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_lalezar").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_aref_ruqaa").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_playfair_display").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_bebas_neue").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_font_pacifico").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_pick_cover_button").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_cover_preview_dark").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_cover_preview_light").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_edge_softness_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_direct_file_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_save_button").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_reset_button").assertIsDisplayed()

        // Edit display name and verify BOTH live preview and font preview grid update immediately
        composeRule.onNodeWithTag("edit_info_title_input").performTextClearance()
        composeRule.onNodeWithTag("edit_info_title_input").performTextInput("الاسم الجديد")
        composeRule.onNodeWithTag("edit_info_preview_text").assertTextEquals("الاسم الجديد")
        composeRule.onNodeWithTag("edit_info_font_sample_amiri", useUnmergedTree = true)
            .assertTextEquals("الاسم الجديد")
        composeRule.onNodeWithTag("edit_info_font_sample_lalezar", useUnmergedTree = true)
            .assertTextEquals("الاسم الجديد")
        composeRule.onNodeWithTag("edit_info_font_sample_pacifico", useUnmergedTree = true)
            .assertTextEquals("الاسم الجديد")

        // Select Amiri font and save without scrolling
        composeRule.onNodeWithTag("edit_info_font_amiri").performClick()
        composeRule.onNodeWithTag("edit_info_save_button").performClick()

        composeRule.runOnIdle {
            assertEquals("الاسم الجديد", savedTitle)
            assertEquals("amiri", savedFontKey)
        }

        // Reset button invokes onReset without scrolling
        composeRule.onNodeWithTag("edit_info_reset_button").performClick()
        composeRule.runOnIdle {
            assertTrue(wasReset)
            assertNull(TrackTitleFontOption.DEFAULT.fontFamily)
        }
    }

    @Test
    fun `now playing quick menu opens edit info updates displayed title and resets to original`() {
        val initial = sampleDomainTrack(id = 88L, title = "Dawn Track")

        composeRule.setContent {
            var currentTrack by remember { mutableStateOf(initial) }
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = currentTrack,
                            queue = listOf(currentTrack),
                            isPlaying = true,
                            durationMs = 180_000L,
                        ),
                    ),
                    onDismiss = {},
                    onSeekTo = {},
                    onSeekForward15s = {},
                    onSeekBackward15s = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    onSkipPrevious = {},
                    onToggleShuffle = {},
                    onCycleRepeat = {},
                    onSelectSpeed = {},
                    onToggleHalftone = {},
                    onToggleFavorite = {},
                    onSaveTrackInfo = { track, customTitle, fontKey, _ ->
                        val orig = track.originalTitle.ifBlank { track.title }
                        currentTrack = track.copy(
                            title = customTitle?.takeIf { it.isNotBlank() } ?: orig,
                            originalTitle = orig,
                            fontKey = fontKey,
                        )
                    },
                    onResetTrackInfo = { track ->
                        val orig = track.originalTitle.ifBlank { track.title }
                        currentTrack = track.copy(title = orig, fontKey = null)
                    },
                    onShareTrack = {},
                    onToggleEqEnabled = {},
                    onSelectEqPreset = {},
                    onSetEqBandLevel = { _, _ -> },
                    onSetBassBoost = {},
                    onStartSleepTimer = {},
                    onCancelSleepTimer = {},
                    onPlayQueueIndex = {},
                    onMoveQueueItem = { _, _ -> },
                    onRemoveQueueItem = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Open quick menu -> tap Edit Info
        composeRule.onNodeWithTag("np_quick_menu_button").performClick()
        composeRule.onNodeWithTag("np_menu_edit_info_item").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Change name & pick Aref Ruqaa -> save
        composeRule.onNodeWithTag("edit_info_title_input").performTextClearance()
        composeRule.onNodeWithTag("edit_info_title_input").performTextInput("عنوان معدل")
        composeRule.onNodeWithTag("edit_info_font_aref_ruqaa").performClick()
        composeRule.onNodeWithTag("edit_info_save_button").performClick()
        composeRule.waitForIdle()

        // Now Playing title reflects new display name
        composeRule.onNodeWithTag("np_track_title").assertTextEquals("عنوان معدل")

        // Open Edit Info again and reset to original
        composeRule.onNodeWithTag("np_quick_menu_button").performClick()
        composeRule.onNodeWithTag("np_menu_edit_info_item").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_info_reset_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("np_track_title").assertTextEquals("Dawn Track")
    }

    @Test
    fun `library long press sheet shows edit info action only for single track`() {
        var clickedEditInfo = false
        val singleTrack = sampleDomainTrack(id = 91L, title = "Solo Track")

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                TrackActionsBottomSheet(
                    tracks = listOf(singleTrack),
                    onAddToPlaylist = {},
                    onShare = {},
                    onShowInfo = {},
                    onSetRingtone = {},
                    onHide = {},
                    onDelete = {},
                    onDismiss = {},
                    onEditInfo = { clickedEditInfo = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("action_edit_info").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertTrue(clickedEditInfo)
        }
    }

    @Test
    fun `edit info has no apply toggle validates blank name and always saves directly to file`() {
        var savedTitle: String? = null
        var savedFontKey: String? = null
        var savedApplyToFile = false

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                EditTrackInfoDialog(
                    currentDisplayTitle = "Original Title",
                    originalTitle = "Original Title",
                    currentFontKey = null,
                    onSave = { title, fontKey, applyToFile ->
                        savedTitle = title
                        savedFontKey = fontKey
                        savedApplyToFile = applyToFile
                    },
                    onReset = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // No separate apply-to-file row or switch should exist anywhere
        composeRule.onNodeWithTag("edit_info_apply_to_file_row").assertDoesNotExist()
        composeRule.onNodeWithTag("edit_info_apply_to_file_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("edit_info_direct_file_hint").assertIsDisplayed()

        // Blank title disables Save by default because real-file editing is always active
        composeRule.onNodeWithTag("edit_info_title_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("edit_info_save_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("edit_info_title_input").performTextInput("  New File Name  ")
        composeRule.onNodeWithTag("edit_info_save_button").assertIsEnabled().performClick()

        composeRule.runOnIdle {
            assertEquals("New File Name", savedTitle)
            assertNull(savedFontKey)
            assertTrue(savedApplyToFile)
        }
    }

    @Test
    fun `edit info in English LTR saves directly to file with no apply toggle`() {
        var savedTitle: String? = null
        var savedApplyToFile = false

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = false,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                EditTrackInfoDialog(
                    currentDisplayTitle = "Morning Song",
                    originalTitle = "Morning Song",
                    currentFontKey = null,
                    onSave = { title, _, applyToFile ->
                        savedTitle = title
                        savedApplyToFile = applyToFile
                    },
                    onReset = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_info_apply_to_file_row").assertDoesNotExist()
        composeRule.onNodeWithTag("edit_info_apply_to_file_switch").assertDoesNotExist()
        composeRule.onNodeWithTag("edit_info_title_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("edit_info_title_input").performTextInput("Evening Song")
        composeRule.onNodeWithTag("edit_info_save_button").assertIsEnabled().performClick()

        composeRule.runOnIdle {
            assertEquals("Evening Song", savedTitle)
            assertTrue(savedApplyToFile)
        }
    }

    @Test
    fun `rename file option is off by default shows warning and passes renameFile when enabled`() {
        var capturedRenameFile: Boolean? = null
        var capturedTitle: String? = null

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                EditTrackInfoDialog(
                    currentDisplayTitle = "Original Song",
                    originalTitle = "Original Song",
                    currentFontKey = null,
                    onSaveWithOptions = { title, _, _, renameFile, _, _, _ ->
                        capturedTitle = title
                        capturedRenameFile = renameFile
                    },
                    onReset = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_info_rename_file_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_rename_file_switch").assertIsOff()
        composeRule.onNodeWithTag("edit_info_rename_file_warning", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("edit_info_title_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("edit_info_title_input").performTextInput("Tags Only Song")
        composeRule.onNodeWithTag("edit_info_save_button").performClick()
        composeRule.runOnIdle {
            assertEquals("Tags Only Song", capturedTitle)
            assertEquals(false, capturedRenameFile)
        }

        composeRule.onNodeWithTag("edit_info_rename_file_switch").performScrollTo().performClick()
        composeRule.onNodeWithTag("edit_info_rename_file_switch").assertIsOn()
        composeRule.onNodeWithTag("edit_info_save_button").performClick()
        composeRule.runOnIdle {
            assertEquals(true, capturedRenameFile)
        }
    }

    @Test
    fun `rename file option displays warning and defaults to off in English LTR`() {
        var capturedRenameFile: Boolean? = null

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = false,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                EditTrackInfoDialog(
                    currentDisplayTitle = "Track Name",
                    originalTitle = "Track Name",
                    currentFontKey = null,
                    onSaveWithOptions = { _, _, _, renameFile, _, _, _ ->
                        capturedRenameFile = renameFile
                    },
                    onReset = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("edit_info_rename_file_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("edit_info_rename_file_switch").assertIsOff()
        composeRule.onNodeWithTag("edit_info_rename_file_warning", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("edit_info_save_button").performClick()
        composeRule.runOnIdle {
            assertEquals(false, capturedRenameFile)
        }
    }

    private fun sampleTrackEntity(id: Long, title: String) = TrackEntity(
        id = id,
        title = title,
        artist = "Test Artist",
        album = "Test Album",
        folderName = "Music",
        folderPath = "Music/",
        duration = 210_000L,
        size = 5_000_000L,
        mimeType = "audio/mpeg",
        dateAdded = 1_700_000_000L,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = null,
        mediaType = MediaType.AUDIO.name,
        fileName = "song_$id.mp3",
    )

    private fun sampleDomainTrack(id: Long, title: String) = MediaTrack(
        id = id,
        title = title,
        artist = "Test Artist",
        album = "Test Album",
        folderName = "Music",
        folderPath = "Music/",
        durationMs = 180_000L,
        sizeBytes = 4_000_000L,
        mimeType = "audio/mpeg",
        dateAddedSec = 1_700_000_000L,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
        originalTitle = title,
    )
}
