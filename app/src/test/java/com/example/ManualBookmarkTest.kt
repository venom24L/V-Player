package com.example

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.PlaybackResumePolicy
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.feature.player.NowPlayingScreen
import com.vplayer.feature.player.PlayerScreenUiState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class ManualBookmarkTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var dbToClose: VPlayerDatabase? = null

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
    }

    @Test
    fun `only manual track opens are eligible for bookmark resume`() {
        assertTrue(PlaybackSource.LIBRARY.isManualResumeEligible)
        assertTrue(PlaybackSource.SEARCH.isManualResumeEligible)
        assertTrue(PlaybackSource.PLAYLIST.isManualResumeEligible)
        assertTrue(PlaybackSource.QUEUE.isManualResumeEligible)

        assertFalse(PlaybackSource.PLAY_ALL.isManualResumeEligible)
        assertFalse(PlaybackSource.SHUFFLE.isManualResumeEligible)
        assertFalse(PlaybackSource.AUTO_NEXT.isManualResumeEligible)
        assertFalse(PlaybackSource.REPEAT_ALL.isManualResumeEligible)
        assertFalse(PlaybackSource.NEXT_BUTTON.isManualResumeEligible)
        assertFalse(PlaybackSource.PREVIOUS_BUTTON.isManualResumeEligible)
        assertFalse(PlaybackSource.NOTIFICATION.isManualResumeEligible)
        assertFalse(PlaybackSource.HEADSET.isManualResumeEligible)
        assertFalse(PlaybackSource.WIDGET.isManualResumeEligible)
        assertFalse(PlaybackSource.RESTORE.isManualResumeEligible)
        assertFalse(PlaybackSource.UNKNOWN.isManualResumeEligible)
    }

    @Test
    fun `saved bookmark persists across full database close and reopen and clears cleanly`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val dbName = "manual_bookmark_${UUID.randomUUID()}.db"
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()

            val track = TrackEntity(
                id = 42L,
                title = "Long Podcast",
                artist = "Host",
                album = "Shows",
                folderName = "Podcasts",
                folderPath = "/storage/emulated/0/Podcasts",
                duration = 900_000L, // 15 min
                size = 18_000_000L,
                mimeType = "audio/mpeg",
                dateAdded = 100L,
                uri = "content://media/external/audio/media/42",
                albumArtUri = null,
                mediaType = MediaType.AUDIO.name,
                dateModified = 1000L,
                fileName = "long_podcast.mp3",
            )
            val fp = TrackFingerprint.fromTrack(track)

            // 1. Open DB, save bookmark at 02:15 (135_000ms), close DB (simulates full app close).
            val firstDb = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            firstDb.trackDao().insertNewTracks(listOf(track))
            firstDb.bookmarkDao().replaceTrackBookmark(trackId = 42L, fingerprint = fp, positionMs = 135_000L)
            firstDb.close()

            // 2. Reopen DB fresh and confirm exact bookmark position is restored on manual open.
            val reopenedDb = Room.databaseBuilder(context, VPlayerDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            dbToClose = reopenedDb
            val saved = reopenedDb.bookmarkDao().getByTrackId(42L)
            assertEquals(1, saved.size)
            assertEquals(135_000L, saved.first().positionMs)
            assertEquals(
                135_000L,
                PlaybackResumePolicy.resolveManualBookmarkStartPosition(
                    durationMs = track.duration,
                    savedBookmarkPositionMs = saved.first().positionMs,
                ),
            )
            // Auto-resume policy stays disabled (returns 0L) even for >5 min tracks.
            assertEquals(
                0L,
                PlaybackResumePolicy.resolveStartPosition(
                    durationMs = track.duration,
                    lastPlayedPositionMs = 135_000L,
                ),
            )

            // 3. Replacing keeps exactly 1 row; clearing removes it completely.
            reopenedDb.bookmarkDao().replaceTrackBookmark(trackId = 42L, fingerprint = fp, positionMs = 885_000L)
            val replaced = reopenedDb.bookmarkDao().getByTrackId(42L)
            assertEquals(1, replaced.size)
            assertEquals(885_000L, replaced.first().positionMs)
            // Even inside final 30 seconds, manual bookmark stays exact.
            assertEquals(
                885_000L,
                PlaybackResumePolicy.resolveManualBookmarkStartPosition(track.duration, replaced.first().positionMs),
            )

            reopenedDb.bookmarkDao().deleteAllByTrackId(42L)
            assertTrue(reopenedDb.bookmarkDao().getByTrackId(42L).isEmpty())

            reopenedDb.close()
            dbToClose = null
            dbFile.delete()
        }

    @Test
    fun `now playing bookmark button saves current time shows active state and clears on second tap`() {
        val sampleTrack = MediaTrack(
            id = 7L,
            title = "Story Episode",
            artist = "Narrator",
            album = "Tales",
            folderName = "Audio",
            folderPath = "/Audio",
            durationMs = 600_000L,
            sizeBytes = 5_000_000L,
            mimeType = "audio/mpeg",
            dateAddedSec = 10L,
            contentUri = "content://media/external/audio/media/7",
            albumArtUri = null,
        )
        var toggleCalls = 0

        composeRule.setContent {
            var savedMs by remember { mutableStateOf<Long?>(null) }
            VPlayerTheme(darkTheme = true, layoutDirection = LayoutDirection.Rtl, languageTag = "ar") {
                NowPlayingScreen(
                    uiState = PlayerScreenUiState(
                        playerState = PlayerUiState(
                            currentTrack = sampleTrack,
                            positionMs = 135_000L, // 02:15
                            durationMs = 600_000L,
                            isPlaying = false,
                        ),
                        savedBookmarkPositionMs = savedMs,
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
                    onToggleBookmark = {
                        toggleCalls++
                        savedMs = if (savedMs == null) 135_000L else null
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

        // First tap saves position 02:15 and displays active timestamp + Arabic feedback snackbar.
        composeRule.onNodeWithTag("np_bookmark_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleCalls)
        composeRule.onNode(
            androidx.compose.ui.test.hasText("02:15") and
                androidx.compose.ui.test.hasParent(androidx.compose.ui.test.hasTestTag("np_bookmark_button")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNodeWithText("تم حفظ الموضع عند 02:15").assertIsDisplayed()

        // Second tap clears saved bookmark and displays cleared Arabic feedback snackbar.
        composeRule.onNodeWithTag("np_bookmark_button").performClick()
        composeRule.waitForIdle()
        assertEquals(2, toggleCalls)
        composeRule.onNodeWithText("تم مسح الموضع المحفوظ").assertIsDisplayed()
    }
}
