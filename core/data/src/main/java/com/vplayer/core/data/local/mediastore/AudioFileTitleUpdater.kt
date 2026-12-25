package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class AudioFileEditFailureKind {
    EMPTY_NAME,
    UNSUPPORTED_FORMAT,
    PERMISSION_DENIED,
    IO_OR_VERIFICATION_FAILED,
}

sealed interface AudioFileUpdateResult {
    data class Success(
        val newTitle: String,
        val newFileName: String,
        val newSizeBytes: Long,
        val newDateModifiedSec: Long,
        val newContentUri: String,
    ) : AudioFileUpdateResult

    data class Failure(
        val kind: AudioFileEditFailureKind,
        val message: String,
        val cause: Throwable? = null,
    ) : AudioFileUpdateResult
}

/**
 * Safely updates an audio file's embedded `TITLE` metadata tag and filename:
 * 1. Copies original file to `cacheDir` temp + backup files off the Main thread.
 * 2. Edits `TITLE` via [AudioFileTagEditor] (TagLib for MP3/M4A/OPUS) on the temp copy.
 * 3. Verifies the edited temp copy works BEFORE touching the original file.
 * 4. Calls [beforeReplaceOriginal] (allowing active playback to close its FD cleanly).
 * 5. Replaces bytes & renames file avoiding collisions (never overwrites a sibling file).
 * 6. Rolls back from backup if replacement or rename fails, leaving the original file intact.
 */
@Singleton
class AudioFileTitleUpdater @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contentResolver: ContentResolver,
    private val tagEditor: AudioFileTagEditor,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun updateTitleAndFileName(
        track: MediaTrack,
        requestedTitle: String,
        beforeReplaceOriginal: suspend () -> Unit = {},
        onRollbackAfterPrepare: suspend () -> Unit = {},
    ): AudioFileUpdateResult = withContext(ioDispatcher) {
        val cleanTitle = requestedTitle.trim()
        if (cleanTitle.isEmpty()) {
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.EMPTY_NAME,
                message = "Requested title is blank",
            )
        }

        val sourceUri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
        if (sourceUri == null || sourceUri == Uri.EMPTY) {
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "Invalid content URI",
            )
        }

        val isSafTrack = track.source == MediaTrackSource.SAF_HIDDEN || !isMediaStoreUri(sourceUri)
        val snapshot = queryTrackFileSnapshot(sourceUri, track, isSafTrack)
        val currentFileName = snapshot.displayName.ifBlank { "${track.originalTitle.ifBlank { track.title }}" }

        if (!AudioFileNameUtils.isSupportedTagFormat(currentFileName, track.mimeType)) {
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.UNSUPPORTED_FORMAT,
                message = "Unsupported audio container for tagging",
            )
        }

        val ext = AudioFileNameUtils.extractExtension(currentFileName, track.mimeType)
        val tempSuffix = if (ext.isNotEmpty()) ".$ext" else ".tmp"
        val uid = UUID.randomUUID().toString()
        val workingFile = File(context.cacheDir, "vplayer_tag_work_$uid$tempSuffix")
        val backupFile = File(context.cacheDir, "vplayer_tag_bak_$uid$tempSuffix")

        var preparedForReplacement = false
        try {
            // Step 1: Copy original audio stream to working & backup temp files without high memory usage.
            val copiedBytes = copyUriToTempFiles(sourceUri, workingFile, backupFile)
            if (copiedBytes <= 0L || workingFile.length() <= 0L || backupFile.length() <= 0L) {
                return@withContext AudioFileUpdateResult.Failure(
                    kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                    message = "Failed to read original file into temporary workspace",
                )
            }

            // Step 2: Edit TITLE tag on temp copy AND verify tag + playability BEFORE touching original.
            when (val tagResult = tagEditor.writeTitleAndVerify(workingFile, cleanTitle, track.mimeType)) {
                is TagEditResult.Failure -> {
                    AppErrorLog.warn(
                        tag = "AudioFileTitleUpdater",
                        message = "Temp tag edit/verify aborted cleanly (original untouched): ${tagResult.reason}",
                        throwable = tagResult.cause,
                    )
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = if (tagResult.isUnsupportedFormat) {
                            AudioFileEditFailureKind.UNSUPPORTED_FORMAT
                        } else {
                            AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED
                        },
                        message = tagResult.reason,
                        cause = tagResult.cause,
                    )
                }

                is TagEditResult.Success -> Unit
            }

            // Step 3: Resolve collision-free filename in the same folder.
            val siblings = if (isSafTrack) {
                emptySet()
            } else {
                queryMediaStoreFolderSiblingNames(
                    trackId = track.id,
                    folderColumnValue = snapshot.folderColumnValue,
                )
            }
            val uniqueFileName = AudioFileNameUtils.resolveUniqueFileName(
                desiredTitle = cleanTitle,
                currentFileName = currentFileName,
                mimeType = track.mimeType,
                existingSiblingNames = siblings,
            )

            // Step 4: Ask active player (if currently playing this track) to release FD while keeping position.
            beforeReplaceOriginal()
            preparedForReplacement = true

            // Step 5: Write verified temp file to original URI; rollback from backup if anything fails.
            val writeOk = writeTempFileToUri(workingFile, sourceUri)
            if (!writeOk) {
                restoreBackup(backupFile, sourceUri)
                onRollbackAfterPrepare()
                return@withContext AudioFileUpdateResult.Failure(
                    kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                    message = "Failed to write verified audio bytes to destination URI",
                )
            }

            // Step 6: Update DISPLAY_NAME (filename) + MediaStore TITLE (or SAF renameDocument).
            val finalUri: Uri = if (isSafTrack) {
                if (!uniqueFileName.equals(currentFileName, ignoreCase = false)) {
                    val renamedUri = runCatching {
                        DocumentsContract.renameDocument(contentResolver, sourceUri, uniqueFileName)
                    }.getOrNull()
                    if (renamedUri == null) {
                        restoreBackup(backupFile, sourceUri)
                        onRollbackAfterPrepare()
                        return@withContext AudioFileUpdateResult.Failure(
                            kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                            message = "SAF renameDocument failed; restored original file",
                        )
                    }
                    renamedUri
                } else {
                    sourceUri
                }
            } else {
                val updated = updateMediaStoreMetadata(
                    uri = sourceUri,
                    newTitle = cleanTitle,
                    newDisplayName = uniqueFileName,
                )
                if (!updated) {
                    restoreBackup(backupFile, sourceUri)
                    onRollbackAfterPrepare()
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                        message = "MediaStore metadata/rename update failed; restored original file",
                    )
                }
                sourceUri
            }

            val updatedSnapshot = queryTrackFileSnapshot(finalUri, track, isSafTrack)
            val resolvedFileName = updatedSnapshot.displayName.ifBlank { uniqueFileName }
            val resolvedSize = updatedSnapshot.sizeBytes.takeIf { it > 0L } ?: workingFile.length()
            val resolvedDateModified = updatedSnapshot.dateModifiedSec.takeIf { it > 0L }
                ?: (System.currentTimeMillis() / 1_000L)

            AudioFileUpdateResult.Success(
                newTitle = cleanTitle,
                newFileName = resolvedFileName,
                newSizeBytes = resolvedSize,
                newDateModifiedSec = resolvedDateModified,
                newContentUri = finalUri.toString(),
            )
        } catch (sec: SecurityException) {
            if (preparedForReplacement) {
                restoreBackup(backupFile, sourceUri)
                onRollbackAfterPrepare()
            }
            AppErrorLog.warn("AudioFileTitleUpdater", "SecurityException updating file", sec)
            AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                message = sec.localizedMessage ?: "Write permission denied",
                cause = sec,
            )
        } catch (t: Throwable) {
            if (preparedForReplacement) {
                restoreBackup(backupFile, sourceUri)
                onRollbackAfterPrepare()
            }
            AppErrorLog.record("AudioFileTitleUpdater", "Failed to update audio file", t)
            AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = t.localizedMessage ?: t.javaClass.simpleName,
                cause = t,
            )
        } finally {
            runCatching { workingFile.delete() }
            runCatching { backupFile.delete() }
        }
    }

    private fun copyUriToTempFiles(
        sourceUri: Uri,
        workingFile: File,
        backupFile: File,
    ): Long {
        var total = 0L
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        contentResolver.openInputStream(sourceUri)?.use { input: InputStream ->
            FileOutputStream(workingFile).use { workOut ->
                FileOutputStream(backupFile).use { bakOut ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        workOut.write(buffer, 0, read)
                        bakOut.write(buffer, 0, read)
                        total += read
                    }
                    workOut.flush()
                    bakOut.flush()
                }
            }
        } ?: return -1L
        return total
    }

    private fun writeTempFileToUri(srcFile: File, destUri: Uri): Boolean {
        return runCatching {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            val pfd = contentResolver.openFileDescriptor(destUri, "wt")
            if (pfd != null) {
                pfd.use { descriptor ->
                    FileOutputStream(descriptor.fileDescriptor).use { out ->
                        FileInputStream(srcFile).use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                            }
                            out.flush()
                            runCatching { descriptor.fileDescriptor.sync() }
                        }
                    }
                }
                true
            } else {
                contentResolver.openOutputStream(destUri, "wt")?.use { out: OutputStream ->
                    FileInputStream(srcFile).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                        }
                        out.flush()
                    }
                } != null
            }
        }.onFailure { t ->
            AppErrorLog.warn("AudioFileTitleUpdater", "writeTempFileToUri failed for $destUri", t)
        }.getOrDefault(false)
    }

    private fun restoreBackup(backupFile: File, destUri: Uri) {
        if (!backupFile.exists() || backupFile.length() <= 0L) return
        runCatching { writeTempFileToUri(backupFile, destUri) }
            .onFailure { t -> AppErrorLog.record("AudioFileTitleUpdater", "Backup rollback failed", t) }
    }

    private fun updateMediaStoreMetadata(
        uri: Uri,
        newTitle: String,
        newDisplayName: String,
    ): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.TITLE, newTitle)
            put(MediaStore.Audio.Media.DISPLAY_NAME, newDisplayName)
        }
        return runCatching {
            contentResolver.update(uri, values, null, null) > 0
        }.onFailure { t ->
            AppErrorLog.warn("AudioFileTitleUpdater", "contentResolver.update failed for $uri", t)
        }.getOrDefault(false)
    }

    private fun queryMediaStoreFolderSiblingNames(
        trackId: Long,
        folderColumnValue: String?,
    ): Set<String> {
        val folderVal = folderColumnValue?.takeIf { it.isNotBlank() } ?: return emptySet()
        val collectionUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME)
        } else {
            @Suppress("DEPRECATION")
            arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DATA)
        }
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Audio.Media.RELATIVE_PATH} = ? AND ${MediaStore.Audio.Media._ID} != ?"
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Audio.Media.DATA} LIKE ? AND ${MediaStore.Audio.Media._ID} != ?"
        }
        val selectionArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(folderVal, trackId.toString())
        } else {
            val normalizedPrefix = folderVal.trimEnd('/') + "/"
            arrayOf("$normalizedPrefix%", trackId.toString())
        }
        val siblings = HashSet<String>()
        runCatching {
            contentResolver.query(collectionUri, projection, selection, selectionArgs, null)?.use { c ->
                val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val dataIdx = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    @Suppress("DEPRECATION")
                    c.getColumnIndex(MediaStore.Audio.Media.DATA)
                } else {
                    -1
                }
                while (c.moveToNext()) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && dataIdx >= 0) {
                        val path = c.getString(dataIdx).orEmpty()
                        val parent = path.substringBeforeLast('/', "")
                        if (parent != folderVal.trimEnd('/')) continue
                    }
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                        c.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let(siblings::add)
                    }
                }
            }
        }
        return siblings
    }

    private data class FileSnapshot(
        val displayName: String,
        val sizeBytes: Long,
        val dateModifiedSec: Long,
        val folderColumnValue: String?,
    )

    private fun queryTrackFileSnapshot(
        uri: Uri,
        fallbackTrack: MediaTrack,
        isSafTrack: Boolean,
    ): FileSnapshot {
        if (isSafTrack) {
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            runCatching {
                contentResolver.query(uri, projection, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                        val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        val name = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx).orEmpty() else ""
                        val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                        val modMs = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                        return FileSnapshot(
                            displayName = name,
                            sizeBytes = size,
                            dateModifiedSec = if (modMs > 0L) modMs / 1_000L else 0L,
                            folderColumnValue = null,
                        )
                    }
                }
            }
            return FileSnapshot("", fallbackTrack.sizeBytes, fallbackTrack.dateModifiedSec, null)
        }

        val folderCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Audio.Media.DATA
        }
        val projection = arrayOf(
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            folderCol,
        )
        runCatching {
            contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                    val modIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                    val folderIdx = c.getColumnIndex(folderCol)
                    val rawFolder = if (folderIdx >= 0 && !c.isNull(folderIdx)) c.getString(folderIdx) else null
                    val folderVal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        rawFolder
                    } else {
                        rawFolder?.substringBeforeLast('/', "")?.takeIf { it.isNotBlank() }
                    }
                    return FileSnapshot(
                        displayName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx).orEmpty() else "",
                        sizeBytes = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L,
                        dateModifiedSec = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L,
                        folderColumnValue = folderVal,
                    )
                }
            }
        }
        return FileSnapshot("", fallbackTrack.sizeBytes, fallbackTrack.dateModifiedSec, null)
    }

    private fun isMediaStoreUri(uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY

    companion object {
        private const val COPY_BUFFER_BYTES = 32 * 1024
    }
}
