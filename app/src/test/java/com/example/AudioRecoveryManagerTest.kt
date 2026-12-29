package com.example

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.mediastore.AudioFileTitleUpdater
import com.vplayer.core.data.local.mediastore.AudioRecoveryManager
import com.vplayer.core.data.local.mediastore.RecoveryCandidateSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AudioRecoveryManagerTest {

    private val createdFiles = mutableListOf<File>()

    @After
    fun tearDown() {
        createdFiles.forEach { runCatching { it.delete() } }
        createdFiles.clear()
    }

    @Test
    fun `scans filesDir cacheDir pending and trashed MediaStore recovers to V-Player Recovered and NEVER deletes sources`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()

            val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply { mkdirs() }
            val backupBytes = "ID3_BACKUP_BYTES_1000117573".toByteArray()
            val backupFile = File(backupDir, "bak_1000117573_lost_song.mp3").apply {
                writeBytes(backupBytes)
                createdFiles.add(this)
            }

            val cacheBytes = "ID3_CACHE_TEMP_BYTES".toByteArray()
            val cacheFile = File(context.cacheDir, "vplayer_tag_9988.mp3").apply {
                writeBytes(cacheBytes)
                createdFiles.add(this)
            }

            val pendingBacking = File(context.cacheDir, "ms_pending_backing.tmp").apply {
                writeBytes("fLaC_PENDING_BYTES".toByteArray())
                createdFiles.add(this)
            }
            val trashedBacking = File(context.cacheDir, "ms_trashed_backing.tmp").apply {
                writeBytes("OggS_TRASHED_BYTES".toByteArray())
                createdFiles.add(this)
            }
            val exportTargetDir = File(context.filesDir, "recovered_exports").apply { mkdirs() }

            val fakeProvider = RecoveryFakeMediaStoreProvider(
                pendingFile = pendingBacking,
                trashedFile = trashedBacking,
                exportDir = exportTargetDir,
            )
            val info = ProviderInfo().apply {
                authority = MediaStore.AUTHORITY
                exported = true
            }
            fakeProvider.attachInfo(context, info)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, fakeProvider)

            val manager = AudioRecoveryManager(
                context = context,
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val candidates = manager.scanRecoverableAudio()

            assertTrue(candidates.any { it.source == RecoveryCandidateSource.FILES_DIR_BACKUP && it.displayName.contains("bak_1000117573_lost_song") })
            assertTrue(candidates.any { it.source == RecoveryCandidateSource.CACHE_DIR_TEMP && it.displayName.contains("vplayer_tag_9988") })
            assertTrue(candidates.any { it.source == RecoveryCandidateSource.MEDIASTORE_PENDING && it.displayName == "pending_track.flac" })
            assertTrue(candidates.any { it.source == RecoveryCandidateSource.MEDIASTORE_TRASHED && it.displayName == "trashed_track.ogg" })

            // Recover all candidates into Music/V-Player Recovered
            val targetSubset = candidates.filter {
                it.sourceUriOrPath == backupFile.absolutePath ||
                    it.sourceUriOrPath == cacheFile.absolutePath ||
                    it.source == RecoveryCandidateSource.MEDIASTORE_PENDING ||
                    it.source == RecoveryCandidateSource.MEDIASTORE_TRASHED
            }
            val exportResult = manager.recoverToMusicFolder(targetSubset)

            assertEquals(4, exportResult.exportedCount)
            assertEquals(0, exportResult.failedCount)
            assertEquals(4, exportResult.exportedUris.size)
            assertEquals(4, fakeProvider.exportedRecords.size)
            assertTrue(fakeProvider.exportedRecords.all { it.relativePath == AudioRecoveryManager.RECOVERED_RELATIVE_PATH })
            assertTrue(fakeProvider.exportedRecords.all { it.isPending == 0 })

            // Verify exported bytes match original sources
            val exportedBackup = fakeProvider.exportedRecords.first { it.displayName.contains("bak_1000117573_lost_song") }
            assertArrayEquals(backupBytes, exportedBackup.file.readBytes())
            val exportedCache = fakeProvider.exportedRecords.first { it.displayName.contains("vplayer_tag_9988") }
            assertArrayEquals(cacheBytes, exportedCache.file.readBytes())

            // CRITICAL INVARIANT: source files in filesDir & cacheDir MUST STILL EXIST untouched!
            assertTrue("filesDir backup must never be deleted during recovery", backupFile.exists())
            assertArrayEquals(backupBytes, backupFile.readBytes())
            assertTrue("cacheDir temp file must never be deleted during recovery", cacheFile.exists())
            assertArrayEquals(cacheBytes, cacheFile.readBytes())

            exportTargetDir.listFiles()?.forEach { runCatching { it.delete() } }
        }

    @Test
    fun `exportEditBackupsToRecoveredFolder copies all backups including bak_1000132375 m4a preserves sources and is idempotent`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            context.getSharedPreferences("vplayer_backup_recovery_ledger", Context.MODE_PRIVATE)
                .edit().clear().commit()

            val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val m4aBytes = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'M'.code.toByte(), '4'.code.toByte(), 'A'.code.toByte(), ' '.code.toByte())
            val bakM4a = File(backupDir, "bak_1000132375_abc123.m4a").apply {
                writeBytes(m4aBytes)
                createdFiles.add(this)
            }
            val unknownBytes = "RAW_BACKUP_PAYLOAD_NO_EXT".toByteArray()
            val bakOther = File(backupDir, "bak_1000132376_raw.bin").apply {
                writeBytes(unknownBytes)
                createdFiles.add(this)
            }

            val exportTargetDir = File(context.filesDir, "recovered_auto_exports").apply { mkdirs() }
            val fakeProvider = RecoveryFakeMediaStoreProvider(
                pendingFile = bakM4a,
                trashedFile = bakOther,
                exportDir = exportTargetDir,
            )
            val info = ProviderInfo().apply {
                authority = MediaStore.AUTHORITY
                exported = true
            }
            fakeProvider.attachInfo(context, info)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, fakeProvider)

            val manager = AudioRecoveryManager(
                context = context,
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
            )

            // First launch exports both backups to Music/V-Player Recovered without deleting originals.
            val firstResult = manager.exportEditBackupsToRecoveredFolder()
            assertEquals(2, firstResult.exportedCount)
            assertEquals(0, firstResult.failedCount)
            assertEquals(2, fakeProvider.exportedRecords.size)
            assertTrue(fakeProvider.exportedRecords.all { it.relativePath == AudioRecoveryManager.RECOVERED_RELATIVE_PATH })
            assertTrue(fakeProvider.exportedRecords.all { it.isPending == 0 })

            val exportedM4a = fakeProvider.exportedRecords.first { it.displayName.contains("bak_1000132375_abc123") }
            assertTrue(exportedM4a.displayName.endsWith(".m4a"))
            assertArrayEquals(m4aBytes, exportedM4a.file.readBytes())
            val exportedOther = fakeProvider.exportedRecords.first { it.displayName.contains("bak_1000132376_raw") }
            assertArrayEquals(unknownBytes, exportedOther.file.readBytes())

            // Backups MUST still exist intact.
            assertTrue(bakM4a.exists())
            assertArrayEquals(m4aBytes, bakM4a.readBytes())
            assertTrue(bakOther.exists())
            assertArrayEquals(unknownBytes, bakOther.readBytes())

            // Second launch is idempotent — zero duplicates exported!
            val secondResult = manager.exportEditBackupsToRecoveredFolder()
            assertEquals(0, secondResult.exportedCount)
            assertEquals(0, secondResult.failedCount)
            assertEquals(2, fakeProvider.exportedRecords.size)

            exportTargetDir.listFiles()?.forEach { runCatching { it.delete() } }
        }

    @Test
    fun `deleting app backup or its exported copy removes filesDir backup and prevents re-export or re-scan`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            context.getSharedPreferences("vplayer_backup_recovery_ledger", Context.MODE_PRIVATE)
                .edit().clear().commit()

            val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val directBak = File(backupDir, "bak_20001_direct.mp3").apply {
                writeBytes("DIRECT_BACKUP_AUDIO".toByteArray())
                createdFiles.add(this)
            }
            val exportedBak = File(backupDir, "bak_20002_exported.mp3").apply {
                writeBytes("EXPORTED_BACKUP_AUDIO".toByteArray())
                createdFiles.add(this)
            }

            val exportTargetDir = File(context.noBackupFilesDir, "recovered_delete_ledger_exports").apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val fakeProvider = RecoveryFakeMediaStoreProvider(
                pendingFile = directBak,
                trashedFile = exportedBak,
                exportDir = exportTargetDir,
            )
            val info = ProviderInfo().apply {
                authority = MediaStore.AUTHORITY
                exported = true
            }
            fakeProvider.attachInfo(context, info)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, fakeProvider)

            val manager = AudioRecoveryManager(
                context = context,
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
            )

            // Export both backups first
            val firstExport = manager.exportEditBackupsToRecoveredFolder()
            assertEquals(2, firstExport.exportedCount)
            assertTrue(directBak.exists())
            assertTrue(exportedBak.exists())

            // 1. Delete the direct app backup file in filesDir
            val directDeleted = manager.markBackupDeletedAndRemoveFile(
                pathOrUri = "file://${directBak.absolutePath}",
                displayName = "bak_20001_direct.mp3",
            )
            assertTrue("Expected direct backup to be deleted from filesDir", directDeleted)
            assertTrue(!directBak.exists())

            // 2. Delete the exported MediaStore copy of the second backup
            val exportedRec = fakeProvider.exportedRecords.first { it.displayName.contains("bak_20002_exported") }
            val exportedUri = ContentUris.withAppendedId(
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                exportedRec.id,
            ).toString()
            manager.markMediaStoreDeletesForBackupLedger(
                listOf(
                    com.vplayer.core.data.model.MediaTrack(
                        id = exportedRec.id,
                        title = exportedRec.displayName.substringBeforeLast('.'),
                        artist = "",
                        album = "",
                        folderName = AudioRecoveryManager.RECOVERED_FOLDER_NAME,
                        folderPath = AudioRecoveryManager.RECOVERED_RELATIVE_PATH,
                        durationMs = 10_000L,
                        sizeBytes = exportedBak.length(),
                        mimeType = "audio/mpeg",
                        dateAddedSec = 100L,
                        contentUri = exportedUri,
                        albumArtUri = null,
                    ),
                ),
            )
            assertTrue("Expected source backup file in filesDir to be deleted when exported copy is permanently deleted", !exportedBak.exists())

            // Simulate backup files reappearing (e.g., same name/contents) and verify neither scan nor export recovers them.
            directBak.writeBytes("DIRECT_BACKUP_AUDIO".toByteArray())
            exportedBak.writeBytes("EXPORTED_BACKUP_AUDIO".toByteArray())
            val reScan = manager.scanRecoverableAudio()
            assertTrue(
                "Deleted backups must never reappear in scanRecoverableAudio()",
                reScan.none { it.displayName.contains("bak_20001_direct") || it.displayName.contains("bak_20002_exported") },
            )
            val reExport = manager.exportEditBackupsToRecoveredFolder()
            assertEquals("Deleted backups must never be re-exported", 0, reExport.exportedCount)

            exportTargetDir.listFiles()?.forEach { runCatching { it.delete() } }
        }

    @Test
    fun `exportEditBackupsToRecoveredFolder skips duplicate and deletes backup when original track exists and is readable`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            context.getSharedPreferences("vplayer_backup_recovery_ledger", Context.MODE_PRIVATE)
                .edit().clear().commit()

            val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val backupBytes = "ID3_INTACT_ORIGINAL_BACKUP".toByteArray()
            val intactBackup = File(backupDir, "bak_90001_intact.mp3").apply {
                writeBytes(backupBytes)
                createdFiles.add(this)
            }

            val originalFile = File(context.cacheDir, "orig_90001_intact.mp3").apply {
                writeBytes("ID3_INTACT_ORIGINAL_PAYLOAD".toByteArray())
                createdFiles.add(this)
            }
            val exportTargetDir = File(context.noBackupFilesDir, "recovered_intact_skip_exports").apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val fakeProvider = RecoveryFakeMediaStoreProvider(
                pendingFile = intactBackup,
                trashedFile = intactBackup,
                exportDir = exportTargetDir,
                originalTracks = mutableListOf(
                    RecoveryFakeMediaStoreProvider.OriginalTrackRecord(
                        id = 90001L,
                        displayName = "Original Intact.mp3",
                        relativePath = "Music/Telegram/",
                        file = originalFile,
                        sizeBytes = originalFile.length(),
                    ),
                ),
            )
            val info = ProviderInfo().apply {
                authority = MediaStore.AUTHORITY
                exported = true
            }
            fakeProvider.attachInfo(context, info)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, fakeProvider)

            val manager = AudioRecoveryManager(
                context = context,
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val result = manager.exportEditBackupsToRecoveredFolder()
            assertEquals("No duplicate should be exported when original is intact", 0, result.exportedCount)
            assertEquals(0, result.failedCount)
            assertTrue("No MediaStore record should be inserted for intact original", fakeProvider.exportedRecords.isEmpty())
            assertTrue("Backup should be deleted after original track is verified intact", !intactBackup.exists())

            exportTargetDir.listFiles()?.forEach { runCatching { it.delete() } }
        }

    @Test
    fun `exportEditBackupsToRecoveredFolder auto-recovers and preserves backup when original is empty zeroed trashed pending or unreadable`(): Unit =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            context.getSharedPreferences("vplayer_backup_recovery_ledger", Context.MODE_PRIVATE)
                .edit().clear().commit()

            val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME).apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val bakUnreadable = File(backupDir, "bak_91001_unreadable.mp3").apply {
                writeBytes("ID3_UNREADABLE_ORIG".toByteArray())
                createdFiles.add(this)
            }
            val bakZeroBytes = File(backupDir, "bak_91002_empty.mp3").apply {
                writeBytes("ID3_EMPTY_ORIG".toByteArray())
                createdFiles.add(this)
            }
            val bakAllZeroes = File(backupDir, "bak_91003_zeroed.mp3").apply {
                writeBytes("ID3_ZEROED_ORIG".toByteArray())
                createdFiles.add(this)
            }
            val bakTrashed = File(backupDir, "bak_91004_trashed.mp3").apply {
                writeBytes("ID3_TRASHED_ORIG".toByteArray())
                createdFiles.add(this)
            }
            val bakPending = File(backupDir, "bak_91005_pending.mp3").apply {
                writeBytes("ID3_PENDING_ORIG".toByteArray())
                createdFiles.add(this)
            }

            val emptyOrigFile = File(context.cacheDir, "orig_91002_empty.mp3").apply {
                writeBytes(ByteArray(0))
                createdFiles.add(this)
            }
            val zeroedOrigFile = File(context.cacheDir, "orig_91003_zeroed.mp3").apply {
                writeBytes(ByteArray(64))
                createdFiles.add(this)
            }
            val trashedOrigFile = File(context.cacheDir, "orig_91004_trashed.mp3").apply {
                writeBytes("ID3_TRASHED_BYTES".toByteArray())
                createdFiles.add(this)
            }
            val pendingOrigFile = File(context.cacheDir, "orig_91005_pending.mp3").apply {
                writeBytes("ID3_PENDING_BYTES".toByteArray())
                createdFiles.add(this)
            }

            val exportTargetDir = File(context.noBackupFilesDir, "recovered_corrupted_orig_exports").apply {
                mkdirs()
                listFiles()?.forEach { runCatching { it.delete() } }
            }
            val fakeProvider = RecoveryFakeMediaStoreProvider(
                pendingFile = bakPending,
                trashedFile = bakTrashed,
                exportDir = exportTargetDir,
                originalTracks = mutableListOf(
                    RecoveryFakeMediaStoreProvider.OriginalTrackRecord(
                        id = 91001L,
                        displayName = "unreadable.mp3",
                        relativePath = "Music/Telegram/",
                        file = null,
                        sizeBytes = 1024L,
                    ),
                    RecoveryFakeMediaStoreProvider.OriginalTrackRecord(
                        id = 91002L,
                        displayName = "empty.mp3",
                        relativePath = "Music/Telegram/",
                        file = emptyOrigFile,
                        sizeBytes = 0L,
                    ),
                    RecoveryFakeMediaStoreProvider.OriginalTrackRecord(
                        id = 91003L,
                        displayName = "zeroed.mp3",
                        relativePath = "Music/Telegram/",
                        file = zeroedOrigFile,
                        sizeBytes = 64L,
                    ),
                    RecoveryFakeMediaStoreProvider.OriginalTrackRecord(
                        id = 91004L,
                        displayName = "trashed.mp3",
                        relativePath = "Music/Telegram/",
                        file = trashedOrigFile,
                        sizeBytes = trashedOrigFile.length(),
                        isTrashed = 1,
                    ),
                    RecoveryFakeMediaStoreProvider.OriginalTrackRecord(
                        id = 91005L,
                        displayName = "pending.mp3",
                        relativePath = "Music/Telegram/",
                        file = pendingOrigFile,
                        sizeBytes = pendingOrigFile.length(),
                        isPending = 1,
                    ),
                ),
            )
            val info = ProviderInfo().apply {
                authority = MediaStore.AUTHORITY
                exported = true
            }
            fakeProvider.attachInfo(context, info)
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, fakeProvider)

            val manager = AudioRecoveryManager(
                context = context,
                contentResolver = context.contentResolver,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val result = manager.exportEditBackupsToRecoveredFolder()
            assertEquals("All 5 backups with broken/inactive originals must auto-recover", 5, result.exportedCount)
            assertEquals(0, result.failedCount)
            assertEquals(5, fakeProvider.exportedRecords.size)
            assertTrue("Backup for unreadable original must be preserved", bakUnreadable.exists())
            assertTrue("Backup for empty original must be preserved", bakZeroBytes.exists())
            assertTrue("Backup for zero-filled original must be preserved", bakAllZeroes.exists())
            assertTrue("Backup for trashed original must be preserved", bakTrashed.exists())
            assertTrue("Backup for pending original must be preserved", bakPending.exists())

            exportTargetDir.listFiles()?.forEach { runCatching { it.delete() } }
        }

    private class RecoveryFakeMediaStoreProvider(
        private val pendingFile: File,
        private val trashedFile: File,
        private val exportDir: File,
        private val originalTracks: MutableList<OriginalTrackRecord> = mutableListOf(),
    ) : ContentProvider() {

        data class OriginalTrackRecord(
            val id: Long,
            val displayName: String,
            val relativePath: String,
            val file: File?,
            val sizeBytes: Long,
            val isPending: Int = 0,
            val isTrashed: Int = 0,
        )

        data class ExportRecord(
            val id: Long,
            val file: File,
            val displayName: String,
            val relativePath: String,
            var isPending: Int,
        )

        val exportedRecords = mutableListOf<ExportRecord>()
        private var nextInsertId = 8000L

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val args = if (selection != null || selectionArgs != null) {
                Bundle().apply {
                    selection?.let { putString(ContentResolver.QUERY_ARG_SQL_SELECTION, it) }
                    selectionArgs?.let { putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, it) }
                }
            } else {
                null
            }
            return query(uri, projection, args, null)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            queryArgs: Bundle?,
            cancellationSignal: CancellationSignal?,
        ): Cursor {
            val cols = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.MIME_TYPE,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.RELATIVE_PATH,
                MediaStore.Audio.Media.IS_PENDING,
                MediaStore.Audio.Media.IS_TRASHED,
            )
            val cursor = MatrixCursor(cols)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && queryArgs != null) {
                if (queryArgs.getInt(MediaStore.QUERY_ARG_MATCH_PENDING, 0) == MediaStore.MATCH_ONLY) {
                    cursor.addRow(
                        arrayOf<Any>(
                            7001L,
                            ".pending-170000-pending_track.flac",
                            "audio/flac",
                            pendingFile.length(),
                            1_700_000L,
                            120_000L,
                            "Music/",
                            1,
                            0,
                        ),
                    )
                    return cursor
                }
                if (queryArgs.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED, 0) == MediaStore.MATCH_ONLY) {
                    cursor.addRow(
                        arrayOf<Any>(
                            7002L,
                            ".trashed-170000-trashed_track.ogg",
                            "audio/ogg",
                            trashedFile.length(),
                            1_700_000L,
                            90_000L,
                            "Music/",
                            0,
                            1,
                        ),
                    )
                    return cursor
                }
            }
            val requestedId = uri.lastPathSegment?.toLongOrNull()
                ?: queryArgs?.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)
                    ?.firstOrNull()
                    ?.toLongOrNull()
            if (requestedId != null) {
                originalTracks.firstOrNull { it.id == requestedId }?.let { rec ->
                    cursor.addRow(
                        arrayOf<Any>(
                            rec.id,
                            rec.displayName,
                            "audio/mpeg",
                            rec.sizeBytes,
                            1_700_000L,
                            120_000L,
                            rec.relativePath,
                            rec.isPending,
                            rec.isTrashed,
                        ),
                    )
                }
            }
            return cursor
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextInsertId++
            val name = values?.getAsString(MediaStore.Audio.Media.DISPLAY_NAME) ?: "recovered_$id.mp3"
            val relPath = values?.getAsString(MediaStore.Audio.Media.RELATIVE_PATH).orEmpty()
            val pending = values?.getAsInteger(MediaStore.Audio.Media.IS_PENDING) ?: 0
            val destFile = File(exportDir, "${id}_$name")
            exportedRecords.add(ExportRecord(id = id, file = destFile, displayName = name, relativePath = relPath, isPending = pending))
            return ContentUris.withAppendedId(uri, id)
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val id = uri.lastPathSegment?.toLongOrNull() ?: return 0
            val rec = exportedRecords.firstOrNull { it.id == id } ?: return 0
            values?.getAsInteger(MediaStore.Audio.Media.IS_PENDING)?.let { rec.isPending = it }
            return 1
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val id = uri.lastPathSegment?.toLongOrNull()
            val file = when (id) {
                7001L -> pendingFile
                7002L -> trashedFile
                else -> originalTracks.firstOrNull { it.id == id }?.file
                    ?: exportedRecords.firstOrNull { it.id == id }?.file
            } ?: throw java.io.FileNotFoundException("Missing $uri")
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, pfdMode)
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun getType(uri: Uri): String = "audio/mpeg"
    }
}
