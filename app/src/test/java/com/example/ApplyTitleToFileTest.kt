package com.example

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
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
            )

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
                ),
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
        override fun onCreate(): Boolean = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            return if (uri.lastPathSegment == trackId.toString()) {
                MatrixCursor(arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.RELATIVE_PATH)).apply {
                    addRow(arrayOf<Any>(displayName, backingFile.length(), 1_700_000_500L, "Music/"))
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
                    ),
                ).apply {
                    addRow(arrayOf<Any>(displayName, backingFile.length(), 1_700_000_123L, "Music/"))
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

    private class FakeRecordingPlayerController(
        initial: PlayerUiState,
    ) : PlayerController {
        data class ReloadCall(
            val trackId: Long,
            val displayTitle: String,
            val fontKey: String?,
            val contentUri: String,
            val dateModifiedSec: Long,
            val positionMs: Long,
            val wasPlaying: Boolean,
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
        ) {
            lastReload = ReloadCall(
                trackId = trackId,
                displayTitle = displayTitle,
                fontKey = fontKey,
                contentUri = contentUri,
                dateModifiedSec = dateModifiedSec,
                positionMs = positionMs,
                wasPlaying = wasPlaying,
            )
            val current = _uiState.value
            if (current.currentTrack?.id == trackId) {
                _uiState.value = current.copy(
                    currentTrack = current.currentTrack?.copy(
                        title = displayTitle,
                        fontKey = fontKey,
                        contentUri = contentUri,
                        dateModifiedSec = dateModifiedSec,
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
