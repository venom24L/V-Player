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
import com.vplayer.core.designsystem.theme.CairoFontFamily
import com.vplayer.core.designsystem.theme.DotMatrixFont
import com.vplayer.core.designsystem.theme.SpaceGroteskFontFamily
import com.vplayer.core.designsystem.theme.TajawalFontFamily
import com.vplayer.core.designsystem.theme.TrackTitleFontOption
import com.vplayer.core.designsystem.theme.VPlayerArabicFontFamily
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
                fontKey = TrackTitleFontOption.CAIRO.key,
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
        assertEquals("cairo", mapped.fontKey)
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
                fontKey = TrackTitleFontOption.TAJAWAL.key,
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
        assertEquals("tajawal", restoredOverride?.fontKey)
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
    fun `font option resolver maps all bundled fonts and falls back cleanly`() {
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey(null))
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey(""))
        assertEquals(TrackTitleFontOption.DEFAULT, TrackTitleFontOption.fromKey("unknown_font"))

        assertEquals(SpaceGroteskFontFamily, resolveTrackTitleFontFamily("space_grotesk", DotMatrixFont))
        assertEquals(VPlayerArabicFontFamily, resolveTrackTitleFontFamily("ibm_plex_sans_arabic", DotMatrixFont))
        assertEquals(CairoFontFamily, resolveTrackTitleFontFamily("cairo", DotMatrixFont))
        assertEquals(TajawalFontFamily, resolveTrackTitleFontFamily("tajawal", DotMatrixFont))
        assertEquals(DotMatrixFont, resolveTrackTitleFontFamily("does_not_exist", DotMatrixFont))
    }

    @Test
    fun `edit info dialog shows live preview, all bundled fonts, saves selection, and supports reset`() {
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
                    onSave = { title, fontKey, applyToFile ->
                        savedTitle = title
                        savedFontKey = fontKey
                    },
                    onReset = { wasReset = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        // All 4 bundled fonts + default are listed
        composeRule.onNodeWithTag("edit_info_font_default").assertExists()
        composeRule.onNodeWithTag("edit_info_font_space_grotesk").assertExists()
        composeRule.onNodeWithTag("edit_info_font_ibm_plex_sans_arabic").assertExists()
        composeRule.onNodeWithTag("edit_info_font_cairo").assertExists()
        composeRule.onNodeWithTag("edit_info_font_tajawal").assertExists()

        // Edit display name and verify live preview updates immediately
        composeRule.onNodeWithTag("edit_info_title_input").performTextClearance()
        composeRule.onNodeWithTag("edit_info_title_input").performTextInput("الاسم الجديد")
        composeRule.onNodeWithTag("edit_info_preview_text").assertTextEquals("الاسم الجديد")

        // Select Cairo font and save
        composeRule.onNodeWithTag("edit_info_font_cairo").performScrollTo().performClick()
        composeRule.onNodeWithTag("edit_info_save_button").performClick()

        composeRule.runOnIdle {
            assertEquals("الاسم الجديد", savedTitle)
            assertEquals("cairo", savedFontKey)
        }

        // Reset button invokes onReset
        composeRule.onNodeWithTag("edit_info_reset_button").performScrollTo().performClick()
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

        // Change name & pick Space Grotesk -> save
        composeRule.onNodeWithTag("edit_info_title_input").performTextClearance()
        composeRule.onNodeWithTag("edit_info_title_input").performTextInput("عنوان معدل")
        composeRule.onNodeWithTag("edit_info_font_space_grotesk").performScrollTo().performClick()
        composeRule.onNodeWithTag("edit_info_save_button").performClick()
        composeRule.waitForIdle()

        // Now Playing title reflects new display name
        composeRule.onNodeWithTag("np_track_title").assertTextEquals("عنوان معدل")

        // Open Edit Info again and reset to original
        composeRule.onNodeWithTag("np_quick_menu_button").performClick()
        composeRule.onNodeWithTag("np_menu_edit_info_item").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_info_reset_button").performScrollTo().performClick()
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
    fun `apply name to file toggle defaults to OFF validates blank name and forwards true when toggled ON`() {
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

        // Must default to OFF
        composeRule.onNodeWithTag("edit_info_apply_to_file_row").performScrollTo()
        composeRule.onNodeWithTag("edit_info_apply_to_file_switch").assertIsOff()

        // Turning ON enables file edit mode; blank title disables Save
        composeRule.onNodeWithTag("edit_info_apply_to_file_row").performClick()
        composeRule.onNodeWithTag("edit_info_apply_to_file_switch").assertIsOn()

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
