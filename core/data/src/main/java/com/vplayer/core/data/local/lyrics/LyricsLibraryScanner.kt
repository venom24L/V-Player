package com.vplayer.core.data.local.lyrics

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import com.vplayer.core.data.local.db.TrackDao
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.db.TrackFingerprint
import com.vplayer.core.data.local.db.TrackLyricsDao
import com.vplayer.core.data.local.db.TrackStatsDao
import com.vplayer.core.data.local.db.TrackStatsEntity
import com.vplayer.core.data.model.MediaType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale

/**
 * Optional provider allowing `:core:data` to read persisted SAF lyrics folder tree URIs
 * without coupling `:core:data` to `:feature:player`.
 */
interface LyricsSafFolderProvider {
    suspend fun getSafFolderUris(): Set<String>
}

/**
 * Result metrics from a batched incremental background lyrics scan.
 */
data class LyricsScanSummary(
    val totalTracks: Int,
    val embeddedProbesRun: Int,
    val updatedRows: Int,
    val withLyricsCount: Int,
)

/**
 * Background, batched, incremental lyrics presence scanner optimized for low-RAM devices
 * (Samsung Galaxy A06, 4GB RAM, Android 15):
 * - Runs strictly on [ioDispatcher] (never blocks the main thread).
 * - Indexes sidecar `.lrc` filenames ONCE per unique direct folder / SAF tree (never per track).
 * - Processes audio tracks in small batches ([batchSize]) and yields between batches.
 * - Re-scans embedded audio tags ONLY when a track is new, changed (`dateModified` / fingerprint),
 *   or previously matched a sidecar `.lrc` that was since removed.
 * - Respects saved in-app lyrics (`track_lyrics`) and explicit user deletions (`lyricsDismissed`).
 * - Writes ONLY changed `track_stats` rows per batch to avoid unnecessary Room invalidations.
 */
class LyricsLibraryScanner(
    private val contentResolver: ContentResolver,
    private val trackDao: TrackDao,
    private val trackLyricsDao: TrackLyricsDao,
    private val trackStatsDao: TrackStatsDao,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val embeddedLyricsChecker: (TrackEntity) -> Boolean = { track ->
        EmbeddedLyricsDetector.hasEmbeddedLyrics(contentResolver, track.uri)
    },
    private val sidecarLrcIndexBuilder: (List<TrackEntity>, Set<String>) -> SidecarLrcIndex = { tracks, safUris ->
        buildSidecarLrcIndex(contentResolver, tracks, safUris)
    },
) {
    suspend fun scanIncremental(
        safFolderUris: Set<String> = emptySet(),
        forceRescanMissing: Boolean = false,
    ): LyricsScanSummary = withContext(ioDispatcher) {
        val allTracks = trackDao.getTracksByType(MediaType.AUDIO.name)
            .filter { !it.isTrashed }
        if (allTracks.isEmpty()) {
            return@withContext LyricsScanSummary(
                totalTracks = 0,
                embeddedProbesRun = 0,
                updatedRows = 0,
                withLyricsCount = 0,
            )
        }

        val savedLyricsIds = trackLyricsDao.getAllLyricsTrackIds().toHashSet()
        val existingStatsById = trackStatsDao.getAll().associateBy { it.trackId }
        val lrcIndex = sidecarLrcIndexBuilder(allTracks, safFolderUris)

        var embeddedProbesRun = 0
        var updatedRows = 0
        var withLyricsCount = 0

        val safeBatchSize = batchSize.coerceAtLeast(1)
        for (batch in allTracks.chunked(safeBatchSize)) {
            val pendingUpdates = mutableListOf<TrackStatsEntity>()

            for (track in batch) {
                val fingerprint = TrackFingerprint.fromTrack(track)
                val existing = existingStatsById[track.id]

                val hasSaved = track.id in savedLyricsIds
                val isDismissed = existing?.lyricsDismissed == true && !hasSaved
                val hasSidecar = !hasSaved && !isDismissed && lrcIndex.matches(track)

                val resolvedHasLyrics: Boolean
                val resolvedScannedModified: Long

                when {
                    hasSaved -> {
                        resolvedHasLyrics = true
                        resolvedScannedModified = existing?.lyricsScannedDateModified ?: -1L
                    }
                    isDismissed -> {
                        resolvedHasLyrics = false
                        resolvedScannedModified = existing.lyricsScannedDateModified
                    }
                    hasSidecar -> {
                        resolvedHasLyrics = true
                        // Preserve existing embedded scan marker so we still notice if .lrc is later removed.
                        resolvedScannedModified = existing?.lyricsScannedDateModified ?: -1L
                    }
                    !forceRescanMissing &&
                        existing != null &&
                        existing.lyricsScannedDateModified >= 0L &&
                        existing.lyricsScannedDateModified == track.dateModified &&
                        existing.fingerprint == fingerprint &&
                        !existing.hasLyrics -> {
                        // Unchanged file already checked with no embedded lyrics -> skip file I/O.
                        resolvedHasLyrics = false
                        resolvedScannedModified = existing.lyricsScannedDateModified
                    }
                    else -> {
                        embeddedProbesRun++
                        resolvedHasLyrics = runCatching { embeddedLyricsChecker(track) }.getOrDefault(false)
                        resolvedScannedModified = track.dateModified.coerceAtLeast(0L)
                    }
                }

                if (resolvedHasLyrics) withLyricsCount++

                val needsWrite = existing == null ||
                    existing.hasLyrics != resolvedHasLyrics ||
                    existing.lyricsScannedDateModified != resolvedScannedModified ||
                    existing.fingerprint != fingerprint ||
                    (hasSaved && existing.lyricsDismissed)

                if (needsWrite) {
                    val updated = TrackStatsEntity(
                        trackId = track.id,
                        fingerprint = fingerprint,
                        manualPlayCount = existing?.manualPlayCount ?: 0,
                        lastManualPlayedAt = existing?.lastManualPlayedAt ?: 0L,
                        hasLyrics = resolvedHasLyrics,
                        lyricsScannedDateModified = resolvedScannedModified,
                        lyricsDismissed = if (hasSaved) false else (existing?.lyricsDismissed ?: false),
                    )
                    pendingUpdates.add(updated)
                }
            }

            if (pendingUpdates.isNotEmpty()) {
                trackStatsDao.upsertBatch(pendingUpdates)
                updatedRows += pendingUpdates.size
            }

            // Yield between batches so CPU and I/O stay responsive on low-RAM devices.
            yield()
        }

        LyricsScanSummary(
            totalTracks = allTracks.size,
            embeddedProbesRun = embeddedProbesRun,
            updatedRows = updatedRows,
            withLyricsCount = withLyricsCount,
        )
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 20

        fun buildSidecarLrcIndex(
            contentResolver: ContentResolver,
            tracks: List<TrackEntity>,
            safFolderUris: Set<String>,
        ): SidecarLrcIndex {
            val safBaseNames = HashSet<String>()
            for (folderUriStr in safFolderUris) {
                val treeUri = runCatching { Uri.parse(folderUriStr) }.getOrNull() ?: continue
                collectSafLrcBaseNames(contentResolver, treeUri, safBaseNames)
            }

            val folderBaseNames = HashMap<String, Set<String>>()
            val uniqueFolderPaths = tracks.mapNotNull { it.folderPath.takeIf(String::isNotBlank) }.toSet()
            for (folderPath in uniqueFolderPaths) {
                val names = collectDirectFolderLrcBaseNames(folderPath)
                if (names.isNotEmpty()) {
                    folderBaseNames[normalizeFolderKey(folderPath)] = names
                }
            }

            return SidecarLrcIndex(
                safBaseNames = safBaseNames,
                folderBaseNames = folderBaseNames,
            )
        }

        private fun collectSafLrcBaseNames(
            contentResolver: ContentResolver,
            treeUri: Uri,
            out: MutableSet<String>,
        ) {
            runCatching {
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                collectSafLrcBaseNamesRecursive(
                    contentResolver = contentResolver,
                    treeUri = treeUri,
                    parentDocId = rootDocId,
                    depth = 0,
                    visitedDocIds = HashSet(),
                    out = out,
                )
            }
        }

        private fun collectSafLrcBaseNamesRecursive(
            contentResolver: ContentResolver,
            treeUri: Uri,
            parentDocId: String,
            depth: Int,
            visitedDocIds: MutableSet<String>,
            out: MutableSet<String>,
        ) {
            if (depth > MAX_SAF_FOLDER_DEPTH || !visitedDocIds.add(parentDocId)) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            val childFolders = mutableListOf<String>()
            runCatching {
                contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    if (nameCol < 0) return@use
                    while (cursor.moveToNext()) {
                        val displayName = cursor.getString(nameCol)?.trim().orEmpty()
                        val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                        if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR && idCol >= 0 && depth < MAX_SAF_FOLDER_DEPTH) {
                            cursor.getString(idCol)?.let(childFolders::add)
                        } else if (displayName.lowercase(Locale.ROOT).endsWith(".lrc")) {
                            val base = normalizeBaseName(displayName.substringBeforeLast('.'))
                            if (base.isNotEmpty()) out.add(base)
                        }
                    }
                }
            }
            for (folderId in childFolders) {
                collectSafLrcBaseNamesRecursive(
                    contentResolver = contentResolver,
                    treeUri = treeUri,
                    parentDocId = folderId,
                    depth = depth + 1,
                    visitedDocIds = visitedDocIds,
                    out = out,
                )
            }
        }

        private const val MAX_SAF_FOLDER_DEPTH = 2

        private fun collectDirectFolderLrcBaseNames(folderPath: String): Set<String> {
            val result = HashSet<String>()
            val candidateDirs = buildList {
                val directDir = File(folderPath)
                if (directDir.isDirectory) add(directDir)
                val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
                if (extRoot != null) {
                    val relDir = File(extRoot, folderPath.trimStart('/'))
                    if (relDir.isDirectory && relDir != directDir) add(relDir)
                }
            }
            for (dir in candidateDirs) {
                val files = runCatching {
                    dir.listFiles { file ->
                        file.isFile &&
                            file.length() > 0L &&
                            file.name.lowercase(Locale.ROOT).endsWith(".lrc")
                    }
                }.getOrNull().orEmpty()
                for (lrcFile in files) {
                    val base = normalizeBaseName(lrcFile.name.substringBeforeLast('.'))
                    if (base.isNotEmpty()) result.add(base)
                }
            }
            return result
        }

        internal fun normalizeFolderKey(path: String): String =
            Normalizer.normalize(
                path.replace('\\', '/').trimEnd('/').trim().lowercase(Locale.ROOT),
                Normalizer.Form.NFC,
            )

        internal fun normalizeBaseName(raw: String): String =
            Normalizer.normalize(raw.trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)
    }
}

/**
 * Pre-indexed lookup table of lowercase `.lrc` sidecar base names grouped by SAF tree or folder.
 */
class SidecarLrcIndex(
    private val safBaseNames: Set<String> = emptySet(),
    private val folderBaseNames: Map<String, Set<String>> = emptyMap(),
) {
    fun matches(track: TrackEntity): Boolean {
        val candidates = candidateBaseNames(track)
        if (candidates.isEmpty()) return false
        if (safBaseNames.isNotEmpty() && candidates.any { it in safBaseNames }) {
            return true
        }
        if (track.folderPath.isNotBlank()) {
            val key = LyricsLibraryScanner.normalizeFolderKey(track.folderPath)
            val folderNames = folderBaseNames[key]
            if (!folderNames.isNullOrEmpty() && candidates.any { it in folderNames }) {
                return true
            }
        }
        return false
    }

    private fun candidateBaseNames(track: TrackEntity): List<String> {
        val result = ArrayList<String>(2)
        val fileBase = LyricsLibraryScanner.normalizeBaseName(track.fileName.substringBeforeLast('.'))
        if (fileBase.isNotEmpty()) result.add(fileBase)
        val titleBase = LyricsLibraryScanner.normalizeBaseName(track.title.substringBeforeLast('.'))
        if (titleBase.isNotEmpty() && titleBase != fileBase) result.add(titleBase)
        return result
    }
}

/**
 * Lightweight bounded embedded lyrics detector delegating to [EmbeddedLyricsReader] so the
 * background playlist scanner and in-player lyrics sheet share identical format support:
 * - MP3 ID3v2.2 (`ULT`), ID3v2.3 / ID3v2.4 (`USLT`, `TXXX`, `SYLT`)
 * - FLAC (`VORBIS_COMMENT`)
 * - MP4 / M4A / AAC (`©lyr`)
 * - OGG Vorbis / Opus (`OggS`)
 */
object EmbeddedLyricsDetector {
    fun hasEmbeddedLyrics(contentResolver: ContentResolver, contentUri: String): Boolean {
        if (contentUri.isBlank()) return false
        val uri = runCatching { Uri.parse(contentUri) }.getOrNull() ?: return false
        return runCatching {
            contentResolver.openInputStream(uri)?.use(::hasEmbeddedLyricsInStream) ?: false
        }.getOrDefault(false)
    }

    fun hasEmbeddedLyricsInStream(input: InputStream): Boolean =
        !EmbeddedLyricsReader.readEmbeddedLyrics(input).isNullOrBlank()
}
