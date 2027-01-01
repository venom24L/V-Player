package com.example

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.app.RemoteAction
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.vplayer.core.data.model.LibrarySyncResult
import com.vplayer.core.data.repository.MediaLibraryRepository
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.db.BookmarkEntity
import com.vplayer.core.data.local.db.PlaylistEntity
import com.vplayer.core.data.local.db.PlaylistTrackCrossRef
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackLyricsEntity
import com.vplayer.core.data.local.db.TrackOverrideEntity
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.local.db.VPlayerDatabase
import com.vplayer.core.data.local.db.toDomain
import com.vplayer.core.data.local.mediastore.AudioFileEditFailureKind
import com.vplayer.core.data.local.mediastore.AudioFileNameUtils
import com.vplayer.core.data.local.mediastore.AudioFileTagEditor
import com.vplayer.core.data.local.mediastore.AudioFileTitleUpdater
import com.vplayer.core.data.local.mediastore.AudioFileUpdateResult
import com.vplayer.core.data.local.mediastore.AudioScanner
import com.vplayer.core.data.local.mediastore.SafHiddenAudioScanner
import com.vplayer.core.data.local.mediastore.TagEditResult
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaType
import com.vplayer.core.data.model.PlaybackSource
import com.vplayer.core.data.repository.LocalMediaLibraryRepository
import com.vplayer.core.designsystem.R as DsR
import com.vplayer.core.player.engine.ActiveTrackPlaybackSnapshot
import com.vplayer.core.player.engine.DefaultSleepTimerManager
import com.vplayer.core.player.engine.EqualizerManager
import com.vplayer.core.player.engine.PlayerController
import com.vplayer.core.player.model.EqualizerUiState
import com.vplayer.core.player.model.PlayerUiState
import com.vplayer.core.player.model.RepeatModeState
import com.vplayer.feature.player.LyricsPreferencesStore
import com.vplayer.feature.player.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApplyTitleToFileTest {

    private var dbToClose: VPlayerDatabase? = null
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        dbToClose?.close()
        dbToClose = null
        tempFiles.forEach { runCatching { it.delete() } }
        tempFiles.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `filename sanitizer strips forbidden characters preserves extensions and avoids collisions`() {
        // Forbidden Windows/Android/FUSE characters stripped cleanly
        assertEquals(
            "My Track Title 2025",
            AudioFileNameUtils.sanitizeFileBaseName("  My:Track/Title\\*2025?\"<>|  "),
        )
        // Leading/trailing dots stripped, Windows reserved names guarded
        assertEquals("CON_", AudioFileNameUtils.sanitizeFileBaseName("CON"))
        assertEquals("hidden", AudioFileNameUtils.sanitizeFileBaseName("...hidden..."))
        assertEquals("audio", AudioFileNameUtils.sanitizeFileBaseName("***///???"))

        // Arabic RTL characters preserved cleanly
        assertEquals("نشيد الفجر 1", AudioFileNameUtils.sanitizeFileBaseName("نشيد: الفجر / 1?"))

        // Extension preservation for MP3, M4A, OPUS
        assertEquals("New Song.mp3", AudioFileNameUtils.resolveUniqueFileName("New Song", "old.mp3"))
        assertEquals("New Song.m4a", AudioFileNameUtils.resolveUniqueFileName("New Song", "old.m4a"))
        assertEquals("New Song.opus", AudioFileNameUtils.resolveUniqueFileName("New Song", "old.opus"))

        // Case-insensitive collision avoidance never overwrites existing sibling
        val siblings = setOf("new song.mp3", "New Song (2).MP3", "other.mp3")
        assertEquals(
            "New Song (3).mp3",
            AudioFileNameUtils.resolveUniqueFileName(
                desiredTitle = "New Song",
                currentFileName = "old.mp3",
                mimeType = "audio/mpeg",
                existingSiblingNames = siblings,
            ),
        )
    }

    @Test
    fun `temp verification failure leaves original file completely untouched and never calls player pause`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val originalBytes = "ORIGINAL_MP3_HEADER_AND_AUDIO_FRAMES".toByteArray()
            val backingFile = createTempAudioFile("orig.mp3", originalBytes)
            val provider = FakeMediaStoreProvider(
                trackId = 501L,
                backingFile = backingFile,
                initialDisplayName = "orig.mp3",
                siblingNames = emptyList(),
            )
            registerMediaStoreProvider(context, provider)

            var preparedCalled = false
            var rollbackCalled = false
            val failingTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(
                    tempFile: File,
                    newTitle: String,
                    mimeType: String,
                ): TagEditResult {
                    // Simulate corrupting tempFile inside tag edit, then verification rejecting it
                    tempFile.writeBytes("CORRUPT_TEMP".toByteArray())
                    return TagEditResult.Failure("Verification failed")
                }
            }

            val updater = AudioFileTitleUpdater(
                context = context,
                contentResolver = context.contentResolver,
                tagEditor = failingTagEditor,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(id = 501L, title = "orig", fileName = "orig.mp3"),
                requestedTitle = "Renamed Title",
                beforeReplaceOriginal = { preparedCalled = true },
                onRollbackAfterPrepare = { rollbackCalled = true },
            )

            assertTrue(result is AudioFileUpdateResult.Failure)
            assertEquals(
                AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                (result as AudioFileUpdateResult.Failure).kind,
            )
            assertFalse("Must abort before disturbing original or player", preparedCalled)
            assertFalse(rollbackCalled)
            assertArrayEquals(originalBytes, backingFile.readBytes())
            assertEquals("orig.mp3", provider.displayName)
            assertTrue(
                "Cache temp files must be deleted",
                context.cacheDir.listFiles()?.none { it.name.startsWith("vplayer_tag_") } ?: true,
            )
        }

    @Test
    fun `mediastore rename failure rolls back exact original bytes from backup and notifies rollback callback`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val originalBytes = "ORIGINAL_BYTES_V1".toByteArray()
            val verifiedTempBytes = "TAGGED_AND_VERIFIED_BYTES_V2".toByteArray()
            val backingFile = createTempAudioFile("track_502.mp3", originalBytes)
            val provider = FakeMediaStoreProvider(
                trackId = 502L,
                backingFile = backingFile,
                initialDisplayName = "track_502.mp3",
                siblingNames = emptyList(),
                failOnUpdate = true,
            )
            registerMediaStoreProvider(context, provider)

            var preparedCalled = false
            var rollbackCalled = false
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(
                    tempFile: File,
                    newTitle: String,
                    mimeType: String,
                ): TagEditResult {
                    assertArrayEquals(originalBytes, tempFile.readBytes())
                    tempFile.writeBytes(verifiedTempBytes)
                    return TagEditResult.Success(newTitle)
                }
            }

            val updater = AudioFileTitleUpdater(
                context = context,
                contentResolver = context.contentResolver,
                tagEditor = tagEditor,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(id = 502L, title = "track_502", fileName = "track_502.mp3"),
                requestedTitle = "Renamed Title",
                beforeReplaceOriginal = { preparedCalled = true },
                onRollbackAfterPrepare = { rollbackCalled = true },
                renameFile = true,
            )

            assertTrue(result is AudioFileUpdateResult.Failure)
            assertTrue(preparedCalled)
            assertTrue(rollbackCalled)
            assertArrayEquals(originalBytes, backingFile.readBytes())
            assertEquals("track_502.mp3", provider.displayName)
        }

    @Test
    fun `successful file edit avoids sibling collision writes verified bytes and preserves DB stats cover bookmark lyrics and playlists`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val trackId = 503L
            val originalBytes = "OLD_AUDIO_BYTES".toByteArray()
            val modifiedBytes = "NEW_TAGGED_M4A_AUDIO_BYTES_LONGER".toByteArray()
            val backingFile = createTempAudioFile("original_name.m4a", originalBytes)

            val oldEntity = TrackEntity(
                id = trackId,
                title = "Old Title",
                artist = "Fairuz",
                album = "Albums",
                folderName = "Music",
                folderPath = "Music/",
                duration = 240_000L,
                size = originalBytes.size.toLong(),
                mimeType = "audio/mp4",
                dateAdded = 1_000L,
                uri = "content://media/external/audio/media/$trackId",
                albumArtUri = null,
                playCount = 12,
                isFavorite = true,
                lastPlayedPosition = 42_000L,
                mediaType = MediaType.AUDIO.name,
                dateModified = 1_700_000_000L,
                fileName = "original_name.m4a",
            )
            val oldFp = TrackFingerprint.fromTrack(oldEntity)
            db.trackDao().insertNewTracks(listOf(oldEntity))
            db.trackStatsDao().upsert(
                TrackStatsEntity(
                    trackId = trackId,
                    fingerprint = oldFp,
                    manualPlayCount = 9,
                    lastManualPlayedAt = 9_999L,
                    hasLyrics = true,
                ),
            )
            db.trackOverrideDao().upsert(
                TrackOverrideEntity(
                    trackId = trackId,
                    fingerprint = oldFp,
                    customTitle = "Temporary Alias",
                    fontKey = "cairo",
                    coverPath = "/data/user/0/custom_cover_503.png",
                    edgeSoftness = 0.75f,
                ),
            )
            db.bookmarkDao().insert(
                BookmarkEntity(trackId = trackId, fingerprint = oldFp, positionMs = 95_000L),
            )
            db.trackLyricsDao().upsertLyrics(
                TrackLyricsEntity(trackId = trackId, content = "[00:01.00]Lyrics", updatedAtMs = 5_000L),
            )
            val playlistId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "Favorites Mix"))
            db.playlistDao().addTrackToPlaylist(
                PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackId, position = 0),
            )

            // Sibling "Target Name.m4a" already exists in the folder -> must resolve to "Target Name (2).m4a"
            val provider = FakeMediaStoreProvider(
                trackId = trackId,
                backingFile = backingFile,
                initialDisplayName = "original_name.m4a",
                siblingNames = listOf("Target Name.m4a"),
                failOnUpdate = false,
            )
            registerMediaStoreProvider(context, provider)

            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(
                    tempFile: File,
                    newTitle: String,
                    mimeType: String,
                ): TagEditResult {
                    assertEquals("Target:Name*", newTitle)
                    tempFile.writeBytes(modifiedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(
                context = context,
                contentResolver = context.contentResolver,
                tagEditor = tagEditor,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val repo = LocalMediaLibraryRepository(
                context = context,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )

            val domainTrack = sampleMediaTrack(
                id = trackId,
                title = "Temporary Alias",
                originalTitle = "Old Title",
                fileName = "original_name.m4a",
                mimeType = "audio/mp4",
                sizeBytes = originalBytes.size.toLong(),
            )

            val result = repo.applyTrackTitleToFile(
                track = domainTrack,
                newTitle = "Target:Name*",
                fontKey = "tajawal",
                renameFile = true,
            )

            assertTrue("Expected Success but got $result", result is AudioFileUpdateResult.Success)
            val success = result as AudioFileUpdateResult.Success
            assertEquals("Target:Name*", success.newTitle)
            // Target Name (2).m4a would not collide with "Target Name.m4a", wait: sanitized base is "Target Name", so with sibling "Target Name.m4a" it becomes "Target Name (2).m4a"
            assertEquals("Target Name (2).m4a", success.newFileName)
            assertArrayEquals(modifiedBytes, backingFile.readBytes())
            assertEquals("Target Name (2).m4a", provider.displayName)
            assertEquals("Target:Name*", provider.titleMetadata)

            // Verify Room database identity & fingerprint updated while all user data survived intact
            val updatedTrack = db.trackDao().getTrackById(trackId)!!
            val expectedFp = TrackFingerprint.fromTrack(updatedTrack)
            assertEquals("Target:Name*", updatedTrack.title)
            assertEquals("Target Name (2).m4a", updatedTrack.fileName)
            assertEquals(12, updatedTrack.playCount)
            assertTrue(updatedTrack.isFavorite)
            assertEquals(42_000L, updatedTrack.lastPlayedPosition)

            val stats = db.trackStatsDao().getByTrackId(trackId)!!
            assertEquals(expectedFp, stats.fingerprint)
            assertEquals(9, stats.manualPlayCount)
            assertEquals(9_999L, stats.lastManualPlayedAt)
            assertTrue(stats.hasLyrics)

            val override = db.trackOverrideDao().getByTrackId(trackId)!!
            assertEquals(expectedFp, override.fingerprint)
            assertNull("customTitle should be cleared so real file title is authoritative", override.customTitle)
            assertEquals("tajawal", override.fontKey)
            assertEquals("/data/user/0/custom_cover_503.png", override.coverPath)
            assertEquals(0.75f, override.edgeSoftness)

            val bookmarks = db.bookmarkDao().getByTrackId(trackId)
            assertEquals(1, bookmarks.size)
            assertEquals(expectedFp, bookmarks.first().fingerprint)
            assertEquals(95_000L, bookmarks.first().positionMs)

            assertEquals("[00:01.00]Lyrics", db.trackLyricsDao().getLyrics(trackId))
            assertEquals(listOf(trackId), db.playlistDao().observeTracksInPlaylist(playlistId).first().map { it.id })
        }

    @Test
    fun `active track playback position and play state are preserved seamlessly during file edit`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val trackId = 504L
            val originalBytes = "ACTIVE_OPUS_BYTES".toByteArray()
            val verifiedBytes = "ACTIVE_OPUS_BYTES_UPDATED".toByteArray()
            val backingFile = createTempAudioFile("active.opus", originalBytes)
            val provider = FakeMediaStoreProvider(
                trackId = trackId,
                backingFile = backingFile,
                initialDisplayName = "active.opus",
                siblingNames = emptyList(),
            )
            registerMediaStoreProvider(context, provider)

            val entity = TrackEntity(
                id = trackId,
                title = "Active Track",
                artist = "Artist",
                album = "Album",
                folderName = "Music",
                folderPath = "Music/",
                duration = 300_000L,
                size = originalBytes.size.toLong(),
                mimeType = "audio/opus",
                dateAdded = 1_000L,
                uri = "content://media/external/audio/media/$trackId",
                albumArtUri = null,
                mediaType = MediaType.AUDIO.name,
                fileName = "active.opus",
            )
            db.trackDao().insertNewTracks(listOf(entity))

            val updater = AudioFileTitleUpdater(
                context = context,
                contentResolver = context.contentResolver,
                tagEditor = object : AudioFileTagEditor {
                    override fun writeTitleAndVerify(
                        tempFile: File,
                        newTitle: String,
                        mimeType: String,
                    ): TagEditResult {
                        tempFile.writeBytes(verifiedBytes)
                        return TagEditResult.Success(newTitle)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined,
            ).apply {
                mediaScannerOverride = { _, _ ->
                    provider.titleMetadata = "Updated Live Track"
                    Uri.parse("content://media/external_primary/audio/media/$trackId")
                }
            }
            val repo = LocalMediaLibraryRepository(
                context = context,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )

            val activeTrack = sampleMediaTrack(
                id = trackId,
                title = "Active Track",
                fileName = "active.opus",
                mimeType = "audio/opus",
                sizeBytes = originalBytes.size.toLong(),
            )
            val fakeController = FakeRecordingPlayerController(
                initial = PlayerUiState(
                    currentTrack = activeTrack,
                    queue = listOf(activeTrack),
                    isPlaying = true,
                    positionMs = 84_500L,
                    durationMs = 300_000L,
                ),
            )
            val vm = PlayerViewModel(
                appContext = context,
                playerController = fakeController,
                equalizerManager = NoOpEqualizerManager(),
                sleepTimerManager = DefaultSleepTimerManager(),
                mediaLibraryRepository = repo,
                lyricsPreferencesStore = LyricsPreferencesStore(context, Dispatchers.Unconfined),
            )

            vm.applyTrackTitleToFile(
                track = activeTrack,
                newTitle = "Updated Live Track",
                fontKey = "cairo",
            )

            withTimeout(5_000L) {
                while (vm.fileEditMessageResId.value == null) {
                    delay(20L)
                }
            }

            assertEquals(listOf(trackId), fakeController.preparedTrackIds)
            assertNotNull(fakeController.lastReload)
            assertEquals("Updated Live Track", fakeController.lastReload?.displayTitle)
            assertEquals("cairo", fakeController.lastReload?.fontKey)
            assertEquals(84_500L, fakeController.lastReload?.positionMs)
            assertEquals(true, fakeController.lastReload?.wasPlaying)
            assertEquals(DsR.string.edit_info_file_updated, vm.fileEditMessageResId.value)

            // Also verify rollback when post-prepare rename fails restores original active playback seamlessly
            val failTrackId = 505L
            val failOriginalBytes = "ORIG_505".toByteArray()
            val failBackingFile = createTempAudioFile("fail_505.mp3", failOriginalBytes)
            val failProvider = FakeMediaStoreProvider(
                trackId = failTrackId,
                backingFile = failBackingFile,
                initialDisplayName = "fail_505.mp3",
                siblingNames = emptyList(),
                failOnUpdate = true,
            )
            registerMediaStoreProvider(context, failProvider)
            val failUpdater = AudioFileTitleUpdater(
                context = context,
                contentResolver = context.contentResolver,
                tagEditor = object : AudioFileTagEditor {
                    override fun writeTitleAndVerify(
                        tempFile: File,
                        newTitle: String,
                        mimeType: String,
                    ): TagEditResult {
                        tempFile.writeBytes("NEW_TEMP_505".toByteArray())
                        return TagEditResult.Success(newTitle)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val failRepo = LocalMediaLibraryRepository(
                context = context,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = failUpdater,
            )
            val failTrack = sampleMediaTrack(
                id = failTrackId,
                title = "Original Live 505",
                fileName = "fail_505.mp3",
                mimeType = "audio/mpeg",
                sizeBytes = failOriginalBytes.size.toLong(),
            )
            val failController = FakeRecordingPlayerController(
                initial = PlayerUiState(
                    currentTrack = failTrack,
                    queue = listOf(failTrack),
                    isPlaying = true,
                    positionMs = 112_000L,
                    durationMs = 240_000L,
                ),
            )
            val failVm = PlayerViewModel(
                appContext = context,
                playerController = failController,
                equalizerManager = NoOpEqualizerManager(),
                sleepTimerManager = DefaultSleepTimerManager(),
                mediaLibraryRepository = failRepo,
                lyricsPreferencesStore = LyricsPreferencesStore(context, Dispatchers.Unconfined),
            )
            failVm.applyTrackTitleToFile(
                track = failTrack,
                newTitle = "Should Rollback",
                fontKey = null,
                renameFile = true,
            )
            withTimeout(5_000L) {
                while (failVm.fileEditMessageResId.value == null) {
                    delay(20L)
                }
            }
            assertArrayEquals(failOriginalBytes, failBackingFile.readBytes())
            assertEquals("Original Live 505", failController.lastReload?.displayTitle)
            assertEquals(112_000L, failController.lastReload?.positionMs)
            assertEquals(true, failController.lastReload?.wasPlaying)
            assertEquals(DsR.string.edit_info_file_failed, failVm.fileEditMessageResId.value)
        }

    @Test
    fun `post-write verification failure rolls back original bytes AND retains backup in filesDir`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME)
            backupDir.listFiles()?.forEach { it.delete() }

            val originalBytes = "ORIGINAL_PERSISTENT_506".toByteArray()
            val writtenBytes = "TAGGED_506_BYTES".toByteArray()
            val backingFile = createTempAudioFile("track_506.mp3", originalBytes)
            val provider = FakeMediaStoreProvider(
                trackId = 506L,
                backingFile = backingFile,
                initialDisplayName = "track_506.mp3",
                siblingNames = emptyList(),
            )
            registerMediaStoreProvider(context, provider)

            var backupExistedBeforeWrite = false
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(
                    tempFile: File,
                    newTitle: String,
                    mimeType: String,
                ): TagEditResult {
                    backupExistedBeforeWrite = backupDir.listFiles()
                        ?.any { it.name.startsWith("bak_506_") && it.readBytes().contentEquals(originalBytes) } == true
                    tempFile.writeBytes(writtenBytes)
                    return TagEditResult.Success(newTitle)
                }

                override fun verifyDestinationUri(
                    context: Context,
                    contentResolver: ContentResolver,
                    uri: Uri,
                    expectedTitle: String,
                    mimeType: String,
                ): TagEditResult = TagEditResult.Failure(reason = "Simulated post-write verification failure")
            }

            val updater = AudioFileTitleUpdater(
                context = context,
                contentResolver = context.contentResolver,
                tagEditor = tagEditor,
                ioDispatcher = Dispatchers.Unconfined,
            )

            var rollbackCalled = false
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(id = 506L, title = "track_506", fileName = "track_506.mp3"),
                requestedTitle = "Renamed 506",
                beforeReplaceOriginal = {},
                onRollbackAfterPrepare = { rollbackCalled = true },
            )

            assertTrue("Backup must exist inside filesDir BEFORE tag edit/write", backupExistedBeforeWrite)
            assertTrue(result is AudioFileUpdateResult.Failure)
            assertTrue(rollbackCalled)
            assertArrayEquals(originalBytes, backingFile.readBytes())
            assertEquals("track_506.mp3", provider.displayName)
            val retainedBackups = backupDir.listFiles()?.filter { it.name.startsWith("bak_506_") }.orEmpty()
            assertTrue(
                "Backup in filesDir MUST be retained when post-write verification fails",
                retainedBackups.isNotEmpty() && retainedBackups.first().readBytes().contentEquals(originalBytes),
            )
            // Clean test artifacts created by this test case
            retainedBackups.forEach { it.delete() }
        }

    @Test
    fun `verified post-write success cleans backup ONLY after destination verification passes`() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME)
            backupDir.listFiles()?.forEach { it.delete() }

            val originalBytes = "ORIGINAL_507".toByteArray()
            val updatedBytes = "UPDATED_507_VERIFIED".toByteArray()
            val backingFile = createTempAudioFile("track_507.mp3", originalBytes)
            val provider = FakeMediaStoreProvider(
                trackId = 507L,
                backingFile = backingFile,
                initialDisplayName = "track_507.mp3",
                siblingNames = emptyList(),
            )
            registerMediaStoreProvider(context, provider)

            var backupExistedDuringPostVerify = false
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(
                    tempFile: File,
                    newTitle: String,
                    mimeType: String,
                ): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }

                override fun verifyDestinationUri(
                    context: Context,
                    contentResolver: ContentResolver,
                    uri: Uri,
                    expectedTitle: String,
                    mimeType: String,
                ): TagEditResult {
                    backupExistedDuringPostVerify = backupDir.listFiles()
                        ?.any { it.name.startsWith("bak_507_") } == true
                    return TagEditResult.Success(verifiedTitle = expectedTitle)
                }
            }

            val updater = AudioFileTitleUpdater(
                context = context,
                contentResolver = context.contentResolver,
                tagEditor = tagEditor,
                ioDispatcher = Dispatchers.Unconfined,
            ).apply {
                mediaScannerOverride = { _, _ ->
                    provider.titleMetadata = "Verified 507"
                    Uri.parse("content://media/external_primary/audio/media/507")
                }
            }

            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(id = 507L, title = "track_507", fileName = "track_507.mp3"),
                requestedTitle = "Verified 507",
                beforeReplaceOriginal = {},
            )

            assertTrue(result is AudioFileUpdateResult.Success)
            assertTrue(
                "Backup in filesDir must STILL exist while verifying final destination URI",
                backupExistedDuringPostVerify,
            )
            assertTrue(
                "Backup in filesDir can be deleted after post-write verification succeeded",
                backupDir.listFiles()?.none { it.name.startsWith("bak_507_") } ?: true,
            )
        }

    @Test
    fun `LibrarySync skips deletion while active edit grace window protects edited track`(): Unit =
        runBlocking {
            val app: Application = ApplicationProvider.getApplicationContext()
            org.robolectric.Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
            val context: Context = app
            val db = Room.inMemoryDatabaseBuilder(context, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val trackId = 1000117573L
            val backingFile = createTempAudioFile("protected_song.mp3", "PROTECTED_BYTES".toByteArray())
            val entity = TrackEntity(
                id = trackId,
                title = "Protected Song",
                artist = "Artist",
                album = "Album",
                folderName = "Music",
                folderPath = "Music/",
                duration = 200_000L,
                size = backingFile.length(),
                mimeType = "audio/mpeg",
                dateAdded = 2_000L,
                uri = "content://media/external/audio/media/$trackId",
                albumArtUri = null,
                mediaType = MediaType.AUDIO.name,
                dateModified = 1_700_000_000L,
                fileName = "protected_song.mp3",
            )
            db.trackDao().insertNewTracks(listOf(entity))

            // Provider reports empty media scan while edit just occurred (simulating transient MediaStore gap)
            val emptyScanProvider = EmptyScanMediaStoreProvider(trackId, backingFile, "protected_song.mp3")
            registerMediaStoreProvider(context, emptyScanProvider)

            val repo = LocalMediaLibraryRepository(
                context = context,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(context, context.contentResolver, Dispatchers.Unconfined),
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = AudioFileTitleUpdater(
                    context = context,
                    contentResolver = context.contentResolver,
                    tagEditor = object : AudioFileTagEditor {
                        override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                            tempFile.writeBytes("UPDATED_PROTECTED_BYTES".toByteArray())
                            return TagEditResult.Success(newTitle)
                        }
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                ).apply {
                    mediaScannerOverride = { _, _ ->
                        emptyScanProvider.titleMetadata = "Protected Renamed"
                        Uri.parse("content://media/external_primary/audio/media/$trackId")
                    }
                },
            )

            // Trigger file edit (adds trackId to recentEditExpiryByTrackId grace window on completion)
            val editRes = repo.applyTrackTitleToFile(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "Protected Song",
                    fileName = "protected_song.mp3",
                    sizeBytes = backingFile.length(),
                ),
                newTitle = "Protected Renamed",
                fontKey = null,
            )
            assertTrue(editRes is AudioFileUpdateResult.Success)

            // Immediate LibrarySync where MediaStore scan returns 0 rows must NOT delete trackId
            val syncResult = repo.refreshAudioLibrary(includeShortAudio = true, pendingTrashIds = emptySet())
            assertTrue(syncResult is LibrarySyncResult.Success)
            val stillInDb = db.trackDao().getTrackById(trackId)
            assertNotNull(
                "LibrarySync must NOT delete track during/immediately after file edit grace window",
                stillInDb,
            )
        }

    private class EmptyScanMediaStoreProvider(
        private val trackId: Long,
        private val backingFile: File,
        initialName: String,
    ) : ContentProvider() {
        var displayName: String = initialName
        var titleMetadata: String = initialName.substringBeforeLast('.')
        override fun onCreate(): Boolean = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            return if (uri.lastPathSegment == trackId.toString()) {
                MatrixCursor(
                    arrayOf(
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ALBUM_ID,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(displayName, backingFile.length(), 1_700_000_500L, "Music/", titleMetadata, 12L))
                }
            } else {
                // Empty collection cursor simulating MediaStore temporarily omitting item mid-edit
                MatrixCursor(
                    arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.DURATION,
                    ),
                )
            }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val pfdMode = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE else ParcelFileDescriptor.MODE_READ_ONLY
            return ParcelFileDescriptor.open(backingFile, pfdMode)
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            values?.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)?.let { displayName = it }
            values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { titleMetadata = it }
            return 1
        }
        override fun getType(uri: Uri): String = "audio/mpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private fun registerMediaStoreProvider(context: Context, provider: ContentProvider) {
        val info = ProviderInfo().apply {
            authority = MediaStore.AUTHORITY
            exported = true
        }
        provider.attachInfo(context, info)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
    }

    private fun createTempAudioFile(name: String, bytes: ByteArray): File {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().filesDir, "test_audio")
        dir.mkdirs()
        return File(dir, "${System.nanoTime()}_$name").apply {
            writeBytes(bytes)
            tempFiles.add(this)
        }
    }

    private fun sampleMediaTrack(
        id: Long,
        title: String,
        originalTitle: String = title,
        fileName: String,
        mimeType: String = "audio/mpeg",
        sizeBytes: Long = 1024L,
    ) = MediaTrack(
        id = id,
        title = title,
        artist = "Test Artist",
        album = "Test Album",
        folderName = "Music",
        folderPath = "Music/",
        durationMs = 240_000L,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        dateAddedSec = 1_000L,
        dateModifiedSec = 1_700_000_000L,
        contentUri = "content://media/external/audio/media/$id",
        albumArtUri = null,
        originalTitle = originalTitle,
    )

    private class FakeMediaStoreProvider(
        private val trackId: Long,
        private val backingFile: File,
        initialDisplayName: String,
        private val siblingNames: List<String>,
        private val failOnUpdate: Boolean = false,
    ) : ContentProvider() {
        var displayName: String = initialDisplayName
        var titleMetadata: String = initialDisplayName.substringBeforeLast('.')

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            return if (uri.lastPathSegment == trackId.toString()) {
                MatrixCursor(
                    arrayOf(
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ALBUM_ID,
                    ),
                ).apply {
                    addRow(arrayOf<Any>(displayName, backingFile.length(), 1_700_000_123L, "Music/", titleMetadata, 42L))
                }
            } else {
                MatrixCursor(
                    arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                    ),
                ).apply {
                    siblingNames.forEachIndexed { index, name ->
                        addRow(arrayOf<Any>(9000L + index, name))
                    }
                }
            }
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_CREATE or
                    if (mode.contains("t")) ParcelFileDescriptor.MODE_TRUNCATE else 0
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(backingFile, pfdMode)
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            if (failOnUpdate) return 0
            values?.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)?.let { displayName = it }
            values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { titleMetadata = it }
            return 1
        }

        override fun getType(uri: Uri): String = "audio/mpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private class NoOpEqualizerManager : EqualizerManager {
        private val _state = MutableStateFlow(EqualizerUiState())
        override val state: StateFlow<EqualizerUiState> = _state.asStateFlow()
        override fun attachAudioSession(audioSessionId: Int) {}
        override fun setEnabled(enabled: Boolean) {}
        override fun selectPreset(preset: com.vplayer.core.player.model.EqualizerPreset) {}
        override fun setBandLevel(bandIndex: Short, levelMb: Short) {}
        override fun setBassBoostStrength(strength: Int) {}
        override fun release() {}
    }

    @Test
    fun `rename invalidating old URI resolves via RELATIVE_PATH and DISPLAY_NAME and migrates all user data to new track ID`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val oldId = 1000132375L
            val newId = 1000199999L
            val oldUri = Uri.parse("content://media/external/audio/media/$oldId")
            val newUri = Uri.parse("content://media/external_primary/audio/media/$newId")
            val audioFile = File(app.cacheDir, "rename_vanish_source.m4a").apply {
                writeBytes("ORIG_M4A_CONTENT_1000132375".toByteArray())
                tempFiles.add(this)
            }
            val provider = VanishingRenameMediaStoreProvider(
                oldId = oldId,
                newId = newId,
                backingFile = audioFile,
                initialName = "Old Track.m4a",
                relativePath = "Music/Albums/",
                mode = VanishingRenameMediaStoreProvider.Mode.MOVE_TO_NEW_ID_ON_RENAME,
            )
            registerMediaStoreProvider(app, provider)

            val trackDao = db.trackDao()
            val playlistDao = db.playlistDao()
            val lyricsDao = db.trackLyricsDao()
            val statsDao = db.trackStatsDao()
            val overrideDao = db.trackOverrideDao()
            val bookmarkDao = db.bookmarkDao()

            val oldFp = TrackFingerprint.build(audioFile.length(), 200_000L, "Old Track.m4a", "Old Track")
            trackDao.insertNewTracks(
                listOf(
                    TrackEntity(
                        id = oldId,
                        title = "Old Track",
                        artist = "Artist X",
                        album = "Album Y",
                        folderName = "Albums",
                        folderPath = "Music/Albums/",
                        duration = 200_000L,
                        size = audioFile.length(),
                        mimeType = "audio/mp4",
                        dateAdded = 100L,
                        dateModified = 200L,
                        uri = oldUri.toString(),
                        albumArtUri = null,
                        playCount = 7,
                        isFavorite = true,
                        lastPlayedPosition = 45_000L,
                        lastPlayedAtMs = 9_999L,
                        skipCount = 2,
                        fileName = "Old Track.m4a",
                    ),
                ),
            )
            val playlistId = playlistDao.insertPlaylist(PlaylistEntity(name = "Favorites Mix"))
            playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = oldId, position = 0))
            lyricsDao.upsertLyrics(TrackLyricsEntity(trackId = oldId, content = "[00:01.00]Hello"))
            statsDao.upsert(TrackStatsEntity(trackId = oldId, fingerprint = oldFp, manualPlayCount = 12, lastManualPlayedAt = 55_000L, hasLyrics = true))
            overrideDao.upsert(TrackOverrideEntity(trackId = oldId, fingerprint = oldFp, customTitle = "Temp", fontKey = "mono", coverPath = "/tmp/cover.jpg", edgeSoftness = 0.4f))
            bookmarkDao.insert(BookmarkEntity(trackId = oldId, fingerprint = oldFp, positionMs = 30_000L))

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("TAGGED_M4A_CONTENT_NEW_TITLE".toByteArray())
                    return TagEditResult.Success(verifiedTitle = newTitle)
                }

                override fun verifyDestinationUri(
                    context: Context,
                    contentResolver: ContentResolver,
                    uri: Uri,
                    expectedTitle: String,
                    mimeType: String,
                ): TagEditResult = if (uri == newUri) {
                    TagEditResult.Success(verifiedTitle = expectedTitle)
                } else {
                    TagEditResult.Failure("Unexpected uri $uri")
                }
            }

            val updater = AudioFileTitleUpdater(
                context = app,
                contentResolver = app.contentResolver,
                tagEditor = fakeTagEditor,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = trackDao,
                playlistDao = playlistDao,
                trackLyricsDao = lyricsDao,
                trackStatsDao = statsDao,
                trackOverrideDao = overrideDao,
                bookmarkDao = bookmarkDao,
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )

            val track = MediaTrack(
                id = oldId,
                title = "Old Track",
                artist = "Artist X",
                album = "Album Y",
                folderName = "Albums",
                folderPath = "Music/Albums/",
                durationMs = 200_000L,
                sizeBytes = audioFile.length(),
                mimeType = "audio/mp4",
                dateAddedSec = 100L,
                dateModifiedSec = 200L,
                contentUri = oldUri.toString(),
                albumArtUri = null,
            )

            val result = repo.applyTrackTitleToFile(
                track = track,
                newTitle = "New Track",
                fontKey = "serif",
                renameFile = true,
            )
            assertTrue("Expected Success but got $result", result is AudioFileUpdateResult.Success)
            val success = result as AudioFileUpdateResult.Success
            assertEquals(newId, success.newTrackId)
            assertEquals(newUri.toString(), success.newContentUri)

            // Old row removed; new row holds migrated position/favorite/playCount/lyrics/override/stats/bookmarks/playlists!
            assertNull(trackDao.getTrackById(oldId))
            val migrated = trackDao.getTrackById(newId)
            assertNotNull(migrated)
            assertEquals("New Track", migrated!!.title)
            assertEquals("New Track.m4a", migrated.fileName)
            assertEquals(45_000L, migrated.lastPlayedPosition)
            assertTrue(migrated.isFavorite)
            assertEquals(7, migrated.playCount)
            assertEquals(12, statsDao.getByTrackId(newId)?.manualPlayCount)
            assertEquals("/tmp/cover.jpg", overrideDao.getByTrackId(newId)?.coverPath)
            assertEquals(0.4f, overrideDao.getByTrackId(newId)?.edgeSoftness)
            assertEquals("serif", overrideDao.getByTrackId(newId)?.fontKey)
            assertEquals("[00:01.00]Hello", lyricsDao.getLyrics(newId))
            assertEquals(listOf(30_000L), bookmarkDao.getByTrackId(newId).map { it.positionMs })
            assertEquals(listOf(newId), playlistDao.observeTracksInPlaylist(playlistId).first().map { it.id })
        }

    @Test
    fun `rename missing from old URI and query falls back to MediaScannerConnection then MediaStore insert`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val oldId = 1000132375L
            val scannedId = 1000188888L
            val audioFile = File(app.cacheDir, "rename_scan_source.m4a").apply {
                writeBytes("ORIG_BYTES_FOR_SCAN".toByteArray())
                tempFiles.add(this)
            }

            // Case 1: Query misses, MediaScannerConnection returns new URI.
            val scanProvider = VanishingRenameMediaStoreProvider(
                oldId = oldId,
                newId = scannedId,
                backingFile = audioFile,
                initialName = "ScanMe.m4a",
                relativePath = "Music/Scan/",
                mode = VanishingRenameMediaStoreProvider.Mode.HIDE_FROM_QUERY_AFTER_RENAME,
            )
            registerMediaStoreProvider(app, scanProvider)
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("TAGGED_BYTES_FOR_SCAN".toByteArray())
                    return TagEditResult.Success(verifiedTitle = newTitle)
                }

                override fun verifyDestinationUri(
                    context: Context,
                    contentResolver: ContentResolver,
                    uri: Uri,
                    expectedTitle: String,
                    mimeType: String,
                ): TagEditResult = TagEditResult.Success(verifiedTitle = expectedTitle)
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            var scanCalled = false
            updater.mediaScannerOverride = { _, _ ->
                scanCalled = true
                Uri.parse("content://media/external/audio/media/$scannedId")
            }
            val track = MediaTrack(
                id = oldId,
                title = "ScanMe",
                artist = "A",
                album = "B",
                folderName = "Scan",
                folderPath = "Music/Scan/",
                durationMs = 120_000L,
                sizeBytes = audioFile.length(),
                mimeType = "audio/mp4",
                dateAddedSec = 10L,
                dateModifiedSec = 20L,
                contentUri = "content://media/external/audio/media/$oldId",
                albumArtUri = null,
            )
            val scanResult = updater.updateTitleAndFileName(track, "ScannedTitle", renameFile = true)
            assertTrue("Expected scan recovery success but got $scanResult", scanResult is AudioFileUpdateResult.Success)
            assertTrue("Expected MediaScannerConnection to be invoked", scanCalled)
            assertEquals(scannedId, (scanResult as AudioFileUpdateResult.Success).newTrackId)

            // Case 2: update() already renamed the file on disk, query misses AND scanner returns null ->
            // MUST NOT call MediaStore.insert (avoids creating a duplicate/corrupted copy) and retains backup.
            val insertProvider = VanishingRenameMediaStoreProvider(
                oldId = oldId,
                newId = scannedId,
                backingFile = audioFile,
                initialName = "ScanMe.m4a",
                relativePath = "Music/Scan/",
                mode = VanishingRenameMediaStoreProvider.Mode.HIDE_FROM_QUERY_AFTER_RENAME,
            )
            registerMediaStoreProvider(app, insertProvider)
            val backupDir = File(app.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            updater.mediaScannerOverride = { _, _ -> null }
            val unresolvedResult = updater.updateTitleAndFileName(track, "NoDuplicateAfterRename", renameFile = true)
            assertTrue(
                "Expected Failure without duplicating when update() succeeded but URI is unresolved, got $unresolvedResult",
                unresolvedResult is AudioFileUpdateResult.Failure,
            )
            assertEquals("Must NOT call MediaStore.insert after update() succeeded", 0, insertProvider.insertedCount)
            assertTrue("Backup must be retained in filesDir when post-rename URI cannot be verified", backupDir.listFiles()?.isNotEmpty() == true)
        }

    @Test
    fun `rollback when old URI vanished recreates original file from backup via MediaStore insert and retains backup`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val oldId = 1000132375L
            val originalBytes = "ORIGINAL_SAFE_BYTES_1000132375".toByteArray()
            val audioFile = File(app.cacheDir, "rollback_vanish_source.m4a").apply {
                writeBytes(originalBytes)
                tempFiles.add(this)
            }
            val backupDir = File(app.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val provider = VanishingRenameMediaStoreProvider(
                oldId = oldId,
                newId = 1000177777L,
                backingFile = audioFile,
                initialName = "SafeSong.m4a",
                relativePath = "Music/Safe/",
                mode = VanishingRenameMediaStoreProvider.Mode.HIDE_FROM_QUERY_AFTER_RENAME,
            )
            registerMediaStoreProvider(app, provider)

            val failingVerifyEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("MODIFIED_BAD_TAG_BYTES".toByteArray())
                    return TagEditResult.Success(verifiedTitle = newTitle)
                }

                override fun verifyDestinationUri(
                    context: Context,
                    contentResolver: ContentResolver,
                    uri: Uri,
                    expectedTitle: String,
                    mimeType: String,
                ): TagEditResult = TagEditResult.Failure("Simulated post-write corruption")
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, failingVerifyEditor, Dispatchers.Unconfined)
            updater.mediaScannerOverride = { _, _ -> null }

            val track = MediaTrack(
                id = oldId,
                title = "SafeSong",
                artist = "A",
                album = "B",
                folderName = "Safe",
                folderPath = "Music/Safe/",
                durationMs = 150_000L,
                sizeBytes = originalBytes.size.toLong(),
                mimeType = "audio/mp4",
                dateAddedSec = 10L,
                dateModifiedSec = 20L,
                contentUri = "content://media/external/audio/media/$oldId",
                albumArtUri = null,
            )
            val result = updater.updateTitleAndFileName(track, "CorruptRename", renameFile = true)
            assertTrue(result is AudioFileUpdateResult.Failure)
            // After MediaStore.update() already renamed the file, rollback MUST NOT call MediaStore.insert
            // (prevents creating a second/corrupted duplicate copy on Android 15).
            assertEquals(
                "Expected rollback after rename not to insert a duplicate file",
                0,
                provider.insertedCount,
            )
            // Backup MUST remain preserved inside filesDir/vplayer_edit_backups with original bytes!
            val savedBackup = backupDir.listFiles()?.firstOrNull { it.name.startsWith("bak_${oldId}_") }
            assertNotNull("Expected backup file to be retained after failed verification", savedBackup)
            assertArrayEquals(originalBytes, savedBackup!!.readBytes())
        }

    @Test
    fun `LibrarySync is skipped while applyTrackTitleToFile is in progress`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val trackId = 1000132375L
            val originalBytes = "ORIG_SYNC_LOCK".toByteArray()
            val backingFile = createTempAudioFile("lock_track.mp3", originalBytes)
            val provider = EmptyScanMediaStoreProvider(trackId, backingFile, "lock_track.mp3")
            registerMediaStoreProvider(app, provider)
            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = trackId,
                        title = "Lock Track",
                        artist = "A",
                        album = "B",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 120_000L,
                        size = originalBytes.size.toLong(),
                        mimeType = "audio/mpeg",
                        dateAdded = 10L,
                        dateModified = 20L,
                        uri = "content://media/external/audio/media/$trackId",
                        albumArtUri = null,
                        fileName = "lock_track.mp3",
                    ),
                ),
            )
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("TAGGED_SYNC_LOCK".toByteArray())
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ ->
                    provider.titleMetadata = "Lock Track Renamed"
                    Uri.parse("content://media/external_primary/audio/media/$trackId")
                }
            }
            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )

            var editingFlagDuringPrepare = false
            var syncResultDuringEdit: LibrarySyncResult? = null
            val res = repo.applyTrackTitleToFile(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "Lock Track",
                    fileName = "lock_track.mp3",
                    sizeBytes = originalBytes.size.toLong(),
                ),
                newTitle = "Lock Track Renamed",
                fontKey = null,
                beforeReplaceOriginal = {
                    editingFlagDuringPrepare = repo.isFileEditInProgress.value
                    syncResultDuringEdit = repo.refreshAudioLibrary(includeShortAudio = true, pendingTrashIds = emptySet())
                },
            )
            assertTrue(res is AudioFileUpdateResult.Success)
            assertTrue("Expected isFileEditInProgress to be true during edit", editingFlagDuringPrepare)
            assertEquals(LibrarySyncResult.Success(syncedTrackCount = 0), syncResultDuringEdit)
            assertEquals(false, repo.isFileEditInProgress.value)
            assertNotNull("Track must remain in DB after skipped sync", db.trackDao().getTrackById(trackId))
        }

    @Test
    fun `cover-only edit writes embedded picture without renaming DISPLAY_NAME and bumps dateModifiedSec`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 10002001L
            val originalBytes = "ORIGINAL_AUDIO_WITH_NO_ART".toByteArray()
            val fakeJpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
            val taggedBytes = originalBytes + "EMBEDDED_COVER".toByteArray()
            val backingFile = createTempAudioFile("cover_only.mp3", originalBytes)
            var renameDisplayNamePassed: String? = null
            var updateCalls = 0
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        @Suppress("DEPRECATION")
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(arrayOf<Any?>(trackId, "cover_only.mp3", backingFile.length(), 100L, "Music/", backingFile.absolutePath))
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val flag = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_READ_ONLY
                    return ParcelFileDescriptor.open(backingFile, flag)
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    updateCalls++
                    if (values?.containsKey(MediaStore.Audio.Media.DISPLAY_NAME) == true) {
                        renameDisplayNamePassed = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)
                    }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mpeg"
            }
            registerMediaStoreProvider(app, provider)

            var capturedCoverEdit: com.vplayer.core.data.local.mediastore.AudioCoverEdit? = null
            var capturedNewTitle: String? = null
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                    TagEditResult.Success(newTitle)

                override fun writeTagsAndVerify(
                    tempFile: File,
                    newTitle: String?,
                    mimeType: String,
                    coverEdit: com.vplayer.core.data.local.mediastore.AudioCoverEdit,
                ): TagEditResult {
                    capturedNewTitle = newTitle
                    capturedCoverEdit = coverEdit
                    tempFile.writeBytes(taggedBytes)
                    return TagEditResult.Success(newTitle.orEmpty(), verifiedHasPicture = true)
                }

                override fun verifyDestinationUri(
                    context: Context,
                    contentResolver: android.content.ContentResolver,
                    uri: Uri,
                    expectedTitle: String?,
                    mimeType: String,
                    coverEdit: com.vplayer.core.data.local.mediastore.AudioCoverEdit,
                ): TagEditResult = TagEditResult.Success(expectedTitle.orEmpty(), verifiedHasPicture = true)
            }
            val cacheKeyBefore = com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.cacheKeyFor(
                trackId = trackId,
                dateModifiedSec = 100L,
                sizeBytes = originalBytes.size.toLong(),
            )
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            var scannedFilePath: String? = null
            updater.mediaScannerOverride = { path, _ ->
                scannedFilePath = path
                null
            }
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "cover_only",
                    fileName = "cover_only.mp3",
                    sizeBytes = originalBytes.size.toLong(),
                ).copy(dateModifiedSec = 100L),
                requestedTitle = "",
                coverEdit = com.vplayer.core.data.local.mediastore.AudioCoverEdit.Replace(fakeJpegBytes),
            )

            assertTrue(result is AudioFileUpdateResult.Success)
            val ok = result as AudioFileUpdateResult.Success
            assertEquals("cover_only.mp3", ok.newFileName)
            assertTrue("dateModifiedSec must update after cover write (got ${ok.newDateModifiedSec})", ok.newDateModifiedSec > 100L)
            assertEquals(backingFile.absolutePath, scannedFilePath)
            com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.invalidateTrack(app, trackId)
            val cacheKeyAfter = com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.cacheKeyFor(
                trackId = trackId,
                dateModifiedSec = ok.newDateModifiedSec,
                sizeBytes = ok.newSizeBytes,
            )
            assertTrue("Artwork cache key must change via updated dateModified/size and invalidation", cacheKeyBefore != cacheKeyAfter)
            assertNull("DISPLAY_NAME must NOT be sent on cover-only edit", renameDisplayNamePassed)
            assertNull("TITLE must not be rewritten when requestedTitle is blank", capturedNewTitle)
            assertTrue(capturedCoverEdit is com.vplayer.core.data.local.mediastore.AudioCoverEdit.Replace)
            assertArrayEquals(taggedBytes, backingFile.readBytes())
        }

    @Test
    fun `failed cover embedding aborts on working copy and leaves original file untouched`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 10002002L
            val originalBytes = "SAFE_ORIGINAL_AUDIO_BYTES".toByteArray()
            val backingFile = createTempAudioFile("safe_song.m4a", originalBytes)
            val provider = EmptyScanMediaStoreProvider(trackId, backingFile, "safe_song.m4a")
            registerMediaStoreProvider(app, provider)

            var pauseCalled = false
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                    TagEditResult.Success(newTitle)

                override fun writeTagsAndVerify(
                    tempFile: File,
                    newTitle: String?,
                    mimeType: String,
                    coverEdit: com.vplayer.core.data.local.mediastore.AudioCoverEdit,
                ): TagEditResult = TagEditResult.Failure(
                    reason = "Simulated picture save failure",
                    isUnsupportedFormat = false,
                )
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "safe_song",
                    fileName = "safe_song.m4a",
                    mimeType = "audio/mp4",
                    sizeBytes = originalBytes.size.toLong(),
                ),
                requestedTitle = "New Title",
                beforeReplaceOriginal = { pauseCalled = true },
                coverEdit = com.vplayer.core.data.local.mediastore.AudioCoverEdit.Replace(byteArrayOf(1, 2, 3)),
            )

            assertTrue(result is AudioFileUpdateResult.Failure)
            assertEquals(false, pauseCalled)
            assertArrayEquals(originalBytes, backingFile.readBytes())
        }

    @Test
    fun `SecurityException opening destination URI reports PERMISSION_DENIED without touching original file`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 10002003L
            val originalBytes = "UNMODIFIED_AUDIO_BYTES".toByteArray()
            val backingFile = createTempAudioFile("locked.mp3", originalBytes)
            var updateCalled = false
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        @Suppress("DEPRECATION")
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(arrayOf<Any?>(trackId, "locked.mp3", backingFile.length(), 10L, "Music/", backingFile.absolutePath))
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (mode.contains("w")) throw SecurityException("Permission revoked")
                    return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    updateCalled = true
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mpeg"
            }
            registerMediaStoreProvider(app, provider)

            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("NEW_TAGGED".toByteArray())
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            var rollbackNotified = false
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "locked",
                    fileName = "locked.mp3",
                    sizeBytes = originalBytes.size.toLong(),
                ),
                requestedTitle = "Unlocked Title",
                onRollbackAfterPrepare = { rollbackNotified = true },
            )

            assertTrue(result is AudioFileUpdateResult.Failure)
            assertEquals(
                AudioFileEditFailureKind.PERMISSION_DENIED,
                (result as AudioFileUpdateResult.Failure).kind,
            )
            assertFalse("No pre-write update or IS_PENDING should run before openFile(w) when renameFile=false", updateCalled)
            assertTrue(rollbackNotified)
            assertArrayEquals(originalBytes, backingFile.readBytes())
        }

    @Test
    fun `clearCoverOverride clears internal coverPath while keeping edgeSoftness and fontKey`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val trackId = 10002004L
            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = trackId,
                        title = "Old",
                        artist = "A",
                        album = "B",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 120_000L,
                        size = 1024L,
                        mimeType = "audio/mpeg",
                        dateAdded = 1L,
                        dateModified = 2L,
                        uri = "content://media/external/audio/media/$trackId",
                        albumArtUri = null,
                        fileName = "Old.mp3",
                    ),
                ),
            )
            db.trackOverrideDao().upsert(
                TrackOverrideEntity(
                    trackId = trackId,
                    fingerprint = "old_fp",
                    customTitle = "Old Custom",
                    fontKey = "amiri",
                    coverPath = "/tmp/old_cover.jpg",
                    edgeSoftness = 0.6f,
                ),
            )

            db.trackDao().applyTrackFileRenameAndMetadataUpdate(
                trackId = trackId,
                newTitle = "New Title",
                newFileName = "New Title.mp3",
                newSizeBytes = 2048L,
                newDateModifiedSec = 5L,
                newUri = "content://media/external/audio/media/$trackId",
                newAlbumArtUri = "vplayer-art://$trackId?v=5",
                fontKey = "amiri",
                newTrackId = trackId,
                clearCoverOverride = true,
                edgeSoftnessOverride = 0.45f,
            )

            val updatedOverride = db.trackOverrideDao().getByTrackId(trackId)
            assertNotNull(updatedOverride)
            assertNull("Redundant internal coverPath must be cleared when embedded in file", updatedOverride!!.coverPath)
            assertEquals("amiri", updatedOverride.fontKey)
            assertEquals(0.45f, updatedOverride.edgeSoftness ?: 0f, 0.001f)
            assertNull(updatedOverride.customTitle)
        }

    @Test
    fun `post-rename verification failure with RecoverableSecurityException surfaces IntentSender and restoreBackupToUri recovers cleanly`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val oldId = 1000132433L
            val newId = 1000132441L
            val originalBytes = "ORIGINAL_LIFE_LETTERS_BYTES_1000132433".toByteArray()
            val corruptedBytes = "SHORT_BAD".toByteArray()
            val backingFile = createTempAudioFile("life_letters_src.m4a", originalBytes)
            val backupDir = File(app.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            var renamed = false
            var permissionGrantedForNewUri = false
            var currentName = "LIFE LETTERS.m4a"
            val newUri = Uri.parse("content://media/external_primary/audio/media/$newId")
            val pendingIntent = PendingIntent.getActivity(
                app,
                42,
                Intent("com.vplayer.test.GRANT_WRITE"),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val recoverableEx = RecoverableSecurityException(
                SecurityException("No write access to $newUri"),
                "Allow edit",
                RemoteAction(
                    Icon.createWithResource(app, android.R.drawable.ic_menu_edit),
                    "Allow",
                    "Allow",
                    pendingIntent,
                ),
            )
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                    )
                    return MatrixCursor(cols).apply {
                        val id = uri.lastPathSegment?.toLongOrNull()
                        val isPrimary = uri.toString().contains("/external_primary/")
                        if (id == oldId && !renamed) {
                            addRow(arrayOf<Any>(oldId, currentName, backingFile.length(), 100L, "Music/", "LIFE LETTERS"))
                        } else if (id == newId && renamed && isPrimary) {
                            addRow(arrayOf<Any>(newId, currentName, backingFile.length(), 101L, "Music/", "LIFE"))
                        } else if (id == null && renamed && isPrimary) {
                            addRow(arrayOf<Any>(newId, currentName, backingFile.length(), 101L, "Music/", "LIFE"))
                        }
                    }
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
                    if (id == oldId && values?.containsKey(MediaStore.Audio.Media.DISPLAY_NAME) == true) {
                        currentName = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME).orEmpty()
                        renamed = true
                        return 1
                    }
                    if (id == newId && permissionGrantedForNewUri) return 1
                    if (id == newId) throw recoverableEx
                    return 0
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val id = uri.lastPathSegment?.toLongOrNull()
                    if (id == oldId && !renamed) {
                        val pfdMode = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE else ParcelFileDescriptor.MODE_READ_ONLY
                        return ParcelFileDescriptor.open(backingFile, pfdMode)
                    }
                    if (id == newId && renamed) {
                        if (mode.contains("w") && !permissionGrantedForNewUri) {
                            throw recoverableEx
                        }
                        val pfdMode = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE else ParcelFileDescriptor.MODE_READ_ONLY
                        return ParcelFileDescriptor.open(backingFile, pfdMode)
                    }
                    throw java.io.FileNotFoundException("No item at $uri")
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mp4"
            }
            registerMediaStoreProvider(app, provider)

            val mismatchTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    // Produce a file longer than what the post-write read sees by simulating a short file during verify.
                    tempFile.writeBytes("EXPECTED_LONGER_TAGGED_BYTES_1234567890".toByteArray())
                    return TagEditResult.Success(verifiedTitle = newTitle)
                }

                override fun verifyDestinationUri(
                    context: Context,
                    contentResolver: ContentResolver,
                    uri: Uri,
                    expectedTitle: String,
                    mimeType: String,
                ): TagEditResult = TagEditResult.Failure("Byte count mismatch")
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, mismatchTagEditor, Dispatchers.Unconfined)
            updater.mediaScannerOverride = { _, _ -> newUri }

            val track = sampleMediaTrack(
                id = oldId,
                title = "LIFE LETTERS",
                fileName = "LIFE LETTERS.m4a",
                mimeType = "audio/mp4",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(folderPath = "Music/")

            // Force mismatch after write by truncating backingFile right when update(DISPLAY_NAME) completes
            val truncatingProvider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor = provider.query(uri, projection, selection, selectionArgs, sortOrder)
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    val count = provider.update(uri, values, selection, selectionArgs)
                    if (uri.lastPathSegment?.toLongOrNull() == oldId && count == 1) {
                        backingFile.writeBytes(corruptedBytes)
                    }
                    return count
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = provider.openFile(uri, mode)
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mp4"
            }
            registerMediaStoreProvider(app, truncatingProvider)

            val result = updater.updateTitleAndFileName(track, "LIFE", renameFile = true)
            assertTrue("Expected Failure, got $result", result is AudioFileUpdateResult.Failure)
            val failure = result as AudioFileUpdateResult.Failure
            assertNotNull("Expected recoverableIntentSender for post-rename RecoverableSecurityException", failure.recoverableIntentSender)
            assertEquals(newUri.toString(), failure.permissionTargetUri)
            assertNotNull("Expected retained backupFilePath for recovery", failure.backupFilePath)
            assertTrue(File(failure.backupFilePath!!).exists())

            // Simulate user granting write permission to the new URI and retry backup restore.
            permissionGrantedForNewUri = true
            val restored = updater.restoreBackupToUri(
                backupFilePath = failure.backupFilePath!!,
                targetUriString = failure.permissionTargetUri!!,
                originalFileName = "LIFE LETTERS.m4a",
                originalTitle = "LIFE LETTERS",
                isSafTrack = false,
            )
            assertTrue("Expected restoreBackupToUri to succeed after permission granted", restored)
            assertArrayEquals(originalBytes, backingFile.readBytes())
            assertFalse("Backup file should be deleted after verified restore", File(failure.backupFilePath!!).exists())
            assertTrue(backupDir.listFiles().isNullOrEmpty())
        }

    @Test
    fun `TITLE-only update returning 0 rows when MediaStore TITLE already matches succeeds cleanly`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 1000132441L
            val originalBytes = "LIFE_ORIGINAL_BYTES".toByteArray()
            val updatedBytes = "LIFE_UPDATED_TAG_BYTES".toByteArray()
            val backingFile = createTempAudioFile("LIFE.m4a", originalBytes)
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(arrayOf<Any>(trackId, "LIFE.m4a", backingFile.length(), 100L, "Music/", "LIFE"))
                    }
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    // Simulate MediaProvider returning 0 rows when TITLE is unchanged.
                    return 0
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val pfdMode = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE else ParcelFileDescriptor.MODE_READ_ONLY
                    return ParcelFileDescriptor.open(backingFile, pfdMode)
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mp4"
            }
            registerMediaStoreProvider(app, provider)

            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(verifiedTitle = newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "LIFE",
                    fileName = "LIFE.m4a",
                    mimeType = "audio/mp4",
                    sizeBytes = originalBytes.size.toLong(),
                ).copy(folderPath = "Music/"),
                requestedTitle = "LIFE",
            )
            assertTrue("Expected Success even when TITLE-only update returns 0 rows, got $result", result is AudioFileUpdateResult.Success)
            assertArrayEquals(updatedBytes, backingFile.readBytes())
        }

    @Test
    fun `repository remaps stale oldTrackId and old URI to renamed trackId and notifies player even when not queued`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val oldId = 1000132443L
            val newId = 1000132444L
            val originalBytes = "LONG_FILE_ORIGINAL_BYTES".toByteArray()
            val backingFile = createTempAudioFile("long_name.m4a", originalBytes)
            val provider = VanishingRenameMediaStoreProvider(
                oldId = oldId,
                newId = newId,
                backingFile = backingFile,
                initialName = "Very Long Old File Name.m4a",
                relativePath = "Music/",
                mode = VanishingRenameMediaStoreProvider.Mode.MOVE_TO_NEW_ID_ON_RENAME,
            )
            registerMediaStoreProvider(app, provider)
            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = oldId,
                        title = "Very Long Old File Name",
                        artist = "A",
                        album = "B",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 120_000L,
                        size = originalBytes.size.toLong(),
                        mimeType = "audio/mp4",
                        dateAdded = 10L,
                        dateModified = 20L,
                        uri = "content://media/external/audio/media/$oldId",
                        albumArtUri = null,
                        fileName = "Very Long Old File Name.m4a",
                    ),
                ),
            )
            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("TAGGED_LIFE_LETTERS".toByteArray())
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )
            val staleTrack = sampleMediaTrack(
                id = oldId,
                title = "Very Long Old File Name",
                fileName = "Very Long Old File Name.m4a",
                mimeType = "audio/mp4",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(folderPath = "Music/")

            val controller = FakeRecordingPlayerController(initial = PlayerUiState(currentTrack = null, queue = emptyList()))
            val vm = PlayerViewModel(
                appContext = app,
                playerController = controller,
                equalizerManager = object : EqualizerManager {
                    override val state: StateFlow<EqualizerUiState> = MutableStateFlow(EqualizerUiState())
                    override fun attachAudioSession(audioSessionId: Int) {}
                    override fun setEnabled(enabled: Boolean) {}
                    override fun selectPreset(preset: com.vplayer.core.player.model.EqualizerPreset) {}
                    override fun setBandLevel(bandIndex: Short, levelMb: Short) {}
                    override fun setBassBoostStrength(strength: Int) {}
                    override fun release() {}
                },
                sleepTimerManager = DefaultSleepTimerManager(),
                mediaLibraryRepository = repo,
                lyricsPreferencesStore = LyricsPreferencesStore(app, Dispatchers.Unconfined),
            )

            vm.applyTrackTitleToFile(track = staleTrack, newTitle = "LIFE LETTERS", fontKey = null, renameFile = true)
            withTimeout(5_000L) {
                while (controller.lastReload == null) delay(20L)
            }

            assertEquals(newId, repo.resolveCurrentTrackId(oldId))
            val resolvedTrack = repo.resolveLatestTrack(staleTrack)
            assertEquals(newId, resolvedTrack.id)
            assertEquals("content://media/external_primary/audio/media/$newId", resolvedTrack.contentUri)
            val resolvedQueue = repo.resolveLatestQueue(listOf(staleTrack))
            assertEquals(newId, resolvedQueue.single().id)
            assertEquals("content://media/external_primary/audio/media/$newId", resolvedQueue.single().contentUri)
            assertEquals(oldId, controller.lastReload?.trackId)
            assertEquals(newId, controller.lastReload?.newTrackId)
            assertEquals("content://media/external_primary/audio/media/$newId", controller.lastReload?.contentUri)
        }

    @Test
    fun `concurrent refreshAudioLibrary and post-edit sync never leave duplicate old and new Room rows`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app).grantPermissions(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            )
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val oldId = 1000132501L
            val newId = 1000132502L
            val originalBytes = "ORIG_RACE_BYTES".toByteArray()
            val backingFile = createTempAudioFile("Old Song Name.m4a", originalBytes)
            val provider = VanishingRenameMediaStoreProvider(
                oldId = oldId,
                newId = newId,
                backingFile = backingFile,
                initialName = "Old Song Name.m4a",
                relativePath = "Music/",
                mode = VanishingRenameMediaStoreProvider.Mode.MOVE_TO_NEW_ID_ON_RENAME,
            )
            registerMediaStoreProvider(app, provider)
            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = oldId,
                        title = "Old Song Name",
                        artist = "A",
                        album = "B",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 120_000L,
                        size = originalBytes.size.toLong(),
                        mimeType = "audio/mp4",
                        dateAdded = 10L,
                        dateModified = 20L,
                        uri = "content://media/external/audio/media/$oldId",
                        albumArtUri = null,
                        fileName = "Old Song Name.m4a",
                        playCount = 5,
                        isFavorite = true,
                    ),
                ),
            )
            val playlistId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "My List"))
            db.playlistDao().addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = oldId, position = 0))

            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("TAGGED_RACE_BYTES".toByteArray())
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.IO)
            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.IO),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.IO),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.IO,
                audioFileTitleUpdater = updater,
            )

            coroutineScope {
                val editDeferred = async {
                    repo.applyTrackTitleToFile(
                        track = sampleMediaTrack(
                            id = oldId,
                            title = "Old Song Name",
                            fileName = "Old Song Name.m4a",
                            mimeType = "audio/mp4",
                            sizeBytes = originalBytes.size.toLong(),
                        ).copy(folderPath = "Music/"),
                        newTitle = "New Song Name",
                        fontKey = null,
                        renameFile = true,
                    )
                }
                val syncDeferred = async {
                    repo.refreshAudioLibrary(includeShortAudio = true, pendingTrashIds = emptySet())
                }
                val editRes = editDeferred.await()
                assertTrue(editRes is AudioFileUpdateResult.Success)
                syncDeferred.await()
            }

            // Even if a subsequent MediaStore sync runs immediately while oldId was transiently lingering,
            // Room must retain strictly the migrated newId row without duplicating oldId.
            repo.refreshAudioLibrary(includeShortAudio = true, pendingTrashIds = emptySet())

            val allAudio = db.trackDao().getTracksByType(MediaType.AUDIO.name)
            assertEquals("Expected strictly 1 audio track row in Room", 1, allAudio.size)
            assertNull(db.trackDao().getTrackById(oldId))
            val kept = db.trackDao().getTrackById(newId)
            assertNotNull(kept)
            assertEquals("New Song Name", kept!!.title)
            assertEquals(5, kept.playCount)
            assertTrue(kept.isFavorite)
            assertEquals(listOf(newId), db.playlistDao().observeTracksInPlaylist(playlistId).first().map { it.id })
        }

    @Test
    fun `RecoverableSecurityException post-rename retry merges oldId into newId and leaves no duplicates`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app).grantPermissions(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            )
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db
            val oldId = 1000132601L
            val newId = 1000132602L
            val originalBytes = "ORIG_RECOVERABLE_RETRY".toByteArray()
            val backingFile = createTempAudioFile("Before Retry.m4a", originalBytes)
            val pi = PendingIntent.getActivity(app, 0, Intent("android.intent.action.VIEW"), PendingIntent.FLAG_IMMUTABLE)
            var requireRecoveryOnce = true
            val provider = object : ContentProvider() {
                private var renamed = false
                private var currentName = "Before Retry.m4a"
                override fun onCreate(): Boolean = true
                override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ARTIST,
                        MediaStore.Audio.Media.ALBUM,
                        MediaStore.Audio.Media.DURATION,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.MIME_TYPE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.IS_MUSIC,
                    )
                    val c = MatrixCursor(cols)
                    val parsedId = uri.lastPathSegment?.toLongOrNull()
                    if (parsedId != null) {
                        if ((parsedId == oldId && !renamed) || (parsedId == newId && renamed)) {
                            c.addRow(arrayOf<Any>(parsedId, currentName, currentName.substringBeforeLast('.'), "A", "B", 120_000L, backingFile.length(), "audio/mp4", 10L, 200L, "Music/", 1))
                        }
                        return c
                    }
                    val activeId = if (renamed) newId else oldId
                    c.addRow(arrayOf<Any>(activeId, currentName, currentName.substringBeforeLast('.'), "A", "B", 120_000L, backingFile.length(), "audio/mp4", 10L, 200L, "Music/", 1))
                    return c
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
                    if (id == oldId && values?.containsKey(MediaStore.Audio.Media.DISPLAY_NAME) == true) {
                        currentName = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME).orEmpty()
                        renamed = true
                        return 1
                    }
                    if (id == newId && renamed) return 1
                    return 0
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val id = uri.lastPathSegment?.toLongOrNull()
                    if (id == newId && renamed && requireRecoveryOnce && !mode.contains("w")) {
                        // First post-rename write/verify hits RecoverableSecurityException before user grants consent.
                    }
                    if (id == newId && renamed && requireRecoveryOnce && mode.contains("w")) {
                        requireRecoveryOnce = false
                        throw RecoverableSecurityException(
                            SecurityException("Needs consent for newId"),
                            "Allow edit",
                            RemoteAction(Icon.createWithResource(app, android.R.drawable.ic_menu_edit), "Allow", "Allow", pi),
                        )
                    }
                    if ((id == oldId && !renamed) || (id == newId && renamed)) {
                        val pfdMode = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE else ParcelFileDescriptor.MODE_READ_ONLY
                        return ParcelFileDescriptor.open(backingFile, pfdMode)
                    }
                    throw java.io.FileNotFoundException("Not found $uri")
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mp4"
            }
            registerMediaStoreProvider(app, provider)

            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = oldId,
                        title = "Before Retry",
                        artist = "A",
                        album = "B",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 120_000L,
                        size = originalBytes.size.toLong(),
                        mimeType = "audio/mp4",
                        dateAdded = 10L,
                        dateModified = 20L,
                        uri = "content://media/external/audio/media/$oldId",
                        albumArtUri = null,
                        fileName = "Before Retry.m4a",
                        playCount = 9,
                        isFavorite = true,
                        lastPlayedPosition = 33_000L,
                    ),
                ),
            )
            val playlistId = db.playlistDao().insertPlaylist(PlaylistEntity(name = "Retry List"))
            db.playlistDao().addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = oldId, position = 0))

            // Simulate state after Attempt 1 renamed MediaStore oldId -> newId and ON_RESUME sync
            // already inserted newId alongside oldId before RecoverableSecurityException retry runs:
            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = newId,
                        title = "After Retry",
                        artist = "A",
                        album = "B",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 120_000L,
                        size = originalBytes.size.toLong(),
                        mimeType = "audio/mp4",
                        dateAdded = 10L,
                        dateModified = 200L,
                        uri = "content://media/external/audio/media/$newId",
                        albumArtUri = null,
                        fileName = "After Retry.m4a",
                    ),
                ),
            )

            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes("TAGGED_AFTER_RETRY".toByteArray())
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )

            val initialOldTrack = sampleMediaTrack(
                id = oldId,
                title = "Before Retry",
                fileName = "Before Retry.m4a",
                mimeType = "audio/mp4",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(folderPath = "Music/")
            val controller = FakeRecordingPlayerController(
                initial = PlayerUiState(currentTrack = null, queue = listOf(initialOldTrack)),
            )
            val vm = PlayerViewModel(
                appContext = app,
                playerController = controller,
                equalizerManager = object : EqualizerManager {
                    override val state: StateFlow<EqualizerUiState> = MutableStateFlow(EqualizerUiState())
                    override fun attachAudioSession(audioSessionId: Int) {}
                    override fun setEnabled(enabled: Boolean) {}
                    override fun selectPreset(preset: com.vplayer.core.player.model.EqualizerPreset) {}
                    override fun setBandLevel(bandIndex: Short, levelMb: Short) {}
                    override fun setBassBoostStrength(strength: Int) {}
                    override fun release() {}
                },
                sleepTimerManager = DefaultSleepTimerManager(),
                mediaLibraryRepository = repo,
                lyricsPreferencesStore = LyricsPreferencesStore(app, Dispatchers.Unconfined),
            )

            val action = PlayerViewModel.PendingRecoverableEditAction(
                intentSender = pi.intentSender,
                track = initialOldTrack,
                newTitle = "After Retry",
                fontKey = null,
                permissionTargetUri = "content://media/external/audio/media/$newId",
                backupFilePath = null,
            )
            // Provider transitions directly to renamed=true to reflect post-Step-6 state on device
            provider.update(Uri.parse("content://media/external/audio/media/$oldId"), ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, "After Retry.m4a")
            }, null, null)
            requireRecoveryOnce = false

            vm.onRecoverableEditPermissionResult(granted = true, action = action)
            withTimeout(5_000L) {
                while (vm.fileEditMessageResId.value == null) delay(20L)
            }
            assertEquals(DsR.string.edit_info_file_updated, vm.fileEditMessageResId.value)
            assertEquals(newId, controller.lastReload?.newTrackId)

            val allAudio = db.trackDao().getTracksByType(MediaType.AUDIO.name)
            assertEquals("Expected strictly 1 audio track row in Room after retry", 1, allAudio.size)
            assertNull("Expected oldId donor row to be removed from Room", db.trackDao().getTrackById(oldId))
            val kept = db.trackDao().getTrackById(newId)
            assertNotNull(kept)
            assertEquals("After Retry", kept!!.title)
            assertEquals(9, kept.playCount)
            assertTrue(kept.isFavorite)
            assertEquals(33_000L, kept.lastPlayedPosition)
            assertEquals(listOf(newId), db.playlistDao().observeTracksInPlaylist(playlistId).first().map { it.id })
            assertEquals(newId, repo.resolveCurrentTrackId(oldId))
        }

    @Test
    fun `resolvePostRenameMediaStoreUri prefers newId over stale oldUri with unconfirmed displayName`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val oldId = 1000132701L
            val newId = 1000132702L
            val originalBytes = "ORIG_SNAP_RACE".toByteArray()
            val backingFile = createTempAudioFile("Stale Snap.m4a", originalBytes)
            val taggedBytes = "TAGGED_SNAP_RACE".toByteArray()
            val provider = object : ContentProvider() {
                private var renamed = false
                private var currentName = "Stale Snap.m4a"
                override fun onCreate(): Boolean = true
                override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                    )
                    val c = MatrixCursor(cols)
                    val parsedId = uri.lastPathSegment?.toLongOrNull()
                    if (parsedId == oldId && renamed) {
                        // Return empty metadata row while oldUri is still briefly readable during MediaProvider rename
                        return c
                    }
                    if (parsedId == oldId && !renamed) {
                        c.addRow(arrayOf<Any>(oldId, currentName, backingFile.length(), 100L, "Music/"))
                        return c
                    }
                    if (parsedId == newId && renamed) {
                        c.addRow(arrayOf<Any>(newId, currentName, backingFile.length(), 200L, "Music/"))
                        return c
                    }
                    if (parsedId == null && renamed) {
                        c.addRow(arrayOf<Any>(newId, currentName, backingFile.length(), 200L, "Music/"))
                    }
                    return c
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
                    if (id == oldId && values?.containsKey(MediaStore.Audio.Media.DISPLAY_NAME) == true) {
                        currentName = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME).orEmpty()
                        renamed = true
                        return 1
                    }
                    return if (id == newId && renamed) 1 else 0
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val pfdMode = if (mode.contains("w")) ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE else ParcelFileDescriptor.MODE_READ_ONLY
                    return ParcelFileDescriptor.open(backingFile, pfdMode)
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mp4"
            }
            registerMediaStoreProvider(app, provider)

            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(taggedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined)
            val track = sampleMediaTrack(
                id = oldId,
                title = "Stale Snap",
                fileName = "Stale Snap.m4a",
                mimeType = "audio/mp4",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(folderPath = "Music/")

            val res = updater.updateTitleAndFileName(track, "Confirmed Target", renameFile = true)
            assertTrue(res is AudioFileUpdateResult.Success)
            res as AudioFileUpdateResult.Success
            assertEquals(newId, res.newTrackId)
            assertEquals("content://media/external_primary/audio/media/$newId", res.newContentUri)
        }

    @Test
    fun `default tags-only edit keeps DISPLAY_NAME MediaStore ID DATE_ADDED lets DATE_MODIFIED update scans file and logs before and after`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            com.vplayer.core.data.logging.AppErrorLog.init(app)
            com.vplayer.core.data.logging.AppErrorLog.clear()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val trackId = 10002555L
            val originalDateAddedSec = 1_650_000_000L
            val originalDateModifiedSec = 1_680_000_123L
            val originalLastModifiedMs = originalDateModifiedSec * 1_000L
            val originalBytes = "TAGS_ONLY_ORIG_BYTES".toByteArray()
            val taggedBytes = "TAGS_ONLY_WRITTEN_BYTES_WITH_COVER".toByteArray()
            val backingFile = createTempAudioFile("original_track.mp3", originalBytes)
            assertTrue(backingFile.setLastModified(originalLastModifiedMs))

            var sentDisplayName: String? = null
            var sentTitle: String? = null
            var sentPending: Int? = null
            var currentTitle = "Original Track"
            var currentDateMod = originalDateModifiedSec
            val albumIdValue = 777L
            val generationModifiedValue = 42L
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        @Suppress("DEPRECATION")
                        MediaStore.Audio.Media.DATA,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ALBUM_ID,
                        MediaStore.MediaColumns.GENERATION_MODIFIED,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(
                            arrayOf<Any?>(
                                trackId,
                                "original_track.mp3",
                                backingFile.length(),
                                originalDateAddedSec,
                                currentDateMod,
                                "Music/",
                                backingFile.absolutePath,
                                currentTitle,
                                albumIdValue,
                                generationModifiedValue,
                            ),
                        )
                    }
                }

                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    if (values?.containsKey(MediaStore.Audio.Media.DISPLAY_NAME) == true) {
                        sentDisplayName = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)
                    }
                    if (values?.containsKey(MediaStore.Audio.Media.IS_PENDING) == true) {
                        sentPending = values.getAsInteger(MediaStore.Audio.Media.IS_PENDING)
                    }
                    values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { sentTitle = it }
                    return 1
                }

                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val pfdMode = if (mode.contains("w")) {
                        currentDateMod = originalDateModifiedSec + 600L
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, pfdMode)
                }

                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mpeg"
            }
            registerMediaStoreProvider(app, provider)

            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = trackId,
                        title = "Original Track",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 210_000L,
                        size = originalBytes.size.toLong(),
                        mimeType = "audio/mpeg",
                        dateAdded = originalDateAddedSec,
                        dateModified = originalDateModifiedSec,
                        uri = "content://media/external/audio/media/$trackId",
                        albumArtUri = null,
                        fileName = "original_track.mp3",
                    ),
                ),
            )

            val tagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(taggedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            var scannedPath: String? = null
            var fileLastModifiedAtScanMs = 0L
            val updater = AudioFileTitleUpdater(app, app.contentResolver, tagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { path, _ ->
                    scannedPath = path
                    fileLastModifiedAtScanMs = File(path).lastModified()
                    currentTitle = "New Embedded Title"
                    Uri.parse("content://media/external_primary/audio/media/$trackId")
                }
            }
            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )

            val domainTrack = sampleMediaTrack(
                id = trackId,
                title = "Original Track",
                fileName = "original_track.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(dateAddedSec = originalDateAddedSec, dateModifiedSec = originalDateModifiedSec)

            val res = repo.applyTrackTitleToFile(
                track = domainTrack,
                newTitle = "New Embedded Title",
                fontKey = null,
            )

            assertTrue("Expected Success but got $res", res is AudioFileUpdateResult.Success)
            val ok = res as AudioFileUpdateResult.Success
            assertNull("DISPLAY_NAME must NOT be passed when renameFile=false", sentDisplayName)
            assertNull("IS_PENDING must NEVER be set when renameFile=false", sentPending)
            assertNull("Pre-write TITLE update must NOT be called when renameFile=false", sentTitle)
            assertEquals("original_track.mp3", ok.newFileName)
            assertEquals(trackId, ok.newTrackId)
            assertEquals("content://media/external_primary/audio/media/$trackId", ok.newContentUri)
            assertEquals(backingFile.absolutePath, scannedPath)
            assertTrue("lastModified must be updated to now before scanFile", fileLastModifiedAtScanMs > originalLastModifiedMs)
            assertEquals(originalDateModifiedSec + 600L, ok.newDateModifiedSec)

            val dbTrack = db.trackDao().getTrackById(trackId)!!
            assertEquals("original_track.mp3", dbTrack.fileName)
            assertEquals(originalDateAddedSec, dbTrack.dateAdded)
            assertEquals(ok.newDateModifiedSec, dbTrack.dateModified)
            assertEquals("New Embedded Title", dbTrack.title)
            assertTrue("lastModified must NOT be restored to old value on success", backingFile.lastModified() > originalLastModifiedMs)

            val logDeadlineMs = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < logDeadlineMs) {
                val snapshot = com.vplayer.core.data.logging.AppErrorLog.logText.value
                if (snapshot.contains("BEFORE edit") &&
                    snapshot.contains("Step 7 post-scan MediaStore row") &&
                    snapshot.contains("AFTER edit")
                ) break
                Thread.sleep(10L)
            }
            val logText = com.vplayer.core.data.logging.AppErrorLog.logText.value
            assertTrue("Expected BEFORE edit log with ID and dates, was:\n$logText", logText.contains("BEFORE edit"))
            assertTrue(logText.contains("mediaStoreId=$trackId"))
            assertTrue(logText.contains("dateAddedSec=$originalDateAddedSec"))
            assertTrue(logText.contains("beforeFileLastModifiedMs=$originalLastModifiedMs"))
            assertTrue("Expected post-scan MediaStore row log with TITLE, ALBUM_ID, DATE_MODIFIED, GENERATION_MODIFIED, was:\n$logText", logText.contains("TITLE='New Embedded Title'"))
            assertTrue(logText.contains("ALBUM_ID=$albumIdValue"))
            assertTrue(logText.contains("DATE_MODIFIED=${originalDateModifiedSec + 600L}"))
            assertTrue(logText.contains("GENERATION_MODIFIED=$generationModifiedValue"))
            assertTrue("Expected AFTER edit log with ID, dates, and scan status", logText.contains("AFTER edit"))
            assertTrue(logText.contains("oldMediaStoreId=$trackId newMediaStoreId=$trackId"))
            assertTrue(logText.contains("beforeDateAddedSec=$originalDateAddedSec afterDateAddedSec=$originalDateAddedSec"))
            assertTrue(logText.contains("afterDateModifiedSec=${ok.newDateModifiedSec}"))
            assertTrue(logText.contains("scanFile=scanned:"))
        }

    @Test
    fun `LibrarySync logs added=0 and prevents phantom rows when MediaStore has video ID collision or duplicate file`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            Shadows.shadowOf(app).grantPermissions(
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            )
            com.vplayer.core.data.logging.AppErrorLog.init(app)
            com.vplayer.core.data.logging.AppErrorLog.clear()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val videoCollisionId = 3001L
            val existingAudioId = 3002L
            val duplicateAudioId = 3003L

            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = videoCollisionId,
                        title = "Clip",
                        artist = "",
                        album = "",
                        folderName = "Movies",
                        folderPath = "Movies/",
                        duration = 60_000L,
                        size = 5_000_000L,
                        mimeType = "video/mp4",
                        dateAdded = 100L,
                        dateModified = 200L,
                        uri = "content://media/external/video/media/$videoCollisionId",
                        albumArtUri = null,
                        mediaType = MediaType.VIDEO.name,
                        fileName = "clip.mp4",
                    ),
                    TrackEntity(
                        id = existingAudioId,
                        title = "Song",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Pop",
                        folderPath = "Music/Pop/",
                        duration = 180_000L,
                        size = 2_000_000L,
                        mimeType = "audio/mpeg",
                        dateAdded = 500L,
                        dateModified = 600L,
                        uri = "content://media/external/audio/media/$existingAudioId",
                        albumArtUri = null,
                        mediaType = MediaType.AUDIO.name,
                        fileName = "Song.mp3",
                    ),
                ),
            )

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    queryArgs: android.os.Bundle?,
                    cancellationSignal: android.os.CancellationSignal?,
                ): Cursor? {
                    val matchTrashed = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED, -1) ?: -1
                    if (matchTrashed == MediaStore.MATCH_ONLY) {
                        return MatrixCursor(arrayOf(MediaStore.Audio.Media._ID))
                    }
                    return query(uri, projection, null, null, null)
                }

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ARTIST,
                        MediaStore.Audio.Media.ALBUM,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.DURATION,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.MIME_TYPE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.IS_MUSIC,
                    )
                    return MatrixCursor(cols).apply {
                        // 1) Duplicate audio row appearing BEFORE existingAudioId in cursor order (DATE_ADDED DESC)
                        addRow(arrayOf<Any>(duplicateAudioId, "Song", "Artist", "Album", "Song.mp3", 180_000L, 2_000_000L, "audio/mpeg", 500L, 600L, "Music/Pop/", 1))
                        // 2) Row whose ID collides with an existing VIDEO primary key
                        addRow(arrayOf<Any>(videoCollisionId, "Clip", "", "", "clip.m4a", 60_000L, 5_000_000L, "audio/mp4", 100L, 200L, "Movies/", 1))
                        // 3) Existing unchanged audio row
                        addRow(arrayOf<Any>(existingAudioId, "Song", "Artist", "Album", "Song.mp3", 180_000L, 2_000_000L, "audio/mpeg", 500L, 600L, "Music/Pop/", 1))
                    }
                }

                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
            )

            repo.refreshAudioLibrary(includeShortAudio = true, pendingTrashIds = emptySet())
            repo.refreshAudioLibrary(includeShortAudio = true, pendingTrashIds = emptySet())

            assertEquals(1, db.trackDao().getTracksByType(MediaType.AUDIO.name).size)
            assertNotNull(db.trackDao().getTrackById(videoCollisionId))

            val syncDeadlineMs = System.currentTimeMillis() + 5_000L
            var syncLines: List<String> = emptyList()
            while (System.currentTimeMillis() < syncDeadlineMs) {
                syncLines = com.vplayer.core.data.logging.AppErrorLog.logText.value
                    .lineSequence()
                    .filter { it.contains("[LibrarySync]") }
                    .toList()
                if (syncLines.size >= 2) break
                Thread.sleep(10L)
            }
            assertEquals(2, syncLines.size)
            assertTrue("Expected added=0 on every sync, logs=$syncLines", syncLines.all { it.contains("added=0") })
        }

    @Test
    fun `rename-only with byte-identical file skips write descriptor preserves DATE_ADDED and lets DATE_MODIFIED update`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 7701L
            val originalBytes = "UNCHANGED_AUDIO_CONTENT".toByteArray()
            val backingFile = createTempAudioFile("old_song.mp3", originalBytes)
            var writeFdOpened = false
            val updateSnapshots = mutableListOf<ContentValues>()
            var currentName = "old_song.mp3"

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    if (uri.lastPathSegment == trackId.toString()) {
                        return MatrixCursor(
                            arrayOf(
                                MediaStore.Audio.Media.DISPLAY_NAME,
                                MediaStore.Audio.Media.SIZE,
                                MediaStore.Audio.Media.DATE_ADDED,
                                MediaStore.Audio.Media.DATE_MODIFIED,
                                MediaStore.Audio.Media.RELATIVE_PATH,
                            ),
                        ).apply {
                            addRow(arrayOf<Any>(currentName, backingFile.length(), 1_600_000_000L, 1_600_000_500L, "Music/"))
                        }
                    }
                    return MatrixCursor(arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME))
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (mode.contains("w")) writeFdOpened = true
                    return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    if (values != null) {
                        updateSnapshots += ContentValues(values)
                        values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)?.let { currentName = it }
                    }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mpeg"
            }
            registerMediaStoreProvider(app, provider)

            val noOpTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                    TagEditResult.Success(newTitle)
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, noOpTagEditor, Dispatchers.Unconfined)
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "New Title",
                    originalTitle = "New Title",
                    fileName = "old_song.mp3",
                    sizeBytes = originalBytes.size.toLong(),
                ),
                requestedTitle = "New Title",
                renameFile = true,
            )

            assertTrue("Expected Success but got $result", result is AudioFileUpdateResult.Success)
            val success = result as AudioFileUpdateResult.Success
            assertEquals("New Title.mp3", success.newFileName)
            assertEquals(trackId, success.newTrackId)
            assertFalse("Must NOT open write FD when audio bytes are identical", writeFdOpened)
            assertTrue("Expected at least 1 update snapshot", updateSnapshots.isNotEmpty())
            val renameUpdate = updateSnapshots.first()
            assertEquals(setOf(MediaStore.Audio.Media.DISPLAY_NAME), renameUpdate.keySet())
            assertEquals("New Title.mp3", renameUpdate.getAsString(MediaStore.Audio.Media.DISPLAY_NAME))
            assertTrue("Must NEVER set IS_PENDING during rename", updateSnapshots.none { it.containsKey(MediaStore.Audio.Media.IS_PENDING) })
            val committedMeta = updateSnapshots.last()
            assertEquals("New Title", committedMeta.getAsString(MediaStore.Audio.Media.TITLE))
            assertEquals(1_600_000_000L, committedMeta.getAsLong(MediaStore.Audio.Media.DATE_ADDED))
            assertNull("Forward metadata update must NOT force DATE_MODIFIED", committedMeta.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED))
        }

    @Test
    fun `tag edit with rename updates DISPLAY_NAME only without IS_PENDING preserves dates and keeps pending 0`() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 7702L
            val originalBytes = "OLD_AUDIO".toByteArray()
            val updatedBytes = "NEW_TAGGED_AUDIO_BYTES".toByteArray()
            val backingFile = createTempAudioFile("before.mp3", originalBytes)
            val events = mutableListOf<String>()
            var currentName = "before.mp3"
            var isPending = 0

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    if (uri.lastPathSegment == trackId.toString()) {
                        return MatrixCursor(
                            arrayOf(
                                MediaStore.Audio.Media.DISPLAY_NAME,
                                MediaStore.Audio.Media.SIZE,
                                MediaStore.Audio.Media.DATE_ADDED,
                                MediaStore.Audio.Media.DATE_MODIFIED,
                                MediaStore.Audio.Media.RELATIVE_PATH,
                                MediaStore.Audio.Media.IS_PENDING,
                            ),
                        ).apply {
                            addRow(arrayOf<Any>(currentName, backingFile.length(), 1_650_000_000L, 1_650_000_999L, "Music/", isPending))
                        }
                    }
                    return MatrixCursor(arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME))
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (mode.contains("w")) {
                        events += "write(pending=$isPending)"
                        return ParcelFileDescriptor.open(
                            backingFile,
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
                        )
                    }
                    return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    if (values == null) return 0
                    val pendingVal = values.getAsInteger(MediaStore.Audio.Media.IS_PENDING)
                    val nameVal = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)
                    val titleVal = values.getAsString(MediaStore.Audio.Media.TITLE)
                    val addedVal = values.getAsLong(MediaStore.Audio.Media.DATE_ADDED)
                    val modVal = values.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)
                    if (pendingVal != null) isPending = pendingVal
                    if (nameVal != null) currentName = nameVal
                    events += "update(pending=$pendingVal,title=$titleVal,name=$nameVal,added=$addedVal,mod=$modVal)"
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun getType(uri: Uri): String = "audio/mpeg"
            }
            registerMediaStoreProvider(app, provider)

            val modifyingTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, modifyingTagEditor, Dispatchers.Unconfined)
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "before",
                    originalTitle = "before",
                    fileName = "before.mp3",
                    sizeBytes = originalBytes.size.toLong(),
                ),
                requestedTitle = "after",
                renameFile = true,
            )

            assertTrue("Expected Success but got $result", result is AudioFileUpdateResult.Success)
            assertEquals(0, isPending)
            assertEquals(
                listOf(
                    "update(pending=null,title=null,name=after.mp3,added=null,mod=null)",
                    "update(pending=null,title=after,name=null,added=1650000000,mod=null)",
                    "write(pending=0)",
                ),
                events,
            )
            assertArrayEquals(updatedBytes, backingFile.readBytes())
        }

    @Test
    fun `post-rename retries same URI by ID with MATCH_PENDING logs isUriReadable exception and logs DISPLAY_NAME and DATA`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            com.vplayer.core.data.logging.AppErrorLog.init(app)
            com.vplayer.core.data.logging.AppErrorLog.clear()

            val trackId = 1000440077L
            val originalBytes = "ORIG_POST_RENAME_AUDIO".toByteArray()
            val updatedBytes = "UPDATED_POST_RENAME_AUDIO".toByteArray()
            val backingFile = File(app.cacheDir, "before_retry_id.mp3").apply {
                writeBytes(originalBytes)
                tempFiles.add(this)
            }
            var currentDisplayName = "before_retry_id.mp3"
            var currentTitle = "before_retry_id"
            var currentDataPath = backingFile.absolutePath
            var isPending = 0
            var failedPostRenameReadOnce = false
            var sawPostRenamePendingQuery = false

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor = query(uri, projection, null, null)

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    queryArgs: Bundle?,
                    cancellationSignal: CancellationSignal?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    val includesPending = queryArgs?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING, 0) == MediaStore.MATCH_INCLUDE
                    if (currentDisplayName == "after_retry_id.mp3" && includesPending) {
                        sawPostRenamePendingQuery = true
                    }
                    // Hide pending row when caller does not request MATCH_INCLUDE.
                    if (isPending == 1 && !includesPending) {
                        return MatrixCursor(cols)
                    }
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> currentDisplayName
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> 1_650_000_000L
                                MediaStore.Audio.Media.DATE_MODIFIED -> 1_650_000_999L
                                MediaStore.Audio.Media.DATA -> currentDataPath
                                else -> null
                            }
                        })
                    }
                }

                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (!mode.contains("w")) {
                        // Fail the first post-rename readability check with a real exception
                        if (currentDisplayName == "after_retry_id.mp3" && !failedPostRenameReadOnce) {
                            failedPostRenameReadOnce = true
                            throw java.io.FileNotFoundException("Transient MediaProvider reopen error")
                        }
                        return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                    val flags = if (mode.contains("t")) {
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_WRITE
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }

                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    if (values == null) return 0
                    values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)?.let {
                        currentDisplayName = it
                        currentDataPath = File(backingFile.parentFile, it).absolutePath
                    }
                    values.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    values.getAsInteger(MediaStore.Audio.Media.IS_PENDING)?.let { isPending = it }
                    return 1
                }

                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }

            val info = ProviderInfo().apply {
                authority = MediaStore.AUTHORITY
                exported = true
            }
            provider.attachInfo(app, info)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ -> null }
            }
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "before_retry_id",
                    originalTitle = "before_retry_id",
                    fileName = "before_retry_id.mp3",
                    sizeBytes = originalBytes.size.toLong(),
                ),
                requestedTitle = "after_retry_id",
                renameFile = true,
            )

            assertTrue("Expected Success after post-rename retry, got $result", result is AudioFileUpdateResult.Success)
            assertTrue("Expected post-rename query to include MATCH_PENDING", sawPostRenamePendingQuery)
            var logText = ""
            for (i in 0 until 40) {
                logText = com.vplayer.core.data.logging.AppErrorLog.logText.value
                if (logText.contains("Transient MediaProvider reopen error") &&
                    logText.contains("displayName='after_retry_id.mp3'")
                ) {
                    break
                }
                kotlinx.coroutines.delay(25L)
            }
            assertTrue("Expected actual isUriReadable exception in log, got:\n$logText", logText.contains("Transient MediaProvider reopen error"))
            assertTrue("Expected DISPLAY_NAME='after_retry_id.mp3' in post-rename log, got:\n$logText", logText.contains("displayName='after_retry_id.mp3'"))
            assertTrue("Expected DATA path in post-rename log, got:\n$logText", logText.contains("after_retry_id.mp3"))
        }

    @Test
    fun `post-rename rollback logs DISPLAY_NAME and DATA after reverting metadata`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            com.vplayer.core.data.logging.AppErrorLog.init(app)
            com.vplayer.core.data.logging.AppErrorLog.clear()

            val trackId = 1000440088L
            val originalBytes = "ORIG_ROLLBACK_LOG_AUDIO".toByteArray()
            val updatedBytes = "UPDATED_ROLLBACK_LOG_AUDIO".toByteArray()
            val backingFile = File(app.cacheDir, "rollback_orig.mp3").apply {
                writeBytes(originalBytes)
                tempFiles.add(this)
            }
            var currentDisplayName = "rollback_orig.mp3"
            var currentTitle = "rollback_orig"
            var currentDataPath = backingFile.absolutePath
            var isPending = 0
            var renameAttempted = false

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor = query(uri, projection, null, null)

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    queryArgs: Bundle?,
                    cancellationSignal: CancellationSignal?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> currentDisplayName
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> 1_650_000_000L
                                MediaStore.Audio.Media.DATE_MODIFIED -> 1_650_000_999L
                                MediaStore.Audio.Media.DATA -> currentDataPath
                                else -> null
                            }
                        })
                    }
                }

                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (renameAttempted) {
                        throw java.io.FileNotFoundException("Unreadable after rename")
                    }
                    val flags = if (mode.contains("w")) {
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }

                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    if (values == null) return 0
                    values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)?.let {
                        currentDisplayName = it
                        currentDataPath = File(backingFile.parentFile, it).absolutePath
                        if (it == "rollback_new.mp3") renameAttempted = true
                    }
                    values.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    values.getAsInteger(MediaStore.Audio.Media.IS_PENDING)?.let { isPending = it }
                    return 1
                }

                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }

            val info = ProviderInfo().apply {
                authority = MediaStore.AUTHORITY
                exported = true
            }
            provider.attachInfo(app, info)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ -> null }
            }
            val result = updater.updateTitleAndFileName(
                track = sampleMediaTrack(
                    id = trackId,
                    title = "rollback_orig",
                    originalTitle = "rollback_orig",
                    fileName = "rollback_orig.mp3",
                    sizeBytes = originalBytes.size.toLong(),
                ),
                requestedTitle = "rollback_new",
                renameFile = true,
            )

            assertTrue("Expected Failure after unreadable post-rename, got $result", result is AudioFileUpdateResult.Failure)
            var logText = ""
            for (i in 0 until 40) {
                logText = com.vplayer.core.data.logging.AppErrorLog.logText.value
                if (logText.contains("AFTER rollback row state") &&
                    logText.contains("displayName='rollback_orig.mp3'") &&
                    logText.contains("Unreadable after rename")
                ) {
                    break
                }
                kotlinx.coroutines.delay(25L)
            }
            assertTrue("Expected 'AFTER rollback row state' log, got:\n$logText", logText.contains("AFTER rollback row state"))
            assertTrue("Expected rollback DISPLAY_NAME in log, got:\n$logText", logText.contains("displayName='rollback_orig.mp3'"))
            assertTrue("Expected rollback DATA in log, got:\n$logText", logText.contains("rollback_orig.mp3"))
            assertTrue("Expected actual exception 'Unreadable after rename' in log, got:\n$logText", logText.contains("Unreadable after rename"))
        }

    @Test
    fun `tags-only edit normalizes generic external URI to external_primary for every MediaStore call`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 1000441122L
            val originalBytes = "ORIG_TELEGRAM_AUDIO".toByteArray()
            val updatedBytes = "UPDATED_TELEGRAM_AUDIO".toByteArray()
            val backingFile = File(app.cacheDir, "telegram_canonical.mp3").apply {
                writeBytes(originalBytes)
                tempFiles.add(this)
            }
            val originalDateAddedSec = 1_620_000_000L
            val originalDateModifiedSec = 1_620_000_500L
            var currentTitle = "Telegram Old"
            var currentDateMod = originalDateModifiedSec
            val seenUris = mutableListOf<String>()

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    seenUris += uri.toString()
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "telegram_canonical.mp3"
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> originalDateAddedSec
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    seenUris += uri.toString()
                    val flags = when {
                        mode.contains("w") && mode.contains("t") ->
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                        mode.contains("w") -> ParcelFileDescriptor.MODE_READ_WRITE
                        else -> ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    seenUris += uri.toString()
                    values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    values?.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)?.let { currentDateMod = it }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ ->
                    currentTitle = "Telegram New"
                    currentDateMod = originalDateModifiedSec + 600L
                    Uri.parse("content://media/external_primary/audio/media/$trackId")
                }
            }
            val track = sampleMediaTrack(
                id = trackId,
                title = "Telegram Old",
                fileName = "telegram_canonical.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                contentUri = "content://media/external/audio/media/$trackId",
                dateAddedSec = originalDateAddedSec,
                dateModifiedSec = originalDateModifiedSec,
            )

            val res = updater.updateTitleAndFileName(track = track, requestedTitle = "Telegram New", renameFile = false)
            assertTrue("Expected Success but got $res", res is AudioFileUpdateResult.Success)
            val ok = res as AudioFileUpdateResult.Success
            assertEquals("content://media/external_primary/audio/media/$trackId", ok.newContentUri)
            assertTrue("DATE_MODIFIED must update naturally after byte write", ok.newDateModifiedSec > originalDateModifiedSec)
            assertTrue("Expected at least one MediaStore call", seenUris.isNotEmpty())
            assertTrue(
                "All URIs must use canonical external_primary, got: $seenUris",
                seenUris.all { it == "content://media/external_primary/audio/media/$trackId" },
            )
        }

    @Test
    fun `RecoverableSecurityException keeps pending canonical URI and ContentValues then retries cleanly and scans file without restoring DATE_MODIFIED`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 1000442233L
            val canonicalUri = "content://media/external_primary/audio/media/$trackId"
            val originalBytes = "ORIG_PENDING_AUDIO".toByteArray()
            val updatedBytes = "UPDATED_PENDING_AUDIO".toByteArray()
            val originalLastModifiedMs = 1_610_000_500_000L
            val backingFile = File(app.cacheDir, "pending_retry.mp3").apply {
                writeBytes(originalBytes)
                setLastModified(originalLastModifiedMs)
                tempFiles.add(this)
            }
            val originalDateAddedSec = 1_610_000_000L
            val originalDateModifiedSec = 1_610_000_500L
            var currentTitle = "Old Pending"
            var currentDateMod = originalDateModifiedSec
            var grantConsent = false
            var scanCalled = false
            val updateUris = mutableListOf<String>()
            val consentIntent = android.app.PendingIntent.getActivity(
                app,
                42,
                android.content.Intent("com.vplayer.TEST_CONSENT"),
                android.app.PendingIntent.FLAG_IMMUTABLE,
            )

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "pending_retry.mp3"
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> originalDateAddedSec
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (mode.contains("w") && !grantConsent) {
                        val action = android.app.RemoteAction(
                            android.graphics.drawable.Icon.createWithContentUri(uri),
                            "Allow",
                            "Allow write",
                            consentIntent,
                        )
                        throw android.app.RecoverableSecurityException(
                            SecurityException("No access to $uri"),
                            "Allow edit",
                            action,
                        )
                    }
                    val flags = when {
                        mode.contains("w") && mode.contains("t") ->
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                        mode.contains("w") -> ParcelFileDescriptor.MODE_READ_WRITE
                        else -> ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    if (mode.contains("w")) {
                        currentDateMod = originalDateModifiedSec + 99_999L
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    updateUris += uri.toString()
                    values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    currentDateMod = originalDateModifiedSec + 99_999L
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ ->
                    scanCalled = true
                    currentTitle = "New Pending"
                    currentDateMod = originalDateModifiedSec + 99_999L
                    Uri.parse(canonicalUri)
                }
            }
            val track = sampleMediaTrack(
                id = trackId,
                title = "Old Pending",
                fileName = "pending_retry.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                contentUri = "content://media/external/audio/media/$trackId",
                dateAddedSec = originalDateAddedSec,
                dateModifiedSec = originalDateModifiedSec,
            )

            val firstResult = updater.updateTitleAndFileName(track = track, requestedTitle = "New Pending", renameFile = false)
            assertTrue("Expected pending Failure, got $firstResult", firstResult is AudioFileUpdateResult.Failure)
            val failure = firstResult as AudioFileUpdateResult.Failure
            assertEquals(AudioFileEditFailureKind.PERMISSION_DENIED, failure.kind)
            assertTrue("Must mark pendingWriteBeforeCommit=true on pre-write SecurityException", failure.pendingWriteBeforeCommit)
            assertFalse("Must NOT fall back to MediaScannerConnection.scanFile on SecurityException", scanCalled)
            assertTrue("Must NOT call contentResolver.update when renameFile=false", updateUris.isEmpty())
            assertEquals(canonicalUri, failure.permissionTargetUri)
            assertNotNull("Must expose RecoverableSecurityException IntentSender", failure.recoverableIntentSender)
            val backupPath = failure.backupFilePath
            assertNotNull("Backup file must be retained while pending consent", backupPath)
            assertTrue(File(backupPath!!).exists())

            // Simulate user clicking "Allow" in system dialog and retrying in-place write.
            grantConsent = true
            val retryResult = updater.updateTitleAndFileName(
                track = track.copy(contentUri = failure.permissionTargetUri!!),
                requestedTitle = "New Pending",
                renameFile = false,
                writePermissionGranted = true,
            )
            assertTrue("Expected Success after retry, got $retryResult", retryResult is AudioFileUpdateResult.Success)
            val ok = retryResult as AudioFileUpdateResult.Success
            assertEquals(canonicalUri, ok.newContentUri)
            assertEquals("New Pending", currentTitle)
            assertEquals(originalDateModifiedSec + 99_999L, currentDateMod)
            assertEquals(originalDateModifiedSec + 99_999L, ok.newDateModifiedSec)
            assertTrue("lastModified must NOT be restored on success", backingFile.lastModified() > originalLastModifiedMs)
            assertTrue("Expected post-edit MediaScannerConnection.scanFile call", scanCalled)
            assertTrue("Must never set IS_PENDING or pre-update MediaStore on renameFile=false", updateUris.isEmpty())
        }

    @Test
    fun `provider rejecting DATE_ADDED keeps DATE_ADDED unchanged and lets DATE_MODIFIED update`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 1000443344L
            val originalBytes = "ORIG_DATE_MOD".toByteArray()
            val updatedBytes = "UPDATED_DATE_MOD".toByteArray()
            val originalLastModifiedMs = 1_600_000_500_000L
            val backingFile = File(app.cacheDir, "preserve_date_mod.mp3").apply {
                writeBytes(originalBytes)
                setLastModified(originalLastModifiedMs)
                tempFiles.add(this)
            }
            val originalDateAddedSec = 1_600_000_000L
            val originalDateModifiedSec = 1_600_000_500L
            var currentTitle = "Old Date"
            var currentDateMod = originalDateModifiedSec
            val recordedUpdates = mutableListOf<Pair<Long?, Long?>>()

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "preserve_date_mod.mp3"
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> originalDateAddedSec
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val flags = when {
                        mode.contains("w") && mode.contains("t") ->
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                        mode.contains("w") -> ParcelFileDescriptor.MODE_READ_WRITE
                        else -> ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    if (mode.contains("w")) {
                        currentDateMod = originalDateModifiedSec + 50_000L
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    val added = values?.getAsLong(MediaStore.Audio.Media.DATE_ADDED)
                    val mod = values?.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)
                    recordedUpdates += added to mod
                    if (added != null) {
                        // Simulate OEM Android 15 provider rejecting writes containing DATE_ADDED.
                        throw IllegalArgumentException("DATE_ADDED is read-only")
                    }
                    values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            var scanCalled = false
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ ->
                    scanCalled = true
                    currentTitle = "New Date"
                    currentDateMod = originalDateModifiedSec + 50_000L
                    Uri.parse("content://media/external_primary/audio/media/$trackId")
                }
            }
            val track = sampleMediaTrack(
                id = trackId,
                title = "Old Date",
                fileName = "preserve_date_mod.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                contentUri = "content://media/external/audio/media/$trackId",
                dateAddedSec = originalDateAddedSec,
                dateModifiedSec = originalDateModifiedSec,
            )

            val res = updater.updateTitleAndFileName(track = track, requestedTitle = "New Date", renameFile = false)
            assertTrue("Expected Success but got $res", res is AudioFileUpdateResult.Success)
            val ok = res as AudioFileUpdateResult.Success
            assertEquals("New Date", currentTitle)
            assertEquals(originalDateModifiedSec + 50_000L, currentDateMod)
            assertEquals(originalDateModifiedSec + 50_000L, ok.newDateModifiedSec)
            assertTrue("lastModified must NOT be restored after success", backingFile.lastModified() > originalLastModifiedMs)
            assertTrue("MediaScannerConnection.scanFile must be called", scanCalled)
            assertTrue("No pre-write contentResolver.update should be issued on renameFile=false", recordedUpdates.isEmpty())
        }

    @Test
    fun `proactive createWriteRequest runs before writing bytes then lets DATE_MODIFIED update and scans after approval`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 1000132915L
            val canonicalUri = "content://media/external_primary/audio/media/$trackId"
            val originalBytes = "ORIG_PROACTIVE".toByteArray()
            val updatedBytes = "UPDATED_PROACTIVE".toByteArray()
            val originalLastModifiedMs = 1_630_000_500_000L
            val backingFile = File(app.cacheDir, "proactive_telegram.mp3").apply {
                writeBytes(originalBytes)
                setLastModified(originalLastModifiedMs)
                tempFiles.add(this)
            }
            val originalDateAddedSec = 1_630_000_000L
            val originalDateModifiedSec = 1_630_000_500L
            var currentTitle = "MONTAGEM TENTA (Slowed)"
            var currentDateMod = originalDateModifiedSec
            var writeOpened = false
            var updateCalled = false
            var scanCalled = false
            val consentIntent = android.app.PendingIntent.getActivity(
                app,
                101,
                android.content.Intent("com.vplayer.PROACTIVE_CONSENT"),
                android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            var requestedConsentUri: Uri? = null

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "proactive_telegram.mp3"
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> originalDateAddedSec
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (mode.contains("w")) {
                        writeOpened = true
                        currentDateMod = originalDateModifiedSec + 44_444L
                    }
                    val flags = when {
                        mode.contains("w") && mode.contains("t") ->
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                        mode.contains("w") -> ParcelFileDescriptor.MODE_READ_WRITE
                        else -> ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    updateCalled = true
                    values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    values?.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)?.let { currentDateMod = it }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                hasWritePermissionOverride = { false }
                writeRequestIntentSenderOverride = { uri ->
                    requestedConsentUri = uri
                    consentIntent.intentSender
                }
                mediaScannerOverride = { _, _ ->
                    scanCalled = true
                    currentTitle = "MONTAGEM TENTA CLEAN"
                    currentDateMod = originalDateModifiedSec + 44_444L
                    Uri.parse(canonicalUri)
                }
            }
            val track = sampleMediaTrack(
                id = trackId,
                title = "MONTAGEM TENTA (Slowed)",
                fileName = "proactive_telegram.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                contentUri = "content://media/external/audio/media/$trackId",
                dateAddedSec = originalDateAddedSec,
                dateModifiedSec = originalDateModifiedSec,
            )

            // Phase 1: Must proactively request consent BEFORE opening file for write or calling update().
            val pending = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = "MONTAGEM TENTA CLEAN",
                renameFile = false,
                writePermissionGranted = false,
            )
            assertTrue("Expected proactive Failure(PERMISSION_DENIED), got $pending", pending is AudioFileUpdateResult.Failure)
            val failure = pending as AudioFileUpdateResult.Failure
            assertEquals(AudioFileEditFailureKind.PERMISSION_DENIED, failure.kind)
            assertTrue("Must mark pendingWriteBeforeCommit=true", failure.pendingWriteBeforeCommit)
            assertFalse("Must NOT write file before RESULT_OK", writeOpened)
            assertFalse("Must NOT call update() before RESULT_OK", updateCalled)
            assertFalse("Must NOT scan file before approval", scanCalled)
            assertEquals(canonicalUri, requestedConsentUri?.toString())
            assertEquals(canonicalUri, failure.permissionTargetUri)
            assertFalse(
                "pendingMetadataValues must NOT force DATE_MODIFIED",
                failure.pendingMetadataValues?.containsKey(MediaStore.Audio.Media.DATE_MODIFIED) == true,
            )
            assertArrayEquals(originalBytes, backingFile.readBytes())

            // Phase 2: After RESULT_OK, retry with writePermissionGranted = true completes write + update + scanFile.
            val approved = updater.updateTitleAndFileName(
                track = track.copy(contentUri = failure.permissionTargetUri!!),
                requestedTitle = "MONTAGEM TENTA CLEAN",
                renameFile = false,
                writePermissionGranted = true,
            )
            assertTrue("Expected Success after RESULT_OK, got $approved", approved is AudioFileUpdateResult.Success)
            val ok = approved as AudioFileUpdateResult.Success
            assertTrue(writeOpened)
            assertFalse("renameFile=false must not pre-update MediaStore before/after in-place write", updateCalled)
            assertTrue(scanCalled)
            assertEquals("MONTAGEM TENTA CLEAN", currentTitle)
            assertEquals(originalDateModifiedSec + 44_444L, currentDateMod)
            assertEquals(originalDateModifiedSec + 44_444L, ok.newDateModifiedSec)
            assertTrue("lastModified must NOT be restored on success", backingFile.lastModified() > originalLastModifiedMs)
            assertArrayEquals(updatedBytes, backingFile.readBytes())
        }

    @Test
    fun `retryPendingMetadataUpdate returning 0 rows on existing row restores backup and preserves artifacts without fake success`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 1000132999L
            val canonicalUri = "content://media/external_primary/audio/media/$trackId"
            val originalBytes = "ORIG_ZERO_ROWS".toByteArray()
            val modifiedBytes = "MODIFIED_ZERO_ROWS".toByteArray()
            val originalLastModifiedMs = 1_640_000_500_000L
            val backingFile = File(app.cacheDir, "zero_rows_existing.mp3").apply {
                writeBytes(modifiedBytes)
                setLastModified(originalLastModifiedMs + 25_000L)
                tempFiles.add(this)
            }
            val backupFile = File(app.filesDir, "bak_zero_rows.mp3").apply {
                writeBytes(originalBytes)
                tempFiles.add(this)
            }
            val workingFile = File(app.cacheDir, "work_zero_rows.mp3").apply {
                writeBytes(modifiedBytes)
                tempFiles.add(this)
            }
            val originalDateModifiedSec = 1_640_000_500L
            var currentDateMod = originalDateModifiedSec + 999L

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "zero_rows_existing.mp3"
                                MediaStore.Audio.Media.TITLE -> "Old Unchanged Title"
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> 1_640_000_000L
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val flags = when {
                        mode.contains("w") && mode.contains("t") ->
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                        mode.contains("w") -> ParcelFileDescriptor.MODE_READ_WRITE
                        else -> ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    // Simulate silent 0 rows for TITLE updates, while allowing DATE_MODIFIED-only restore.
                    if (values != null && !values.containsKey(MediaStore.Audio.Media.TITLE)) {
                        values.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)?.let { currentDateMod = it }
                        return 1
                    }
                    return 0
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                    TagEditResult.Success(newTitle)
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined)
            val pendingValues = ContentValues().apply {
                put(MediaStore.Audio.Media.TITLE, "New Title Should Fail")
                put(MediaStore.Audio.Media.DATE_MODIFIED, originalDateModifiedSec)
            }

            val res = updater.retryPendingMetadataUpdate(
                targetUriString = canonicalUri,
                pendingValues = pendingValues,
                originalDateAddedSec = 1_640_000_000L,
                originalDateModifiedSec = originalDateModifiedSec,
                expectedTitle = "New Title Should Fail",
                expectedFileName = "zero_rows_existing.mp3",
                expectedSizeBytes = modifiedBytes.size.toLong(),
                backupFilePath = backupFile.absolutePath,
                workingFilePath = workingFile.absolutePath,
                beforeLastModifiedMs = originalLastModifiedMs,
                candidatePaths = listOf(backingFile.absolutePath),
                fallbackTrackId = trackId,
            )
            assertTrue("Expected permanent Failure on 0-row existing row, got $res", res is AudioFileUpdateResult.Failure)
            val failure = res as AudioFileUpdateResult.Failure
            assertNull("Must not spin with retry IntentSender", failure.recoverableIntentSender)
            assertNull("Must clear pendingMetadataValues on permanent failure", failure.pendingMetadataValues)
            assertArrayEquals("Original bytes must be restored from backup", originalBytes, backingFile.readBytes())
            assertEquals(originalLastModifiedMs, backingFile.lastModified())
            assertEquals(originalDateModifiedSec, currentDateMod)
            assertTrue("Backup file must remain preserved on failure", backupFile.exists())
            assertTrue("Working file must remain preserved on failure", workingFile.exists())
        }

    @Test
    fun `retryPendingMetadataUpdate rebinds trackId via DATA path when row disappeared after re-scan`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val oldId = 1000132555L
            val newId = 1000132777L
            val oldCanonicalUri = "content://media/external_primary/audio/media/$oldId"
            val newCanonicalUri = "content://media/external_primary/audio/media/$newId"
            val updatedBytes = "REBOUND_AUDIO_CONTENT".toByteArray()
            val originalLastModifiedMs = 1_650_000_500_000L
            val backingFile = File(app.cacheDir, "rebind_rescan.mp3").apply {
                writeBytes(updatedBytes)
                setLastModified(originalLastModifiedMs + 10_000L)
                tempFiles.add(this)
            }
            val backupFile = File(app.filesDir, "bak_rebind.mp3").apply {
                writeBytes("ORIG".toByteArray())
                tempFiles.add(this)
            }
            val workingFile = File(app.cacheDir, "work_rebind.mp3").apply {
                writeBytes(updatedBytes)
                tempFiles.add(this)
            }
            val originalDateModifiedSec = 1_650_000_500L
            var currentTitle = "Stale Rescanned Title"
            var currentDateMod = originalDateModifiedSec + 500L

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    val cursor = MatrixCursor(cols)
                    val isOldRow = uri.toString() == oldCanonicalUri
                    val isNewRow = uri.toString() == newCanonicalUri
                    val isDataQuery = selection?.contains(MediaStore.Audio.Media.DATA) == true &&
                        selectionArgs?.firstOrNull() == backingFile.absolutePath
                    if (!isOldRow && (isNewRow || isDataQuery)) {
                        cursor.addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> newId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "rebind_rescan.mp3"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> 1_650_000_000L
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                    return cursor
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (uri.toString() == oldCanonicalUri) throw java.io.FileNotFoundException("Old row gone")
                    return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    if (uri.toString() != newCanonicalUri) return 0
                    values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    values?.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)?.let { currentDateMod = it }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                    TagEditResult.Success(newTitle)
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined)
            val pendingValues = ContentValues().apply {
                put(MediaStore.Audio.Media.TITLE, "Rebound Final Title")
                put(MediaStore.Audio.Media.DATE_MODIFIED, originalDateModifiedSec)
            }

            val res = updater.retryPendingMetadataUpdate(
                targetUriString = oldCanonicalUri,
                pendingValues = pendingValues,
                originalDateAddedSec = 1_650_000_000L,
                originalDateModifiedSec = originalDateModifiedSec,
                expectedTitle = "Rebound Final Title",
                expectedFileName = "rebind_rescan.mp3",
                expectedSizeBytes = updatedBytes.size.toLong(),
                backupFilePath = backupFile.absolutePath,
                workingFilePath = workingFile.absolutePath,
                beforeLastModifiedMs = originalLastModifiedMs,
                candidatePaths = listOf(backingFile.absolutePath),
                fallbackTrackId = oldId,
            )
            assertTrue("Expected Success after DATA-path rebind, got $res", res is AudioFileUpdateResult.Success)
            val ok = res as AudioFileUpdateResult.Success
            assertEquals(newId, ok.newTrackId)
            assertEquals(newCanonicalUri, ok.newContentUri)
            assertEquals("Rebound Final Title", currentTitle)
            assertEquals(originalDateModifiedSec + 500L, currentDateMod)
            assertEquals(originalDateModifiedSec + 500L, ok.newDateModifiedSec)
            assertEquals(originalLastModifiedMs + 10_000L, backingFile.lastModified())
            assertFalse("Backup must be deleted after verified rebind success", backupFile.exists())
            assertFalse("Working copy must be deleted after verified rebind success", workingFile.exists())
        }

    @Test
    fun `update-before-write succeeds when post-write IS_PENDING clear returns 0 rows and lets DATE_MODIFIED update`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val trackId = 1000551100L
            val originalBytes = "ORIG_UBW".toByteArray()
            val updatedBytes = "UPDATED_UBW".toByteArray()
            val originalLastModifiedMs = 1_660_000_500_000L
            val backingFile = File(app.cacheDir, "ubw_before.mp3").apply {
                writeBytes(originalBytes)
                setLastModified(originalLastModifiedMs)
                tempFiles.add(this)
            }
            val originalDateAddedSec = 1_660_000_000L
            val originalDateModifiedSec = 1_660_000_500L
            var currentTitle = "Before UBW"
            var currentName = "ubw_before.mp3"
            var currentDateMod = originalDateModifiedSec
            val orderLog = mutableListOf<String>()

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> currentName
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> originalDateAddedSec
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (mode.contains("w")) {
                        orderLog += "write"
                        currentDateMod = originalDateModifiedSec + 33_333L
                    }
                    val flags = when {
                        mode.contains("w") && mode.contains("t") ->
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
                        mode.contains("w") -> ParcelFileDescriptor.MODE_READ_WRITE
                        else -> ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    val pending = values?.getAsInteger(MediaStore.Audio.Media.IS_PENDING)
                    val title = values?.getAsString(MediaStore.Audio.Media.TITLE)
                    val name = values?.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)
                    val mod = values?.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)
                    orderLog += "update(pending=$pending,title=$title,name=$name,mod=$mod)"
                    if (pending == 0 && title == null) {
                        return 0
                    }
                    title?.let { currentTitle = it }
                    name?.let { currentName = it }
                    mod?.let { currentDateMod = it }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined)
            val track = sampleMediaTrack(
                id = trackId,
                title = "Before UBW",
                fileName = "ubw_before.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                dateAddedSec = originalDateAddedSec,
                dateModifiedSec = originalDateModifiedSec,
            )

            val res = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = "After UBW",
                renameFile = true,
                writePermissionGranted = true,
            )
            assertTrue("Expected Success, got $res", res is AudioFileUpdateResult.Success)
            val ok = res as AudioFileUpdateResult.Success
            assertEquals("After UBW", currentTitle)
            assertEquals("After UBW.mp3", currentName)
            assertEquals(originalDateModifiedSec + 33_333L, currentDateMod)
            assertEquals(originalDateModifiedSec + 33_333L, ok.newDateModifiedSec)
            assertTrue("lastModified must NOT be restored on success", backingFile.lastModified() > originalLastModifiedMs)
            assertArrayEquals(updatedBytes, backingFile.readBytes())
            assertEquals(
                listOf(
                    "update(pending=null,title=null,name=After UBW.mp3,mod=null)",
                    "update(pending=null,title=After UBW,name=null,mod=null)",
                    "write",
                ),
                orderLog,
            )
        }

    @Test
    fun `renameFile=false fails and logs diagnostics when post-scan MediaStore TITLE does not match file tag`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            com.vplayer.core.data.logging.AppErrorLog.init(app)
            com.vplayer.core.data.logging.AppErrorLog.clear()
            val trackId = 1000552200L
            val originalBytes = "ORIG_TITLE_MISMATCH".toByteArray()
            val updatedBytes = "UPDATED_TITLE_MISMATCH".toByteArray()
            val originalLastModifiedMs = 1_670_000_500_000L
            val backingFile = File(app.cacheDir, "post_scan_mismatch.mp3").apply {
                writeBytes(originalBytes)
                setLastModified(originalLastModifiedMs)
                tempFiles.add(this)
            }
            var writeOpened = false
            var sentPending: Int? = null
            var updateCount = 0
            var scanCalled = false

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ALBUM_ID,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.MediaColumns.GENERATION_MODIFIED,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(
                            arrayOf<Any?>(
                                trackId,
                                "post_scan_mismatch.mp3",
                                "Music/Telegram/",
                                "Stale MediaStore Title",
                                88L,
                                backingFile.length(),
                                1_670_000_000L,
                                1_670_000_500L,
                                19L,
                                backingFile.absolutePath,
                            ),
                        )
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val flags = if (mode.contains("w")) {
                        writeOpened = true
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    updateCount++
                    if (values?.containsKey(MediaStore.Audio.Media.IS_PENDING) == true) {
                        sentPending = values.getAsInteger(MediaStore.Audio.Media.IS_PENDING)
                    }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ ->
                    scanCalled = true
                    // Simulate MediaScanner NOT updating TITLE on Android 15.
                    Uri.parse("content://media/external_primary/audio/media/$trackId")
                }
            }
            val track = sampleMediaTrack(
                id = trackId,
                title = "Stale MediaStore Title",
                fileName = "post_scan_mismatch.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                dateAddedSec = 1_670_000_000L,
                dateModifiedSec = 1_670_000_500L,
            )

            val res = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = "Expected File Tag Title",
                renameFile = false,
                writePermissionGranted = true,
            )
            assertTrue("Expected Failure when post-scan MediaStore TITLE mismatches file tag, got $res", res is AudioFileUpdateResult.Failure)
            val failure = res as AudioFileUpdateResult.Failure
            assertEquals(AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED, failure.kind)
            assertTrue("Expected in-place write to happen before scanFile", writeOpened)
            assertTrue("Expected scanFile to run", scanCalled)
            assertEquals("Must NEVER call contentResolver.update or set IS_PENDING on renameFile=false", 0, updateCount)
            assertNull("IS_PENDING must NEVER be set", sentPending)
            assertTrue("lastModified must NOT be restored to old value", backingFile.lastModified() > originalLastModifiedMs)
            assertTrue(
                "Failure message should explain TITLE mismatch, was: ${failure.message}",
                failure.message.contains("TITLE mismatch", ignoreCase = true),
            )
            assertNotNull("Backup file must be preserved on failure", failure.backupFilePath)
            assertTrue(File(failure.backupFilePath!!).exists())

            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline) {
                val txt = com.vplayer.core.data.logging.AppErrorLog.logText.value
                if (txt.contains("GENERATION_MODIFIED=19") && txt.contains("Step 7 FAILED")) break
                Thread.sleep(10L)
            }
            val logText = com.vplayer.core.data.logging.AppErrorLog.logText.value
            assertTrue(logText.contains("TITLE='Stale MediaStore Title'"))
            assertTrue(logText.contains("ALBUM_ID=88"))
            assertTrue(logText.contains("DATE_MODIFIED=1670000500"))
            assertTrue(logText.contains("GENERATION_MODIFIED=19"))
        }

    @Test
    fun `rename falls back to updating without IS_PENDING when provider returns 0 rows for IS_PENDING=1`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val backingFile = File(app.cacheDir, "fallback_no_pending.mp3")
            val originalBytes = ByteArray(1024) { (it % 59).toByte() }
            val updatedBytes = ByteArray(1100) { ((it + 9) % 59).toByte() }
            backingFile.writeBytes(originalBytes)

            val trackId = 1000155001L
            var currentTitle = "Old"
            var currentName = "old_track.mp3"
            var currentDateMod = 1_660_000_200L
            val currentDateAdded = 1_660_000_000L
            var sawClearPending = false
            var sawNoPendingRename = false

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(
                            arrayOf<Any>(
                                trackId,
                                currentTitle,
                                currentName,
                                backingFile.length(),
                                currentDateAdded,
                                currentDateMod,
                                "Music/Telegram/",
                            ),
                        )
                    }
                }

                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    if (values == null) return 0
                    val pending = values.getAsInteger(MediaStore.Audio.Media.IS_PENDING)
                    if (pending == 1) {
                        // Simulate Android 15 rejecting IS_PENDING=1 on a non-owned file.
                        return 0
                    }
                    if (pending == 0) {
                        sawClearPending = true
                        return 0
                    }
                    if (values.containsKey(MediaStore.Audio.Media.DISPLAY_NAME)) {
                        sawNoPendingRename = true
                        currentName = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)
                    }
                    values.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    values.getAsLong(MediaStore.Audio.Media.DATE_MODIFIED)?.let { currentDateMod = it }
                    return 1
                }

                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val modeFlag = if (mode.contains("w")) {
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, modeFlag)
                }
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined)
            val track = sampleMediaTrack(
                id = trackId,
                title = "Old",
                fileName = "old_track.mp3",
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                dateAddedSec = currentDateAdded,
                dateModifiedSec = currentDateMod,
            )

            val res = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = "Renamed Safe",
                renameFile = true,
                writePermissionGranted = true,
            )
            assertTrue("Expected Success via no-IS_PENDING fallback, got $res", res is AudioFileUpdateResult.Success)
            assertTrue("Expected rename without IS_PENDING=1", sawNoPendingRename)
            assertFalse("Must NOT call IS_PENDING=0 clear when IS_PENDING=1 was never committed", sawClearPending)
            assertEquals("Renamed Safe", currentTitle)
            assertEquals("Renamed Safe.mp3", currentName)
            assertEquals(1_660_000_200L, currentDateMod)
            assertArrayEquals(updatedBytes, backingFile.readBytes())
        }

    @Test
    fun `renameFile=false writes in place without pre-write update or IS_PENDING and updates via scanFile`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val backingFile = File(app.cacheDir, "in_place_scan_only.mp3")
            val originalBytes = ByteArray(1024) { (it % 43).toByte() }
            val updatedBytes = ByteArray(1080) { ((it + 5) % 43).toByte() }
            backingFile.writeBytes(originalBytes)
            tempFiles.add(backingFile)

            val trackId = 1000155002L
            var currentTitle = "Original Title"
            val currentName = "telegram_audio.mp3"
            var currentDateMod = 1_665_000_300L
            val currentDateAdded = 1_665_000_000L
            var updateCalls = 0
            var scanCalled = false

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ALBUM_ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(
                            arrayOf<Any>(
                                trackId,
                                currentTitle,
                                55L,
                                currentName,
                                backingFile.length(),
                                currentDateAdded,
                                currentDateMod,
                                "Music/Telegram/",
                                backingFile.absolutePath,
                            ),
                        )
                    }
                }

                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    updateCalls++
                    return 0
                }

                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val modeFlag = if (mode.contains("w")) {
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, modeFlag)
                }
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined).apply {
                mediaScannerOverride = { _, _ ->
                    scanCalled = true
                    currentTitle = "Updated Title"
                    currentDateMod = 1_665_000_999L
                    Uri.parse("content://media/external_primary/audio/media/$trackId")
                }
            }
            val track = sampleMediaTrack(
                id = trackId,
                title = "Original Title",
                fileName = currentName,
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                dateAddedSec = currentDateAdded,
                dateModifiedSec = currentDateMod,
            )

            val res = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = "Updated Title",
                renameFile = false,
                writePermissionGranted = true,
            )
            assertTrue("Expected Success via in-place write + scanFile, got $res", res is AudioFileUpdateResult.Success)
            assertEquals("Must never call contentResolver.update on renameFile=false", 0, updateCalls)
            assertTrue("scanFile must run and be awaited", scanCalled)
            assertEquals("Updated Title", currentTitle)
            assertEquals(1_665_000_999L, currentDateMod)
            assertArrayEquals(updatedBytes, backingFile.readBytes())
        }

    @Test
    fun `rename updates DISPLAY_NAME only without IS_PENDING=1 and clears IS_PENDING=0 if any step fails`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val backingFile = File(app.cacheDir, "rename_never_pending.mp3")
            val originalBytes = "ORIG_NEVER_PENDING".toByteArray()
            val updatedBytes = "FAIL_AFTER_RENAME".toByteArray()
            backingFile.writeBytes(originalBytes)
            tempFiles.add(backingFile)

            val trackId = 1000155099L
            var currentTitle = "Before Track"
            var currentName = "before_track.mp3"
            var isPending = 0
            var everSetPendingTo1 = false
            val updateCalls = mutableListOf<ContentValues>()

            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor = query(uri, projection, null, null)

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    queryArgs: Bundle?,
                    cancellationSignal: CancellationSignal?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.IS_PENDING,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> trackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> currentName
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/Telegram/"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> 1_665_000_000L
                                MediaStore.Audio.Media.DATE_MODIFIED -> 1_665_000_400L
                                MediaStore.Audio.Media.IS_PENDING -> isPending
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }

                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int {
                    if (values == null) return 0
                    updateCalls += ContentValues(values)
                    if (values.getAsInteger(MediaStore.Audio.Media.IS_PENDING) == 1) {
                        everSetPendingTo1 = true
                    }
                    values.getAsInteger(MediaStore.Audio.Media.IS_PENDING)?.let { isPending = it }
                    values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)?.let {
                        currentName = it
                        // Simulate OEM provider or concurrent state leaving row pending when renamed!
                        if (it == "After Fail.mp3") {
                            isPending = 1
                        }
                    }
                    values.getAsString(MediaStore.Audio.Media.TITLE)?.let { currentTitle = it }
                    return 1
                }

                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    if (mode.contains("w")) {
                        throw java.io.IOException("Simulated write failure after rename")
                    }
                    return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.MODE_READ_ONLY)
                }

                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            val fakeTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                    tempFile.writeBytes(updatedBytes)
                    return TagEditResult.Success(newTitle)
                }
            }
            val updater = AudioFileTitleUpdater(app, app.contentResolver, fakeTagEditor, Dispatchers.Unconfined)
            val track = sampleMediaTrack(
                id = trackId,
                title = currentTitle,
                fileName = currentName,
                sizeBytes = originalBytes.size.toLong(),
            ).copy(
                folderPath = "Music/Telegram/",
                dateAddedSec = 1_665_000_000L,
                dateModifiedSec = 1_665_000_400L,
            )

            val res = updater.updateTitleAndFileName(
                track = track,
                requestedTitle = "After Fail",
                renameFile = true,
                writePermissionGranted = true,
            )
            assertTrue("Expected Failure on write I/O error, got $res", res is AudioFileUpdateResult.Failure)
            assertFalse("App MUST NEVER send IS_PENDING=1 during rename", everSetPendingTo1)
            val firstUpdate = updateCalls.first()
            assertEquals("First rename update must ONLY contain DISPLAY_NAME", setOf(MediaStore.Audio.Media.DISPLAY_NAME), firstUpdate.keySet())
            assertEquals("After Fail.mp3", firstUpdate.getAsString(MediaStore.Audio.Media.DISPLAY_NAME))
            assertEquals("IS_PENDING MUST be cleared to 0 after failure", 0, isPending)
            assertEquals("DISPLAY_NAME must be rolled back on failure", "before_track.mp3", currentName)
            assertArrayEquals(originalBytes, backingFile.readBytes())
        }

    @Test
    fun `successful title edit invalidates artwork cache preserves DATE_ADDED and keeps newest sort ordered by DATE_ADDED`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val olderTrackId = 1000881101L
            val newerTrackId = 1000881102L
            val olderDateAddedSec = 1_500_000_000L
            val newerDateAddedSec = 1_700_000_000L
            val initialDateModifiedSec = 1_500_000_100L
            val originalBytes = "OLDER_ADDED_ORIG_BYTES".toByteArray()
            val updatedBytes = "OLDER_ADDED_UPDATED_BYTES_LONGER".toByteArray()
            val backingFile = createTempAudioFile("older_added.mp3", originalBytes)
            assertTrue(backingFile.setLastModified(initialDateModifiedSec * 1_000L))

            var currentDateMod = initialDateModifiedSec
            var currentTitle = "Older Track"
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> olderTrackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "older_added.mp3"
                                MediaStore.Audio.Media.TITLE -> currentTitle
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> olderDateAddedSec
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/"
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val flags = if (mode.contains("w")) {
                        currentDateMod = newerDateAddedSec + 50_000L
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 1
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = olderTrackId,
                        title = "Older Track",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 180_000L,
                        size = originalBytes.size.toLong(),
                        mimeType = "audio/mpeg",
                        dateAdded = olderDateAddedSec,
                        dateModified = initialDateModifiedSec,
                        uri = "content://media/external_primary/audio/media/$olderTrackId",
                        albumArtUri = com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.buildUri(
                            trackId = olderTrackId,
                            dateModifiedSec = initialDateModifiedSec,
                            contentUri = "content://media/external_primary/audio/media/$olderTrackId",
                            sizeBytes = originalBytes.size.toLong(),
                        ),
                        fileName = "older_added.mp3",
                    ),
                    TrackEntity(
                        id = newerTrackId,
                        title = "Newer Track",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 180_000L,
                        size = 4_096L,
                        mimeType = "audio/mpeg",
                        dateAdded = newerDateAddedSec,
                        dateModified = newerDateAddedSec,
                        uri = "content://media/external_primary/audio/media/$newerTrackId",
                        albumArtUri = null,
                        fileName = "newer_added.mp3",
                    ),
                ),
            )

            var invalidatedTrackId: Long? = null
            val listener: (Long) -> Unit = { id -> invalidatedTrackId = id }
            com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.registerInvalidationListener(listener)
            try {
                val updater = AudioFileTitleUpdater(
                    app,
                    app.contentResolver,
                    object : AudioFileTagEditor {
                        override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult {
                            tempFile.writeBytes(updatedBytes)
                            return TagEditResult.Success(newTitle)
                        }
                    },
                    Dispatchers.Unconfined,
                ).apply {
                    mediaScannerOverride = { _, _ ->
                        currentTitle = "Edited Older Track"
                        Uri.parse("content://media/external_primary/audio/media/$olderTrackId")
                    }
                }
                val repo = LocalMediaLibraryRepository(
                    context = app,
                    trackDao = db.trackDao(),
                    playlistDao = db.playlistDao(),
                    trackLyricsDao = db.trackLyricsDao(),
                    trackStatsDao = db.trackStatsDao(),
                    trackOverrideDao = db.trackOverrideDao(),
                    bookmarkDao = db.bookmarkDao(),
                    audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                    safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                    contentResolver = app.contentResolver,
                    ioDispatcher = Dispatchers.Unconfined,
                    audioFileTitleUpdater = updater,
                )
                val keyBefore = com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.cacheKeyFor(
                    trackId = olderTrackId,
                    dateModifiedSec = initialDateModifiedSec,
                    sizeBytes = originalBytes.size.toLong(),
                )

                val res = repo.applyTrackTitleToFile(
                    track = sampleMediaTrack(
                        id = olderTrackId,
                        title = "Older Track",
                        fileName = "older_added.mp3",
                        sizeBytes = originalBytes.size.toLong(),
                    ).copy(dateAddedSec = olderDateAddedSec, dateModifiedSec = initialDateModifiedSec),
                    newTitle = "Edited Older Track",
                    fontKey = null,
                    renameFile = false,
                )
                assertTrue(res is AudioFileUpdateResult.Success)
                val ok = res as AudioFileUpdateResult.Success
                assertEquals(olderTrackId, invalidatedTrackId)
                val keyAfter = com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.cacheKeyFor(
                    trackId = olderTrackId,
                    dateModifiedSec = ok.newDateModifiedSec,
                    sizeBytes = ok.newSizeBytes,
                )
                assertTrue("Artwork cache key must change after edit", keyBefore != keyAfter)

                val dbOrderedIds = db.trackDao()
                    .observeTracksByDateDesc(MediaType.AUDIO.name, includeShort = true, includeSystemHidden = true)
                    .first()
                    .map { it.id }
                assertEquals(
                    "Editing an older track's tag must NOT push it ahead of newer DATE_ADDED tracks in DAO Newest sort",
                    listOf(newerTrackId, olderTrackId),
                    dbOrderedIds,
                )

                val domainTracks = db.trackDao().getTracksByType(MediaType.AUDIO.name).map { it.toDomain() }
                val sortedByNewest = com.vplayer.core.data.model.TrackSortOption(
                    sortBy = com.vplayer.core.data.model.TrackSortBy.DATE_ADDED,
                    direction = com.vplayer.core.data.model.SortDirection.DESC,
                ).sortTracks(domainTracks)
                assertEquals(
                    "TrackSortOption Newest must sort strictly by DATE_ADDED",
                    listOf(newerTrackId, olderTrackId),
                    sortedByNewest.map { it.id },
                )
            } finally {
                com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork.unregisterInvalidationListener(listener)
            }
        }

    @Test
    fun `adding lyrics via PlayerViewModel embeds them in audio file preserves DATE_ADDED keeps newest sort order and preserves playback`(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, VPlayerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            dbToClose = db

            val olderTrackId = 1000991101L
            val newerTrackId = 1000991102L
            val olderDateAddedSec = 1_500_000_000L
            val newerDateAddedSec = 1_750_000_000L
            val initialDateModifiedSec = 1_500_000_100L
            val rawMp3 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) + ByteArray(256) { 0x19 }
            val backingFile = createTempAudioFile("older_lyrics_song.mp3", rawMp3)

            var currentDateAdded = olderDateAddedSec
            var currentDateMod = initialDateModifiedSec
            val provider = object : ContentProvider() {
                override fun onCreate(): Boolean = true
                override fun getType(uri: Uri): String = "audio/mpeg"
                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): Cursor {
                    val cols = projection ?: arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.SIZE,
                        MediaStore.Audio.Media.DATE_ADDED,
                        MediaStore.Audio.Media.DATE_MODIFIED,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.DATA,
                    )
                    return MatrixCursor(cols).apply {
                        addRow(cols.map { col ->
                            when (col) {
                                MediaStore.Audio.Media._ID -> olderTrackId
                                MediaStore.Audio.Media.DISPLAY_NAME -> "older_lyrics_song.mp3"
                                MediaStore.Audio.Media.TITLE -> "Older Lyrics Song"
                                MediaStore.Audio.Media.SIZE -> backingFile.length()
                                MediaStore.Audio.Media.DATE_ADDED -> currentDateAdded
                                MediaStore.Audio.Media.DATE_MODIFIED -> currentDateMod
                                MediaStore.Audio.Media.RELATIVE_PATH -> "Music/"
                                MediaStore.Audio.Media.DATA -> backingFile.absolutePath
                                else -> null
                            }
                        })
                    }
                }
                override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                    val flags = if (mode.contains("w")) {
                        currentDateMod = newerDateAddedSec + 99_000L
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
                    } else {
                        ParcelFileDescriptor.MODE_READ_ONLY
                    }
                    return ParcelFileDescriptor.open(backingFile, flags)
                }
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                    values?.getAsLong(MediaStore.Audio.Media.DATE_ADDED)?.let { currentDateAdded = it }
                    return 1
                }
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
            }
            registerMediaStoreProvider(app, provider)

            db.trackDao().insertNewTracks(
                listOf(
                    TrackEntity(
                        id = olderTrackId,
                        title = "Older Lyrics Song",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 180_000L,
                        size = rawMp3.size.toLong(),
                        mimeType = "audio/mpeg",
                        dateAdded = olderDateAddedSec,
                        dateModified = initialDateModifiedSec,
                        uri = "content://media/external_primary/audio/media/$olderTrackId",
                        albumArtUri = null,
                        fileName = "older_lyrics_song.mp3",
                    ),
                    TrackEntity(
                        id = newerTrackId,
                        title = "Newer Track",
                        artist = "Artist",
                        album = "Album",
                        folderName = "Music",
                        folderPath = "Music/",
                        duration = 180_000L,
                        size = 4_096L,
                        mimeType = "audio/mpeg",
                        dateAdded = newerDateAddedSec,
                        dateModified = newerDateAddedSec,
                        uri = "content://media/external_primary/audio/media/$newerTrackId",
                        albumArtUri = null,
                        fileName = "newer_track.mp3",
                    ),
                ),
            )
            // Also keep an existing customTitle alias to make sure embedding lyrics does not clear it.
            val oldFp = TrackFingerprint.fromTrack(db.trackDao().getTrackById(olderTrackId)!!)
            db.trackOverrideDao().upsert(
                TrackOverrideEntity(
                    trackId = olderTrackId,
                    fingerprint = oldFp,
                    customTitle = "My Custom Alias",
                    fontKey = "cairo",
                ),
            )

            // Tag editor that uses EmbeddedLyricsWriter directly (without native MediaExtractor JNI in JVM Robolectric).
            val lyricsCapableTagEditor = object : AudioFileTagEditor {
                override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                    TagEditResult.Success(newTitle)

                override fun writeTagsAndVerify(
                    tempFile: File,
                    newTitle: String?,
                    mimeType: String,
                    coverEdit: com.vplayer.core.data.local.mediastore.AudioCoverEdit,
                    lyricsEdit: com.vplayer.core.data.local.mediastore.AudioLyricsEdit,
                ): TagEditResult {
                    return when (val r = com.vplayer.core.data.local.lyrics.EmbeddedLyricsWriter.writeAndVerify(tempFile, lyricsEdit)) {
                        is com.vplayer.core.data.local.lyrics.EmbeddedLyricsWriter.WriteResult.Updated -> TagEditResult.Success("")
                        is com.vplayer.core.data.local.lyrics.EmbeddedLyricsWriter.WriteResult.UnsupportedFormat ->
                            TagEditResult.Failure(r.reason, isUnsupportedFormat = true)
                        is com.vplayer.core.data.local.lyrics.EmbeddedLyricsWriter.WriteResult.Failed ->
                            TagEditResult.Failure(r.reason, cause = r.cause)
                    }
                }
            }

            val updater = AudioFileTitleUpdater(
                app,
                app.contentResolver,
                lyricsCapableTagEditor,
                Dispatchers.Unconfined,
            ).apply {
                hasWritePermissionOverride = { true }
                mediaScannerOverride = { _, _ ->
                    Uri.parse("content://media/external_primary/audio/media/$olderTrackId")
                }
            }

            val repo = LocalMediaLibraryRepository(
                context = app,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                trackLyricsDao = db.trackLyricsDao(),
                trackStatsDao = db.trackStatsDao(),
                trackOverrideDao = db.trackOverrideDao(),
                bookmarkDao = db.bookmarkDao(),
                audioScanner = AudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                safHiddenAudioScanner = SafHiddenAudioScanner(app, app.contentResolver, Dispatchers.Unconfined),
                contentResolver = app.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
                audioFileTitleUpdater = updater,
            )

            val activeTrack = db.trackDao().getTrackById(olderTrackId)!!.toDomain()
            val playerController = FakeRecordingPlayerController(
                PlayerUiState(
                    currentTrack = activeTrack,
                    queue = listOf(activeTrack),
                    positionMs = 45_000L,
                    isPlaying = true,
                ),
            )
            val eqManager = object : EqualizerManager {
                override val state: StateFlow<EqualizerUiState> = MutableStateFlow(EqualizerUiState()).asStateFlow()
                override fun attachAudioSession(audioSessionId: Int) {}
                override fun setEnabled(enabled: Boolean) {}
                override fun selectPreset(preset: com.vplayer.core.player.model.EqualizerPreset) {}
                override fun setBandLevel(bandIndex: Short, levelMb: Short) {}
                override fun setBassBoostStrength(strength: Int) {}
                override fun release() {}
            }
            val vm = PlayerViewModel(
                appContext = app,
                playerController = playerController,
                equalizerManager = eqManager,
                sleepTimerManager = DefaultSleepTimerManager(),
                mediaLibraryRepository = repo,
                lyricsPreferencesStore = LyricsPreferencesStore(app, Dispatchers.Unconfined),
            )

            val lyricsInput = "[00:03.00]Lyrics visible in all apps\n[00:07.00]كلمات مدمجة"
            vm.savePastedOrEditedLyrics(lyricsInput)
            withTimeout(5_000L) {
                while (vm.fileEditMessageResId.value == null) {
                    delay(20)
                }
            }

            // 1. Lyrics must be saved in Room AND physically embedded in the audio file bytes!
            assertEquals(lyricsInput, repo.getTrackLyrics(olderTrackId))
            assertEquals(
                lyricsInput,
                backingFile.inputStream().use { com.vplayer.core.data.local.lyrics.EmbeddedLyricsReader.readEmbeddedLyrics(it) },
            )
            assertEquals(DsR.string.lyrics_embedded_saved, vm.fileEditMessageResId.value)

            // 2. Active playback state (positionMs & wasPlaying) must be restored cleanly!
            assertEquals(45_000L, playerController.lastReload?.positionMs)
            assertEquals(true, playerController.lastReload?.wasPlaying)

            // 3. customTitle override and DATE_ADDED must be preserved; newest sort keeps newerTrackId first!
            assertEquals("My Custom Alias", db.trackOverrideDao().getByTrackId(olderTrackId)?.customTitle)
            assertEquals(olderDateAddedSec, currentDateAdded)
            val orderedIds = db.trackDao()
                .observeTracksByDateDesc(MediaType.AUDIO.name, includeShort = true, includeSystemHidden = true)
                .first()
                .map { it.id }
            assertEquals(listOf(newerTrackId, olderTrackId), orderedIds)
        }

    private fun registerMediaStoreProvider(app: Application, provider: ContentProvider) {
        val info = ProviderInfo().apply {
            authority = MediaStore.AUTHORITY
            exported = true
        }
        provider.attachInfo(app, info)
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
    }

    private class VanishingRenameMediaStoreProvider(
        private val oldId: Long,
        private val newId: Long,
        private val backingFile: File,
        initialName: String,
        private val relativePath: String,
        private val mode: Mode,
    ) : ContentProvider() {
        enum class Mode {
            MOVE_TO_NEW_ID_ON_RENAME,
            HIDE_FROM_QUERY_AFTER_RENAME,
        }

        private var renamed = false
        private var currentName = initialName
        private var nextInsertId = 1000200000L
        var insertedCount = 0
        val insertedFiles = mutableListOf<File>()
        private val insertedMap = mutableMapOf<Long, File>()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.RELATIVE_PATH,
            )
            val c = MatrixCursor(cols)
            val parsedId = uri.lastPathSegment?.toLongOrNull()
            if (parsedId != null) {
                if (parsedId == oldId && !renamed) {
                    c.addRow(arrayOf<Any>(oldId, currentName, backingFile.length(), 200L, relativePath))
                } else if (parsedId == newId && renamed) {
                    c.addRow(arrayOf<Any>(newId, currentName, backingFile.length(), 201L, relativePath))
                } else if (insertedMap.containsKey(parsedId)) {
                    c.addRow(arrayOf<Any>(parsedId, currentName, insertedMap[parsedId]!!.length(), 202L, relativePath))
                }
                return c
            }
            if (renamed && mode == Mode.MOVE_TO_NEW_ID_ON_RENAME) {
                val matchesName = selectionArgs?.any { it.equals(currentName, ignoreCase = true) } != false
                if (matchesName) {
                    c.addRow(arrayOf<Any>(newId, currentName, backingFile.length(), 201L, relativePath))
                }
            }
            return c
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
            if (id == oldId && values?.containsKey(MediaStore.Audio.Media.DISPLAY_NAME) == true) {
                currentName = values.getAsString(MediaStore.Audio.Media.DISPLAY_NAME).orEmpty()
                renamed = true
                return 1
            }
            if (insertedMap.containsKey(id)) return 1
            return 0
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextInsertId++
            insertedCount++
            val dest = File(context!!.cacheDir, "ms_inserted_$id.m4a")
            insertedFiles.add(dest)
            insertedMap[id] = dest
            values?.getAsString(MediaStore.Audio.Media.DISPLAY_NAME)?.let { currentName = it }
            return Uri.withAppendedPath(uri, id.toString())
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = uri.lastPathSegment?.toLongOrNull()
            val file = when {
                id == oldId && !renamed -> backingFile
                id == newId && renamed -> backingFile
                id != null && insertedMap.containsKey(id) -> insertedMap[id]!!
                else -> throw java.io.FileNotFoundException("Vanished URI $uri")
            }
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun getType(uri: Uri): String = "audio/mp4"
    }

    private class FakeRecordingPlayerController(
        initial: PlayerUiState,
    ) : PlayerController {
        data class ReloadCall(
            val trackId: Long,
            val newTrackId: Long,
            val displayTitle: String,
            val fontKey: String?,
            val contentUri: String,
            val dateModifiedSec: Long,
            val positionMs: Long,
            val wasPlaying: Boolean,
            val sizeBytes: Long = 0L,
        )

        private val _uiState = MutableStateFlow(initial)
        override val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

        val preparedTrackIds = mutableListOf<Long>()
        var lastReload: ReloadCall? = null

        override suspend fun pauseAndPrepareForFileEdit(trackId: Long): ActiveTrackPlaybackSnapshot {
            preparedTrackIds += trackId
            val current = _uiState.value
            val isActive = current.currentTrack?.id == trackId
            val snapshot = ActiveTrackPlaybackSnapshot(
                isActiveTrack = isActive,
                positionMs = current.positionMs,
                wasPlaying = current.isPlaying,
            )
            if (isActive) {
                _uiState.value = current.copy(isPlaying = false)
            }
            return snapshot
        }

        override suspend fun reloadTrackAfterFileEdit(
            trackId: Long,
            displayTitle: String,
            fontKey: String?,
            contentUri: String,
            dateModifiedSec: Long,
            positionMs: Long,
            wasPlaying: Boolean,
            newTrackId: Long,
            sizeBytes: Long,
        ) {
            val resolvedId = newTrackId.takeIf { it > 0L } ?: trackId
            lastReload = ReloadCall(
                trackId = trackId,
                newTrackId = resolvedId,
                displayTitle = displayTitle,
                fontKey = fontKey,
                contentUri = contentUri,
                dateModifiedSec = dateModifiedSec,
                positionMs = positionMs,
                wasPlaying = wasPlaying,
                sizeBytes = sizeBytes,
            )
            val current = _uiState.value
            if (current.currentTrack?.id == trackId) {
                _uiState.value = current.copy(
                    currentTrack = current.currentTrack?.copy(
                        id = resolvedId,
                        title = displayTitle,
                        fontKey = fontKey,
                        contentUri = contentUri,
                        dateModifiedSec = dateModifiedSec,
                        sizeBytes = sizeBytes.takeIf { it > 0L } ?: current.currentTrack?.sizeBytes ?: 0L,
                    ),
                    positionMs = positionMs,
                    isPlaying = wasPlaying,
                )
            }
        }

        override fun playTrack(track: MediaTrack, queue: List<MediaTrack>, source: PlaybackSource) {}
        override fun togglePlayPause() {}
        override fun seekTo(positionMs: Long) {}
        override fun seekForward15s() {}
        override fun seekBackward15s() {}
        override fun skipToNext() {}
        override fun skipToPrevious() {}
        override fun setRepeatMode(mode: RepeatModeState) {}
        override fun toggleShuffle() {}
        override fun setPlaybackSpeed(speed: Float) {}
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) {}
        override fun playQueueIndex(index: Int) {}
        override fun removeQueueItem(index: Int) {}
        override fun setUiVisible(visible: Boolean) {}
        override fun release() {}
    }
}
