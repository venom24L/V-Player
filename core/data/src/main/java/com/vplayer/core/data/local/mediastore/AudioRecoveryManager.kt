package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class RecoveryCandidateSource {
    FILES_DIR_BACKUP,
    CACHE_DIR_TEMP,
    MEDIASTORE_PENDING,
    MEDIASTORE_TRASHED,
}

data class RecoveryCandidate(
    val id: String,
    val displayName: String,
    val source: RecoveryCandidateSource,
    val sourceUriOrPath: String,
    val sizeBytes: Long,
    val modifiedAtMs: Long,
    val mimeType: String,
    val durationMs: Long = 0L,
)

data class RecoveryExportResult(
    val exportedCount: Int,
    val failedCount: Int,
    val exportedUris: List<String>,
)

/**
 * Non-destructive lost audio recovery scanner and exporter:
 * - Scans `filesDir`, `cacheDir`, and MediaStore (`IS_PENDING` + `IS_TRASHED`) off the Main thread.
 * - NEVER deletes or modifies any source file in `cacheDir`, `filesDir`, or MediaStore.
 * - Exports recovered files cleanly into `Music/V-Player Recovered` via MediaStore with collision-free names.
 */
@Singleton
class AudioRecoveryManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contentResolver: ContentResolver,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun scanRecoverableAudio(): List<RecoveryCandidate> = withContext(ioDispatcher) {
        val candidates = ArrayList<RecoveryCandidate>()
        val seenKeys = HashSet<String>()

        // 1. Scan persistent filesDir (including vplayer_edit_backups) without deleting anything.
        scanDirectory(
            root = context.filesDir,
            source = RecoveryCandidateSource.FILES_DIR_BACKUP,
            out = candidates,
            seenKeys = seenKeys,
        )

        // 2. Scan cacheDir (including any leftover vplayer_tag_* files) without deleting anything.
        scanDirectory(
            root = context.cacheDir,
            source = RecoveryCandidateSource.CACHE_DIR_TEMP,
            out = candidates,
            seenKeys = seenKeys,
        )

        // 3. Query MediaStore pending & trashed audio entries (Android 11+ / Robolectric).
        queryMediaStoreRecoveryCandidates(
            matchArg = MediaStore.QUERY_ARG_MATCH_PENDING,
            expectedColumn = MediaStore.Audio.Media.IS_PENDING,
            source = RecoveryCandidateSource.MEDIASTORE_PENDING,
            out = candidates,
            seenKeys = seenKeys,
        )
        queryMediaStoreRecoveryCandidates(
            matchArg = MediaStore.QUERY_ARG_MATCH_TRASHED,
            expectedColumn = MediaStore.Audio.Media.IS_TRASHED,
            source = RecoveryCandidateSource.MEDIASTORE_TRASHED,
            out = candidates,
            seenKeys = seenKeys,
        )

        val sorted = candidates.sortedWith(
            compareByDescending<RecoveryCandidate> { it.modifiedAtMs }
                .thenBy { it.displayName.lowercase(Locale.ROOT) },
        )
        AppErrorLog.info(
            tag = TAG,
            message = "scanRecoverableAudio found=${sorted.size} " +
                "filesDir=${sorted.count { it.source == RecoveryCandidateSource.FILES_DIR_BACKUP }} " +
                "cacheDir=${sorted.count { it.source == RecoveryCandidateSource.CACHE_DIR_TEMP }} " +
                "pending=${sorted.count { it.source == RecoveryCandidateSource.MEDIASTORE_PENDING }} " +
                "trashed=${sorted.count { it.source == RecoveryCandidateSource.MEDIASTORE_TRASHED }}",
        )
        sorted
    }

    suspend fun recoverToMusicFolder(
        candidates: List<RecoveryCandidate>,
    ): RecoveryExportResult = withContext(ioDispatcher) {
        if (candidates.isEmpty()) {
            return@withContext RecoveryExportResult(exportedCount = 0, failedCount = 0, exportedUris = emptyList())
        }

        val existingRecoveredNames = queryExistingRecoveredNames().toMutableSet()
        val exportedUris = ArrayList<String>(candidates.size)
        var failedCount = 0

        val prefs = context.getSharedPreferences(BACKUP_EXPORT_PREFS_NAME, Context.MODE_PRIVATE)
        val exportedMappings = prefs.getStringSet(KEY_EXPORTED_BACKUP_MAPPINGS, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME)
        var mappingsChanged = false

        for (candidate in candidates) {
            val exportedUri = exportSingleCandidate(
                candidate = candidate,
                existingNames = existingRecoveredNames,
            )
            if (exportedUri != null) {
                exportedUris.add(exportedUri.toString())
                if (candidate.source == RecoveryCandidateSource.FILES_DIR_BACKUP) {
                    val file = File(candidate.sourceUriOrPath)
                    if (isInsideDir(file, backupDir)) {
                        val relPath = runCatching { file.relativeTo(backupDir).path }.getOrDefault(file.name)
                        val signature = "$relPath|${candidate.sizeBytes}|${candidate.modifiedAtMs}"
                        val canonicalUri = AudioWriteRequestHelper.toCanonicalAudioUri(exportedUri.toString())
                        exportedMappings.add("$canonicalUri||$relPath||$signature||${candidate.displayName}")
                        mappingsChanged = true
                    }
                }
                AppErrorLog.info(
                    tag = TAG,
                    message = "Recovered candidate id=${candidate.id} source=${candidate.source} -> $exportedUri (source preserved)",
                )
            } else {
                failedCount++
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Failed recovering candidate id=${candidate.id} source=${candidate.source} uriOrPath=${candidate.sourceUriOrPath}",
                )
            }
        }

        if (mappingsChanged) {
            prefs.edit().putStringSet(KEY_EXPORTED_BACKUP_MAPPINGS, exportedMappings).commit()
        }

        RecoveryExportResult(
            exportedCount = exportedUris.size,
            failedCount = failedCount,
            exportedUris = exportedUris,
        )
    }

    /**
     * Checks backups inside `filesDir/vplayer_edit_backups` (e.g. `bak_<trackId>_...m4a`):
     * - If the backup is already in the user-deleted ledger, skips it without re-exporting.
     * - Otherwise, if the original MediaStore track (`<trackId>`) still exists, is active
     *   (non-pending, non-trashed), and is fully readable, skips creating a duplicate and deletes
     *   the backup ONLY after that intactness verification succeeds.
     * - Only when the original track is missing or unreadable does it auto-recover the backup into
     *   `Music/V-Player Recovered` (idempotently) while preserving the backup source file.
     */
    suspend fun exportEditBackupsToRecoveredFolder(): RecoveryExportResult = withContext(ioDispatcher) {
        val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME)
        if (!backupDir.exists() || !backupDir.isDirectory) {
            return@withContext RecoveryExportResult(exportedCount = 0, failedCount = 0, exportedUris = emptyList())
        }

        val backupFiles = ArrayList<File>()
        val stack = ArrayDeque<File>()
        stack.addLast(backupDir)
        while (stack.isNotEmpty()) {
            val dir = stack.removeFirst()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    stack.addLast(child)
                } else if (child.isFile) {
                    val size = runCatching { child.length() }.getOrDefault(0L)
                    if (size > 0L) {
                        backupFiles.add(child)
                    }
                }
            }
        }

        if (backupFiles.isEmpty()) {
            return@withContext RecoveryExportResult(exportedCount = 0, failedCount = 0, exportedUris = emptyList())
        }

        val prefs = context.getSharedPreferences(BACKUP_EXPORT_PREFS_NAME, Context.MODE_PRIVATE)
        val alreadyExported = prefs.getStringSet(KEY_EXPORTED_BACKUP_SIGNATURES, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        val deletedSignatures = prefs.getStringSet(KEY_DELETED_BACKUP_SIGNATURES, emptySet()).orEmpty()
        val deletedNames = prefs.getStringSet(KEY_DELETED_BACKUP_NAMES, emptySet()).orEmpty()
        val exportedMappings = prefs.getStringSet(KEY_EXPORTED_BACKUP_MAPPINGS, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        val existingRecoveredNames = queryExistingRecoveredNames().toMutableSet()
        val exportedUris = ArrayList<String>()
        var failedCount = 0
        var ledgerChanged = false

        val sortedBackups = backupFiles.sortedBy { it.name.lowercase(Locale.ROOT) }
        for (file in sortedBackups) {
            val relPath = runCatching { file.relativeTo(backupDir).path }.getOrDefault(file.name)
            val sizeBytes = runCatching { file.length() }.getOrDefault(0L)
            val modifiedMs = runCatching { file.lastModified() }.getOrDefault(0L)
            val signature = "$relPath|$sizeBytes|$modifiedMs"
            val rawLower = file.name.lowercase(Locale.ROOT)
            val detectedMime = resolveMimeType(
                fileName = file.name,
                rawMime = sniffAudioHeaderMime(file).orEmpty(),
            )
            val displayName = sanitizeBackupExportFileName(rawName = file.name, mimeType = detectedMime)
            val displayLower = displayName.lowercase(Locale.ROOT)

            if (signature in deletedSignatures || rawLower in deletedNames || displayLower in deletedNames) {
                AppErrorLog.info(
                    tag = TAG,
                    message = "Skipping auto-recovery for user-deleted backup '$relPath' (displayName='$displayName')",
                )
                continue
            }

            val originalTrackId = parseBackupOriginalTrackId(file.name)
            if (originalTrackId != null && isOriginalTrackIntactAndReadable(originalTrackId)) {
                var deleteError: Throwable? = null
                val deleted = try {
                    file.delete()
                } catch (t: Throwable) {
                    deleteError = t
                    false
                }
                val existsAfter = runCatching { file.exists() }.getOrDefault(true)
                AppErrorLog.info(
                    tag = TAG,
                    message = "Original trackId=$originalTrackId verified intact and readable; skipped duplicate recovery for '$relPath' " +
                        "(backupDeleted=$deleted existsAfter=$existsAfter)" +
                        (deleteError?.let { " error=${it.javaClass.simpleName}: ${it.message}" } ?: ""),
                )
                continue
            }

            if (signature in alreadyExported) {
                continue
            }

            val candidate = RecoveryCandidate(
                id = "backup:$relPath",
                displayName = displayName,
                source = RecoveryCandidateSource.FILES_DIR_BACKUP,
                sourceUriOrPath = file.absolutePath,
                sizeBytes = sizeBytes,
                modifiedAtMs = modifiedMs,
                mimeType = detectedMime,
            )

            val exportedUri = exportSingleCandidate(
                candidate = candidate,
                existingNames = existingRecoveredNames,
            )
            if (exportedUri != null) {
                val canonicalUri = AudioWriteRequestHelper.toCanonicalAudioUri(exportedUri.toString())
                exportedUris.add(exportedUri.toString())
                alreadyExported.add(signature)
                exportedMappings.add("$canonicalUri||$relPath||$signature||$displayName")
                ledgerChanged = true
                AppErrorLog.info(
                    tag = TAG,
                    message = "Auto-recovered backup '$relPath' ($sizeBytes bytes) -> $exportedUri (backup preserved)",
                )
            } else {
                failedCount++
                AppErrorLog.warn(
                    tag = TAG,
                    message = "Failed auto-recovering backup '$relPath' ($sizeBytes bytes); backup preserved",
                )
            }
        }

        if (ledgerChanged) {
            prefs.edit()
                .putStringSet(KEY_EXPORTED_BACKUP_SIGNATURES, alreadyExported)
                .putStringSet(KEY_EXPORTED_BACKUP_MAPPINGS, exportedMappings)
                .commit()
        }

        RecoveryExportResult(
            exportedCount = exportedUris.size,
            failedCount = failedCount,
            exportedUris = exportedUris,
        )
    }

    /**
     * Permanently marks a backup (and optional exported MediaStore URI) as deleted by the user,
     * deletes any matching file(s) inside `filesDir/vplayer_edit_backups`, and ensures neither
     * `scanRecoverableAudio()` nor `exportEditBackupsToRecoveredFolder()` will ever recover it again.
     */
    suspend fun markBackupDeletedAndRemoveFile(
        pathOrUri: String,
        displayName: String = "",
        exportedUri: String = "",
    ): Boolean = withContext(ioDispatcher) {
        val prefs = context.getSharedPreferences(BACKUP_EXPORT_PREFS_NAME, Context.MODE_PRIVATE)
        val deletedSignatures = prefs.getStringSet(KEY_DELETED_BACKUP_SIGNATURES, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        val deletedNames = prefs.getStringSet(KEY_DELETED_BACKUP_NAMES, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        val deletedExportedUris = prefs.getStringSet(KEY_DELETED_EXPORTED_URIS, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        val exportedMappings = prefs.getStringSet(KEY_EXPORTED_BACKUP_MAPPINGS, emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()

        val canonicalExported = exportedUri.takeIf { it.isNotBlank() }
            ?.let(AudioWriteRequestHelper::toCanonicalAudioUri)
        if (!canonicalExported.isNullOrBlank()) {
            deletedExportedUris.add(canonicalExported)
            deletedExportedUris.add(exportedUri)
        }
        val normalizedDisplay = displayName.trim().lowercase(Locale.ROOT)
        if (normalizedDisplay.isNotBlank()) {
            deletedNames.add(normalizedDisplay)
        }

        val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME)
        val resolvedInputFile = resolveLocalFileIfInsideFilesDir(pathOrUri)
        val matchedFiles = LinkedHashSet<File>()
        val targetRelPaths = LinkedHashSet<String>()

        if (resolvedInputFile != null) {
            matchedFiles.add(resolvedInputFile)
            if (isInsideDir(resolvedInputFile, backupDir)) {
                runCatching { resolvedInputFile.relativeTo(backupDir).path }.getOrNull()?.let(targetRelPaths::add)
            }
            deletedNames.add(resolvedInputFile.name.lowercase(Locale.ROOT))
        } else if (pathOrUri.isNotBlank()) {
            val fileNameHint = pathOrUri.substringAfterLast('/').trim().lowercase(Locale.ROOT)
            if (fileNameHint.isNotBlank() && !pathOrUri.startsWith("content://")) {
                deletedNames.add(fileNameHint)
            }
        }

        val mappingsIterator = exportedMappings.iterator()
        while (mappingsIterator.hasNext()) {
            val entry = mappingsIterator.next()
            val parts = entry.split("||")
            if (parts.size < 4) continue
            val mapUri = parts[0]
            val mapRelPath = parts[1]
            val mapSig = parts[2]
            val mapDisplay = parts[3]
            val matchesUri = !canonicalExported.isNullOrBlank() &&
                (mapUri == canonicalExported || mapUri == exportedUri)
            val matchesName = normalizedDisplay.isNotBlank() &&
                mapDisplay.equals(normalizedDisplay, ignoreCase = true)
            val matchesRel = mapRelPath in targetRelPaths
            if (matchesUri || matchesName || matchesRel) {
                deletedSignatures.add(mapSig)
                deletedNames.add(mapDisplay.lowercase(Locale.ROOT))
                deletedNames.add(mapRelPath.substringAfterLast('/').lowercase(Locale.ROOT))
                deletedExportedUris.add(mapUri)
                targetRelPaths.add(mapRelPath)
                if (backupDir.exists()) {
                    matchedFiles.add(File(backupDir, mapRelPath))
                }
                mappingsIterator.remove()
            }
        }

        // Also locate any backup files inside filesDir/vplayer_edit_backups matching deleted names.
        if (backupDir.exists() && backupDir.isDirectory) {
            val stack = ArrayDeque<File>()
            stack.addLast(backupDir)
            while (stack.isNotEmpty()) {
                val dir = stack.removeFirst()
                val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
                for (child in children) {
                    if (child.isDirectory) {
                        stack.addLast(child)
                    } else if (child.isFile) {
                        val relPath = runCatching { child.relativeTo(backupDir).path }.getOrDefault(child.name)
                        val rawLower = child.name.lowercase(Locale.ROOT)
                        val sanitizedLower = sanitizeBackupExportFileName(
                            rawName = child.name,
                            mimeType = resolveMimeType(child.name, ""),
                        ).lowercase(Locale.ROOT)
                        val sanitizedStem = sanitizedLower.substringBeforeLast('.')
                        val inputStem = normalizedDisplay.substringBeforeLast('.')
                        val matchesByName = rawLower in deletedNames ||
                            sanitizedLower in deletedNames ||
                            (inputStem.isNotBlank() && inputStem == sanitizedStem && isRecoveredBackupStem(inputStem))
                        if (relPath in targetRelPaths || matchesByName) {
                            matchedFiles.add(child)
                        }
                    }
                }
            }
        }

        var anyDeleted = false
        for (file in matchedFiles) {
            val existsBefore = runCatching { file.exists() }.getOrDefault(false)
            if (existsBefore) {
                val sizeBytes = runCatching { file.length() }.getOrDefault(0L)
                val modifiedMs = runCatching { file.lastModified() }.getOrDefault(0L)
                val relPath = if (isInsideDir(file, backupDir)) {
                    runCatching { file.relativeTo(backupDir).path }.getOrDefault(file.name)
                } else {
                    file.name
                }
                deletedSignatures.add("$relPath|$sizeBytes|$modifiedMs")
                deletedNames.add(file.name.lowercase(Locale.ROOT))
                deletedNames.add(
                    sanitizeBackupExportFileName(
                        rawName = file.name,
                        mimeType = resolveMimeType(file.name, ""),
                    ).lowercase(Locale.ROOT),
                )
            }
            var deleteError: Throwable? = null
            val deleted = if (existsBefore) {
                try {
                    file.delete()
                } catch (t: Throwable) {
                    deleteError = t
                    false
                }
            } else {
                false
            }
            val existsAfter = runCatching { file.exists() }.getOrDefault(false)
            if (deleted && !existsAfter) anyDeleted = true
            AppErrorLog.info(
                tag = TAG,
                message = "markBackupDeletedAndRemoveFile path='${file.absolutePath}' " +
                    "existsBefore=$existsBefore deleted=$deleted existsAfter=$existsAfter" +
                    (deleteError?.let { " error=${it.javaClass.simpleName}: ${it.message}" } ?: ""),
            )
            if (deleteError != null) {
                AppErrorLog.warn(TAG, "Failed deleting backup file '${file.absolutePath}'", deleteError)
            }
        }

        prefs.edit()
            .putStringSet(KEY_DELETED_BACKUP_SIGNATURES, deletedSignatures)
            .putStringSet(KEY_DELETED_BACKUP_NAMES, deletedNames)
            .putStringSet(KEY_DELETED_EXPORTED_URIS, deletedExportedUris)
            .putStringSet(KEY_EXPORTED_BACKUP_MAPPINGS, exportedMappings)
            .commit()

        anyDeleted
    }

    /**
     * Records permanently deleted MediaStore tracks in the backup ledger and removes any matching
     * source backup files inside `filesDir/vplayer_edit_backups` so deleted recovered copies are
     * never auto-recovered or re-exported on future launches.
     */
    suspend fun markMediaStoreDeletesForBackupLedger(tracks: List<MediaTrack>) = withContext(ioDispatcher) {
        if (tracks.isEmpty()) return@withContext
        val prefs = context.getSharedPreferences(BACKUP_EXPORT_PREFS_NAME, Context.MODE_PRIVATE)
        val exportedMappings = prefs.getStringSet(KEY_EXPORTED_BACKUP_MAPPINGS, emptySet()).orEmpty()

        for (track in tracks) {
            val canonicalUri = AudioWriteRequestHelper.toCanonicalAudioUri(track.contentUri)
            val isMappedExport = exportedMappings.any { entry ->
                val parts = entry.split("||")
                parts.size >= 4 && (parts[0] == canonicalUri || parts[0] == track.contentUri)
            }
            val isRecoveredFolder = track.folderName.equals(RECOVERED_FOLDER_NAME, ignoreCase = true) ||
                track.folderPath.contains(RECOVERED_FOLDER_NAME, ignoreCase = true)
            if (isMappedExport || isRecoveredFolder) {
                val fileNameHint = if (isMappedExport) {
                    exportedMappings.firstOrNull { entry ->
                        val parts = entry.split("||")
                        parts.size >= 4 && (parts[0] == canonicalUri || parts[0] == track.contentUri)
                    }?.split("||")?.getOrNull(3).orEmpty()
                } else {
                    track.title
                }
                AppErrorLog.info(
                    tag = TAG,
                    message = "Recording permanently deleted MediaStore track in backup ledger: " +
                        "id=${track.id} uri=$canonicalUri folder='${track.folderName}' title='${track.title}' mapped=$isMappedExport",
                )
                markBackupDeletedAndRemoveFile(
                    pathOrUri = "",
                    displayName = fileNameHint,
                    exportedUri = canonicalUri,
                )
            }
        }
    }

    private fun resolveLocalFileIfInsideFilesDir(pathOrUri: String): File? {
        if (pathOrUri.isBlank()) return null
        val rawPath: String = if (pathOrUri.startsWith("file://", ignoreCase = true)) {
            runCatching { Uri.parse(pathOrUri).path }.getOrNull() ?: return null
        } else if (!pathOrUri.startsWith("content://", ignoreCase = true)) {
            pathOrUri
        } else {
            return null
        }
        val candidate = File(rawPath)
        return if (isInsideDir(candidate, context.filesDir)) candidate else null
    }

    private fun isInsideDir(file: File, dir: File): Boolean = runCatching {
        val dirPath = dir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        file.canonicalPath.startsWith(dirPath)
    }.getOrDefault(false)

    private fun isRecoveredBackupStem(stem: String): Boolean =
        stem.startsWith("bak_") || stem.startsWith("vplayer_tag_")

    private fun sanitizeBackupExportFileName(rawName: String, mimeType: String): String {
        val trimmed = rawName.trim()
        val rawExt = trimmed.substringAfterLast('.', "").takeIf { it.isNotBlank() && it != trimmed }
        val ext = rawExt?.lowercase(Locale.ROOT)
            ?.takeIf { it != "tmp" }
            ?: AudioFileNameUtils.extractExtension("", mimeType).ifBlank { "m4a" }
        val base = if (rawExt != null) trimmed.substringBeforeLast('.') else trimmed
        val cleanBase = AudioFileNameUtils.sanitizeFileBaseName(base, fallback = "recovered_backup")
        return "$cleanBase.$ext"
    }

    private fun scanDirectory(
        root: File?,
        source: RecoveryCandidateSource,
        out: MutableList<RecoveryCandidate>,
        seenKeys: MutableSet<String>,
    ) {
        if (root == null || !root.exists() || !root.isDirectory) return
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        val prefs = context.getSharedPreferences(BACKUP_EXPORT_PREFS_NAME, Context.MODE_PRIVATE)
        val deletedSignatures = prefs.getStringSet(KEY_DELETED_BACKUP_SIGNATURES, emptySet()).orEmpty()
        val deletedNames = prefs.getStringSet(KEY_DELETED_BACKUP_NAMES, emptySet()).orEmpty()
        val backupDir = File(context.filesDir, AudioFileTitleUpdater.BACKUP_DIR_NAME)

        while (stack.isNotEmpty()) {
            val dir = stack.removeFirst()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    if (child.name !in IGNORED_INTERNAL_DIRS) {
                        stack.addLast(child)
                    }
                    continue
                }
                if (!child.isFile) continue
                val sizeBytes = runCatching { child.length() }.getOrDefault(0L)
                if (sizeBytes <= 0L) continue
                if (child.name in IGNORED_SYSTEM_FILES ||
                    child.name.endsWith(".db-wal", ignoreCase = true) ||
                    child.name.endsWith(".db-shm", ignoreCase = true) ||
                    child.name.endsWith(".preferences_pb", ignoreCase = true)
                ) {
                    continue
                }
                if (source == RecoveryCandidateSource.FILES_DIR_BACKUP && isInsideDir(child, backupDir)) {
                    val relPath = runCatching { child.relativeTo(backupDir).path }.getOrDefault(child.name)
                    val signature = "$relPath|$sizeBytes|${child.lastModified()}"
                    val rawLower = child.name.lowercase(Locale.ROOT)
                    val sanitizedLower = sanitizeBackupExportFileName(
                        rawName = child.name,
                        mimeType = resolveMimeType(child.name, ""),
                    ).lowercase(Locale.ROOT)
                    if (signature in deletedSignatures || rawLower in deletedNames || sanitizedLower in deletedNames) {
                        continue
                    }
                }

                val isTagTempOrBackup = child.name.startsWith("vplayer_tag_") ||
                    child.name.startsWith("bak_")
                val detected = detectLocalAudioFile(child, allowTagTempFallback = isTagTempOrBackup)
                if (!detected.isAudio) continue

                val dedupKey = "file:${child.absolutePath}"
                if (!seenKeys.add(dedupKey)) continue

                val cleanName = sanitizeRecoveredFileName(
                    rawName = child.name,
                    mimeType = detected.mimeType,
                )
                out.add(
                    RecoveryCandidate(
                        id = dedupKey,
                        displayName = cleanName,
                        source = source,
                        sourceUriOrPath = child.absolutePath,
                        sizeBytes = sizeBytes,
                        modifiedAtMs = child.lastModified(),
                        mimeType = detected.mimeType,
                        durationMs = detected.durationMs,
                    ),
                )
            }
        }
    }

    private fun queryMediaStoreRecoveryCandidates(
        matchArg: String,
        expectedColumn: String,
        source: RecoveryCandidateSource,
        out: MutableList<RecoveryCandidate>,
        seenKeys: MutableSet<String>,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val collectionUri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.RELATIVE_PATH,
            expectedColumn,
        )
        val queryArgs = Bundle().apply {
            putInt(matchArg, MediaStore.MATCH_ONLY)
        }
        runCatching {
            contentResolver.query(collectionUri, projection, queryArgs, null)?.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                if (idIdx < 0) return@use
                val nameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val modIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val durIdx = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val relPathIdx = c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                val flagIdx = c.getColumnIndex(expectedColumn)

                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    if (id <= 0L) continue
                    if (flagIdx >= 0 && !c.isNull(flagIdx) && c.getInt(flagIdx) != 1) continue

                    val relPath = if (relPathIdx >= 0 && !c.isNull(relPathIdx)) {
                        c.getString(relPathIdx).orEmpty()
                    } else {
                        ""
                    }
                    if (relPath.contains(RECOVERED_FOLDER_NAME, ignoreCase = true)) continue

                    val uri = ContentUris.withAppendedId(collectionUri, id)
                    val dedupKey = "ms:${source.name}:$id"
                    if (!seenKeys.add(dedupKey)) continue

                    val sizeBytes = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val canReadBytes = canOpenNonEmptyUri(uri)
                    if (!canReadBytes && sizeBytes <= 0L) continue

                    val rawName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx).orEmpty() else ""
                    val rawMime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx).orEmpty() else ""
                    val durationMs = if (durIdx >= 0 && !c.isNull(durIdx)) c.getLong(durIdx).coerceAtLeast(0L) else 0L
                    val modSec = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx).coerceAtLeast(0L) else 0L
                    val mimeType = resolveMimeType(rawName, rawMime)

                    out.add(
                        RecoveryCandidate(
                            id = dedupKey,
                            displayName = sanitizeRecoveredFileName(
                                rawName = rawName.ifBlank { "recovered_$id" },
                                mimeType = mimeType,
                            ),
                            source = source,
                            sourceUriOrPath = uri.toString(),
                            sizeBytes = sizeBytes,
                            modifiedAtMs = modSec * 1_000L,
                            mimeType = mimeType,
                            durationMs = durationMs,
                        ),
                    )
                }
            }
        }.onFailure { t ->
            AppErrorLog.warn(TAG, "MediaStore recovery query failed ($matchArg)", t)
        }
    }

    private fun exportSingleCandidate(
        candidate: RecoveryCandidate,
        existingNames: MutableSet<String>,
    ): Uri? {
        val targetDisplayName = resolveUniqueRecoveryFileName(
            preferredFileName = candidate.displayName,
            mimeType = candidate.mimeType,
            existingNames = existingNames,
        )
        val collectionUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, targetDisplayName)
            put(MediaStore.Audio.Media.TITLE, targetDisplayName.substringBeforeLast('.').ifBlank { targetDisplayName })
            put(MediaStore.Audio.Media.MIME_TYPE, candidate.mimeType.ifBlank { "audio/mpeg" })
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, RECOVERED_RELATIVE_PATH)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
                val recoveredDir = File(musicDir, RECOVERED_FOLDER_NAME).apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.Audio.Media.DATA, File(recoveredDir, targetDisplayName).absolutePath)
            }
        }

        val destUri = runCatching { contentResolver.insert(collectionUri, values) }
            .onFailure { t -> AppErrorLog.warn(TAG, "MediaStore insert failed for $targetDisplayName", t) }
            .getOrNull() ?: return null

        val copiedBytes = runCatching {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var total = 0L
            openCandidateInputStream(candidate)?.use { input ->
                val pfd = runCatching { contentResolver.openFileDescriptor(destUri, "w") }.getOrNull()
                if (pfd != null) {
                    pfd.use { descriptor ->
                        FileOutputStream(descriptor.fileDescriptor).use { out ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                                total += read
                            }
                            out.flush()
                            runCatching { descriptor.fileDescriptor.sync() }
                        }
                    }
                } else {
                    contentResolver.openOutputStream(destUri, "w")?.use { out ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            total += read
                        }
                        out.flush()
                    }
                }
            }
            total
        }.onFailure { t ->
            AppErrorLog.warn(TAG, "Copy failed writing candidate ${candidate.id} to $destUri", t)
        }.getOrDefault(-1L)

        if (copiedBytes <= 0L || !canOpenNonEmptyUri(destUri)) {
            runCatching { contentResolver.delete(destUri, null, null) }
            return null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val publishValues = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            runCatching { contentResolver.update(destUri, publishValues, null, null) }
        }

        existingNames.add(targetDisplayName.lowercase(Locale.ROOT))
        return destUri
    }

    private fun openCandidateInputStream(candidate: RecoveryCandidate) = when (candidate.source) {
        RecoveryCandidateSource.FILES_DIR_BACKUP,
        RecoveryCandidateSource.CACHE_DIR_TEMP,
        -> runCatching {
            val f = File(candidate.sourceUriOrPath)
            if (f.exists() && f.isFile && f.length() > 0L) FileInputStream(f) else null
        }.getOrNull()

        RecoveryCandidateSource.MEDIASTORE_PENDING,
        RecoveryCandidateSource.MEDIASTORE_TRASHED,
        -> runCatching {
            val uri = Uri.parse(candidate.sourceUriOrPath)
            contentResolver.openInputStream(uri)
        }.getOrNull()
    }

    private fun parseBackupOriginalTrackId(fileName: String): Long? =
        BACKUP_TRACK_ID_REGEX.matchEntire(fileName.trim())
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull()
            ?.takeIf { it > 0L }

    /**
     * Verifies whether the original MediaStore audio track [trackId] still exists, is active
     * (not pending and not trashed), and is fully readable with non-empty, non-zero payload.
     */
    private fun isOriginalTrackIntactAndReadable(trackId: Long): Boolean {
        if (trackId <= 0L) return false
        val collections = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            )
        } else {
            listOf(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        }
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.SIZE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.IS_PENDING)
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.Audio.Media.IS_TRASHED)
            }
        }.toTypedArray()

        for (collectionUri in collections) {
            val itemUri = ContentUris.withAppendedId(collectionUri, trackId)
            val rowResult = queryActiveOriginalRow(
                queryUri = itemUri,
                projection = projection,
                selection = null,
                selectionArgs = null,
                expectedId = trackId,
            ) ?: queryActiveOriginalRow(
                queryUri = collectionUri,
                projection = projection,
                selection = "${MediaStore.Audio.Media._ID} = ?",
                selectionArgs = arrayOf(trackId.toString()),
                expectedId = trackId,
            )
            if (rowResult != null) {
                if (isUriFullyReadableAndNonZero(itemUri, expectedSizeBytes = rowResult.reportedSizeBytes)) {
                    return true
                }
            }
        }
        return false
    }

    private data class ActiveOriginalRow(
        val reportedSizeBytes: Long,
    )

    private fun queryActiveOriginalRow(
        queryUri: Uri,
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        expectedId: Long,
    ): ActiveOriginalRow? = runCatching {
        contentResolver.query(queryUri, projection, selection, selectionArgs, null)?.use { c ->
            val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
            val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val pendingIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Audio.Media.IS_PENDING)
            } else {
                -1
            }
            val trashedIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.Audio.Media.IS_TRASHED)
            } else {
                -1
            }
            val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                -1
            }
            while (c.moveToNext()) {
                if (idIdx >= 0 && !c.isNull(idIdx) && c.getLong(idIdx) != expectedId) {
                    continue
                }
                if (pendingIdx >= 0 && !c.isNull(pendingIdx) && c.getInt(pendingIdx) == 1) {
                    return@use null
                }
                if (trashedIdx >= 0 && !c.isNull(trashedIdx) && c.getInt(trashedIdx) == 1) {
                    return@use null
                }
                if (relIdx >= 0 && !c.isNull(relIdx)) {
                    val rel = c.getString(relIdx).orEmpty()
                    if (rel.contains(RECOVERED_FOLDER_NAME, ignoreCase = true)) {
                        continue
                    }
                }
                val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
                if (sizeIdx >= 0 && !c.isNull(sizeIdx) && size <= 0L) {
                    return@use null
                }
                return@use ActiveOriginalRow(reportedSizeBytes = size)
            }
            null
        }
    }.getOrNull()

    private fun isUriFullyReadableAndNonZero(
        uri: Uri,
        expectedSizeBytes: Long,
    ): Boolean = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            var total = 0L
            var hasNonZero = false
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (!hasNonZero) {
                    for (i in 0 until read) {
                        if (buffer[i] != 0.toByte()) {
                            hasNonZero = true
                            break
                        }
                    }
                }
            }
            if (total <= 0L || !hasNonZero) return@use false
            if (expectedSizeBytes > 0L && total != expectedSizeBytes) return@use false
            true
        } ?: false
    }.onFailure { t ->
        AppErrorLog.warn(TAG, "Original track readability check failed for $uri", t)
    }.getOrDefault(false)

    private fun canOpenNonEmptyUri(uri: Uri): Boolean = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(16)
            input.read(buf) > 0
        } ?: false
    }.getOrDefault(false)

    private fun queryExistingRecoveredNames(): Set<String> {
        val names = HashSet<String>()
        val collectionUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(MediaStore.Audio.Media.DISPLAY_NAME)
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Audio.Media.RELATIVE_PATH} = ? OR ${MediaStore.Audio.Media.RELATIVE_PATH} = ?"
        } else {
            null
        }
        val args = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            arrayOf(RECOVERED_RELATIVE_PATH, RECOVERED_RELATIVE_PATH.trimEnd('/'))
        } else {
            null
        }
        runCatching {
            contentResolver.query(collectionUri, projection, selection, args, null)?.use { c ->
                val idx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                if (idx >= 0) {
                    while (c.moveToNext()) {
                        if (!c.isNull(idx)) {
                            c.getString(idx)?.takeIf { it.isNotBlank() }?.let {
                                names.add(it.lowercase(Locale.ROOT))
                            }
                        }
                    }
                }
            }
        }
        return names
    }

    private data class DetectedAudioInfo(
        val isAudio: Boolean,
        val mimeType: String,
        val durationMs: Long,
    )

    private fun detectLocalAudioFile(file: File, allowTagTempFallback: Boolean): DetectedAudioInfo {
        val ext = file.extension.lowercase(Locale.ROOT)
        val headerMime = sniffAudioHeaderMime(file)
        var detectedMime = resolveMimeType(file.name, headerMime ?: "")
        var durationMs = 0L
        var verifiedAudioTrack = false

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val trackMime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (trackMime.startsWith("audio/", ignoreCase = true)) {
                    verifiedAudioTrack = true
                    if (detectedMime == "audio/*") {
                        detectedMime = trackMime
                    }
                    break
                }
            }
        } catch (_: Throwable) {
            // Unavailable or fake bytes in test; fall through to extension / magic / tag-temp check.
        } finally {
            runCatching { extractor.release() }
        }

        if (verifiedAudioTrack || ext in AUDIO_EXTENSIONS || headerMime != null) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.coerceAtLeast(0L)
                    ?: 0L
            } catch (_: Throwable) {
                // Ignore if container lacks duration metadata or in unit test.
            } finally {
                runCatching { retriever.release() }
            }
        }

        val isAudio = verifiedAudioTrack ||
            ext in AUDIO_EXTENSIONS ||
            headerMime != null ||
            allowTagTempFallback

        return DetectedAudioInfo(
            isAudio = isAudio,
            mimeType = detectedMime,
            durationMs = durationMs,
        )
    }

    private fun sniffAudioHeaderMime(file: File): String? = runCatching {
        val header = ByteArray(16)
        val read = FileInputStream(file).use { it.read(header) }
        if (read < 3) return null
        when {
            read >= 3 && header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte() ->
                "audio/mpeg"
            (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xE0) == 0xE0 ->
                "audio/mpeg"
            read >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte() ->
                "audio/mp4"
            read >= 4 && header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
                header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte() ->
                "audio/ogg"
            read >= 4 && header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
                header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte() ->
                "audio/flac"
            read >= 12 && header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
                header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
                header[8] == 'W'.code.toByte() && header[9] == 'A'.code.toByte() ->
                "audio/wav"
            else -> null
        }
    }.getOrNull()

    private fun sanitizeRecoveredFileName(rawName: String, mimeType: String): String {
        var stripped = rawName.trim()
        stripped = TRASHED_PREFIX_REGEX.matchEntire(stripped)?.groupValues?.getOrNull(1)?.trim() ?: stripped
        stripped = PENDING_PREFIX_REGEX.matchEntire(stripped)?.groupValues?.getOrNull(1)?.trim() ?: stripped
        val ext = AudioFileNameUtils.extractExtension(stripped, mimeType)
            .takeIf { it.lowercase(Locale.ROOT) != "tmp" }
            ?: AudioFileNameUtils.extractExtension("", mimeType).ifBlank { "mp3" }
        val base = stripped.substringBeforeLast('.').ifBlank { "recovered_audio" }
        val cleanBase = AudioFileNameUtils.sanitizeFileBaseName(base, fallback = "recovered_audio")
        return "$cleanBase.$ext"
    }

    private fun resolveUniqueRecoveryFileName(
        preferredFileName: String,
        mimeType: String,
        existingNames: Set<String>,
    ): String {
        val ext = AudioFileNameUtils.extractExtension(preferredFileName, mimeType).ifBlank { "mp3" }
        val base = preferredFileName.substringBeforeLast('.').ifBlank { "recovered_audio" }
        return AudioFileNameUtils.resolveUniqueFileName(
            desiredTitle = base,
            currentFileName = "seed.$ext",
            mimeType = mimeType,
            existingSiblingNames = existingNames,
        )
    }

    private fun resolveMimeType(fileName: String, rawMime: String): String {
        val cleaned = rawMime.trim().lowercase(Locale.ROOT).substringBefore(';').trim()
        if (cleaned.startsWith("audio/") && cleaned != "audio/*") return cleaned
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4", "m4b", "aac" -> "audio/mp4"
            "opus" -> "audio/opus"
            "ogg", "oga" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "wma" -> "audio/x-ms-wma"
            else -> "audio/mpeg"
        }
    }

    companion object {
        private const val TAG = "AudioRecoveryManager"
        const val RECOVERED_FOLDER_NAME = "V-Player Recovered"
        const val RECOVERED_RELATIVE_PATH = "Music/$RECOVERED_FOLDER_NAME/"
        private const val BACKUP_EXPORT_PREFS_NAME = "vplayer_backup_recovery_ledger"
        private const val KEY_EXPORTED_BACKUP_SIGNATURES = "exported_backup_signatures"
        private const val KEY_DELETED_BACKUP_SIGNATURES = "deleted_backup_signatures"
        private const val KEY_DELETED_BACKUP_NAMES = "deleted_backup_names"
        private const val KEY_DELETED_EXPORTED_URIS = "deleted_exported_uris"
        private const val KEY_EXPORTED_BACKUP_MAPPINGS = "exported_backup_mappings"
        private const val COPY_BUFFER_BYTES = 32 * 1024

        private val TRASHED_PREFIX_REGEX = Regex("^\\.trashed-\\d+-(.+)$")
        private val PENDING_PREFIX_REGEX = Regex("^\\.pending-\\d+-(.+)$")
        private val BACKUP_TRACK_ID_REGEX = Regex("^bak_(\\d+)_.+$")

        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "wma", "amr", "3gp", "mka", "oga", "m4b",
        )

        private val IGNORED_INTERNAL_DIRS = setOf(
            "album_art_cache",
            "track_covers",
            "theme_bg",
            "default_artwork",
            "error_logs",
            "databases",
            "shared_prefs",
            "datastore",
            "no_backup",
            "code_cache",
            "app_textures",
            "lib",
            "test_audio",
        )

        private val IGNORED_SYSTEM_FILES = setOf(
            "vplayer_local.db",
            "vplayer_errors.log",
            "vplayer_errors.log.1",
        )
    }
}
