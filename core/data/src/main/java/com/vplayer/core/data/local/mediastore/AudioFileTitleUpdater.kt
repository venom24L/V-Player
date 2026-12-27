package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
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
 * 1. Copies original audio into a persistent backup in `filesDir/vplayer_edit_backups`
 *    plus a working temp copy in `cacheDir` BEFORE any write or player release.
 * 2. Edits `TITLE` via [AudioFileTagEditor] on the working copy and verifies tags + playability.
 * 3. Resolves a collision-free filename preserving the original extension.
 * 4. Calls [beforeReplaceOriginal] (releasing active ExoPlayer FD while keeping playback state).
 * 5. Writes verified bytes into the SAME destination URI (never delete+insert) and updates `DISPLAY_NAME`/`TITLE`.
 * 6. Re-opens and verifies destination URI readability, size, and tags after write + rename.
 * 7. On any failure or post-write verification failure: restores from the `filesDir` backup,
 *    notifies [onRollbackAfterPrepare], and RETAINS the `filesDir` backup (never deletes before verified success).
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
            AppErrorLog.warn(TAG, "Aborted edit: requested title is blank for trackId=${track.id}")
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.EMPTY_NAME,
                message = "Requested title is blank",
            )
        }

        val sourceUri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
        if (sourceUri == null || sourceUri == Uri.EMPTY) {
            AppErrorLog.warn(TAG, "Aborted edit: invalid URI '${track.contentUri}' for trackId=${track.id}")
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "Invalid content URI",
            )
        }

        val isSafTrack = track.source == MediaTrackSource.SAF_HIDDEN || !isMediaStoreUri(sourceUri)
        val snapshot = queryTrackFileSnapshot(sourceUri, track, isSafTrack)
        val currentFileName = snapshot.displayName.ifBlank {
            track.originalTitle.ifBlank { track.title }
        }

        AppErrorLog.info(
            tag = TAG,
            message = "Start edit trackId=${track.id} currentFile='$currentFileName' requestedTitle='$cleanTitle' uri=$sourceUri saf=$isSafTrack",
        )

        if (!AudioFileNameUtils.isSupportedTagFormat(currentFileName, track.mimeType)) {
            AppErrorLog.warn(
                tag = TAG,
                message = "Unsupported format trackId=${track.id} file='$currentFileName' mime=${track.mimeType}",
            )
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.UNSUPPORTED_FORMAT,
                message = "Unsupported audio container for tagging",
            )
        }

        val ext = AudioFileNameUtils.extractExtension(currentFileName, track.mimeType)
        val tempSuffix = if (ext.isNotEmpty()) ".$ext" else ".tmp"
        val uid = UUID.randomUUID().toString()
        val workingFile = File(context.cacheDir, "vplayer_tag_work_$uid$tempSuffix")
        val backupDir = File(context.filesDir, BACKUP_DIR_NAME).apply { mkdirs() }
        val backupFile = File(backupDir, "bak_${track.id}_$uid$tempSuffix")

        var preparedForReplacement = false
        var postWriteVerified = false
        var renamedUri: Uri? = null

        try {
            // Step 1: Copy original audio stream into persistent filesDir backup + working temp file.
            val copiedBytes = copyUriToTempFiles(sourceUri, workingFile, backupFile)
            if (copiedBytes <= 0L || workingFile.length() <= 0L || backupFile.length() != copiedBytes) {
                AppErrorLog.record(
                    tag = TAG,
                    message = "Step 1 backup copy failed trackId=${track.id} copiedBytes=$copiedBytes workLen=${workingFile.length()} bakLen=${backupFile.length()}",
                )
                return@withContext AudioFileUpdateResult.Failure(
                    kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                    message = "Failed to copy original file into backup/working files",
                )
            }
            AppErrorLog.info(
                tag = TAG,
                message = "Step 1 OK: persistent backup created (${backupFile.absolutePath}, $copiedBytes bytes)",
            )

            // Step 2: Edit TITLE tag on working temp copy AND verify tag + playability BEFORE touching original.
            when (val tagResult = tagEditor.writeTitleAndVerify(workingFile, cleanTitle, track.mimeType)) {
                is TagEditResult.Failure -> {
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "Step 2 temp tag edit/verify aborted cleanly (original untouched): ${tagResult.reason}",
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
            val expectedWorkingSize = workingFile.length()
            AppErrorLog.info(
                tag = TAG,
                message = "Step 2 OK: tags written & verified on working copy ($expectedWorkingSize bytes)",
            )

            // Step 3: Resolve collision-free filename preserving extension in the same folder.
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
            AppErrorLog.info(
                tag = TAG,
                message = "Step 3 OK: resolved unique filename '$uniqueFileName' (old='$currentFileName', siblings=${siblings.size})",
            )

            // Step 4: Release active player FD cleanly before touching original URI.
            beforeReplaceOriginal()
            preparedForReplacement = true
            AppErrorLog.info(tag = TAG, message = "Step 4 OK: player prepared & released FD for trackId=${track.id}")

            // Step 5: Write verified working copy bytes into the SAME original URI (never delete+insert).
            val writtenBytes = writeTempFileToUri(workingFile, sourceUri)
            if (writtenBytes <= 0L || writtenBytes != expectedWorkingSize) {
                AppErrorLog.record(
                    tag = TAG,
                    message = "Step 5 write failed trackId=${track.id} written=$writtenBytes expected=$expectedWorkingSize; restoring backup",
                )
                restoreAndRevertMetadata(backupFile, sourceUri, currentFileName, track.originalTitle, isSafTrack)
                onRollbackAfterPrepare()
                return@withContext AudioFileUpdateResult.Failure(
                    kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                    message = "Failed to write verified audio bytes to destination URI",
                )
            }
            AppErrorLog.info(tag = TAG, message = "Step 5 OK: wrote $writtenBytes bytes to same URI $sourceUri")

            // Step 6: Update DISPLAY_NAME (preserving extension, never overwriting sibling) + MediaStore TITLE.
            val finalUri: Uri = if (isSafTrack) {
                if (!uniqueFileName.equals(currentFileName, ignoreCase = false)) {
                    val docRenamed = runCatching {
                        DocumentsContract.renameDocument(contentResolver, sourceUri, uniqueFileName)
                    }.onFailure { t ->
                        AppErrorLog.warn(TAG, "Step 6 SAF renameDocument exception", t)
                    }.getOrNull()
                    if (docRenamed == null) {
                        AppErrorLog.record(TAG, "Step 6 SAF rename failed; restoring from backup")
                        restoreAndRevertMetadata(backupFile, sourceUri, currentFileName, track.originalTitle, isSafTrack = true)
                        onRollbackAfterPrepare()
                        return@withContext AudioFileUpdateResult.Failure(
                            kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                            message = "SAF renameDocument failed; restored original file",
                        )
                    }
                    renamedUri = docRenamed
                    docRenamed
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
                    AppErrorLog.record(TAG, "Step 6 MediaStore rename/metadata update failed; restoring from backup")
                    restoreAndRevertMetadata(backupFile, sourceUri, currentFileName, track.originalTitle, isSafTrack = false)
                    onRollbackAfterPrepare()
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                        message = "MediaStore metadata/rename update failed; restored original file",
                    )
                }
                sourceUri
            }
            AppErrorLog.info(tag = TAG, message = "Step 6 OK: updated DISPLAY_NAME='$uniqueFileName' finalUri=$finalUri")

            // Step 7: Post-write verification on final destination URI BEFORE deleting backup!
            val verifyFailure = verifyFinalDestinationUri(
                finalUri = finalUri,
                expectedBytes = expectedWorkingSize,
                expectedTitle = cleanTitle,
                mimeType = track.mimeType,
            )
            if (verifyFailure != null) {
                AppErrorLog.record(
                    tag = TAG,
                    message = "Step 7 post-write verification FAILED ($verifyFailure) for finalUri=$finalUri; restoring backup and keeping backup file ${backupFile.absolutePath}",
                )
                restoreAndRevertMetadata(
                    backupFile = backupFile,
                    currentUri = finalUri,
                    originalFileName = currentFileName,
                    originalTitle = track.originalTitle.ifBlank { track.title },
                    isSafTrack = isSafTrack,
                    fallbackOriginalUri = sourceUri,
                )
                onRollbackAfterPrepare()
                return@withContext AudioFileUpdateResult.Failure(
                    kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                    message = "Post-write verification failed: $verifyFailure",
                )
            }

            postWriteVerified = true
            val updatedSnapshot = queryTrackFileSnapshot(finalUri, track, isSafTrack)
            val resolvedFileName = updatedSnapshot.displayName.ifBlank { uniqueFileName }
            val resolvedSize = updatedSnapshot.sizeBytes.takeIf { it > 0L } ?: expectedWorkingSize
            val resolvedDateModified = updatedSnapshot.dateModifiedSec.takeIf { it > 0L }
                ?: (System.currentTimeMillis() / 1_000L)

            AppErrorLog.info(
                tag = TAG,
                message = "Step 7 OK: post-write verify passed trackId=${track.id} finalName='$resolvedFileName' size=$resolvedSize uri=$finalUri",
            )

            AudioFileUpdateResult.Success(
                newTitle = cleanTitle,
                newFileName = resolvedFileName,
                newSizeBytes = resolvedSize,
                newDateModifiedSec = resolvedDateModified,
                newContentUri = finalUri.toString(),
            )
        } catch (sec: SecurityException) {
            if (preparedForReplacement) {
                restoreAndRevertMetadata(
                    backupFile = backupFile,
                    currentUri = renamedUri ?: sourceUri,
                    originalFileName = currentFileName,
                    originalTitle = track.originalTitle.ifBlank { track.title },
                    isSafTrack = isSafTrack,
                    fallbackOriginalUri = sourceUri,
                )
                onRollbackAfterPrepare()
            }
            AppErrorLog.warn(TAG, "SecurityException updating trackId=${track.id} (backup preserved=${backupFile.exists()})", sec)
            AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                message = sec.localizedMessage ?: "Write permission denied",
                cause = sec,
            )
        } catch (t: Throwable) {
            if (preparedForReplacement) {
                restoreAndRevertMetadata(
                    backupFile = backupFile,
                    currentUri = renamedUri ?: sourceUri,
                    originalFileName = currentFileName,
                    originalTitle = track.originalTitle.ifBlank { track.title },
                    isSafTrack = isSafTrack,
                    fallbackOriginalUri = sourceUri,
                )
                onRollbackAfterPrepare()
            }
            AppErrorLog.record(TAG, "Failed updating trackId=${track.id} (backup preserved=${backupFile.exists()})", t)
            AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = t.localizedMessage ?: t.javaClass.simpleName,
                cause = t,
            )
        } finally {
            if (postWriteVerified) {
                // Only remove temporary working/backup files AFTER post-write verification succeeds.
                runCatching { workingFile.delete() }
                runCatching { backupFile.delete() }
                AppErrorLog.info(TAG, "Step 8 OK: post-write verified; removed filesDir backup & cache working file")
            } else if (!preparedForReplacement) {
                // Aborted cleanly before touching the original file.
                runCatching { workingFile.delete() }
                runCatching { backupFile.delete() }
            } else {
                // Original was touched and post-write verification did NOT pass: keep backup & temp for recovery!
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Preserving backup (${backupFile.absolutePath}) and working copy (${workingFile.absolutePath}) because post-write verification did not succeed",
                )
            }
        }
    }

    private fun verifyFinalDestinationUri(
        finalUri: Uri,
        expectedBytes: Long,
        expectedTitle: String,
        mimeType: String,
    ): String? {
        val streamReadBytes = runCatching {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var total = 0L
            contentResolver.openInputStream(finalUri)?.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                }
            } ?: return@runCatching -1L
            total
        }.onFailure { t ->
            AppErrorLog.warn(TAG, "openInputStream failed during post-write verification for $finalUri", t)
        }.getOrDefault(-1L)

        if (streamReadBytes <= 0L) {
            return "Destination URI unreadable or empty (readBytes=$streamReadBytes)"
        }
        if (expectedBytes > 0L && streamReadBytes != expectedBytes) {
            return "Byte count mismatch after write (expected=$expectedBytes actual=$streamReadBytes)"
        }

        return when (val verify = tagEditor.verifyDestinationUri(
            context = context,
            contentResolver = contentResolver,
            uri = finalUri,
            expectedTitle = expectedTitle,
            mimeType = mimeType,
        )) {
            is TagEditResult.Success -> null
            is TagEditResult.Failure -> verify.reason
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

    private fun writeTempFileToUri(srcFile: File, destUri: Uri): Long {
        return runCatching {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            val pfd = runCatching { contentResolver.openFileDescriptor(destUri, "rwt") }.getOrNull()
                ?: runCatching { contentResolver.openFileDescriptor(destUri, "wt") }.getOrNull()
            if (pfd != null) {
                var written = 0L
                pfd.use { descriptor ->
                    FileOutputStream(descriptor.fileDescriptor).use { out ->
                        FileInputStream(srcFile).use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                                written += read
                            }
                            out.flush()
                            runCatching { descriptor.fileDescriptor.sync() }
                        }
                    }
                }
                written
            } else {
                var written = 0L
                contentResolver.openOutputStream(destUri, "wt")?.use { out: OutputStream ->
                    FileInputStream(srcFile).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            written += read
                        }
                        out.flush()
                    }
                } ?: return@runCatching -1L
                written
            }
        }.onFailure { t ->
            AppErrorLog.warn(TAG, "writeTempFileToUri failed for $destUri", t)
        }.getOrDefault(-1L)
    }

    private fun restoreAndRevertMetadata(
        backupFile: File,
        currentUri: Uri,
        originalFileName: String,
        originalTitle: String,
        isSafTrack: Boolean,
        fallbackOriginalUri: Uri = currentUri,
    ) {
        if (!backupFile.exists() || backupFile.length() <= 0L) {
            AppErrorLog.record(TAG, "Cannot restore backup: backup missing or empty at ${backupFile.absolutePath}")
            return
        }
        val restoredBytes = writeTempFileToUri(backupFile, currentUri)
        val restoredTargetUri = if (restoredBytes > 0L) {
            currentUri
        } else if (fallbackOriginalUri != currentUri && writeTempFileToUri(backupFile, fallbackOriginalUri) > 0L) {
            fallbackOriginalUri
        } else {
            null
        }
        if (restoredTargetUri == null) {
            AppErrorLog.record(TAG, "Backup restoration write failed for uri=$currentUri; backup kept at ${backupFile.absolutePath}")
            return
        }

        if (isSafTrack) {
            if (originalFileName.isNotBlank()) {
                runCatching {
                    DocumentsContract.renameDocument(contentResolver, restoredTargetUri, originalFileName)
                }
            }
        } else {
            if (originalFileName.isNotBlank() || originalTitle.isNotBlank()) {
                val values = ContentValues().apply {
                    if (originalTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, originalTitle)
                    if (originalFileName.isNotBlank()) put(MediaStore.Audio.Media.DISPLAY_NAME, originalFileName)
                }
                runCatching { contentResolver.update(restoredTargetUri, values, null, null) }
            }
        }
        AppErrorLog.info(TAG, "Backup restored successfully to $restoredTargetUri")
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
            AppErrorLog.warn(TAG, "contentResolver.update failed for $uri", t)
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
        private const val TAG = "AudioFileTitleUpdater"
        const val BACKUP_DIR_NAME = "vplayer_edit_backups"
        private const val COPY_BUFFER_BYTES = 32 * 1024
    }
}
