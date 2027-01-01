package com.vplayer.core.data.local.mediastore

import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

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
        val newTrackId: Long = -1L,
    ) : AudioFileUpdateResult

    data class Failure(
        val kind: AudioFileEditFailureKind,
        val message: String,
        val cause: Throwable? = null,
        val recoverableIntentSender: IntentSender? = null,
        val permissionTargetUri: String? = null,
        val backupFilePath: String? = null,
        val pendingMetadataValues: ContentValues? = null,
        val pendingDateModifiedSec: Long = 0L,
        val pendingDateAddedSec: Long = 0L,
        val pendingExpectedTitle: String = "",
        val pendingExpectedFileName: String = "",
        val pendingExpectedSizeBytes: Long = 0L,
        val pendingClearIsPending: Boolean = false,
        val pendingWorkingFilePath: String? = null,
        val pendingBeforeLastModifiedMs: Long = 0L,
        val pendingCandidatePaths: List<String> = emptyList(),
        val pendingWriteBeforeCommit: Boolean = false,
    ) : AudioFileUpdateResult
}

/**
 * Safely updates an audio file's embedded `TITLE` metadata tag and filename:
 * 1. Captures volume, `RELATIVE_PATH`, `DATA` (if available), `DISPLAY_NAME`, and size BEFORE any edit.
 * 2. Copies original audio into a persistent backup in `filesDir/vplayer_edit_backups`
 *    plus a working temp copy in `cacheDir` BEFORE any write or player release.
 * 3. Edits `TITLE` via [AudioFileTagEditor] on the working copy and verifies tags + playability.
 * 4. Resolves a collision-free filename preserving the original extension.
 * 5. Calls [beforeReplaceOriginal] (releasing active ExoPlayer FD while keeping playback state).
 * 6. Writes verified bytes into the SAME destination URI (never delete+insert) and updates `DISPLAY_NAME`/`TITLE`.
 * 7. After rename, does NOT assume the old URI remains valid: resolves by `RELATIVE_PATH` + `DISPLAY_NAME`,
 *    then awaits `MediaScannerConnection.scanFile`, and if still missing recreates via `MediaStore.insert`.
 * 8. Re-opens and verifies the resolved destination URI readability, size, and tags.
 * 9. On any failure: rolls back WITHOUT relying on the old URI (resolves existing URI / folder query /
 *    MediaScanner / `MediaStore.insert` from backup), notifies [onRollbackAfterPrepare], and RETAINS the backup.
 */
@Singleton
class AudioFileTitleUpdater @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contentResolver: ContentResolver,
    private val tagEditor: AudioFileTagEditor,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /** Optional test hook replacing [MediaScannerConnection.scanFile] in unit/Robolectric tests. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    var mediaScannerOverride: (suspend (String, String?) -> Uri?)? = null

    /** Optional test hook replacing [MediaStore.createWriteRequest] in unit/Robolectric tests. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    var writeRequestIntentSenderOverride: ((Uri) -> IntentSender?)? = null

    /** Optional test hook overriding [AudioWriteRequestHelper.hasWritePermission] in unit/Robolectric tests. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    var hasWritePermissionOverride: ((Uri) -> Boolean)? = null

    suspend fun updateTitleAndFileName(
        track: MediaTrack,
        requestedTitle: String,
        beforeReplaceOriginal: suspend () -> Unit = {},
        onRollbackAfterPrepare: suspend () -> Unit = {},
        coverEdit: AudioCoverEdit = AudioCoverEdit.Keep,
        lyricsEdit: AudioLyricsEdit = AudioLyricsEdit.Keep,
        renameFile: Boolean = false,
        writePermissionGranted: Boolean = false,
    ): AudioFileUpdateResult = withContext(ioDispatcher) {
        val cleanTitle = requestedTitle.trim()
        val hasCoverEdit = coverEdit !is AudioCoverEdit.Keep
        val hasLyricsEdit = lyricsEdit !is AudioLyricsEdit.Keep
        if (cleanTitle.isEmpty() && !hasCoverEdit && !hasLyricsEdit) {
            AppErrorLog.warn(TAG, "Aborted edit: requested title is blank for trackId=${track.id}")
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.EMPTY_NAME,
                message = "Requested title is blank",
            )
        }

        val rawSourceUri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
        if (rawSourceUri == null || rawSourceUri == Uri.EMPTY) {
            AppErrorLog.warn(TAG, "Aborted edit: invalid URI '${track.contentUri}' for trackId=${track.id}")
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "Invalid content URI",
            )
        }

        val isSafTrack = track.source == MediaTrackSource.SAF_HIDDEN || !isMediaStoreUri(rawSourceUri)
        // Always normalize generic `media/external/audio/media/<id>` to the canonical
        // `media/external_primary/audio/media/<id>` URI so reads, IS_PENDING, writes,
        // contentResolver.update, DATE_MODIFIED restore, and consent grants share ONE URI.
        val sourceUri = if (isSafTrack) {
            rawSourceUri
        } else {
            AudioWriteRequestHelper.toCanonicalAudioUri(rawSourceUri)
        }
        val snapshot = queryTrackFileSnapshot(sourceUri, track, isSafTrack)
        val currentFileName = snapshot.displayName
            .ifBlank { snapshot.dataPath?.substringAfterLast('/')?.takeIf { it.isNotBlank() }.orEmpty() }
            .ifBlank { track.originalTitle.ifBlank { track.title } }
        val effectiveTitle = cleanTitle.ifBlank {
            track.originalTitle.ifBlank { track.title.ifBlank { currentFileName.substringBeforeLast('.') } }
        }
        val savedVolumeName = if (isSafTrack) null else snapshot.volumeName ?: resolveVolumeName(sourceUri)
        val savedRelativePath = snapshot.relativePath
        val savedSizeBytes = snapshot.sizeBytes.takeIf { it > 0L } ?: track.sizeBytes

        val beforeMediaStoreId = if (isSafTrack) track.id else (parseMediaStoreId(sourceUri) ?: track.id)
        val beforeDateAddedSec = snapshot.dateAddedSec.takeIf { it > 0L } ?: track.dateAddedSec
        val beforeDateModifiedSec = snapshot.dateModifiedSec.takeIf { it > 0L } ?: track.dateModifiedSec
        val beforeFilePath = if (isSafTrack) {
            null
        } else {
            snapshot.dataPath?.takeIf { runCatching { File(it).exists() }.getOrDefault(false) }
                ?: deriveAbsolutePath(snapshot, currentFileName)
        }
        val beforeLastModifiedMs = beforeFilePath
            ?.let(::File)
            ?.takeIf { runCatching { it.exists() }.getOrDefault(false) }
            ?.let { runCatching { it.lastModified() }.getOrDefault(0L) }
            ?.takeIf { it > 0L }
            ?: (beforeDateModifiedSec * 1_000L).takeIf { it > 0L }
            ?: 0L

        AppErrorLog.info(
            tag = TAG,
            message = "Start edit trackId=${track.id} currentFile='$currentFileName' requestedTitle='$effectiveTitle' " +
                "renameFile=$renameFile coverEdit=${coverEdit.javaClass.simpleName} lyricsEdit=${lyricsEdit.javaClass.simpleName} " +
                "uri=$sourceUri saf=$isSafTrack volume=$savedVolumeName " +
                "relPath='$savedRelativePath' dataPath='${snapshot.dataPath.orEmpty()}' size=$savedSizeBytes",
        )
        AppErrorLog.info(
            tag = TAG,
            message = "BEFORE edit trackId=${track.id} mediaStoreId=$beforeMediaStoreId " +
                "dateAddedSec=$beforeDateAddedSec dateModifiedSec=$beforeDateModifiedSec " +
                "fileLastModifiedMs=$beforeLastModifiedMs displayName='$currentFileName' renameFile=$renameFile",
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

        // Proactive MediaStore.createWriteRequest BEFORE writing any bytes on Android 11–15+.
        // On Android 15, contentResolver.update can return 0 rows silently without throwing
        // RecoverableSecurityException when per-URI write consent was not proactively granted.
        val hasExistingWritePermission = hasWritePermissionOverride?.invoke(sourceUri)
            ?: AudioWriteRequestHelper.hasWritePermission(context, sourceUri)
        if (
            !isSafTrack &&
            !writePermissionGranted &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            !hasExistingWritePermission
        ) {
            val proactiveSender = writeRequestIntentSenderOverride?.invoke(sourceUri)
                ?: AudioWriteRequestHelper.createWritePendingIntent(context, sourceUri)?.intentSender
            if (proactiveSender != null) {
                val proactiveTargetFileName = if (!renameFile || cleanTitle.isEmpty()) {
                    currentFileName
                } else {
                    val siblings = queryMediaStoreFolderSiblingNames(
                        trackId = track.id,
                        folderColumnValue = snapshot.folderColumnValue,
                        volumeName = savedVolumeName,
                        snapshot = snapshot,
                        excludeDisplayName = currentFileName,
                    )
                    AudioFileNameUtils.resolveUniqueFileName(
                        desiredTitle = cleanTitle,
                        currentFileName = currentFileName,
                        mimeType = track.mimeType,
                        existingSiblingNames = siblings,
                    )
                }
                val proactiveValues = ContentValues().apply {
                    if (effectiveTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, effectiveTitle)
                    if (renameFile && !proactiveTargetFileName.equals(currentFileName, ignoreCase = false)) {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, proactiveTargetFileName)
                    }
                    if (beforeDateAddedSec > 0L) put(MediaStore.Audio.Media.DATE_ADDED, beforeDateAddedSec)
                }
                val candidatePaths = listOfNotNull(
                    snapshot.dataPath,
                    deriveAbsolutePath(snapshot, currentFileName),
                    beforeFilePath,
                ).distinct()
                AppErrorLog.info(
                    tag = TAG,
                    message = "Proactive MediaStore.createWriteRequest before write for trackId=$beforeMediaStoreId uri=$sourceUri dateMod=$beforeDateModifiedSec",
                )
                return@withContext AudioFileUpdateResult.Failure(
                    kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                    message = "Write permission required before editing $sourceUri",
                    recoverableIntentSender = proactiveSender,
                    permissionTargetUri = sourceUri.toString(),
                    pendingMetadataValues = proactiveValues,
                    pendingDateModifiedSec = beforeDateModifiedSec,
                    pendingDateAddedSec = beforeDateAddedSec,
                    pendingExpectedTitle = effectiveTitle,
                    pendingExpectedFileName = proactiveTargetFileName,
                    pendingBeforeLastModifiedMs = beforeLastModifiedMs,
                    pendingCandidatePaths = candidatePaths,
                    pendingWriteBeforeCommit = true,
                )
            }
            AppErrorLog.warn(
                tag = TAG,
                message = "Proactive createWriteRequest returned null for $sourceUri; proceeding with guarded write/update",
            )
        }

        val ext = AudioFileNameUtils.extractExtension(currentFileName, track.mimeType)
        val tempSuffix = if (ext.isNotEmpty()) ".$ext" else ".tmp"
        val uid = UUID.randomUUID().toString()
        val workingFile = File(context.cacheDir, "vplayer_tag_work_$uid$tempSuffix")
        val backupDir = File(context.filesDir, BACKUP_DIR_NAME).apply { mkdirs() }
        val backupFile = File(backupDir, "bak_${track.id}_$uid$tempSuffix")

        var preparedForReplacement = false
        var originalPossiblyModified = false
        var metadataUpdatedBeforeWrite = false
        var renameCommitted = false
        var markedPending = false
        var postWriteVerified = false
        var keepPendingArtifactsForRetry = false
        var keepArtifactsOnFailure = false
        var renamedUri: Uri? = null
        var attemptedFileName = currentFileName
        var shouldRename = false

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
                message = "Step 1 OK: persistent backup created (${backupFile.absolutePath}, $copiedBytes bytes, originalSize=$savedSizeBytes)",
            )

            // Step 2: Edit TITLE tag and/or embedded cover picture on working temp copy AND verify BEFORE touching original.
            val beforeCustom1Snapshot = Mp4Custom1AtomEditor.read(workingFile)
            if (beforeCustom1Snapshot != null) {
                AppErrorLog.info(
                    tag = TAG,
                    message = "Step 2 CUSTOM1 before tag write: mean='${beforeCustom1Snapshot.mean}' " +
                        "name='${beforeCustom1Snapshot.name}' oldMetaLastModified=${beforeCustom1Snapshot.metaLastModified} " +
                        "oldMetaCoverLastModified=${beforeCustom1Snapshot.metaCoverLastModified} " +
                        "oldJson='${beforeCustom1Snapshot.rawJson}'",
                )
            }
            val tagResult = tagEditor.writeTagsAndVerify(
                tempFile = workingFile,
                newTitle = cleanTitle.ifBlank { null },
                mimeType = track.mimeType,
                coverEdit = coverEdit,
                lyricsEdit = lyricsEdit,
            )
            val verifiedTagTitle = when (tagResult) {
                is TagEditResult.Failure -> {
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "Step 2 temp tag/picture edit aborted cleanly (original untouched): ${tagResult.reason}",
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

                is TagEditResult.Success -> tagResult.verifiedTitle
            }

            // Step 2b: Directly update MP4/M4A freeform atom mean="com.apple.iTunes" name="CUSTOM1"
            // (TagLib's PropertyMap does not expose arbitrary ----:com.apple.iTunes:* atoms) and verify
            // by re-reading the file that metaLastModified (and metaCoverLastModified if cover changed)
            // actually changed. Never adds the atom if missing.
            val custom1UpdateResult = Mp4Custom1AtomEditor.updateAndVerify(
                file = workingFile,
                coverChanged = hasCoverEdit,
                nowMs = System.currentTimeMillis(),
                expectedOldSnapshot = beforeCustom1Snapshot,
            )
            when (custom1UpdateResult) {
                Mp4Custom1AtomEditor.UpdateResult.NotApplicableOrMissing -> Unit
                is Mp4Custom1AtomEditor.UpdateResult.Updated -> {
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Step 2 CUSTOM1 OK: mean='${custom1UpdateResult.mean}' name='${custom1UpdateResult.name}' " +
                            "oldMetaLastModified=${custom1UpdateResult.oldMetaLastModified} -> " +
                            "newMetaLastModified=${custom1UpdateResult.newMetaLastModified} " +
                            "oldMetaCoverLastModified=${custom1UpdateResult.oldMetaCoverLastModified} -> " +
                            "newMetaCoverLastModified=${custom1UpdateResult.newMetaCoverLastModified} " +
                            "coverChanged=${custom1UpdateResult.coverChanged}",
                    )
                }
                is Mp4Custom1AtomEditor.UpdateResult.Failed -> {
                    AppErrorLog.record(
                        tag = TAG,
                        message = "Step 2 CUSTOM1 FAILED (original untouched): ${custom1UpdateResult.reason}",
                        throwable = custom1UpdateResult.cause,
                    )
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                        message = custom1UpdateResult.reason,
                        cause = custom1UpdateResult.cause,
                    )
                }
            }

            val expectedWorkingSize = workingFile.length()
            AppErrorLog.info(
                tag = TAG,
                message = "Step 2 OK: tags/picture written & verified on working copy ($expectedWorkingSize bytes)",
            )

            // Step 3: Preserve DISPLAY_NAME unless explicit file rename is requested;
            // when renaming, resolve a collision-free filename preserving extension in the same folder.
            val uniqueFileName = if (!renameFile || cleanTitle.isEmpty()) {
                currentFileName
            } else {
                val siblings = if (isSafTrack) {
                    emptySet()
                } else {
                    queryMediaStoreFolderSiblingNames(
                        trackId = track.id,
                        folderColumnValue = snapshot.folderColumnValue,
                        volumeName = savedVolumeName,
                        snapshot = snapshot,
                        excludeDisplayName = currentFileName,
                    )
                }
                AudioFileNameUtils.resolveUniqueFileName(
                    desiredTitle = cleanTitle,
                    currentFileName = currentFileName,
                    mimeType = track.mimeType,
                    existingSiblingNames = siblings,
                )
            }
            shouldRename = renameFile && !uniqueFileName.equals(currentFileName, ignoreCase = false)
            attemptedFileName = uniqueFileName
            AppErrorLog.info(
                tag = TAG,
                message = "Step 3 OK: resolved filename '$uniqueFileName' (old='$currentFileName', renameFile=$renameFile, shouldRename=$shouldRename)",
            )

            // Step 4: Release active player FD cleanly before touching original URI.
            beforeReplaceOriginal()
            preparedForReplacement = true
            AppErrorLog.info(tag = TAG, message = "Step 4 OK: player prepared & released FD for trackId=${track.id}")

            // Step 5: Decide if file bytes need rewriting.
            val contentBytesChanged = coverEdit !is AudioCoverEdit.Keep ||
                lyricsEdit !is AudioLyricsEdit.Keep ||
                !areFilesByteIdentical(backupFile, workingFile)

            // Step 5 (MediaStore — Android 15 safe order): UPDATE MediaStore BEFORE openFileDescriptor("w")!
            // On Android 15 (SDK 35), contentResolver.update() after openFileDescriptor("w") returns 0 rows
            // silently, whereas update-before-write returns rows > 0 reliably on the exact same URI.
            var finalUri: Uri = sourceUri
            if (!isSafTrack) {
                val candidatePaths = listOfNotNull(
                    snapshot.dataPath,
                    deriveAbsolutePath(snapshot, uniqueFileName),
                    deriveAbsolutePath(snapshot, currentFileName),
                    beforeFilePath,
                ).distinct()

                if (!shouldRename) {
                    // For renameFile=false: never touch IS_PENDING and never pre-update MediaStore.
                    // Write bytes in place to the same URI, fsync+close, set lastModified=now,
                    // scanFile on the real path, then verify MediaStore TITLE matches the file tag.
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Step 5 (in-place, no IS_PENDING): skipping pre-write MediaStore update for trackId=${track.id} uri=$sourceUri renameFile=$renameFile",
                    )
                } else {
                    // Rename updates DISPLAY_NAME only and NEVER puts an existing (or non-owned) file into IS_PENDING=1.
                    val updateOutcome = updateDisplayNameOnlyOutcome(
                        uri = sourceUri,
                        newDisplayName = uniqueFileName,
                    )
                    if (updateOutcome is MetadataUpdateOutcome.SecurityFailure) {
                        AppErrorLog.warn(
                            tag = TAG,
                            message = "Step 5 (update-before-write) rename hit fallback SecurityException for $sourceUri; file NOT written",
                            throwable = updateOutcome.error,
                        )
                        clearPendingIfRowPending(sourceUri)
                        val recoverableSender = extractRecoverableIntentSender(updateOutcome.error, sourceUri)
                        keepPendingArtifactsForRetry = true
                        keepArtifactsOnFailure = true
                        onRollbackAfterPrepare()
                        val retryValues = ContentValues().apply {
                            if (effectiveTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, effectiveTitle)
                            put(MediaStore.Audio.Media.DISPLAY_NAME, uniqueFileName)
                            if (beforeDateAddedSec > 0L) put(MediaStore.Audio.Media.DATE_ADDED, beforeDateAddedSec)
                        }
                        return@withContext AudioFileUpdateResult.Failure(
                            kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                            message = updateOutcome.error.localizedMessage ?: "Write permission denied during rename",
                            cause = updateOutcome.error,
                            recoverableIntentSender = recoverableSender,
                            permissionTargetUri = sourceUri.toString(),
                            backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                            pendingMetadataValues = retryValues,
                            pendingDateModifiedSec = beforeDateModifiedSec,
                            pendingDateAddedSec = beforeDateAddedSec,
                            pendingExpectedTitle = effectiveTitle,
                            pendingExpectedFileName = uniqueFileName,
                            pendingExpectedSizeBytes = expectedWorkingSize,
                            pendingClearIsPending = false,
                            pendingWorkingFilePath = if (workingFile.exists()) workingFile.absolutePath else null,
                            pendingBeforeLastModifiedMs = beforeLastModifiedMs,
                            pendingCandidatePaths = candidatePaths,
                            pendingWriteBeforeCommit = true,
                        )
                    }
                    if (updateOutcome == MetadataUpdateOutcome.ZeroRows) {
                        AppErrorLog.record(TAG, "Step 5 (update-before-write) rename returned 0 rows; checking if rename actually moved the URI")
                        val oldStillReadable = isUriReadable(sourceUri)
                        val oldSnap = if (oldStillReadable) queryTrackFileSnapshotOrNull(sourceUri) else null
                        val oldStillHasOriginalName = oldStillReadable &&
                            oldSnap != null &&
                            oldSnap.displayName.isNotBlank() &&
                            !oldSnap.displayName.equals(uniqueFileName, ignoreCase = true)
                        val maybeMoved = if (oldStillHasOriginalName) {
                            queryMediaStoreUriByFolderAndName(
                                volumeName = savedVolumeName,
                                relativePath = snapshot.relativePath,
                                folderColumnValue = snapshot.folderColumnValue,
                                displayName = uniqueFileName,
                                includePending = true,
                                expectedSizeBytes = savedSizeBytes,
                            )?.takeIf { isUriReadable(it) }
                        } else if (!oldStillReadable) {
                            resolvePostRenameMediaStoreUri(
                                oldUri = sourceUri,
                                volumeName = savedVolumeName,
                                snapshot = snapshot,
                                targetDisplayName = uniqueFileName,
                                mimeType = track.mimeType,
                                workingFileForInsertFallback = null,
                                targetTitle = effectiveTitle,
                                expectedSizeBytes = savedSizeBytes,
                            )
                        } else {
                            null
                        }
                        if (maybeMoved == null) {
                            clearPendingIfRowPending(sourceUri)
                            keepArtifactsOnFailure = true
                            onRollbackAfterPrepare()
                            val retryConsentSender = if (!writePermissionGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                writeRequestIntentSenderOverride?.invoke(sourceUri)
                                    ?: AudioWriteRequestHelper.createWritePendingIntent(context, sourceUri)?.intentSender
                            } else {
                                null
                            }
                            if (retryConsentSender != null) {
                                val retryValues = ContentValues().apply {
                                    if (effectiveTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, effectiveTitle)
                                    put(MediaStore.Audio.Media.DISPLAY_NAME, uniqueFileName)
                                    if (beforeDateAddedSec > 0L) put(MediaStore.Audio.Media.DATE_ADDED, beforeDateAddedSec)
                                }
                                return@withContext AudioFileUpdateResult.Failure(
                                    kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                                    message = "MediaStore rename update returned 0 rows on $sourceUri; write consent required",
                                    recoverableIntentSender = retryConsentSender,
                                    permissionTargetUri = sourceUri.toString(),
                                    backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                                    pendingMetadataValues = retryValues,
                                    pendingDateModifiedSec = beforeDateModifiedSec,
                                    pendingDateAddedSec = beforeDateAddedSec,
                                    pendingExpectedTitle = effectiveTitle,
                                    pendingExpectedFileName = uniqueFileName,
                                    pendingExpectedSizeBytes = expectedWorkingSize,
                                    pendingClearIsPending = false,
                                    pendingWorkingFilePath = if (workingFile.exists()) workingFile.absolutePath else null,
                                    pendingBeforeLastModifiedMs = beforeLastModifiedMs,
                                    pendingCandidatePaths = candidatePaths,
                                    pendingWriteBeforeCommit = true,
                                )
                            }
                            return@withContext AudioFileUpdateResult.Failure(
                                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                                message = "MediaStore metadata/rename update returned 0 rows before write on $sourceUri",
                                backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                                pendingWorkingFilePath = if (workingFile.exists()) workingFile.absolutePath else null,
                            )
                        }
                        renameCommitted = true
                        renamedUri = maybeMoved
                        finalUri = maybeMoved
                    } else {
                        renameCommitted = true
                        val resolvedAfterRename = resolvePostRenameMediaStoreUri(
                            oldUri = sourceUri,
                            volumeName = savedVolumeName,
                            snapshot = snapshot,
                            targetDisplayName = uniqueFileName,
                            mimeType = track.mimeType,
                            workingFileForInsertFallback = null,
                            targetTitle = effectiveTitle,
                            expectedSizeBytes = savedSizeBytes,
                        )
                        if (resolvedAfterRename == null) {
                            AppErrorLog.record(
                                tag = TAG,
                                message = "Step 5 (update-before-write) post-rename URI resolution FAILED for '$uniqueFileName' (oldUri=$sourceUri); rolling back metadata",
                            )
                            val restoreOutcome = restoreAndRevertMetadata(
                                backupFile = backupFile,
                                currentUri = sourceUri,
                                originalFileName = currentFileName,
                                attemptedFileName = uniqueFileName,
                                originalTitle = track.originalTitle.ifBlank { track.title },
                                isSafTrack = false,
                                snapshot = snapshot,
                                savedVolumeName = savedVolumeName,
                                mimeType = track.mimeType,
                                fallbackOriginalUri = sourceUri,
                                allowInsertFallback = false,
                                renameCommitted = true,
                                originalDateAddedSec = beforeDateAddedSec,
                                originalDateModifiedSec = beforeDateModifiedSec,
                                clearPending = true,
                                restoreBytes = false,
                            )
                            clearPendingIfRowPending(sourceUri)
                            markedPending = false
                            keepArtifactsOnFailure = true
                            onRollbackAfterPrepare()
                            val hasSec = restoreOutcome.securityException != null
                            return@withContext AudioFileUpdateResult.Failure(
                                kind = if (hasSec) {
                                    AudioFileEditFailureKind.PERMISSION_DENIED
                                } else {
                                    AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED
                                },
                                message = restoreOutcome.securityException?.localizedMessage
                                    ?: "Renamed file could not be located in MediaStore",
                                cause = restoreOutcome.securityException,
                                recoverableIntentSender = restoreOutcome.recoverableIntentSender,
                                permissionTargetUri = restoreOutcome.permissionTargetUri?.toString(),
                                backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                                pendingWorkingFilePath = if (workingFile.exists()) workingFile.absolutePath else null,
                            )
                        }
                        renamedUri = resolvedAfterRename
                        finalUri = resolvedAfterRename
                        AppErrorLog.info(
                            tag = TAG,
                            message = "Step 5a OK (DISPLAY_NAME-only rename, IS_PENDING not set): oldUri=$sourceUri resolvedUri=$finalUri name='$uniqueFileName'",
                        )
                    }

                    // Step 5b: Now update TITLE + preserve DATE_ADDED BEFORE openFileDescriptor("w"), letting DATE_MODIFIED update naturally.
                    // Also clear IS_PENDING=0 if the row was ever pending.
                    val titleAfterRename = resolveTitleOnlyUpdateUri(
                        sourceUri = finalUri,
                        effectiveTitle = effectiveTitle,
                        originalDateAddedSec = beforeDateAddedSec,
                        originalDateModifiedSec = 0L,
                        clearPending = isMediaStoreRowPending(finalUri),
                        dataPaths = candidatePaths,
                        volumeName = savedVolumeName,
                    )
                    when (titleAfterRename) {
                        is TitleOnlyUpdateResult.Updated -> {
                            finalUri = titleAfterRename.uri
                            if (finalUri != sourceUri) renamedUri = finalUri
                            metadataUpdatedBeforeWrite = true
                            AppErrorLog.info(
                                tag = TAG,
                                message = "Step 5b OK (update-before-write): TITLE updated after rename on $finalUri title='$effectiveTitle'",
                            )
                        }
                        is TitleOnlyUpdateResult.PermissionDenied -> {
                            val deniedUri = titleAfterRename.targetUri
                            AppErrorLog.warn(
                                tag = TAG,
                                message = "Step 5b (post-rename TITLE update) hit SecurityException on $deniedUri; reverting rename",
                                throwable = titleAfterRename.error,
                            )
                            restoreAndRevertMetadata(
                                backupFile = backupFile,
                                currentUri = deniedUri,
                                originalFileName = currentFileName,
                                attemptedFileName = uniqueFileName,
                                originalTitle = track.originalTitle.ifBlank { track.title },
                                isSafTrack = false,
                                snapshot = snapshot,
                                savedVolumeName = savedVolumeName,
                                mimeType = track.mimeType,
                                fallbackOriginalUri = sourceUri,
                                allowInsertFallback = false,
                                renameCommitted = true,
                                originalDateAddedSec = beforeDateAddedSec,
                                originalDateModifiedSec = beforeDateModifiedSec,
                                clearPending = true,
                                restoreBytes = false,
                            )
                            clearPendingIfRowPending(deniedUri)
                            clearPendingIfRowPending(sourceUri)
                            val sender = extractRecoverableIntentSender(titleAfterRename.error, deniedUri)
                            keepPendingArtifactsForRetry = true
                            keepArtifactsOnFailure = true
                            onRollbackAfterPrepare()
                            return@withContext AudioFileUpdateResult.Failure(
                                kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                                message = titleAfterRename.error.localizedMessage ?: "Write permission denied",
                                cause = titleAfterRename.error,
                                recoverableIntentSender = sender,
                                permissionTargetUri = deniedUri.toString(),
                                backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                                pendingMetadataValues = ContentValues(titleAfterRename.pendingValues),
                                pendingDateModifiedSec = beforeDateModifiedSec,
                                pendingDateAddedSec = beforeDateAddedSec,
                                pendingExpectedTitle = effectiveTitle,
                                pendingExpectedFileName = uniqueFileName,
                                pendingExpectedSizeBytes = expectedWorkingSize,
                                pendingClearIsPending = false,
                                pendingWorkingFilePath = if (workingFile.exists()) workingFile.absolutePath else null,
                                pendingBeforeLastModifiedMs = beforeLastModifiedMs,
                                pendingCandidatePaths = candidatePaths,
                                pendingWriteBeforeCommit = true,
                            )
                        }
                        is TitleOnlyUpdateResult.Failed -> {
                            AppErrorLog.warn(
                                tag = TAG,
                                message = "Step 5b (post-rename TITLE update) non-fatal on $finalUri (${titleAfterRename.reason}); keeping DISPLAY_NAME rename",
                            )
                        }
                    }
                }
            }

            // Step 6: Write verified working copy bytes into the updated URI (skip if byte-identical).
            if (!contentBytesChanged) {
                AppErrorLog.info(
                    tag = TAG,
                    message = "Step 6 skipped: working copy is byte-identical to original for trackId=${track.id}; skipping disk rewrite",
                )
            } else {
                val writeOutcome = writeTempFileToUriOutcome(workingFile, finalUri)
                if (writeOutcome.openedForWrite) {
                    originalPossiblyModified = true
                }
                val writtenBytes = writeOutcome.writtenBytes
                if (writtenBytes <= 0L || writtenBytes != expectedWorkingSize) {
                    AppErrorLog.record(
                        tag = TAG,
                        message = "Step 6 write failed trackId=${track.id} uri=$finalUri written=$writtenBytes expected=$expectedWorkingSize opened=${writeOutcome.openedForWrite}; rolling back metadata & backup",
                        throwable = writeOutcome.failure,
                    )
                    val needsRollback = originalPossiblyModified || renameCommitted || metadataUpdatedBeforeWrite
                    val restoreOutcome = if (needsRollback) {
                        restoreAndRevertMetadata(
                            backupFile = backupFile,
                            currentUri = finalUri,
                            originalFileName = currentFileName,
                            attemptedFileName = if (shouldRename) uniqueFileName else currentFileName,
                            originalTitle = track.originalTitle.ifBlank { track.title },
                            isSafTrack = isSafTrack,
                            snapshot = snapshot,
                            savedVolumeName = savedVolumeName,
                            mimeType = track.mimeType,
                            fallbackOriginalUri = sourceUri,
                            allowInsertFallback = false,
                            renameCommitted = renameCommitted,
                            originalDateAddedSec = beforeDateAddedSec,
                            originalDateModifiedSec = beforeDateModifiedSec,
                            clearPending = shouldRename && (markedPending || isMediaStoreRowPending(finalUri)),
                            restoreBytes = originalPossiblyModified,
                        )
                    } else {
                        null
                    }
                    if (shouldRename || markedPending) {
                        clearPendingIfRowPending(finalUri)
                        clearPendingIfRowPending(sourceUri)
                    }
                    markedPending = false
                    val directSec = writeOutcome.failure as? SecurityException
                    val preWritePermissionFailure = directSec != null && !originalPossiblyModified && !renameCommitted
                    keepPendingArtifactsForRetry = preWritePermissionFailure
                    keepArtifactsOnFailure = true
                    onRollbackAfterPrepare()
                    val effectiveSec = directSec ?: restoreOutcome?.securityException
                    val permissionUri = if (directSec != null) finalUri else restoreOutcome?.permissionTargetUri
                    val recoverableSender = when {
                        directSec != null -> extractRecoverableIntentSender(directSec, finalUri)
                        restoreOutcome?.recoverableIntentSender != null -> restoreOutcome.recoverableIntentSender
                        effectiveSec != null -> extractRecoverableIntentSender(effectiveSec, permissionUri)
                        else -> null
                    }
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = if (effectiveSec != null) {
                            AudioFileEditFailureKind.PERMISSION_DENIED
                        } else {
                            AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED
                        },
                        message = writeOutcome.failure?.localizedMessage
                            ?: "Failed to write verified audio bytes to destination URI",
                        cause = writeOutcome.failure ?: effectiveSec,
                        recoverableIntentSender = recoverableSender,
                        permissionTargetUri = permissionUri?.toString(),
                        backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                        pendingWorkingFilePath = if (workingFile.exists()) workingFile.absolutePath else null,
                        pendingWriteBeforeCommit = preWritePermissionFailure,
                    )
                }
                AppErrorLog.info(tag = TAG, message = "Step 6 OK: wrote $writtenBytes bytes to URI $finalUri")
            }

            // Clear IS_PENDING=0 after writing only on rename paths if we marked it or MediaProvider set IS_PENDING=1.
            if (!isSafTrack && shouldRename && (markedPending || isMediaStoreRowPending(finalUri))) {
                clearMediaStorePendingBestEffort(
                    uri = finalUri,
                    volumeName = savedVolumeName,
                    snapshot = snapshot,
                    displayName = uniqueFileName,
                )
                markedPending = false
            }

            // SAF tracks perform renameDocument after writing verified bytes.
            if (isSafTrack && shouldRename) {
                val docRenamed = runCatching {
                    DocumentsContract.renameDocument(contentResolver, sourceUri, uniqueFileName)
                }.onFailure { t ->
                    AppErrorLog.warn(TAG, "Step 6 SAF renameDocument exception", t)
                }.getOrNull()
                if (docRenamed == null) {
                    AppErrorLog.record(TAG, "Step 6 SAF rename failed; restoring from backup")
                    restoreAndRevertMetadata(
                        backupFile = backupFile,
                        currentUri = sourceUri,
                        originalFileName = currentFileName,
                        attemptedFileName = uniqueFileName,
                        originalTitle = track.originalTitle.ifBlank { track.title },
                        isSafTrack = true,
                        snapshot = snapshot,
                        savedVolumeName = null,
                        mimeType = track.mimeType,
                        fallbackOriginalUri = sourceUri,
                        allowInsertFallback = false,
                        renameCommitted = false,
                        restoreBytes = originalPossiblyModified,
                    )
                    keepArtifactsOnFailure = true
                    onRollbackAfterPrepare()
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                        message = "SAF renameDocument failed; restored original file",
                        backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                        pendingWorkingFilePath = if (workingFile.exists()) workingFile.absolutePath else null,
                    )
                }
                renamedUri = docRenamed
                finalUri = docRenamed
            }
            AppErrorLog.info(
                tag = TAG,
                message = "Step 6 done: shouldRename=$shouldRename name='$uniqueFileName' oldUri=$sourceUri resolvedUri=$finalUri metadataUpdatedBeforeWrite=$metadataUpdatedBeforeWrite",
            )

            // Step 7: Post-write verification on the RESOLVED final destination URI BEFORE deleting backup!
            val verifyOutcome = verifyFinalDestinationUriWithRetry(
                initialUri = finalUri,
                expectedBytes = expectedWorkingSize,
                expectedTitle = cleanTitle.ifBlank { null },
                mimeType = track.mimeType,
                coverEdit = coverEdit,
                lyricsEdit = lyricsEdit,
                isSafTrack = isSafTrack,
                volumeName = savedVolumeName,
                snapshot = snapshot,
                targetDisplayName = uniqueFileName,
                targetTitle = effectiveTitle,
            )
            finalUri = verifyOutcome.verifiedUri
            if (finalUri != sourceUri) {
                renamedUri = finalUri
            }
            val verifyFailure = verifyOutcome.error
            if (verifyFailure != null) {
                AppErrorLog.record(
                    tag = TAG,
                    message = "Step 7 post-write verification FAILED ($verifyFailure) for finalUri=$finalUri; restoring backup and keeping backup file ${backupFile.absolutePath}",
                )
                val restoreOutcome = restoreAndRevertMetadata(
                    backupFile = backupFile,
                    currentUri = finalUri,
                    originalFileName = currentFileName,
                    attemptedFileName = uniqueFileName,
                    originalTitle = track.originalTitle.ifBlank { track.title },
                    isSafTrack = isSafTrack,
                    snapshot = snapshot,
                    savedVolumeName = savedVolumeName,
                    mimeType = track.mimeType,
                    fallbackOriginalUri = sourceUri,
                    // File already exists at finalUri (or was renamed by MediaStore); never insert a duplicate copy.
                    allowInsertFallback = false,
                    renameCommitted = renameCommitted,
                    originalDateAddedSec = beforeDateAddedSec,
                    originalDateModifiedSec = beforeDateModifiedSec,
                    clearPending = shouldRename && (markedPending || isMediaStoreRowPending(finalUri)),
                    restoreBytes = originalPossiblyModified,
                )
                if (shouldRename || markedPending) {
                    clearPendingIfRowPending(finalUri)
                    clearPendingIfRowPending(sourceUri)
                }
                markedPending = false
                onRollbackAfterPrepare()
                val hasRecoverablePermission = restoreOutcome.securityException != null &&
                    restoreOutcome.restoredUri == null
                return@withContext AudioFileUpdateResult.Failure(
                    kind = if (hasRecoverablePermission) {
                        AudioFileEditFailureKind.PERMISSION_DENIED
                    } else {
                        AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED
                    },
                    message = if (hasRecoverablePermission) {
                        "Post-write verification failed ($verifyFailure); write permission required to restore ${restoreOutcome.permissionTargetUri ?: finalUri}"
                    } else {
                        "Post-write verification failed: $verifyFailure"
                    },
                    cause = restoreOutcome.securityException,
                    recoverableIntentSender = if (hasRecoverablePermission) restoreOutcome.recoverableIntentSender else null,
                    permissionTargetUri = if (hasRecoverablePermission) restoreOutcome.permissionTargetUri?.toString() else null,
                    backupFilePath = if (restoreOutcome.restoredUri == null && backupFile.exists()) {
                        backupFile.absolutePath
                    } else {
                        null
                    },
                )
            }

            val preScanSnapshot = if (isSafTrack) null else queryTrackFileSnapshotOrNull(finalUri)
            val candidateDisplayNameForPath = preScanSnapshot?.displayName?.ifBlank { null } ?: uniqueFileName
            val scanPath = if (isSafTrack) {
                null
            } else {
                listOfNotNull(
                    preScanSnapshot?.dataPath,
                    snapshot.dataPath,
                    preScanSnapshot?.let { deriveAbsolutePath(it, candidateDisplayNameForPath) },
                    deriveAbsolutePath(snapshot, candidateDisplayNameForPath),
                    beforeFilePath,
                ).firstOrNull { it.isNotBlank() }
            }

            // For renameFile=false: set lastModified to now before scanFile so MediaScanner re-reads the file.
            // Never restore the old lastModified afterwards.
            val touchStatus = if (!isSafTrack && !shouldRename) {
                val nowMsForTouch = System.currentTimeMillis()
                val result = if (!scanPath.isNullOrBlank()) {
                    val realFile = File(scanPath)
                    if (runCatching { realFile.exists() }.getOrDefault(false)) {
                        val touched = runCatching { realFile.setLastModified(nowMsForTouch) }
                        if (touched.getOrDefault(false)) {
                            "updated(${realFile.lastModified()}ms)"
                        } else {
                            "failed(${touched.exceptionOrNull()?.javaClass?.simpleName ?: "returned_false"})"
                        }
                    } else {
                        "missing_file"
                    }
                } else {
                    "no_path"
                }
                AppErrorLog.info(
                    tag = TAG,
                    message = "Step 7 setLastModified(now=$nowMsForTouch) path='${scanPath.orEmpty()}' result=$result",
                )
                result
            } else {
                "skipped"
            }

            var scannedCanonicalUri: Uri? = null
            val scanStatus = if (isSafTrack) {
                "skipped_saf"
            } else if (scanPath.isNullOrBlank()) {
                "skipped_no_path"
            } else {
                val scannedUri = scanFileAndAwait(
                    path = scanPath,
                    mimeType = track.mimeType.ifBlank { null },
                )
                if (scannedUri != null && scannedUri != Uri.EMPTY && isMediaStoreUri(scannedUri)) {
                    val canonicalScanned = AudioWriteRequestHelper.toCanonicalAudioUri(scannedUri)
                    scannedCanonicalUri = canonicalScanned
                    if (shouldRename) {
                        if (canonicalScanned != finalUri && isUriReadable(canonicalScanned)) {
                            finalUri = canonicalScanned
                            if (finalUri != sourceUri) {
                                renamedUri = finalUri
                            }
                        }
                    } else if (canonicalScanned != finalUri && !isUriReadable(finalUri) && isUriReadable(canonicalScanned)) {
                        finalUri = canonicalScanned
                        if (finalUri != sourceUri) {
                            renamedUri = finalUri
                        }
                    }
                }
                "scanned:${scannedUri ?: "null"}"
            }

            var postScanRow: PostScanMediaStoreRow? = if (!isSafTrack) {
                queryPostScanMediaStoreRow(finalUri)
                    ?: scannedCanonicalUri?.takeIf { it != finalUri }?.let(::queryPostScanMediaStoreRow)
            } else {
                null
            }

            if (!isSafTrack && !shouldRename) {
                val expectedTagTitle = cleanTitle.ifBlank {
                    verifiedTagTitle.ifBlank { tagEditor.readEmbeddedTitle(workingFile).orEmpty() }
                }.trim()
                AppErrorLog.info(
                    tag = TAG,
                    message = "Step 7 post-scan MediaStore row uri=$finalUri " +
                        "TITLE='${postScanRow?.title}' ALBUM_ID=${postScanRow?.albumId} " +
                        "DATE_MODIFIED=${postScanRow?.dateModifiedSec} " +
                        "GENERATION_MODIFIED=${postScanRow?.generationModified} " +
                        "expectedTagTitle='$expectedTagTitle' scan=$scanStatus touch=$touchStatus",
                )
                val actualMediaStoreTitle = postScanRow?.title?.trim()
                val titleMismatch = cleanTitle.isNotEmpty() &&
                    expectedTagTitle.isNotEmpty() &&
                    actualMediaStoreTitle != expectedTagTitle
                if (postScanRow == null || titleMismatch) {
                    val mismatchMsg = if (postScanRow == null) {
                        "MediaStore row missing after scanFile for $finalUri"
                    } else {
                        "MediaStore TITLE mismatch after scanFile (mediaStore='${postScanRow.title.orEmpty()}', fileTag='$expectedTagTitle')"
                    }
                    AppErrorLog.record(
                        tag = TAG,
                        message = "Step 7 FAILED: $mismatchMsg uri=$finalUri " +
                            "TITLE='${postScanRow?.title}' ALBUM_ID=${postScanRow?.albumId} " +
                            "DATE_MODIFIED=${postScanRow?.dateModifiedSec} " +
                            "GENERATION_MODIFIED=${postScanRow?.generationModified}",
                    )
                    keepArtifactsOnFailure = true
                    onRollbackAfterPrepare()
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                        message = mismatchMsg,
                        backupFilePath = if (backupFile.exists()) backupFile.absolutePath else null,
                    )
                }
            }

            postWriteVerified = true
            var updatedSnapshot = queryTrackFileSnapshot(finalUri, track, isSafTrack)
            if (!isSafTrack && beforeDateAddedSec > 0L && updatedSnapshot.dateAddedSec > 0L &&
                updatedSnapshot.dateAddedSec != beforeDateAddedSec
            ) {
                val keepAddedValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.DATE_ADDED, beforeDateAddedSec)
                }
                runCatching { contentResolver.update(finalUri, keepAddedValues, null, null) }
                updatedSnapshot = queryTrackFileSnapshot(finalUri, track, isSafTrack)
                postScanRow = queryPostScanMediaStoreRow(finalUri) ?: postScanRow
            }
            val resolvedFileName = updatedSnapshot.displayName.ifBlank { uniqueFileName }
            val resolvedSize = expectedWorkingSize.takeIf { it > 0L }
                ?: updatedSnapshot.sizeBytes.takeIf { it > 0L }
                ?: savedSizeBytes
            val nowSec = System.currentTimeMillis() / 1_000L
            val afterFilePath = if (isSafTrack) {
                null
            } else {
                updatedSnapshot.dataPath?.takeIf { runCatching { File(it).exists() }.getOrDefault(false) }
                    ?: deriveAbsolutePath(updatedSnapshot, resolvedFileName)
                    ?: scanPath
                    ?: beforeFilePath
            }
            val afterLastModifiedMs = afterFilePath
                ?.let(::File)
                ?.takeIf { runCatching { it.exists() }.getOrDefault(false) }
                ?.let { runCatching { it.lastModified() }.getOrDefault(0L) }
                ?.takeIf { it > 0L }
            val fileLastModifiedSec = afterLastModifiedMs?.div(1_000L)?.takeIf { it > 0L }
            val effectiveDateModified = when {
                updatedSnapshot.dateModifiedSec > 0L && updatedSnapshot.dateModifiedSec != beforeDateModifiedSec ->
                    updatedSnapshot.dateModifiedSec
                contentBytesChanged && fileLastModifiedSec != null && fileLastModifiedSec > beforeDateModifiedSec ->
                    fileLastModifiedSec
                updatedSnapshot.dateModifiedSec > 0L -> updatedSnapshot.dateModifiedSec
                fileLastModifiedSec != null -> fileLastModifiedSec
                else -> nowSec
            }
            val resolvedTrackId = if (isSafTrack) {
                track.id
            } else {
                parseMediaStoreId(finalUri)?.takeIf { it > 0L } ?: track.id
            }
            val afterDateAddedSec = when {
                beforeDateAddedSec > 0L -> beforeDateAddedSec
                updatedSnapshot.dateAddedSec > 0L -> updatedSnapshot.dateAddedSec
                else -> 0L
            }
            val loggedAfterLastModifiedMs = afterLastModifiedMs
                ?: (effectiveDateModified * 1_000L).takeIf { it > 0L }
                ?: 0L

            AppErrorLog.info(
                tag = TAG,
                message = "Step 7 OK: post-write verify passed oldTrackId=${track.id} newTrackId=$resolvedTrackId " +
                    "finalName='$resolvedFileName' size=$resolvedSize dateMod=$effectiveDateModified " +
                    "TITLE='${postScanRow?.title}' ALBUM_ID=${postScanRow?.albumId} " +
                    "GENERATION_MODIFIED=${postScanRow?.generationModified} scan=$scanStatus uri=$finalUri",
            )
            AppErrorLog.info(
                tag = TAG,
                message = "AFTER edit trackId=${track.id} oldMediaStoreId=$beforeMediaStoreId newMediaStoreId=$resolvedTrackId " +
                    "beforeDateAddedSec=$beforeDateAddedSec afterDateAddedSec=$afterDateAddedSec " +
                    "beforeDateModifiedSec=$beforeDateModifiedSec afterDateModifiedSec=$effectiveDateModified " +
                    "beforeFileLastModifiedMs=$beforeLastModifiedMs afterFileLastModifiedMs=$loggedAfterLastModifiedMs " +
                    "scanFile=$scanStatus touch=$touchStatus oldName='$currentFileName' newName='$resolvedFileName' renameFile=$renameFile",
            )

            AudioFileUpdateResult.Success(
                newTitle = effectiveTitle,
                newFileName = resolvedFileName,
                newSizeBytes = resolvedSize,
                newDateModifiedSec = effectiveDateModified,
                newContentUri = finalUri.toString(),
                newTrackId = resolvedTrackId,
            )
        } catch (sec: SecurityException) {
            val restoreOutcome = if (preparedForReplacement && (originalPossiblyModified || renameCommitted || metadataUpdatedBeforeWrite)) {
                val outcome = restoreAndRevertMetadata(
                    backupFile = backupFile,
                    currentUri = renamedUri ?: sourceUri,
                    originalFileName = currentFileName,
                    attemptedFileName = attemptedFileName,
                    originalTitle = track.originalTitle.ifBlank { track.title },
                    isSafTrack = isSafTrack,
                    snapshot = snapshot,
                    savedVolumeName = savedVolumeName,
                    mimeType = track.mimeType,
                    fallbackOriginalUri = sourceUri,
                    allowInsertFallback = false,
                    renameCommitted = renameCommitted,
                    originalDateAddedSec = beforeDateAddedSec,
                    originalDateModifiedSec = beforeDateModifiedSec,
                    clearPending = markedPending || isMediaStoreRowPending(renamedUri ?: sourceUri),
                    restoreBytes = originalPossiblyModified,
                )
                clearPendingIfRowPending(renamedUri)
                clearPendingIfRowPending(sourceUri)
                markedPending = false
                onRollbackAfterPrepare()
                outcome
            } else if (preparedForReplacement) {
                onRollbackAfterPrepare()
                null
            } else {
                null
            }
            val permissionUri = restoreOutcome?.permissionTargetUri ?: renamedUri ?: sourceUri
            val recoverableSender = extractRecoverableIntentSender(sec, permissionUri)
                ?: restoreOutcome?.recoverableIntentSender
            val preWriteFailure = !originalPossiblyModified && !renameCommitted
            if (preWriteFailure) {
                keepPendingArtifactsForRetry = true
            }
            AppErrorLog.warn(TAG, "SecurityException updating trackId=${track.id} targetUri=$permissionUri (backup preserved=${backupFile.exists()}, preWrite=$preWriteFailure)", sec)
            AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                message = sec.localizedMessage ?: "Write permission denied",
                cause = sec,
                recoverableIntentSender = recoverableSender,
                permissionTargetUri = permissionUri.toString(),
                backupFilePath = if (originalPossiblyModified && restoreOutcome?.restoredUri == null && backupFile.exists()) {
                    backupFile.absolutePath
                } else {
                    null
                },
                pendingWriteBeforeCommit = preWriteFailure,
            )
        } catch (t: Throwable) {
            val restoreOutcome = if (preparedForReplacement && (originalPossiblyModified || renameCommitted || metadataUpdatedBeforeWrite)) {
                val outcome = restoreAndRevertMetadata(
                    backupFile = backupFile,
                    currentUri = renamedUri ?: sourceUri,
                    originalFileName = currentFileName,
                    attemptedFileName = attemptedFileName,
                    originalTitle = track.originalTitle.ifBlank { track.title },
                    isSafTrack = isSafTrack,
                    snapshot = snapshot,
                    savedVolumeName = savedVolumeName,
                    mimeType = track.mimeType,
                    fallbackOriginalUri = sourceUri,
                    allowInsertFallback = !renameCommitted && originalPossiblyModified,
                    renameCommitted = renameCommitted,
                    originalDateAddedSec = beforeDateAddedSec,
                    originalDateModifiedSec = beforeDateModifiedSec,
                    clearPending = markedPending || isMediaStoreRowPending(renamedUri ?: sourceUri),
                    restoreBytes = originalPossiblyModified,
                )
                clearPendingIfRowPending(renamedUri)
                clearPendingIfRowPending(sourceUri)
                markedPending = false
                onRollbackAfterPrepare()
                outcome
            } else if (preparedForReplacement) {
                onRollbackAfterPrepare()
                null
            } else {
                null
            }
            AppErrorLog.record(TAG, "Failed updating trackId=${track.id} (backup preserved=${backupFile.exists()})", t)
            val hasRecoverablePermission = restoreOutcome?.securityException != null &&
                restoreOutcome.restoredUri == null
            AudioFileUpdateResult.Failure(
                kind = if (hasRecoverablePermission) {
                    AudioFileEditFailureKind.PERMISSION_DENIED
                } else {
                    AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED
                },
                message = t.localizedMessage ?: t.javaClass.simpleName,
                cause = t,
                recoverableIntentSender = if (hasRecoverablePermission) restoreOutcome.recoverableIntentSender else null,
                permissionTargetUri = if (hasRecoverablePermission) restoreOutcome.permissionTargetUri?.toString() else null,
                backupFilePath = if (originalPossiblyModified && restoreOutcome?.restoredUri == null && backupFile.exists()) {
                    backupFile.absolutePath
                } else {
                    null
                },
            )
        } finally {
            if (!postWriteVerified && !isSafTrack && (shouldRename || markedPending)) {
                // On rename failures, always make sure IS_PENDING is never left as 1 (even if preserving artifacts).
                val urisToCheck = listOfNotNull(renamedUri, sourceUri).distinct()
                val candidateNames = listOf(attemptedFileName, currentFileName)
                    .filter { it.isNotBlank() }
                    .distinct()
                for (u in urisToCheck) {
                    if (markedPending || isMediaStoreRowPending(u)) {
                        clearMediaStorePendingBestEffort(
                            uri = u,
                            volumeName = savedVolumeName,
                            snapshot = snapshot,
                            displayName = candidateNames.firstOrNull().orEmpty(),
                        )
                    }
                }
                if (shouldRename) {
                    for (name in candidateNames) {
                        val discovered = queryMediaStoreUriByFolderAndName(
                            volumeName = savedVolumeName,
                            relativePath = snapshot.relativePath,
                            folderColumnValue = snapshot.folderColumnValue,
                            displayName = name,
                            includePending = true,
                        )
                        if (discovered != null && (markedPending || isMediaStoreRowPending(discovered))) {
                            clearMediaStorePendingBestEffort(
                                uri = discovered,
                                volumeName = savedVolumeName,
                                snapshot = snapshot,
                                displayName = name,
                            )
                        }
                    }
                }
                markedPending = false
            }
            if (keepPendingArtifactsForRetry || keepArtifactsOnFailure) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Preserving backup (${backupFile.absolutePath}) and working copy (${workingFile.absolutePath}) on pending/failed edit",
                )
            } else {
                if (postWriteVerified) {
                    // Only remove temporary working/backup files AFTER post-write verification succeeds.
                    runCatching { workingFile.delete() }
                    runCatching { backupFile.delete() }
                    AppErrorLog.info(TAG, "Step 8 OK: post-write verified; removed filesDir backup & cache working file")
                } else if (!preparedForReplacement) {
                    // Aborted cleanly before touching the original file.
                    runCatching { workingFile.delete() }
                    runCatching { backupFile.delete() }
                } else if (!originalPossiblyModified && !renameCommitted && !metadataUpdatedBeforeWrite) {
                    // Original file bytes, filename, and metadata were never touched.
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
    }

    private sealed interface TitleOnlyUpdateResult {
        data class Updated(val uri: Uri) : TitleOnlyUpdateResult
        data class PermissionDenied(
            val error: SecurityException,
            val pendingValues: ContentValues,
            val targetUri: Uri,
        ) : TitleOnlyUpdateResult
        data class Failed(val reason: String) : TitleOnlyUpdateResult
    }

    private fun resolveTitleOnlyUpdateUri(
        sourceUri: Uri,
        effectiveTitle: String,
        originalDateAddedSec: Long = 0L,
        originalDateModifiedSec: Long = 0L,
        clearPending: Boolean = false,
        dataPaths: List<String> = emptyList(),
        volumeName: String? = null,
    ): TitleOnlyUpdateResult {
        val primaryOutcome = updateMediaStoreMetadataOutcome(
            uri = sourceUri,
            newTitle = effectiveTitle,
            newDisplayName = null,
            originalDateAddedSec = originalDateAddedSec,
            originalDateModifiedSec = originalDateModifiedSec,
            clearPending = clearPending,
        )
        when (primaryOutcome) {
            MetadataUpdateOutcome.Updated,
            MetadataUpdateOutcome.UpdatedWithoutPending,
            -> return TitleOnlyUpdateResult.Updated(sourceUri)
            is MetadataUpdateOutcome.SecurityFailure -> {
                // Fallback path only: NEVER fall back to alternate volume URI or scanFile.
                return TitleOnlyUpdateResult.PermissionDenied(
                    error = primaryOutcome.error,
                    pendingValues = ContentValues(primaryOutcome.attemptedValues),
                    targetUri = sourceUri,
                )
            }
            MetadataUpdateOutcome.ZeroRows -> Unit
        }
        // Re-query the exact URI to distinguish:
        // (a) Row EXISTS -> SQLite 0-row no-op ONLY if values already match; otherwise try same-DISPLAY_NAME
        //     fallback (matching Android 15 restore path behavior) before failing permanently.
        // (b) Row MISSING (MediaStore re-scanned after byte write) -> re-bind trackId by DATA path and retry.
        val existingSnap = queryTrackFileSnapshotOrNull(sourceUri)
        if (existingSnap != null) {
            val existingTitle = queryMediaStoreTitle(sourceUri)
            if (existingTitle != null && existingTitle.trim() == effectiveTitle) {
                val dateModMatches = originalDateModifiedSec <= 0L ||
                    existingSnap.dateModifiedSec == originalDateModifiedSec
                if (dateModMatches) {
                    AppErrorLog.info(TAG, "Step 5 TITLE-only update returned 0 rows because MediaStore TITLE and DATE_MODIFIED already match for $sourceUri")
                    return TitleOnlyUpdateResult.Updated(sourceUri)
                }
            }
            if (existingSnap.displayName.isNotBlank()) {
                val sameNameOutcome = updateMediaStoreMetadataOutcome(
                    uri = sourceUri,
                    newTitle = effectiveTitle,
                    newDisplayName = existingSnap.displayName,
                    originalDateAddedSec = originalDateAddedSec,
                    originalDateModifiedSec = originalDateModifiedSec,
                    clearPending = clearPending,
                )
                when (sameNameOutcome) {
                    MetadataUpdateOutcome.Updated,
                    MetadataUpdateOutcome.UpdatedWithoutPending,
                    -> {
                        AppErrorLog.info(
                            tag = TAG,
                            message = "Step 5 TITLE-only update succeeded using same-DISPLAY_NAME fallback ('${existingSnap.displayName}') on $sourceUri",
                        )
                        return TitleOnlyUpdateResult.Updated(sourceUri)
                    }
                    is MetadataUpdateOutcome.SecurityFailure -> return TitleOnlyUpdateResult.PermissionDenied(
                        error = sameNameOutcome.error,
                        pendingValues = ContentValues(sameNameOutcome.attemptedValues),
                        targetUri = sourceUri,
                    )
                    MetadataUpdateOutcome.ZeroRows -> Unit
                }
            }
            return TitleOnlyUpdateResult.Failed(
                reason = "MediaStore TITLE-only update returned 0 rows on existing row $sourceUri (existingTitle='${existingTitle.orEmpty()}', name='${existingSnap.displayName}', dateMod=${existingSnap.dateModifiedSec})",
            )
        }

        val reboundUri = rebindUriByDataPaths(
            originalUri = sourceUri,
            dataPaths = dataPaths,
            volumeName = volumeName,
        ) ?: return TitleOnlyUpdateResult.Failed(
            reason = "MediaStore row disappeared on $sourceUri and could not be rebound via DATA path",
        )
        val reboundOutcome = updateMediaStoreMetadataOutcome(
            uri = reboundUri,
            newTitle = effectiveTitle,
            newDisplayName = null,
            originalDateAddedSec = originalDateAddedSec,
            originalDateModifiedSec = originalDateModifiedSec,
            clearPending = clearPending,
        )
        return when (reboundOutcome) {
            MetadataUpdateOutcome.Updated,
            MetadataUpdateOutcome.UpdatedWithoutPending,
            -> {
                val verifiedTitle = queryMediaStoreTitle(reboundUri)
                if (verifiedTitle != null && verifiedTitle.trim() != effectiveTitle) {
                    TitleOnlyUpdateResult.Failed(
                        reason = "Rebound MediaStore update on $reboundUri did not persist TITLE (got '$verifiedTitle', expected '$effectiveTitle')",
                    )
                } else {
                    AppErrorLog.info(TAG, "Step 5 TITLE-only update succeeded after rebinding $sourceUri -> $reboundUri")
                    TitleOnlyUpdateResult.Updated(reboundUri)
                }
            }
            is MetadataUpdateOutcome.SecurityFailure -> TitleOnlyUpdateResult.PermissionDenied(
                error = reboundOutcome.error,
                pendingValues = ContentValues(reboundOutcome.attemptedValues),
                targetUri = reboundUri,
            )
            MetadataUpdateOutcome.ZeroRows -> {
                val reboundTitle = queryMediaStoreTitle(reboundUri)
                if (reboundTitle != null && reboundTitle.trim() == effectiveTitle) {
                    TitleOnlyUpdateResult.Updated(reboundUri)
                } else {
                    TitleOnlyUpdateResult.Failed(
                        reason = "Rebound MediaStore TITLE-only update returned 0 rows on $reboundUri (existingTitle='${reboundTitle.orEmpty()}')",
                    )
                }
            }
        }
    }

    /**
     * Retries a pending `contentResolver.update` on the exact canonical [targetUriString] with the
     * exact saved [pendingValues] after the user grants write consent.
     * If `update` returns 0 rows:
     * - If the row STILL exists at [targetUriString] with mismatched values: restores backup and fails permanently.
     * - If the row disappeared (MediaStore re-scanned after write): re-binds the new `trackId` via DATA path
     *   and retries `contentResolver.update` on the new canonical URI.
     * Never treats TITLE-only re-scan as success. Deletes backup & working copy only after verified success.
     */
    suspend fun retryPendingMetadataUpdate(
        targetUriString: String,
        pendingValues: ContentValues,
        originalDateAddedSec: Long = 0L,
        originalDateModifiedSec: Long = 0L,
        clearPending: Boolean = false,
        expectedTitle: String = "",
        expectedFileName: String = "",
        expectedSizeBytes: Long = 0L,
        backupFilePath: String? = null,
        workingFilePath: String? = null,
        beforeLastModifiedMs: Long = 0L,
        candidatePaths: List<String> = emptyList(),
        fallbackTrackId: Long = -1L,
        mimeType: String = "",
    ): AudioFileUpdateResult = withContext(ioDispatcher) {
        val rawTargetUri = runCatching { Uri.parse(targetUriString) }.getOrNull()
        if (rawTargetUri == null || rawTargetUri == Uri.EMPTY) {
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "Invalid pending metadata URI",
            )
        }
        var activeUri = AudioWriteRequestHelper.toCanonicalAudioUri(rawTargetUri)
        val savedVolumeName = resolveVolumeName(activeUri)
        val valuesToApply = ContentValues(pendingValues).apply {
            remove(MediaStore.Audio.Media.DATE_MODIFIED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val hadPendingSet = getAsInteger(MediaStore.Audio.Media.IS_PENDING) == 1
                if (hadPendingSet) {
                    remove(MediaStore.Audio.Media.IS_PENDING)
                }
                if (clearPending || hadPendingSet || isMediaStoreRowPending(activeUri)) {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
            }
            if (originalDateAddedSec > 0L && !containsKey(MediaStore.Audio.Media.DATE_ADDED)) {
                put(MediaStore.Audio.Media.DATE_ADDED, originalDateAddedSec)
            }
        }
        val resolvedExpectedTitle = expectedTitle.ifBlank {
            valuesToApply.getAsString(MediaStore.Audio.Media.TITLE).orEmpty()
        }

        var outcome = applyContentValuesWithTimestampFallback(
            uri = activeUri,
            primaryValues = valuesToApply,
            newTitle = resolvedExpectedTitle,
            newDisplayName = valuesToApply.getAsString(MediaStore.Audio.Media.DISPLAY_NAME),
            originalDateAddedSec = originalDateAddedSec,
            originalDateModifiedSec = 0L,
            clearPending = clearPending,
        )
        if (outcome is MetadataUpdateOutcome.SecurityFailure) {
            val sender = extractRecoverableIntentSender(outcome.error, activeUri)
            AppErrorLog.warn(
                tag = TAG,
                message = "retryPendingMetadataUpdate hit fallback SecurityException again on $activeUri; keeping pending state",
                throwable = outcome.error,
            )
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                message = outcome.error.localizedMessage ?: "Write permission still required",
                cause = outcome.error,
                recoverableIntentSender = sender,
                permissionTargetUri = activeUri.toString(),
                backupFilePath = backupFilePath,
                pendingMetadataValues = ContentValues(valuesToApply),
                pendingDateModifiedSec = originalDateModifiedSec,
                pendingDateAddedSec = originalDateAddedSec,
                pendingExpectedTitle = resolvedExpectedTitle,
                pendingExpectedFileName = expectedFileName,
                pendingExpectedSizeBytes = expectedSizeBytes,
                pendingClearIsPending = clearPending,
                pendingWorkingFilePath = workingFilePath,
                pendingBeforeLastModifiedMs = beforeLastModifiedMs,
                pendingCandidatePaths = candidatePaths,
                pendingWriteBeforeCommit = false,
            )
        }

        if (outcome == MetadataUpdateOutcome.ZeroRows) {
            val existingSnap = queryTrackFileSnapshotOrNull(activeUri)
            if (existingSnap != null) {
                val existingTitle = queryMediaStoreTitle(activeUri)
                val titleMatches = resolvedExpectedTitle.isBlank() ||
                    (existingTitle != null && existingTitle.trim() == resolvedExpectedTitle.trim())
                val nameMatches = expectedFileName.isBlank() ||
                    existingSnap.displayName.equals(expectedFileName, ignoreCase = true)
                if (!titleMatches || !nameMatches) {
                    AppErrorLog.record(
                        tag = TAG,
                        message = "retryPendingMetadataUpdate failed permanently: 0 rows on existing row $activeUri " +
                            "(existingTitle='${existingTitle.orEmpty()}', name='${existingSnap.displayName}', dateMod=${existingSnap.dateModifiedSec}); restoring backup",
                    )
                    if (!backupFilePath.isNullOrBlank()) {
                        val backupFile = File(backupFilePath)
                        if (backupFile.exists() && backupFile.length() > 0L) {
                            val restoredBytes = writeTempFileToUriOutcome(backupFile, activeUri)
                            if (restoredBytes.writtenBytes == backupFile.length()) {
                                restoreLastModifiedBestEffort(beforeLastModifiedMs, candidatePaths)
                                if (originalDateModifiedSec > 0L) {
                                    restoreMediaStoreDateModifiedOnly(activeUri, originalDateModifiedSec)
                                }
                            }
                        }
                    }
                    // Preserve backup & working copy on failure per safe-failure guarantee, and clear pending.
                    clearPendingIfRowPending(activeUri)
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                        message = "MediaStore update returned 0 rows on existing file $activeUri",
                        backupFilePath = backupFilePath?.takeIf { File(it).exists() },
                        pendingWorkingFilePath = workingFilePath?.takeIf { File(it).exists() },
                    )
                }
            } else {
                val reboundUri = rebindUriByDataPaths(
                    originalUri = activeUri,
                    dataPaths = candidatePaths,
                    volumeName = savedVolumeName,
                )
                if (reboundUri == null) {
                    clearPendingIfRowPending(activeUri)
                    AppErrorLog.record(
                        tag = TAG,
                        message = "retryPendingMetadataUpdate failed: row missing on $activeUri and DATA-path rebind found no match",
                    )
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                        message = "MediaStore row disappeared and could not be rebound via DATA path",
                        backupFilePath = backupFilePath?.takeIf { File(it).exists() },
                        pendingWorkingFilePath = workingFilePath?.takeIf { File(it).exists() },
                    )
                }
                activeUri = reboundUri
                outcome = applyContentValuesWithTimestampFallback(
                    uri = activeUri,
                    primaryValues = valuesToApply,
                    newTitle = resolvedExpectedTitle,
                    newDisplayName = valuesToApply.getAsString(MediaStore.Audio.Media.DISPLAY_NAME),
                    originalDateAddedSec = originalDateAddedSec,
                    originalDateModifiedSec = 0L,
                    clearPending = clearPending,
                )
                if (outcome is MetadataUpdateOutcome.SecurityFailure) {
                    clearPendingIfRowPending(activeUri)
                    val sender = extractRecoverableIntentSender(outcome.error, activeUri)
                    return@withContext AudioFileUpdateResult.Failure(
                        kind = AudioFileEditFailureKind.PERMISSION_DENIED,
                        message = outcome.error.localizedMessage ?: "Write permission required on rebound URI",
                        cause = outcome.error,
                        recoverableIntentSender = sender,
                        permissionTargetUri = activeUri.toString(),
                        backupFilePath = backupFilePath,
                        pendingMetadataValues = ContentValues(valuesToApply),
                        pendingDateModifiedSec = originalDateModifiedSec,
                        pendingDateAddedSec = originalDateAddedSec,
                        pendingExpectedTitle = resolvedExpectedTitle,
                        pendingExpectedFileName = expectedFileName,
                        pendingExpectedSizeBytes = expectedSizeBytes,
                        pendingClearIsPending = clearPending,
                        pendingWorkingFilePath = workingFilePath,
                        pendingBeforeLastModifiedMs = beforeLastModifiedMs,
                        pendingCandidatePaths = candidatePaths,
                        pendingWriteBeforeCommit = false,
                    )
                }
                if (outcome == MetadataUpdateOutcome.ZeroRows) {
                    val reboundSnap = queryTrackFileSnapshotOrNull(activeUri)
                    val reboundTitle = queryMediaStoreTitle(activeUri)
                    val titleOk = resolvedExpectedTitle.isBlank() ||
                        (reboundTitle != null && reboundTitle.trim() == resolvedExpectedTitle.trim())
                    val nameOk = expectedFileName.isBlank() ||
                        reboundSnap?.displayName.equals(expectedFileName, ignoreCase = true)
                    if (!titleOk || !nameOk) {
                        clearPendingIfRowPending(activeUri)
                        return@withContext AudioFileUpdateResult.Failure(
                            kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                            message = "Rebound MediaStore update returned 0 rows for $activeUri",
                            backupFilePath = backupFilePath?.takeIf { File(it).exists() },
                            pendingWorkingFilePath = workingFilePath?.takeIf { File(it).exists() },
                        )
                    }
                }
            }
        }

        // Verify updated MediaStore values before restoring timestamps and deleting temp/backup files.
        val verifyTitle = queryMediaStoreTitle(activeUri)
        val verifySnap = queryTrackFileSnapshotOrNull(activeUri)
        val titleVerified = resolvedExpectedTitle.isBlank() || verifyTitle == null ||
            verifyTitle.trim() == resolvedExpectedTitle.trim()
        val nameVerified = expectedFileName.isBlank() || verifySnap == null ||
            verifySnap.displayName.equals(expectedFileName, ignoreCase = true)
        if (!titleVerified || !nameVerified) {
            AppErrorLog.record(
                tag = TAG,
                message = "retryPendingMetadataUpdate verification failed on $activeUri " +
                    "(gotTitle='$verifyTitle' expected='$resolvedExpectedTitle', gotName='${verifySnap?.displayName}' expected='$expectedFileName')",
            )
            if (!backupFilePath.isNullOrBlank()) {
                val backupFile = File(backupFilePath)
                if (backupFile.exists() && backupFile.length() > 0L) {
                    val restoredBytes = writeTempFileToUriOutcome(backupFile, activeUri)
                    if (restoredBytes.writtenBytes == backupFile.length()) {
                        restoreLastModifiedBestEffort(beforeLastModifiedMs, candidatePaths)
                        if (originalDateModifiedSec > 0L) {
                            restoreMediaStoreDateModifiedOnly(activeUri, originalDateModifiedSec)
                        }
                    }
                }
            }
            clearPendingIfRowPending(activeUri)
            return@withContext AudioFileUpdateResult.Failure(
                kind = AudioFileEditFailureKind.IO_OR_VERIFICATION_FAILED,
                message = "MediaStore values did not match after update on $activeUri",
                backupFilePath = backupFilePath?.takeIf { File(it).exists() },
                pendingWorkingFilePath = workingFilePath?.takeIf { File(it).exists() },
            )
        }

        // Let DATE_MODIFIED update, keep DATE_ADDED unchanged, and trigger MediaScannerConnection.scanFile.
        var afterSnapshot = queryTrackFileSnapshotOrNull(activeUri)
        val scanDisplayName = afterSnapshot?.displayName?.ifBlank { null } ?: expectedFileName
        val scanPath = afterSnapshot?.dataPath?.takeIf { it.isNotBlank() }
            ?: candidatePaths.firstOrNull { path ->
                path.isNotBlank() && runCatching { File(path).exists() }.getOrDefault(false)
            }
            ?: afterSnapshot?.let { deriveAbsolutePath(it, scanDisplayName) }
            ?: candidatePaths.firstOrNull { it.isNotBlank() }
        val scanStatus = if (scanPath.isNullOrBlank()) {
            "skipped_no_path"
        } else {
            val scannedUri = scanFileAndAwait(path = scanPath, mimeType = mimeType.ifBlank { null })
            if (scannedUri != null && scannedUri != Uri.EMPTY && isMediaStoreUri(scannedUri)) {
                val canonicalScanned = AudioWriteRequestHelper.toCanonicalAudioUri(scannedUri)
                if (canonicalScanned != activeUri && isUriReadable(canonicalScanned)) {
                    activeUri = canonicalScanned
                }
            }
            afterSnapshot = queryTrackFileSnapshotOrNull(activeUri) ?: afterSnapshot
            "scanned:${scannedUri ?: "null"}"
        }
        if (originalDateAddedSec > 0L && afterSnapshot != null &&
            afterSnapshot.dateAddedSec > 0L && afterSnapshot.dateAddedSec != originalDateAddedSec
        ) {
            val keepAddedValues = ContentValues().apply {
                put(MediaStore.Audio.Media.DATE_ADDED, originalDateAddedSec)
            }
            runCatching { contentResolver.update(activeUri, keepAddedValues, null, null) }
            afterSnapshot = queryTrackFileSnapshotOrNull(activeUri) ?: afterSnapshot
        }

        // Clean up backup & working copy only after the pending update succeeded AND verified.
        workingFilePath?.let { runCatching { File(it).delete() } }
        backupFilePath?.let { runCatching { File(it).delete() } }

        val resolvedId = parseMediaStoreId(activeUri)?.takeIf { it > 0L } ?: fallbackTrackId
        val resolvedName = afterSnapshot?.displayName?.ifBlank { null } ?: expectedFileName
        val resolvedSize = expectedSizeBytes.takeIf { it > 0L } ?: afterSnapshot?.sizeBytes ?: 0L
        val fileModSec = scanPath
            ?.let(::File)
            ?.takeIf { runCatching { it.exists() }.getOrDefault(false) }
            ?.let { runCatching { it.lastModified() }.getOrDefault(0L) / 1_000L }
            ?.takeIf { it > 0L }
        val resolvedDateMod = when {
            (afterSnapshot?.dateModifiedSec ?: 0L) > 0L && afterSnapshot?.dateModifiedSec != originalDateModifiedSec ->
                afterSnapshot!!.dateModifiedSec
            fileModSec != null && fileModSec > originalDateModifiedSec -> fileModSec
            (afterSnapshot?.dateModifiedSec ?: 0L) > 0L -> afterSnapshot!!.dateModifiedSec
            fileModSec != null -> fileModSec
            else -> (System.currentTimeMillis() / 1_000L)
        }
        AppErrorLog.info(
            tag = TAG,
            message = "retryPendingMetadataUpdate OK uri=$activeUri id=$resolvedId title='$resolvedExpectedTitle' " +
                "name='$resolvedName' dateMod=$resolvedDateMod scan=$scanStatus",
        )
        AudioFileUpdateResult.Success(
            newTitle = resolvedExpectedTitle,
            newFileName = resolvedName,
            newSizeBytes = resolvedSize,
            newDateModifiedSec = resolvedDateMod,
            newContentUri = activeUri.toString(),
            newTrackId = resolvedId,
        )
    }

    /**
     * Restores a preserved backup file to [targetUriString] after the user grants write consent
     * (e.g., recovering from a post-rename `RecoverableSecurityException`).
     * Deletes the backup ONLY after verifying the restored bytes match the backup length.
     */
    suspend fun restoreBackupToUri(
        backupFilePath: String,
        targetUriString: String,
        originalFileName: String = "",
        originalTitle: String = "",
        isSafTrack: Boolean = false,
    ): Boolean = withContext(ioDispatcher) {
        val backupFile = File(backupFilePath)
        val targetUri = runCatching { Uri.parse(targetUriString) }.getOrNull()
        if (!backupFile.exists() || backupFile.length() <= 0L || targetUri == null || targetUri == Uri.EMPTY) {
            AppErrorLog.warn(TAG, "restoreBackupToUri skipped: backupExists=${backupFile.exists()} uri='$targetUriString'")
            return@withContext false
        }
        val writeOutcome = writeTempFileToUriOutcome(backupFile, targetUri)
        if (writeOutcome.writtenBytes != backupFile.length()) {
            AppErrorLog.warn(
                TAG,
                "restoreBackupToUri failed for $targetUri (written=${writeOutcome.writtenBytes} expected=${backupFile.length()})",
                writeOutcome.failure,
            )
            return@withContext false
        }
        val verifiedBytes = readUriByteCount(targetUri)
        if (verifiedBytes != backupFile.length()) {
            AppErrorLog.warn(
                TAG,
                "restoreBackupToUri verification mismatch for $targetUri (actual=$verifiedBytes expected=${backupFile.length()})",
            )
            return@withContext false
        }
        if (isSafTrack) {
            if (originalFileName.isNotBlank()) {
                runCatching { DocumentsContract.renameDocument(contentResolver, targetUri, originalFileName) }
            }
        } else if (originalFileName.isNotBlank() || originalTitle.isNotBlank()) {
            val values = ContentValues().apply {
                if (originalTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, originalTitle)
                if (originalFileName.isNotBlank()) put(MediaStore.Audio.Media.DISPLAY_NAME, originalFileName)
            }
            runCatching { contentResolver.update(targetUri, values, null, null) }
        }
        runCatching { backupFile.delete() }
        AppErrorLog.info(TAG, "restoreBackupToUri succeeded & verified for $targetUri; backup removed")
        true
    }

    /**
     * Resolves the real MediaStore URI after updating `DISPLAY_NAME`:
     * 1. Checks if [oldUri] still resolves and opens cleanly (preferring exact match on [targetDisplayName] and [expectedSizeBytes]).
     * 2. Queries MediaStore by `RELATIVE_PATH` + `DISPLAY_NAME` (or `DATA` on API < 29) across external/primary volumes.
     * 3. Invokes `MediaScannerConnection.scanFile` on the target path and awaits its result.
     * 4. Re-queries MediaStore by `RELATIVE_PATH` + `DISPLAY_NAME`.
     * 5. If still missing and [workingFileForInsertFallback] is provided, recreates the entry via `MediaStore.insert`.
     */
    private suspend fun resolvePostRenameMediaStoreUri(
        oldUri: Uri,
        volumeName: String?,
        snapshot: FileSnapshot,
        targetDisplayName: String,
        mimeType: String,
        workingFileForInsertFallback: File?,
        targetTitle: String,
        expectedSizeBytes: Long = -1L,
    ): Uri? {
        var firstReadableCandidate: Uri? = null
        // 1 & 2. Poll briefly for MediaProvider to commit/index the renamed row (including pending rows).
        for ((attempt, delayMs) in POST_RENAME_RETRY_DELAYS_MS.withIndex()) {
            if (delayMs > 0L) delay(delayMs)

            // Re-query the same URI by ID first (including IS_PENDING=1 rows) before checking stream readability.
            val checkSnap = queryTrackFileSnapshotOrNull(oldUri, includePending = true)
                ?: queryRowByIdFallback(oldUri, includePending = true)
            val oldReadable = isUriReadable(oldUri)
            AppErrorLog.info(
                tag = TAG,
                message = "Post-rename check attempt=${attempt + 1}/${POST_RENAME_RETRY_DELAYS_MS.size} delayMs=$delayMs " +
                    "uri=$oldUri found=${checkSnap != null} readable=$oldReadable " +
                    "displayName='${checkSnap?.displayName}' data='${checkSnap?.dataPath}' " +
                    "size=${checkSnap?.sizeBytes} target='$targetDisplayName'",
            )

            if (checkSnap != null &&
                checkSnap.displayName.equals(targetDisplayName, ignoreCase = true)
            ) {
                val oldSizeMatches = expectedSizeBytes <= 0L ||
                    checkSnap.sizeBytes <= 0L ||
                    checkSnap.sizeBytes == expectedSizeBytes ||
                    (oldReadable && readUriByteCount(oldUri) == expectedSizeBytes)
                if (oldReadable && oldSizeMatches) {
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Resolved renamed file on same URI: uri=$oldUri " +
                            "displayName='${checkSnap.displayName}' data='${checkSnap.dataPath}' size=${checkSnap.sizeBytes}",
                    )
                    return oldUri
                }
                if (oldReadable && firstReadableCandidate == null) {
                    firstReadableCandidate = oldUri
                }
            } else if (oldReadable && (checkSnap == null || checkSnap.displayName.isBlank()) && firstReadableCandidate == null) {
                firstReadableCandidate = oldUri
            }

            if (checkSnap == null && !oldReadable && attempt == 0) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Old URI $oldUri not yet visible/readable after rename to '$targetDisplayName'; will retry by ID and query folder",
                )
            } else if (checkSnap != null && !checkSnap.displayName.equals(targetDisplayName, ignoreCase = true) && attempt == 0) {
                AppErrorLog.info(
                    tag = TAG,
                    message = "Old URI $oldUri still has DISPLAY_NAME='${checkSnap.displayName}' DATA='${checkSnap.dataPath}' != '$targetDisplayName'; retrying and querying folder",
                )
            }

            val queried = queryMediaStoreUriByFolderAndName(
                volumeName = volumeName,
                relativePath = snapshot.relativePath,
                folderColumnValue = snapshot.folderColumnValue,
                displayName = targetDisplayName,
                includePending = true,
                expectedSizeBytes = expectedSizeBytes,
            )
            if (queried != null && isUriReadable(queried)) {
                val qSize = readUriByteCount(queried)
                val qSnap = queryTrackFileSnapshotOrNull(queried, includePending = true)
                if (expectedSizeBytes <= 0L || qSize == expectedSizeBytes) {
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Resolved renamed file via MediaStore query: uri=$queried " +
                            "displayName='${qSnap?.displayName}' data='${qSnap?.dataPath}' size=$qSize",
                    )
                    return queried
                }
                if (firstReadableCandidate == null) {
                    firstReadableCandidate = queried
                }
            }
        }

        // 3. Trigger MediaScannerConnection.scanFile and await callback result.
        val candidatePath = deriveAbsolutePath(snapshot, targetDisplayName)
        if (!candidatePath.isNullOrBlank()) {
            AppErrorLog.info(tag = TAG, message = "Running MediaScannerConnection.scanFile for '$candidatePath'")
            val scannedUri = scanFileAndAwait(candidatePath, mimeType.ifBlank { null })
            AppErrorLog.info(tag = TAG, message = "MediaScannerConnection.scanFile result uri=$scannedUri for '$candidatePath'")
            if (scannedUri != null && isUriReadable(scannedUri)) {
                val scannedSize = readUriByteCount(scannedUri)
                val scannedSnap = queryTrackFileSnapshotOrNull(scannedUri, includePending = true)
                if (expectedSizeBytes <= 0L || scannedSize == expectedSizeBytes) {
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Resolved renamed file via scanFile: uri=$scannedUri " +
                            "displayName='${scannedSnap?.displayName}' data='${scannedSnap?.dataPath}' size=$scannedSize",
                    )
                    return scannedUri
                }
                if (firstReadableCandidate == null) {
                    firstReadableCandidate = scannedUri
                }
            }
        }

        // 4. Re-query MediaStore (including pending) after scan completed.
        val reQueried = queryMediaStoreUriByFolderAndName(
            volumeName = volumeName,
            relativePath = snapshot.relativePath,
            folderColumnValue = snapshot.folderColumnValue,
            displayName = targetDisplayName,
            includePending = true,
            expectedSizeBytes = expectedSizeBytes,
        )
        if (reQueried != null && isUriReadable(reQueried)) {
            val rqSnap = queryTrackFileSnapshotOrNull(reQueried, includePending = true)
            AppErrorLog.info(
                tag = TAG,
                message = "Resolved renamed file via post-scan MediaStore query: uri=$reQueried " +
                    "displayName='${rqSnap?.displayName}' data='${rqSnap?.dataPath}'",
            )
            return reQueried
        }

        if (firstReadableCandidate != null) {
            val candSnap = queryTrackFileSnapshotOrNull(firstReadableCandidate, includePending = true)
            AppErrorLog.info(
                tag = TAG,
                message = "Using first readable candidate after rename: uri=$firstReadableCandidate " +
                    "displayName='${candSnap?.displayName}' data='${candSnap?.dataPath}'",
            )
            return firstReadableCandidate
        }

        // Final ID re-query log right before declaring renamed file missing.
        val finalOldSnap = queryTrackFileSnapshotOrNull(oldUri, includePending = true)
            ?: queryRowByIdFallback(oldUri, includePending = true)
        AppErrorLog.warn(
            tag = TAG,
            message = "Post-rename resolution exhausted retries for oldUri=$oldUri target='$targetDisplayName': " +
                "finalRowFound=${finalOldSnap != null} displayName='${finalOldSnap?.displayName}' data='${finalOldSnap?.dataPath}'",
        )

        // 5. Only recreate via MediaStore.insert if caller explicitly requested it AND no matching
        // MediaStore row or physical file exists on disk (never create duplicates).
        if (workingFileForInsertFallback != null &&
            workingFileForInsertFallback.exists() &&
            workingFileForInsertFallback.length() > 0L &&
            !hasExistingFileOnDiskOrMediaStore(volumeName, snapshot, targetDisplayName)
        ) {
            val inserted = recreateFileViaMediaStoreInsert(
                srcFile = workingFileForInsertFallback,
                volumeName = volumeName,
                relativePath = snapshot.relativePath,
                legacyFolderPath = snapshot.dataPath?.substringBeforeLast('/', ""),
                displayName = targetDisplayName,
                title = targetTitle,
                mimeType = mimeType,
            )
            if (inserted != null) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Recreated missing renamed file via MediaStore.insert from verified working copy: $inserted",
                )
                return inserted
            }
        }

        return null
    }

    private suspend fun scanFileAndAwait(path: String, mimeType: String?): Uri? {
        val override = mediaScannerOverride
        if (override != null) {
            return runCatching { override(path, mimeType) }
                .onFailure { AppErrorLog.warn(TAG, "mediaScannerOverride failed for '$path'", it) }
                .getOrNull()
        }
        val timeoutMs = if ("robolectric".equals(Build.FINGERPRINT, ignoreCase = true)) {
            25L
        } else {
            MEDIA_SCAN_TIMEOUT_MS
        }
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                runCatching {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(path),
                        if (mimeType.isNullOrBlank()) null else arrayOf(mimeType),
                    ) { _, uri ->
                        if (cont.isActive) {
                            cont.resume(uri)
                        }
                    }
                }.onFailure { t ->
                    AppErrorLog.warn(TAG, "MediaScannerConnection.scanFile threw for '$path'", t)
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        }
    }

    private fun recreateFileViaMediaStoreInsert(
        srcFile: File,
        volumeName: String?,
        relativePath: String?,
        legacyFolderPath: String?,
        displayName: String,
        title: String,
        mimeType: String,
    ): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            queryMediaStoreUriByFolderAndName(
                volumeName = volumeName,
                relativePath = relativePath,
                folderColumnValue = relativePath,
                displayName = displayName,
                includePending = true,
            ) != null
        ) {
            AppErrorLog.warn(
                tag = TAG,
                message = "Skipping MediaStore.insert for '$displayName' because an entry already exists in '$relativePath'",
            )
            return null
        }
        val collectionUri = mediaStoreCollectionUri(volumeName)
        val safeRelativePath = normalizeRelativePath(relativePath) ?: "Music/"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.TITLE, title.ifBlank { displayName.substringBeforeLast('.') })
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType.ifBlank { "audio/mpeg" })
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, safeRelativePath)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            } else {
                val baseDir = legacyFolderPath?.takeIf { it.isNotBlank() }?.let(::File)
                    ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                baseDir.mkdirs()
                @Suppress("DEPRECATION")
                put(MediaStore.Audio.Media.DATA, File(baseDir, displayName).absolutePath)
            }
        }
        val destUri = runCatching { contentResolver.insert(collectionUri, values) }
            .onFailure { t ->
                AppErrorLog.warn(TAG, "MediaStore.insert failed for '$displayName' in '$safeRelativePath'", t)
            }
            .getOrNull() ?: return null

        val written = writeTempFileToUri(srcFile, destUri)
        if (written <= 0L || written != srcFile.length()) {
            AppErrorLog.warn(
                tag = TAG,
                message = "MediaStore.insert copy mismatch for $destUri (written=$written expected=${srcFile.length()})",
            )
            runCatching { contentResolver.delete(destUri, null, null) }
            return null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val publishValues = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            runCatching { contentResolver.update(destUri, publishValues, null, null) }
        }

        return if (isUriReadable(destUri)) destUri else null
    }

    private data class VerifyOutcome(
        val verifiedUri: Uri,
        val error: String? = null,
    )

    private suspend fun verifyFinalDestinationUriWithRetry(
        initialUri: Uri,
        expectedBytes: Long,
        expectedTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit,
        lyricsEdit: AudioLyricsEdit = AudioLyricsEdit.Keep,
        isSafTrack: Boolean,
        volumeName: String?,
        snapshot: FileSnapshot,
        targetDisplayName: String,
        targetTitle: String,
    ): VerifyOutcome {
        var activeUri = initialUri
        var lastError: String? = null
        for ((index, delayMs) in POST_RENAME_RETRY_DELAYS_MS.withIndex()) {
            if (delayMs > 0L) delay(delayMs)
            val err = verifyFinalDestinationUri(
                finalUri = activeUri,
                expectedBytes = expectedBytes,
                expectedTitle = expectedTitle,
                mimeType = mimeType,
                coverEdit = coverEdit,
                lyricsEdit = lyricsEdit,
            )
            if (err == null) return VerifyOutcome(verifiedUri = activeUri, error = null)
            lastError = err

            // If URI became stale or size mismatched after rename, attempt to re-resolve before failing.
            if (!isSafTrack && targetDisplayName.isNotBlank()) {
                val reQueried = queryMediaStoreUriByFolderAndName(
                    volumeName = volumeName,
                    relativePath = snapshot.relativePath,
                    folderColumnValue = snapshot.folderColumnValue,
                    displayName = targetDisplayName,
                    includePending = true,
                    expectedSizeBytes = expectedBytes,
                )?.takeIf { it != activeUri && isUriReadable(it) }
                val altUri = if (reQueried == null && index == POST_RENAME_RETRY_DELAYS_MS.lastIndex) {
                    val path = deriveAbsolutePath(snapshot, targetDisplayName)
                    if (!path.isNullOrBlank()) {
                        scanFileAndAwait(path, mimeType.ifBlank { null })?.takeIf { it != activeUri && isUriReadable(it) }
                    } else {
                        null
                    }
                } else {
                    reQueried
                }
                if (altUri != null) {
                    val altErr = verifyFinalDestinationUri(
                        finalUri = altUri,
                        expectedBytes = expectedBytes,
                        expectedTitle = expectedTitle,
                        mimeType = mimeType,
                        coverEdit = coverEdit,
                        lyricsEdit = lyricsEdit,
                    )
                    if (altErr == null) {
                        AppErrorLog.info(TAG, "Step 7 verification succeeded after re-resolving URI from $activeUri to $altUri")
                        return VerifyOutcome(verifiedUri = altUri, error = null)
                    }
                }
            }
        }
        return VerifyOutcome(verifiedUri = activeUri, error = lastError)
    }

    private fun readUriByteCount(uri: Uri): Long = runCatching {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        var total = 0L
        contentResolver.openInputStream(uri)?.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
            }
        } ?: return@runCatching -1L
        total
    }.onFailure { t ->
        AppErrorLog.warn(TAG, "openInputStream failed reading byte count for $uri", t)
    }.getOrDefault(-1L)

    private fun verifyFinalDestinationUri(
        finalUri: Uri,
        expectedBytes: Long,
        expectedTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit = AudioCoverEdit.Keep,
        lyricsEdit: AudioLyricsEdit = AudioLyricsEdit.Keep,
    ): String? {
        val streamReadBytes = readUriByteCount(finalUri)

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
            coverEdit = coverEdit,
            lyricsEdit = lyricsEdit,
        )) {
            is TagEditResult.Success -> null
            is TagEditResult.Failure -> verify.reason
        }
    }

    private fun isUriReadable(uri: Uri): Boolean = try {
        val stream = contentResolver.openInputStream(uri)
        if (stream == null) {
            AppErrorLog.warn(
                tag = TAG,
                message = "isUriReadable failed for $uri: openInputStream returned null",
            )
            false
        } else {
            stream.use { input ->
                val buf = ByteArray(16)
                val read = input.read(buf)
                if (read < 0) {
                    AppErrorLog.warn(
                        tag = TAG,
                        message = "isUriReadable failed for $uri: input.read returned $read (EOF)",
                    )
                    false
                } else {
                    true
                }
            }
        }
    } catch (t: Throwable) {
        AppErrorLog.warn(
            tag = TAG,
            message = "isUriReadable threw for $uri: ${t.javaClass.simpleName}: ${t.message}",
            throwable = t,
        )
        false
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

    private data class WriteOutcome(
        val writtenBytes: Long,
        val openedForWrite: Boolean,
        val failure: Throwable? = null,
    )

    private fun writeTempFileToUri(srcFile: File, destUri: Uri): Long =
        writeTempFileToUriOutcome(srcFile, destUri).writtenBytes

    private fun writeTempFileToUriOutcome(srcFile: File, destUri: Uri): WriteOutcome {
        var opened = false
        return try {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            val pfd = try {
                contentResolver.openFileDescriptor(destUri, "rwt")
            } catch (sec: SecurityException) {
                throw sec
            } catch (_: Throwable) {
                contentResolver.openFileDescriptor(destUri, "wt")
            }
            if (pfd != null) {
                opened = true
                var written = 0L
                pfd.use { descriptor ->
                    FileOutputStream(descriptor.fileDescriptor).use { out ->
                        // Ensure no trailing garbage bytes remain on Android 10-15 FUSE providers.
                        runCatching { out.channel.truncate(0L) }
                        FileInputStream(srcFile).use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                                written += read
                            }
                            out.flush()
                            runCatching { descriptor.fileDescriptor.sync() }
                                .onFailure { t ->
                                    AppErrorLog.warn(TAG, "fsync failed for $destUri", t)
                                }
                        }
                    }
                }
                WriteOutcome(writtenBytes = written, openedForWrite = true)
            } else {
                var written = 0L
                val outStream = contentResolver.openOutputStream(destUri, "wt")
                    ?: return WriteOutcome(writtenBytes = -1L, openedForWrite = false)
                opened = true
                outStream.use { out: OutputStream ->
                    FileInputStream(srcFile).use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            written += read
                        }
                        out.flush()
                    }
                }
                WriteOutcome(writtenBytes = written, openedForWrite = true)
            }
        } catch (t: Throwable) {
            AppErrorLog.warn(TAG, "writeTempFileToUri failed for $destUri (opened=$opened)", t)
            WriteOutcome(writtenBytes = -1L, openedForWrite = opened, failure = t)
        }
    }

    private data class RestoreOutcome(
        val restoredUri: Uri?,
        val securityException: SecurityException? = null,
        val permissionTargetUri: Uri? = null,
        val recoverableIntentSender: IntentSender? = null,
    )

    private sealed interface MetadataUpdateOutcome {
        data object Updated : MetadataUpdateOutcome
        data object UpdatedWithoutPending : MetadataUpdateOutcome
        data object ZeroRows : MetadataUpdateOutcome
        data class SecurityFailure(
            val error: SecurityException,
            val attemptedValues: ContentValues = ContentValues(),
        ) : MetadataUpdateOutcome
    }

    /**
     * Rolls back from [backupFile] WITHOUT assuming the old URI still exists:
     * 1. Attempts resolved [currentUri] first.
     * 2. For MediaStore tracks, queries `RELATIVE_PATH` + attempted/original `DISPLAY_NAME`.
     * 3. Runs `MediaScannerConnection.scanFile` on attempted/original paths.
     * 4. Only tries [fallbackOriginalUri] if rename did not commit or it is still readable.
     * 5. Preserves any [RecoverableSecurityException] / [SecurityException] so callers can prompt
     *    the user for write consent on the resolved URI instead of failing silently.
     * Backup file is NEVER deleted here.
     */
    private suspend fun restoreAndRevertMetadata(
        backupFile: File,
        currentUri: Uri,
        originalFileName: String,
        attemptedFileName: String,
        originalTitle: String,
        isSafTrack: Boolean,
        snapshot: FileSnapshot,
        savedVolumeName: String?,
        mimeType: String,
        fallbackOriginalUri: Uri = currentUri,
        allowInsertFallback: Boolean = true,
        renameCommitted: Boolean = false,
        originalDateAddedSec: Long = 0L,
        originalDateModifiedSec: Long = 0L,
        clearPending: Boolean = false,
        restoreBytes: Boolean = true,
    ): RestoreOutcome {
        if (!restoreBytes) {
            if (!isSafTrack) {
                val resolvedByFolder = if (renameCommitted) {
                    listOf(attemptedFileName, originalFileName)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .firstNotNullOfOrNull { name ->
                            queryMediaStoreUriByFolderAndName(
                                volumeName = savedVolumeName,
                                relativePath = snapshot.relativePath,
                                folderColumnValue = snapshot.folderColumnValue,
                                displayName = name,
                                includePending = true,
                            )
                        }
                } else {
                    null
                }
                val targetUri = when {
                    isUriReadable(currentUri) -> currentUri
                    resolvedByFolder != null -> resolvedByFolder
                    isUriReadable(fallbackOriginalUri) -> fallbackOriginalUri
                    else -> currentUri
                }
                val shouldClearPending = clearPending || isMediaStoreRowPending(targetUri)
                if (renameCommitted && originalFileName.isNotBlank()) {
                    // Revert DISPLAY_NAME cleanly first without touching IS_PENDING=1.
                    updateDisplayNameOnlyOutcome(targetUri, originalFileName)
                }
                if (originalFileName.isNotBlank() || originalTitle.isNotBlank()) {
                    val outcome = updateMediaStoreMetadataOutcome(
                        uri = targetUri,
                        newTitle = originalTitle,
                        newDisplayName = if (renameCommitted) originalFileName else null,
                        originalDateAddedSec = originalDateAddedSec,
                        originalDateModifiedSec = originalDateModifiedSec,
                        clearPending = shouldClearPending,
                    )
                    if (shouldClearPending && outcome != MetadataUpdateOutcome.Updated && outcome != MetadataUpdateOutcome.UpdatedWithoutPending) {
                        clearMediaStorePendingBestEffort(targetUri, volumeName = savedVolumeName, snapshot = snapshot, displayName = originalFileName)
                    }
                    if (fallbackOriginalUri != targetUri && (clearPending || isMediaStoreRowPending(fallbackOriginalUri))) {
                        clearMediaStorePendingBestEffort(fallbackOriginalUri, volumeName = savedVolumeName, snapshot = snapshot, displayName = originalFileName)
                    }
                    if (outcome is MetadataUpdateOutcome.SecurityFailure) {
                        return RestoreOutcome(
                            restoredUri = null,
                            securityException = outcome.error,
                            permissionTargetUri = targetUri,
                            recoverableIntentSender = extractRecoverableIntentSender(outcome.error, targetUri),
                        )
                    }
                } else if (shouldClearPending) {
                    clearMediaStorePendingBestEffort(targetUri, volumeName = savedVolumeName, snapshot = snapshot, displayName = originalFileName)
                }
                val afterRollbackSnap = queryTrackFileSnapshotOrNull(targetUri, includePending = true)
                    ?: queryRowByIdFallback(targetUri, includePending = true)
                AppErrorLog.info(
                    tag = TAG,
                    message = "AFTER rollback row state (metadata-only) uri=$targetUri " +
                        "found=${afterRollbackSnap != null} displayName='${afterRollbackSnap?.displayName}' " +
                        "data='${afterRollbackSnap?.dataPath}' size=${afterRollbackSnap?.sizeBytes} " +
                        "dateMod=${afterRollbackSnap?.dateModifiedSec}",
                )
            }
            return RestoreOutcome(restoredUri = currentUri)
        }

        if (!backupFile.exists() || backupFile.length() <= 0L) {
            AppErrorLog.record(TAG, "Cannot restore backup: backup missing or empty at ${backupFile.absolutePath}")
            if (!isSafTrack && (clearPending || isMediaStoreRowPending(currentUri))) {
                clearMediaStorePendingBestEffort(currentUri)
            }
            return RestoreOutcome(restoredUri = null)
        }

        val candidates = LinkedHashSet<Uri>()
        candidates.add(currentUri)

        if (!isSafTrack) {
            for (name in listOf(attemptedFileName, originalFileName).filter { it.isNotBlank() }.distinct()) {
                queryMediaStoreUriByFolderAndName(
                    volumeName = savedVolumeName,
                    relativePath = snapshot.relativePath,
                    folderColumnValue = snapshot.folderColumnValue,
                    displayName = name,
                    includePending = true,
                )?.let(candidates::add)
            }
        }
        if (fallbackOriginalUri != currentUri && (!renameCommitted || isUriReadable(fallbackOriginalUri))) {
            candidates.add(fallbackOriginalUri)
        }

        var capturedSec: SecurityException? = null
        var capturedSecUri: Uri? = null
        var capturedSender: IntentSender? = null
        var restoredTargetUri: Uri? = null

        fun tryWriteCandidate(candidate: Uri): Boolean {
            val outcome = writeTempFileToUriOutcome(backupFile, candidate)
            if (outcome.writtenBytes == backupFile.length()) {
                return true
            }
            val sec = outcome.failure as? SecurityException
            if (sec != null && capturedSec == null) {
                capturedSec = sec
                capturedSecUri = candidate
                capturedSender = extractRecoverableIntentSender(sec, candidate)
            }
            return false
        }

        for (candidate in candidates) {
            if (tryWriteCandidate(candidate)) {
                restoredTargetUri = candidate
                break
            }
        }

        if (restoredTargetUri == null && !isSafTrack) {
            // Try MediaScannerConnection on both possible filenames before recreating via MediaStore.insert.
            for (name in listOf(attemptedFileName, originalFileName).filter { it.isNotBlank() }.distinct()) {
                val path = deriveAbsolutePath(snapshot, name) ?: continue
                val scanned = scanFileAndAwait(path, mimeType.ifBlank { null })
                if (scanned != null && scanned !in candidates && tryWriteCandidate(scanned)) {
                    restoredTargetUri = scanned
                    AppErrorLog.info(TAG, "Rollback located target via MediaScannerConnection: $scanned")
                    break
                }
            }
        }

        if (restoredTargetUri == null && !isSafTrack && allowInsertFallback) {
            // Only recreate original file via MediaStore.insert when rename did NOT commit AND NO entry
            // exists on disk or in MediaStore (including pending rows), so rollback never duplicates.
            val existingPresent = listOf(attemptedFileName, originalFileName)
                .filter { it.isNotBlank() }
                .distinct()
                .any { name -> hasExistingFileOnDiskOrMediaStore(savedVolumeName, snapshot, name) }
            if (existingPresent) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Skipping rollback MediaStore.insert because file already exists on disk or in MediaStore; backup KEPT at ${backupFile.absolutePath}",
                )
            } else {
                val recreateName = originalFileName.ifBlank { attemptedFileName.ifBlank { backupFile.name } }
                val recreated = recreateFileViaMediaStoreInsert(
                    srcFile = backupFile,
                    volumeName = savedVolumeName,
                    relativePath = snapshot.relativePath,
                    legacyFolderPath = snapshot.dataPath?.substringBeforeLast('/', ""),
                    displayName = recreateName,
                    title = originalTitle,
                    mimeType = mimeType,
                )
                if (recreated != null) {
                    AppErrorLog.info(
                        tag = TAG,
                        message = "Rollback recreated original file via MediaStore.insert from backup: $recreated (backup retained at ${backupFile.absolutePath})",
                    )
                    return RestoreOutcome(restoredUri = recreated)
                }
            }
        }

        if (restoredTargetUri == null) {
            if (!isSafTrack) {
                for (u in (candidates + fallbackOriginalUri + currentUri).distinct()) {
                    if (clearPending || isMediaStoreRowPending(u)) {
                        clearMediaStorePendingBestEffort(u, volumeName = savedVolumeName, snapshot = snapshot, displayName = originalFileName)
                    }
                }
            }
            AppErrorLog.record(
                tag = TAG,
                message = "Backup restoration failed for all candidates (oldUri=$fallbackOriginalUri, currentUri=$currentUri, permissionUri=$capturedSecUri); backup KEPT at ${backupFile.absolutePath}",
                throwable = capturedSec,
            )
            return RestoreOutcome(
                restoredUri = null,
                securityException = capturedSec,
                permissionTargetUri = capturedSecUri,
                recoverableIntentSender = capturedSender,
            )
        }

        if (isSafTrack) {
            if (originalFileName.isNotBlank()) {
                runCatching {
                    DocumentsContract.renameDocument(contentResolver, restoredTargetUri, originalFileName)
                }
            }
        } else {
            val shouldClearPending = clearPending || isMediaStoreRowPending(restoredTargetUri)
            if (renameCommitted && originalFileName.isNotBlank()) {
                updateDisplayNameOnlyOutcome(restoredTargetUri, originalFileName)
            }
            val revertOutcome = updateMediaStoreMetadataOutcome(
                uri = restoredTargetUri,
                newTitle = originalTitle,
                newDisplayName = originalFileName.ifBlank { null },
                originalDateAddedSec = originalDateAddedSec,
                originalDateModifiedSec = originalDateModifiedSec,
                clearPending = shouldClearPending,
            )
            if (shouldClearPending && revertOutcome != MetadataUpdateOutcome.Updated && revertOutcome != MetadataUpdateOutcome.UpdatedWithoutPending) {
                clearMediaStorePendingBestEffort(restoredTargetUri, volumeName = savedVolumeName, snapshot = snapshot, displayName = originalFileName)
            }
            if (fallbackOriginalUri != restoredTargetUri && (clearPending || isMediaStoreRowPending(fallbackOriginalUri))) {
                clearMediaStorePendingBestEffort(fallbackOriginalUri, volumeName = savedVolumeName, snapshot = snapshot, displayName = originalFileName)
            }
            val afterRollbackSnap = queryTrackFileSnapshotOrNull(restoredTargetUri, includePending = true)
                ?: queryRowByIdFallback(restoredTargetUri, includePending = true)
            AppErrorLog.info(
                tag = TAG,
                message = "AFTER rollback row state uri=$restoredTargetUri " +
                    "found=${afterRollbackSnap != null} displayName='${afterRollbackSnap?.displayName}' " +
                    "data='${afterRollbackSnap?.dataPath}' size=${afterRollbackSnap?.sizeBytes} " +
                    "dateMod=${afterRollbackSnap?.dateModifiedSec}",
            )
        }
        AppErrorLog.info(TAG, "Backup restored successfully to $restoredTargetUri (backup retained at ${backupFile.absolutePath})")
        return RestoreOutcome(restoredUri = restoredTargetUri)
    }

    private fun extractRecoverableIntentSender(
        throwable: Throwable?,
        targetUri: Uri?,
    ): IntentSender? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && throwable is RecoverableSecurityException) {
            return runCatching { throwable.userAction.actionIntent.intentSender }.getOrNull()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && targetUri != null && isMediaStoreUri(targetUri)) {
            val canonicalUri = AudioWriteRequestHelper.toCanonicalAudioUri(targetUri)
            return AudioWriteRequestHelper.createWritePendingIntent(context, canonicalUri)?.intentSender
        }
        return null
    }

    private data class PostScanMediaStoreRow(
        val title: String?,
        val albumId: Long?,
        val dateModifiedSec: Long?,
        val generationModified: Long?,
    )

    private fun queryPostScanMediaStoreRow(uri: Uri): PostScanMediaStoreRow? = runCatching {
        val projection = buildList {
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DATE_MODIFIED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.MediaColumns.GENERATION_MODIFIED)
            }
        }.toTypedArray()
        contentResolver.query(uri, projection, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val albumIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val modIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            val genIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.MediaColumns.GENERATION_MODIFIED)
            } else {
                -1
            }
            PostScanMediaStoreRow(
                title = if (titleIdx >= 0 && !c.isNull(titleIdx)) c.getString(titleIdx) else null,
                albumId = if (albumIdx >= 0 && !c.isNull(albumIdx)) c.getLong(albumIdx) else null,
                dateModifiedSec = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else null,
                generationModified = if (genIdx >= 0 && !c.isNull(genIdx)) c.getLong(genIdx) else null,
            )
        }
    }.onFailure { t ->
        AppErrorLog.warn(TAG, "queryPostScanMediaStoreRow failed for $uri", t)
    }.getOrNull()

    private fun queryMediaStoreTitle(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(MediaStore.Audio.Media.TITLE), null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val idx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
            if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null
        }
    }.getOrNull()

    private fun areFilesByteIdentical(first: File, second: File): Boolean {
        if (!first.exists() || !second.exists()) return false
        if (first.length() != second.length()) return false
        return runCatching {
            val bufA = ByteArray(COPY_BUFFER_BYTES)
            val bufB = ByteArray(COPY_BUFFER_BYTES)
            FileInputStream(first).use { inA ->
                FileInputStream(second).use { inB ->
                    while (true) {
                        val readA = inA.read(bufA)
                        val readB = inB.read(bufB)
                        if (readA != readB) return@use false
                        if (readA <= 0) return@use true
                        for (i in 0 until readA) {
                            if (bufA[i] != bufB[i]) return@use false
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    true
                }
            }
        }.getOrDefault(false)
    }

    private fun setMediaStorePendingOutcome(uri: Uri, pending: Boolean): MetadataUpdateOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return MetadataUpdateOutcome.ZeroRows
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.IS_PENDING, if (pending) 1 else 0)
        }
        return try {
            if (contentResolver.update(uri, values, null, null) > 0) {
                MetadataUpdateOutcome.Updated
            } else {
                MetadataUpdateOutcome.ZeroRows
            }
        } catch (sec: SecurityException) {
            AppErrorLog.warn(TAG, "setMediaStorePending($pending) hit SecurityException for $uri", sec)
            MetadataUpdateOutcome.SecurityFailure(sec)
        } catch (t: Throwable) {
            AppErrorLog.warn(TAG, "setMediaStorePending($pending) failed for $uri", t)
            MetadataUpdateOutcome.ZeroRows
        }
    }

    private fun updateWithPendingMatchBundle(uri: Uri, values: ContentValues): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        val extras = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        return contentResolver.update(uri, values, extras)
    }

    private fun isMediaStoreRowPending(uri: Uri?): Boolean {
        if (uri == null || uri == Uri.EMPTY || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !isMediaStoreUri(uri)) {
            return false
        }
        val projection = arrayOf(MediaStore.Audio.Media.IS_PENDING)
        return runCatching {
            val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bundle = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                runCatching { contentResolver.query(uri, projection, bundle, null) }.getOrNull()
                    ?: contentResolver.query(uri, projection, null, null, null)
            } else {
                contentResolver.query(uri, projection, null, null, null)
            }
            cursor?.use { c ->
                if (!c.moveToFirst()) return@use false
                val idx = c.getColumnIndex(MediaStore.Audio.Media.IS_PENDING)
                idx >= 0 && !c.isNull(idx) && c.getInt(idx) == 1
            } ?: false
        }.getOrDefault(false)
    }

    private fun clearPendingIfRowPending(uri: Uri?) {
        if (uri != null && isMediaStoreRowPending(uri)) {
            clearMediaStorePendingBestEffort(uri)
        }
    }

    private fun updateDisplayNameOnlyOutcome(
        uri: Uri,
        newDisplayName: String,
    ): MetadataUpdateOutcome {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, newDisplayName)
        }
        return try {
            val rows = contentResolver.update(uri, values, null, null)
            AppErrorLog.info(TAG, "contentResolver.update rename (DISPLAY_NAME only) uri=$uri rows=$rows name='$newDisplayName'")
            if (rows > 0) {
                MetadataUpdateOutcome.Updated
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bundleRows = runCatching { updateWithPendingMatchBundle(uri, values) }
                    .onFailure { t -> AppErrorLog.warn(TAG, "rename (DISPLAY_NAME only, MATCH_PENDING) failed for $uri", t) }
                    .getOrDefault(0)
                if (bundleRows > 0) {
                    AppErrorLog.info(TAG, "contentResolver.update rename (DISPLAY_NAME only, MATCH_PENDING) uri=$uri rows=$bundleRows")
                    MetadataUpdateOutcome.Updated
                } else {
                    MetadataUpdateOutcome.ZeroRows
                }
            } else {
                MetadataUpdateOutcome.ZeroRows
            }
        } catch (sec: SecurityException) {
            AppErrorLog.warn(TAG, "rename (DISPLAY_NAME only) hit SecurityException for $uri", sec)
            MetadataUpdateOutcome.SecurityFailure(sec, values)
        } catch (t: Throwable) {
            AppErrorLog.warn(TAG, "rename (DISPLAY_NAME only) failed for $uri", t)
            MetadataUpdateOutcome.ZeroRows
        }
    }

    private fun clearMediaStorePendingBestEffort(
        uri: Uri,
        volumeName: String? = null,
        snapshot: FileSnapshot? = null,
        displayName: String = "",
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.IS_PENDING, 0)
        }
        val primaryRows = runCatching { contentResolver.update(uri, values, null, null) }
            .onFailure { t -> AppErrorLog.warn(TAG, "Failed clearing IS_PENDING=0 for $uri", t) }
            .getOrDefault(0)
        if (primaryRows > 0) {
            AppErrorLog.info(TAG, "Cleared IS_PENDING=0 on $uri (rows=$primaryRows)")
            return
        }
        val bundleRows = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { updateWithPendingMatchBundle(uri, values) }
                .onFailure { t -> AppErrorLog.warn(TAG, "Bundle IS_PENDING=0 clear failed for $uri", t) }
                .getOrDefault(0)
        } else {
            0
        }
        if (bundleRows > 0) {
            AppErrorLog.info(TAG, "Cleared IS_PENDING=0 via MATCH_PENDING bundle on $uri (rows=$bundleRows)")
            return
        }
        if (snapshot != null && displayName.isNotBlank()) {
            val resolved = queryMediaStoreUriByFolderAndName(
                volumeName = volumeName,
                relativePath = snapshot.relativePath,
                folderColumnValue = snapshot.folderColumnValue,
                displayName = displayName,
                includePending = true,
            )?.takeIf { it != uri }
            if (resolved != null) {
                val resolvedRows = runCatching { contentResolver.update(resolved, values, null, null) }
                    .getOrDefault(0)
                if (resolvedRows > 0) {
                    AppErrorLog.info(TAG, "Cleared IS_PENDING=0 on re-resolved URI $resolved (rows=$resolvedRows)")
                    return
                }
            }
        }
        AppErrorLog.warn(TAG, "Clearing IS_PENDING=0 returned 0 rows (non-fatal) for $uri")
    }

    private fun restoreMediaStoreDateModifiedOnly(
        uri: Uri,
        originalDateModifiedSec: Long,
    ): MetadataUpdateOutcome {
        if (originalDateModifiedSec <= 0L) return MetadataUpdateOutcome.Updated
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DATE_MODIFIED, originalDateModifiedSec)
        }
        return try {
            val rows = contentResolver.update(uri, values, null, null)
            if (rows > 0) return MetadataUpdateOutcome.Updated
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bundleRows = runCatching { updateWithPendingMatchBundle(uri, values) }.getOrDefault(0)
                if (bundleRows > 0) return MetadataUpdateOutcome.Updated
            }
            MetadataUpdateOutcome.ZeroRows
        } catch (sec: SecurityException) {
            AppErrorLog.warn(TAG, "restoreMediaStoreDateModifiedOnly hit SecurityException for $uri", sec)
            MetadataUpdateOutcome.SecurityFailure(sec, ContentValues(values))
        } catch (t: Throwable) {
            AppErrorLog.warn(TAG, "restoreMediaStoreDateModifiedOnly failed for $uri", t)
            MetadataUpdateOutcome.ZeroRows
        }
    }

    private fun updateMediaStoreMetadataOutcome(
        uri: Uri,
        newTitle: String,
        newDisplayName: String?,
        originalDateAddedSec: Long = 0L,
        originalDateModifiedSec: Long = 0L,
        clearPending: Boolean = false,
        setPending: Boolean = false,
    ): MetadataUpdateOutcome {
        val pendingVal: Int? = when {
            setPending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> 1
            clearPending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> 0
            else -> null
        }
        val primaryValues = ContentValues().apply {
            if (newTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, newTitle)
            if (!newDisplayName.isNullOrBlank()) put(MediaStore.Audio.Media.DISPLAY_NAME, newDisplayName)
            if (pendingVal != null) put(MediaStore.Audio.Media.IS_PENDING, pendingVal)
            if (originalDateAddedSec > 0L) put(MediaStore.Audio.Media.DATE_ADDED, originalDateAddedSec)
            if (originalDateModifiedSec > 0L) put(MediaStore.Audio.Media.DATE_MODIFIED, originalDateModifiedSec)
        }
        return applyContentValuesWithTimestampFallback(
            uri = uri,
            primaryValues = primaryValues,
            newTitle = newTitle,
            newDisplayName = newDisplayName,
            originalDateAddedSec = originalDateAddedSec,
            originalDateModifiedSec = originalDateModifiedSec,
            clearPending = clearPending,
            setPending = setPending,
        )
    }

    /**
     * Applies [primaryValues] on [uri] with strict timestamp preservation:
     * 1. Attempts full values (including `DATE_ADDED` + `DATE_MODIFIED`).
     * 2. If a non-security error/0 rows occurs and `DATE_ADDED` was included, retries keeping
     *    `DATE_MODIFIED` intact (dropping only `DATE_ADDED`, which OEM MediaProviders often reject).
     * 3. Only if that also fails with a non-security error/0 rows, retries without timestamps.
     * On any [SecurityException], returns [MetadataUpdateOutcome.SecurityFailure] immediately
     * carrying the exact [ContentValues] to retry after user consent.
     */
    private fun applyContentValuesWithTimestampFallback(
        uri: Uri,
        primaryValues: ContentValues,
        newTitle: String,
        newDisplayName: String?,
        originalDateAddedSec: Long,
        originalDateModifiedSec: Long,
        clearPending: Boolean,
        setPending: Boolean = false,
    ): MetadataUpdateOutcome {
        val pendingVal: Int? = when {
            setPending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> 1
            clearPending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> 0
            else -> null
        }
        if (primaryValues.size() == 0) return MetadataUpdateOutcome.Updated

        val pendingRetryValues = ContentValues(primaryValues).apply {
            if (originalDateAddedSec > 0L) remove(MediaStore.Audio.Media.DATE_ADDED)
            if (originalDateModifiedSec > 0L) put(MediaStore.Audio.Media.DATE_MODIFIED, originalDateModifiedSec)
        }.takeIf { it.size() > 0 } ?: ContentValues(primaryValues)

        val primaryOutcome = try {
            val rows = contentResolver.update(uri, primaryValues, null, null)
            AppErrorLog.info(TAG, "contentResolver.update tier=1 uri=$uri rows=$rows keys=${primaryValues.keySet()}")
            if (rows > 0) {
                MetadataUpdateOutcome.Updated
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bundleRows = runCatching { updateWithPendingMatchBundle(uri, primaryValues) }
                    .onFailure { t -> AppErrorLog.warn(TAG, "contentResolver.update tier=1b (MATCH_PENDING) failed for $uri", t) }
                    .getOrDefault(0)
                if (bundleRows > 0) {
                    AppErrorLog.info(TAG, "contentResolver.update tier=1b (MATCH_PENDING) uri=$uri rows=$bundleRows")
                    MetadataUpdateOutcome.Updated
                } else {
                    MetadataUpdateOutcome.ZeroRows
                }
            } else {
                MetadataUpdateOutcome.ZeroRows
            }
        } catch (sec: SecurityException) {
            AppErrorLog.warn(TAG, "contentResolver.update tier=1 hit fallback SecurityException for $uri", sec)
            return MetadataUpdateOutcome.SecurityFailure(sec, pendingRetryValues)
        } catch (t: Throwable) {
            AppErrorLog.warn(TAG, "contentResolver.update tier=1 failed for $uri (timestamps=all)", t)
            MetadataUpdateOutcome.ZeroRows
        }
        if (primaryOutcome == MetadataUpdateOutcome.Updated) {
            return primaryOutcome
        }

        // Tier 2: Preserve DATE_MODIFIED even when the provider rejects DATE_ADDED.
        if (originalDateAddedSec > 0L && originalDateModifiedSec > 0L) {
            val dateModifiedOnlyValues = ContentValues().apply {
                if (newTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, newTitle)
                if (!newDisplayName.isNullOrBlank()) put(MediaStore.Audio.Media.DISPLAY_NAME, newDisplayName)
                if (pendingVal != null) put(MediaStore.Audio.Media.IS_PENDING, pendingVal)
                put(MediaStore.Audio.Media.DATE_MODIFIED, originalDateModifiedSec)
            }
            val tier2Outcome = try {
                val rows = contentResolver.update(uri, dateModifiedOnlyValues, null, null)
                AppErrorLog.info(TAG, "contentResolver.update tier=2 uri=$uri rows=$rows dateMod=$originalDateModifiedSec")
                if (rows > 0) MetadataUpdateOutcome.Updated else MetadataUpdateOutcome.ZeroRows
            } catch (sec: SecurityException) {
                AppErrorLog.warn(TAG, "Tier-2 contentResolver.update hit fallback SecurityException for $uri", sec)
                return MetadataUpdateOutcome.SecurityFailure(sec, ContentValues(dateModifiedOnlyValues))
            } catch (t: Throwable) {
                AppErrorLog.warn(TAG, "Tier-2 contentResolver.update failed for $uri (timestamps=date_modified_only)", t)
                MetadataUpdateOutcome.ZeroRows
            }
            if (tier2Outcome == MetadataUpdateOutcome.Updated) {
                return tier2Outcome
            }
        }

        // Tier 3: Last resort with IS_PENDING intact — only if the provider rejects explicit timestamps as well.
        if (originalDateAddedSec > 0L || originalDateModifiedSec > 0L) {
            val noTimestampValues = ContentValues().apply {
                if (newTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, newTitle)
                if (!newDisplayName.isNullOrBlank()) put(MediaStore.Audio.Media.DISPLAY_NAME, newDisplayName)
                if (pendingVal != null) put(MediaStore.Audio.Media.IS_PENDING, pendingVal)
            }
            if (noTimestampValues.size() > 0) {
                val tier3Outcome = try {
                    val rows = contentResolver.update(uri, noTimestampValues, null, null)
                    AppErrorLog.info(TAG, "contentResolver.update tier=3 (no timestamps) uri=$uri rows=$rows")
                    if (rows > 0) MetadataUpdateOutcome.Updated else MetadataUpdateOutcome.ZeroRows
                } catch (sec: SecurityException) {
                    AppErrorLog.warn(TAG, "Tier-3 contentResolver.update hit fallback SecurityException for $uri", sec)
                    return MetadataUpdateOutcome.SecurityFailure(sec, ContentValues(noTimestampValues))
                } catch (t: Throwable) {
                    AppErrorLog.warn(TAG, "Tier-3 contentResolver.update failed for $uri", t)
                    MetadataUpdateOutcome.ZeroRows
                }
                if (tier3Outcome == MetadataUpdateOutcome.Updated) {
                    return tier3Outcome
                }
            }
        }

        // Tier 4: On Android 15 (SDK 35), MediaProvider may return 0 rows when setting IS_PENDING=1
        // on a file owned by another app (e.g. Music/Telegram/). Retry without IS_PENDING and report
        // UpdatedWithoutPending so callers do not attempt to clear IS_PENDING=0 afterwards.
        if (setPending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val noPendingWithDateMod = ContentValues().apply {
                if (newTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, newTitle)
                if (!newDisplayName.isNullOrBlank()) put(MediaStore.Audio.Media.DISPLAY_NAME, newDisplayName)
                if (originalDateModifiedSec > 0L) put(MediaStore.Audio.Media.DATE_MODIFIED, originalDateModifiedSec)
            }
            if (noPendingWithDateMod.size() > 0) {
                val tier4Outcome = try {
                    val rows = contentResolver.update(uri, noPendingWithDateMod, null, null)
                    AppErrorLog.info(TAG, "contentResolver.update tier=4 (no IS_PENDING) uri=$uri rows=$rows")
                    if (rows > 0) MetadataUpdateOutcome.UpdatedWithoutPending else MetadataUpdateOutcome.ZeroRows
                } catch (sec: SecurityException) {
                    AppErrorLog.warn(TAG, "Tier-4 contentResolver.update hit fallback SecurityException for $uri", sec)
                    return MetadataUpdateOutcome.SecurityFailure(sec, ContentValues(noPendingWithDateMod))
                } catch (t: Throwable) {
                    AppErrorLog.warn(TAG, "Tier-4 contentResolver.update failed for $uri", t)
                    MetadataUpdateOutcome.ZeroRows
                }
                if (tier4Outcome == MetadataUpdateOutcome.UpdatedWithoutPending) {
                    return tier4Outcome
                }
            }
            if (originalDateModifiedSec > 0L) {
                val noPendingNoDate = ContentValues().apply {
                    if (newTitle.isNotBlank()) put(MediaStore.Audio.Media.TITLE, newTitle)
                    if (!newDisplayName.isNullOrBlank()) put(MediaStore.Audio.Media.DISPLAY_NAME, newDisplayName)
                }
                if (noPendingNoDate.size() > 0) {
                    val tier5Outcome = try {
                        val rows = contentResolver.update(uri, noPendingNoDate, null, null)
                        AppErrorLog.info(TAG, "contentResolver.update tier=5 (no IS_PENDING, no timestamps) uri=$uri rows=$rows")
                        if (rows > 0) MetadataUpdateOutcome.UpdatedWithoutPending else MetadataUpdateOutcome.ZeroRows
                    } catch (sec: SecurityException) {
                        AppErrorLog.warn(TAG, "Tier-5 contentResolver.update hit fallback SecurityException for $uri", sec)
                        return MetadataUpdateOutcome.SecurityFailure(sec, ContentValues(noPendingNoDate))
                    } catch (t: Throwable) {
                        AppErrorLog.warn(TAG, "Tier-5 contentResolver.update failed for $uri", t)
                        MetadataUpdateOutcome.ZeroRows
                    }
                    if (tier5Outcome == MetadataUpdateOutcome.UpdatedWithoutPending) {
                        return tier5Outcome
                    }
                }
            }
        }

        return MetadataUpdateOutcome.ZeroRows
    }

    /**
     * Queries MediaStore on the canonical primary audio collection by exact filesystem `DATA` path
     * to re-bind a track's URI if MediaStore re-scanned the file and assigned a new `trackId`.
     */
    private fun queryMediaStoreUriByDataPath(
        dataPath: String,
        volumeName: String?,
    ): Uri? {
        val cleanPath = dataPath.trim()
        if (cleanPath.isEmpty()) return null
        val collection = mediaStoreCollectionUri(volumeName)
        @Suppress("DEPRECATION")
        val selection = "${MediaStore.Audio.Media.DATA} = ?"
        val selectionArgs = arrayOf(cleanPath)
        val projection = arrayOf(MediaStore.Audio.Media._ID)
        return runCatching {
            contentResolver.query(collection, projection, selection, selectionArgs, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                if (idIdx < 0 || c.isNull(idIdx)) return@use null
                val id = c.getLong(idIdx)
                if (id <= 0L) return@use null
                AudioWriteRequestHelper.toCanonicalAudioUri(ContentUris.withAppendedId(collection, id))
            }
        }.getOrNull()
    }

    private fun rebindUriByDataPaths(
        originalUri: Uri,
        dataPaths: List<String>,
        volumeName: String?,
    ): Uri? {
        for (path in dataPaths.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            val candidate = queryMediaStoreUriByDataPath(path, volumeName)
            if (candidate != null && candidate != originalUri && isUriReadable(candidate)) {
                AppErrorLog.info(TAG, "Rebound missing MediaStore row via DATA='$path': $originalUri -> $candidate")
                return candidate
            }
        }
        return null
    }

    private fun hasExistingFileOnDiskOrMediaStore(
        volumeName: String?,
        snapshot: FileSnapshot,
        displayName: String,
    ): Boolean {
        if (displayName.isBlank()) return false
        val msUri = queryMediaStoreUriByFolderAndName(
            volumeName = volumeName,
            relativePath = snapshot.relativePath,
            folderColumnValue = snapshot.folderColumnValue,
            displayName = displayName,
            includePending = true,
        )
        if (msUri != null) return true
        val diskPath = deriveAbsolutePath(snapshot, displayName)
        if (!diskPath.isNullOrBlank()) {
            val f = File(diskPath)
            if (runCatching { f.exists() && f.length() > 0L }.getOrDefault(false)) {
                return true
            }
        }
        return false
    }

    private fun queryMediaStoreUriByFolderAndName(
        volumeName: String?,
        relativePath: String?,
        folderColumnValue: String?,
        displayName: String,
        includePending: Boolean = false,
        expectedSizeBytes: Long = -1L,
    ): Uri? {
        if (displayName.isBlank()) return null
        val urisToQuery = LinkedHashSet<Uri>()
        // Query canonical VOLUME_EXTERNAL_PRIMARY URI first so resolved URIs match writes/updates.
        urisToQuery.add(mediaStoreCollectionUri(volumeName))
        urisToQuery.add(mediaStoreAllExternalCollectionUri())

        val normRel = normalizeRelativePath(relativePath ?: folderColumnValue)
        val trimmedRel = normRel?.trimEnd('/')

        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.RELATIVE_PATH,
                MediaStore.Audio.Media.SIZE,
            )
        } else {
            @Suppress("DEPRECATION")
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.SIZE,
            )
        }

        var firstMatch: Uri? = null
        for (collectionUri in urisToQuery) {
            val found = runCatching {
                val (selection, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !normRel.isNullOrBlank()) {
                    "(${MediaStore.Audio.Media.RELATIVE_PATH} = ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} = ?) AND ${MediaStore.Audio.Media.DISPLAY_NAME} = ? COLLATE NOCASE" to
                        arrayOf(normRel, trimmedRel.orEmpty(), displayName)
                } else {
                    "${MediaStore.Audio.Media.DISPLAY_NAME} = ? COLLATE NOCASE" to arrayOf(displayName)
                }
                val cursor = if (includePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val queryArgs = android.os.Bundle().apply {
                        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    }
                    runCatching { contentResolver.query(collectionUri, projection, queryArgs, null) }.getOrNull()
                        ?: contentResolver.query(collectionUri, projection, selection, args, null)
                } else {
                    contentResolver.query(collectionUri, projection, selection, args, null)
                }
                cursor?.use { c ->
                    val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                    val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                    val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                    } else {
                        -1
                    }
                    val dataIdx = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        @Suppress("DEPRECATION")
                        c.getColumnIndex(MediaStore.Audio.Media.DATA)
                    } else {
                        -1
                    }
                    while (c.moveToNext()) {
                        if (idIdx < 0 || c.isNull(idIdx)) continue
                        val id = c.getLong(idIdx)
                        if (id <= 0L) continue
                        if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                            val rowName = c.getString(nameIdx).orEmpty()
                            if (rowName.isNotBlank() && !rowName.equals(displayName, ignoreCase = true)) continue
                        }
                        if (!normRel.isNullOrBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && relIdx >= 0 && !c.isNull(relIdx)) {
                            val rowRel = normalizeRelativePath(c.getString(relIdx))
                            if (rowRel != null && !rowRel.equals(normRel, ignoreCase = true)) continue
                        }
                        if (!folderColumnValue.isNullOrBlank() && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && dataIdx >= 0 && !c.isNull(dataIdx)) {
                            val parent = c.getString(dataIdx).orEmpty().substringBeforeLast('/', "")
                            if (parent != folderColumnValue.trimEnd('/')) continue
                        }
                        val candidateUri = AudioWriteRequestHelper.toCanonicalAudioUri(
                            ContentUris.withAppendedId(collectionUri, id),
                        )
                        if (firstMatch == null) {
                            firstMatch = candidateUri
                        }
                        if (expectedSizeBytes > 0L && sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                            if (c.getLong(sizeIdx) == expectedSizeBytes) {
                                return@use candidateUri
                            }
                        } else if (expectedSizeBytes <= 0L) {
                            return@use candidateUri
                        }
                    }
                    null
                }
            }.getOrNull()
            if (found != null) return found
        }
        return firstMatch
    }

    private fun queryMediaStoreFolderSiblingNames(
        trackId: Long,
        folderColumnValue: String?,
        volumeName: String?,
        snapshot: FileSnapshot? = null,
        excludeDisplayName: String = "",
    ): Set<String> {
        val siblings = HashSet<String>()
        val folderVal = folderColumnValue?.takeIf { it.isNotBlank() }
        if (folderVal != null) {
            val collections = LinkedHashSet<Uri>()
            collections.add(mediaStoreCollectionUri(volumeName))
            collections.add(mediaStoreAllExternalCollectionUri())
            val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME)
            } else {
                @Suppress("DEPRECATION")
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DATA)
            }
            val normRel = normalizeRelativePath(folderVal)
            val trimmedRel = normRel?.trimEnd('/')
            val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "(${MediaStore.Audio.Media.RELATIVE_PATH} = ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} = ?) AND ${MediaStore.Audio.Media._ID} != ?"
            } else {
                @Suppress("DEPRECATION")
                "${MediaStore.Audio.Media.DATA} LIKE ? AND ${MediaStore.Audio.Media._ID} != ?"
            }
            val selectionArgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf(normRel ?: folderVal, trimmedRel ?: folderVal, trackId.toString())
            } else {
                val normalizedPrefix = folderVal.trimEnd('/') + "/"
                arrayOf("$normalizedPrefix%", trackId.toString())
            }
            for (collectionUri in collections) {
                runCatching {
                    val cursor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val queryArgs = android.os.Bundle().apply {
                            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                        }
                        runCatching { contentResolver.query(collectionUri, projection, queryArgs, null) }.getOrNull()
                            ?: contentResolver.query(collectionUri, projection, selection, selectionArgs, null)
                    } else {
                        contentResolver.query(collectionUri, projection, selection, selectionArgs, null)
                    }
                    cursor?.use { c ->
                        val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                        val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                        val dataIdx = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                            @Suppress("DEPRECATION")
                            c.getColumnIndex(MediaStore.Audio.Media.DATA)
                        } else {
                            -1
                        }
                        while (c.moveToNext()) {
                            if (idIdx >= 0 && !c.isNull(idIdx) && c.getLong(idIdx) == trackId) {
                                continue
                            }
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && dataIdx >= 0) {
                                val path = c.getString(dataIdx).orEmpty()
                                val parent = path.substringBeforeLast('/', "")
                                if (parent != folderVal.trimEnd('/')) continue
                            }
                            if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                                val name = c.getString(nameIdx)?.takeIf { it.isNotBlank() } ?: continue
                                if (excludeDisplayName.isNotBlank() && name.equals(excludeDisplayName, ignoreCase = true)) {
                                    continue
                                }
                                siblings.add(name)
                            }
                        }
                    }
                }
            }
        }
        // Also inspect physical directory entries when accessible so an unindexed/stale sibling
        // file on disk (e.g. an existing 'LIFE.m4a') is never collided with during rename.
        if (snapshot != null) {
            val parentDir = snapshot.dataPath?.substringBeforeLast('/', "")?.takeIf { it.isNotBlank() }
                ?.let(::File)
                ?: normalizeRelativePath(snapshot.relativePath)?.let { rel ->
                    runCatching { File(Environment.getExternalStorageDirectory(), rel) }.getOrNull()
                }
            if (parentDir != null) {
                runCatching {
                    parentDir.listFiles()?.forEach { file ->
                        val name = file.name
                        if (name.isNotBlank() && !name.equals(excludeDisplayName, ignoreCase = true)) {
                            siblings.add(name)
                        }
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
        val dateAddedSec: Long = 0L,
        val folderColumnValue: String?,
        val relativePath: String? = null,
        val dataPath: String? = null,
        val volumeName: String? = null,
    )

    private fun queryTrackFileSnapshotOrNull(
        uri: Uri,
        includePending: Boolean = false,
    ): FileSnapshot? {
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.RELATIVE_PATH,
                @Suppress("DEPRECATION")
                MediaStore.Audio.Media.DATA,
            )
        } else {
            @Suppress("DEPRECATION")
            arrayOf(
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DATA,
            )
        }
        fun parseSnapshot(c: android.database.Cursor): FileSnapshot? {
            if (!c.moveToFirst()) return null
            val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val modIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            val addedIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                -1
            }
            @Suppress("DEPRECATION")
            val dataIdx = c.getColumnIndex(MediaStore.Audio.Media.DATA)
            val rawRel = if (relIdx >= 0 && !c.isNull(relIdx)) c.getString(relIdx) else null
            val rawData = if (dataIdx >= 0 && !c.isNull(dataIdx)) c.getString(dataIdx) else null
            val folderVal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                rawRel
            } else {
                rawData?.substringBeforeLast('/', "")?.takeIf { it.isNotBlank() }
            }
            return FileSnapshot(
                displayName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx).orEmpty() else "",
                sizeBytes = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L,
                dateModifiedSec = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L,
                dateAddedSec = if (addedIdx >= 0 && !c.isNull(addedIdx)) c.getLong(addedIdx) else 0L,
                folderColumnValue = folderVal,
                relativePath = normalizeRelativePath(rawRel),
                dataPath = rawData?.takeIf { it.isNotBlank() },
                volumeName = resolveVolumeName(uri),
            )
        }
        if (includePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val bundle = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                val snap = contentResolver.query(uri, projection, bundle, null)?.use(::parseSnapshot)
                if (snap != null) return snap
            } catch (t: Throwable) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "queryTrackFileSnapshotOrNull(MATCH_PENDING) failed for $uri",
                    throwable = t,
                )
            }
        }
        return try {
            contentResolver.query(uri, projection, null, null, null)?.use(::parseSnapshot)
        } catch (t: Throwable) {
            AppErrorLog.warn(
                tag = TAG,
                message = "queryTrackFileSnapshotOrNull failed for $uri",
                throwable = t,
            )
            null
        }
    }

    private fun queryRowByIdFallback(
        uri: Uri,
        includePending: Boolean = true,
    ): FileSnapshot? {
        if (!isMediaStoreUri(uri)) return null
        val id = parseMediaStoreId(uri) ?: return null
        val collectionUri = mediaStoreCollectionUri(resolveVolumeName(uri))
        val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.RELATIVE_PATH,
                @Suppress("DEPRECATION")
                MediaStore.Audio.Media.DATA,
            )
        } else {
            @Suppress("DEPRECATION")
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DATA,
            )
        }
        fun parseSnapshot(c: android.database.Cursor): FileSnapshot? {
            val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
            val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val modIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            val addedIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                -1
            }
            @Suppress("DEPRECATION")
            val dataIdx = c.getColumnIndex(MediaStore.Audio.Media.DATA)
            while (c.moveToNext()) {
                if (idIdx >= 0 && !c.isNull(idIdx)) {
                    val rowId = c.getLong(idIdx)
                    if (rowId > 0L && rowId != id) continue
                }
                val rawRel = if (relIdx >= 0 && !c.isNull(relIdx)) c.getString(relIdx) else null
                val rawData = if (dataIdx >= 0 && !c.isNull(dataIdx)) c.getString(dataIdx) else null
                val folderVal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    rawRel
                } else {
                    rawData?.substringBeforeLast('/', "")?.takeIf { it.isNotBlank() }
                }
                return FileSnapshot(
                    displayName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx).orEmpty() else "",
                    sizeBytes = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L,
                    dateModifiedSec = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L,
                    dateAddedSec = if (addedIdx >= 0 && !c.isNull(addedIdx)) c.getLong(addedIdx) else 0L,
                    folderColumnValue = folderVal,
                    relativePath = normalizeRelativePath(rawRel),
                    dataPath = rawData?.takeIf { it.isNotBlank() },
                    volumeName = resolveVolumeName(uri),
                )
            }
            return null
        }
        val selection = "${MediaStore.Audio.Media._ID} = ?"
        val selectionArgs = arrayOf(id.toString())
        if (includePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val bundle = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                val snap = contentResolver.query(collectionUri, projection, bundle, null)?.use(::parseSnapshot)
                if (snap != null) return snap
            } catch (t: Throwable) {
                AppErrorLog.warn(
                    tag = TAG,
                    message = "queryRowByIdFallback(MATCH_PENDING) failed for id=$id collection=$collectionUri",
                    throwable = t,
                )
            }
        }
        return try {
            contentResolver.query(collectionUri, projection, selection, selectionArgs, null)?.use(::parseSnapshot)
        } catch (t: Throwable) {
            AppErrorLog.warn(
                tag = TAG,
                message = "queryRowByIdFallback failed for id=$id collection=$collectionUri",
                throwable = t,
            )
            null
        }
    }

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
                            dateAddedSec = fallbackTrack.dateAddedSec,
                            folderColumnValue = null,
                        )
                    }
                }
            }
            return FileSnapshot(
                displayName = "",
                sizeBytes = fallbackTrack.sizeBytes,
                dateModifiedSec = fallbackTrack.dateModifiedSec,
                dateAddedSec = fallbackTrack.dateAddedSec,
                folderColumnValue = null,
            )
        }

        val queried = queryTrackFileSnapshotOrNull(uri)
        if (queried != null) return queried

        val fallbackRel = fallbackTrack.folderPath.takeIf { it.isNotBlank() }?.let(::normalizeRelativePath)
        return FileSnapshot(
            displayName = "",
            sizeBytes = fallbackTrack.sizeBytes,
            dateModifiedSec = fallbackTrack.dateModifiedSec,
            dateAddedSec = fallbackTrack.dateAddedSec,
            folderColumnValue = fallbackRel,
            relativePath = fallbackRel,
            dataPath = null,
            volumeName = resolveVolumeName(uri),
        )
    }

    private fun restoreLastModifiedBestEffort(
        beforeLastModifiedMs: Long,
        candidatePaths: List<String>,
    ): String {
        if (beforeLastModifiedMs <= 0L) return "skipped_no_timestamp"
        var sawExistingFile = false
        var lastError = "not_found"
        for (path in candidatePaths) {
            if (path.isBlank()) continue
            val file = File(path)
            if (!runCatching { file.exists() }.getOrDefault(false)) continue
            sawExistingFile = true
            val attempt = runCatching { file.setLastModified(beforeLastModifiedMs) }
            if (attempt.getOrDefault(false)) {
                return "restored(${file.lastModified()}ms)"
            }
            lastError = attempt.exceptionOrNull()?.javaClass?.simpleName ?: "returned_false"
        }
        return if (sawExistingFile) {
            "blocked($lastError)"
        } else {
            "file_not_directly_accessible"
        }
    }

    private fun deriveAbsolutePath(snapshot: FileSnapshot, targetFileName: String): String? {
        if (targetFileName.isBlank()) return null
        val existingParent = snapshot.dataPath?.substringBeforeLast('/', "")?.takeIf { it.isNotBlank() }
        if (existingParent != null) {
            return "$existingParent/$targetFileName"
        }
        val rel = normalizeRelativePath(snapshot.relativePath) ?: return null
        val rootDir = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return null
        return File(File(rootDir, rel), targetFileName).absolutePath
    }

    private fun normalizeRelativePath(raw: String?): String? {
        val cleaned = raw?.trim()?.replace('\\', '/')?.trimStart('/')?.takeIf { it.isNotBlank() } ?: return null
        return if (cleaned.endsWith("/")) cleaned else "$cleaned/"
    }

    private fun resolveVolumeName(uri: Uri): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fromApi = runCatching { MediaStore.getVolumeName(uri) }.getOrNull()?.takeIf { it.isNotBlank() }
            if (fromApi != null && fromApi != MediaStore.VOLUME_EXTERNAL) return fromApi
        }
        val seg = uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
        return if (seg != null && seg != "external") seg else MediaStore.VOLUME_EXTERNAL_PRIMARY
    }

    private fun mediaStoreCollectionUri(volumeName: String?): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val targetVol = volumeName?.takeIf { it.isNotBlank() && it != MediaStore.VOLUME_EXTERNAL }
                ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
            MediaStore.Audio.Media.getContentUri(targetVol)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

    private fun mediaStoreAllExternalCollectionUri(): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

    private fun parseMediaStoreId(uri: Uri): Long? =
        runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L }

    private fun isMediaStoreUri(uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY

    companion object {
        private const val TAG = "AudioFileTitleUpdater"
        const val BACKUP_DIR_NAME = "vplayer_edit_backups"
        private const val COPY_BUFFER_BYTES = 32 * 1024
        private const val MEDIA_SCAN_TIMEOUT_MS = 8_000L
        private val POST_RENAME_RETRY_DELAYS_MS = longArrayOf(0L, 150L, 350L, 700L)
    }
}
