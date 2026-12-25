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
import java.nio.charset.Charset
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
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
                val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (nameCol < 0) return@use
                    while (cursor.moveToNext()) {
                        val displayName = cursor.getString(nameCol)?.trim().orEmpty()
                        if (displayName.lowercase(Locale.ROOT).endsWith(".lrc")) {
                            val base = displayName.substringBeforeLast('.').trim().lowercase(Locale.ROOT)
                            if (base.isNotEmpty()) out.add(base)
                        }
                    }
                }
            }
        }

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
                    val base = lrcFile.name.substringBeforeLast('.').trim().lowercase(Locale.ROOT)
                    if (base.isNotEmpty()) result.add(base)
                }
            }
            return result
        }

        internal fun normalizeFolderKey(path: String): String =
            path.replace('\\', '/').trimEnd('/').trim().lowercase(Locale.ROOT)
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
        val fileBase = track.fileName.substringBeforeLast('.').trim().lowercase(Locale.ROOT)
        if (fileBase.isNotEmpty()) result.add(fileBase)
        val titleBase = track.title.substringBeforeLast('.').trim().lowercase(Locale.ROOT)
        if (titleBase.isNotEmpty() && titleBase != fileBase) result.add(titleBase)
        return result
    }
}

/**
 * Lightweight bounded embedded lyrics detector supporting:
 * - MP3 ID3v2.3 / ID3v2.4 `USLT` frames (UTF-8, UTF-16, UTF-16BE, ISO-8859-1)
 * - FLAC Vorbis comment blocks (`LYRICS=` / `UNSYNCEDLYRICS=`)
 *
 * Reads at most 512 KB of the audio header to stay fast and memory-safe on low-RAM devices.
 */
object EmbeddedLyricsDetector {
    private const val MAX_TAG_HEADER_BYTES = 512 * 1024

    fun hasEmbeddedLyrics(contentResolver: ContentResolver, contentUri: String): Boolean {
        if (contentUri.isBlank()) return false
        val uri = runCatching { Uri.parse(contentUri) }.getOrNull() ?: return false
        return runCatching {
            contentResolver.openInputStream(uri)?.use(::hasEmbeddedLyricsInStream) ?: false
        }.getOrDefault(false)
    }

    fun hasEmbeddedLyricsInStream(input: InputStream): Boolean {
        val header = ByteArray(MAX_TAG_HEADER_BYTES)
        var totalRead = 0
        while (totalRead < header.size) {
            val read = input.read(header, totalRead, header.size - totalRead)
            if (read <= 0) break
            totalRead += read
        }
        if (totalRead < 10) return false

        if (header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        ) {
            return hasId3v2Uslt(header, totalRead)
        }

        if (header[0] == 'f'.code.toByte() &&
            header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() &&
            header[3] == 'C'.code.toByte()
        ) {
            return hasFlacVorbisLyrics(header, totalRead)
        }

        return false
    }

    private fun hasId3v2Uslt(bytes: ByteArray, length: Int): Boolean {
        val majorVersion = bytes[3].toInt() and 0xFF
        if (majorVersion !in 3..4) return false
        val tagSize = syncSafeInt(bytes, 6)
        val limit = (10 + tagSize).coerceAtMost(length)
        var pos = 10

        while (pos + 10 <= limit) {
            val frameId = String(bytes, pos, 4, Charsets.ISO_8859_1)
            if (frameId.all { it == '\u0000' }) break
            val frameSize = if (majorVersion == 4) {
                syncSafeInt(bytes, pos + 4)
            } else {
                bigEndianInt(bytes, pos + 4)
            }
            if (frameSize <= 0 || pos + 10 + frameSize > limit) break

            if (frameId == "USLT") {
                val contentStart = pos + 10
                val contentEnd = contentStart + frameSize
                if (contentEnd - contentStart >= 4) {
                    val encoding = bytes[contentStart].toInt() and 0xFF
                    val text = decodeId3TextAfterDescriptor(bytes, contentStart + 4, contentEnd, encoding)
                    if (!text.isNullOrBlank()) return true
                }
            }
            pos += 10 + frameSize
        }
        return false
    }

    private fun decodeId3TextAfterDescriptor(
        bytes: ByteArray,
        start: Int,
        end: Int,
        encoding: Int,
    ): String? {
        val isTwoByte = encoding == 1 || encoding == 2
        var textStart = start
        if (isTwoByte) {
            while (textStart + 1 < end) {
                if (bytes[textStart] == 0.toByte() && bytes[textStart + 1] == 0.toByte()) {
                    textStart += 2
                    break
                }
                textStart += 2
            }
        } else {
            while (textStart < end) {
                if (bytes[textStart] == 0.toByte()) {
                    textStart += 1
                    break
                }
                textStart++
            }
        }
        if (textStart >= end) return null
        val charset: Charset = when (encoding) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return String(bytes, textStart, end - textStart, charset).trim('\u0000', ' ', '\r', '\n')
    }

    private fun hasFlacVorbisLyrics(bytes: ByteArray, length: Int): Boolean {
        var pos = 4
        while (pos + 4 <= length) {
            val blockHeader = bytes[pos].toInt() and 0xFF
            val isLast = (blockHeader and 0x80) != 0
            val blockType = blockHeader and 0x7F
            val blockSize = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + blockSize > length) break

            if (blockType == 4 && blockSize >= 8) {
                var vp = pos
                val vendorLen = littleEndianInt(bytes, vp)
                vp += 4 + vendorLen
                if (vp + 4 <= pos + blockSize) {
                    val count = littleEndianInt(bytes, vp)
                    vp += 4
                    for (i in 0 until count) {
                        if (vp + 4 > pos + blockSize) break
                        val len = littleEndianInt(bytes, vp)
                        vp += 4
                        if (len < 0 || vp + len > pos + blockSize) break
                        val comment = String(bytes, vp, len, Charsets.UTF_8)
                        vp += len
                        val upper = comment.uppercase(Locale.ROOT)
                        if (upper.startsWith("LYRICS=") && comment.substring(7).isNotBlank()) {
                            return true
                        } else if (upper.startsWith("UNSYNCEDLYRICS=") && comment.substring(15).isNotBlank()) {
                            return true
                        }
                    }
                }
            }
            pos += blockSize
            if (isLast) break
        }
        return false
    }

    private fun syncSafeInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun bigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
