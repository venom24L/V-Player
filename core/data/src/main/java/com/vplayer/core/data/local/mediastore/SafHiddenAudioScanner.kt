package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import com.vplayer.core.data.R as DataR
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrackSource
import com.vplayer.core.data.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result returned by [SafHiddenAudioScanner.scanTreeUris].
 */
sealed interface SafScanResult {
    data class Success(
        val tracks: List<TrackEntity>,
        val hadPermissionError: Boolean = false,
    ) : SafScanResult

    data class Failure(
        val message: String,
        val cause: Throwable? = null,
    ) : SafScanResult
}

/**
 * Lightweight Storage Access Framework scanner for user-selected folders that contain
 * `.nomedia` markers or dot-prefixed files/subdirectories hidden from MediaStore.
 *
 * Uses [DocumentsContract] directly with zero extra dependencies and never requests
 * `MANAGE_EXTERNAL_STORAGE`.
 */
@Singleton
class SafHiddenAudioScanner @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contentResolver: ContentResolver,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun scanTreeUris(treeUriStrings: Set<String>): SafScanResult = withContext(ioDispatcher) {
        if (treeUriStrings.isEmpty()) {
            return@withContext SafScanResult.Success(emptyList())
        }

        val collected = LinkedHashMap<Long, TrackEntity>()
        var hadPermissionError = false

        try {
            for (rawUri in treeUriStrings) {
                if (collected.size >= MAX_SCANNED_FILES) break
                val treeUri = runCatching { Uri.parse(rawUri) }.getOrNull() ?: continue
                val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
                    ?: continue
                val rootFolderName = extractReadableTreeName(treeUri, rootDocId)
                val ok = scanDirectoryRecursive(
                    treeUri = treeUri,
                    parentDocumentId = rootDocId,
                    folderName = rootFolderName,
                    folderPath = rootFolderName,
                    depth = 0,
                    outTracks = collected,
                )
                if (!ok) {
                    hadPermissionError = true
                }
            }
            SafScanResult.Success(
                tracks = collected.values.toList(),
                hadPermissionError = hadPermissionError,
            )
        } catch (throwable: Throwable) {
            AppErrorLog.record("SafHiddenAudioScanner", "SAF hidden folder scan failed", throwable)
            SafScanResult.Failure(
                message = throwable.localizedMessage ?: context.getString(DataR.string.error_saf_scan_failed),
                cause = throwable,
            )
        }
    }

    private fun scanDirectoryRecursive(
        treeUri: Uri,
        parentDocumentId: String,
        folderName: String,
        folderPath: String,
        depth: Int,
        outTracks: LinkedHashMap<Long, TrackEntity>,
    ): Boolean {
        if (depth > MAX_RECURSION_DEPTH || outTracks.size >= MAX_SCANNED_FILES) return true

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocumentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )

        val subDirs = mutableListOf<Pair<String, String>>()

        val cursor = try {
            contentResolver.query(childrenUri, projection, null, null, null)
        } catch (_: SecurityException) {
            return false
        } catch (_: Throwable) {
            return false
        } ?: return false

        cursor.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

            if (idIdx < 0) return true

            while (c.moveToNext() && outTracks.size < MAX_SCANNED_FILES) {
                runCatching {
                    val docId = c.getString(idIdx).orEmpty()
                    if (docId.isBlank()) return@runCatching
                    val displayName = if (nameIdx >= 0 && !c.isNull(nameIdx)) {
                        c.getString(nameIdx).orEmpty()
                    } else {
                        docId.substringAfterLast('/')
                    }
                    val mimeType = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) {
                        c.getString(mimeIdx).orEmpty()
                    } else {
                        ""
                    }

                    if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val subName = displayName.ifBlank { folderName }
                        subDirs.add(docId to subName)
                        return@runCatching
                    }

                    if (!isAudioDocument(mimeType, displayName)) return@runCatching

                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val trackId = stableNegativeId(docUri.toString())
                    if (outTracks.containsKey(trackId)) return@runCatching

                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                        c.getLong(sizeIdx).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                    val dateAddedSec = if (modIdx >= 0 && !c.isNull(modIdx)) {
                        (c.getLong(modIdx).coerceAtLeast(0L) / 1000L)
                    } else {
                        0L
                    }

                    val fallbackTitle = displayName.substringBeforeLast('.').ifBlank { displayName }
                    val metadata = extractBasicMetadata(docUri)
                    val unknownArtist = context.getString(DataR.string.fallback_unknown_artist)
                    val rawId3 = if (
                        AudioTagEncodingFixer.needsRawTagLookup(metadata.title) ||
                        (!metadata.artist.isNullOrBlank() && AudioTagEncodingFixer.needsRawTagLookup(metadata.artist)) ||
                        (!metadata.album.isNullOrBlank() && AudioTagEncodingFixer.needsRawTagLookup(metadata.album))
                    ) {
                        AudioTagEncodingFixer.readId3Tags(contentResolver, docUri)
                    } else {
                        null
                    }

                    outTracks[trackId] = TrackEntity(
                        id = trackId,
                        title = AudioTagEncodingFixer.resolveCleanTag(
                            mediaStoreValue = metadata.title,
                            rawId3Value = rawId3?.title,
                            fallback = fallbackTitle,
                            maxLength = MAX_TITLE_LENGTH,
                        ),
                        artist = AudioTagEncodingFixer.resolveCleanTag(
                            mediaStoreValue = metadata.artist,
                            rawId3Value = rawId3?.artist,
                            fallback = unknownArtist,
                            maxLength = MAX_METADATA_LENGTH,
                        ),
                        album = AudioTagEncodingFixer.resolveCleanTag(
                            mediaStoreValue = metadata.album,
                            rawId3Value = rawId3?.album,
                            fallback = "",
                            maxLength = MAX_METADATA_LENGTH,
                        ),
                        folderName = folderName.take(MAX_METADATA_LENGTH),
                        folderPath = folderPath.take(MAX_PATH_LENGTH),
                        duration = metadata.durationMs,
                        size = size,
                        mimeType = mimeType.ifBlank { DEFAULT_MIME_TYPE }.take(64),
                        dateAdded = dateAddedSec,
                        uri = docUri.toString(),
                        albumArtUri = null,
                        mediaType = MediaType.AUDIO.name,
                        source = MediaTrackSource.SAF_HIDDEN.name,
                        fileName = displayName.take(MAX_TITLE_LENGTH),
                    )
                }
            }
        }

        var allOk = true
        for ((subId, subName) in subDirs) {
            if (outTracks.size >= MAX_SCANNED_FILES) break
            val childPath = "$folderPath/$subName"
            val childOk = scanDirectoryRecursive(
                treeUri = treeUri,
                parentDocumentId = subId,
                folderName = subName,
                folderPath = childPath,
                depth = depth + 1,
                outTracks = outTracks,
            )
            if (!childOk) allOk = false
        }
        return allOk
    }

    private data class AudioMeta(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val durationMs: Long = 0L,
    )

    private fun extractBasicMetadata(documentUri: Uri): AudioMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, documentUri)
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
            val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            AudioMeta(title = title, artist = artist, album = album, durationMs = durationMs)
        } catch (_: Throwable) {
            AudioMeta()
        } finally {
            runCatching { retriever.release() }
        }
    }

    companion object {
        private const val MAX_RECURSION_DEPTH = 6
        private const val MAX_SCANNED_FILES = 1500
        private const val MAX_TITLE_LENGTH = 240
        private const val MAX_METADATA_LENGTH = 160
        private const val MAX_PATH_LENGTH = 512
        private const val DEFAULT_MIME_TYPE = "audio/*"

        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "wav", "flac", "m4a", "aac", "ogg", "oga", "opus",
            "amr", "wma", "mp2", "aiff", "aif", "mid", "midi", "mka", "wv", "ape",
        )

        fun isAudioDocument(mimeType: String?, displayName: String): Boolean {
            val normalizedMime = mimeType.orEmpty().lowercase(Locale.US)
            if (normalizedMime.startsWith("audio/")) return true
            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
            return ext.isNotEmpty() && ext in AUDIO_EXTENSIONS
        }

        /**
         * Produces a deterministic strictly-negative 64-bit ID (never 0) from a document URI
         * so SAF-indexed tracks cannot collide with positive MediaStore `_ID` primary keys.
         */
        fun stableNegativeId(uriString: String): Long {
            var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
            for (ch in uriString) {
                hash = hash xor ch.code.toLong()
                hash *= 1099511628211L // FNV-1a 64-bit prime
            }
            val negative = if (hash == Long.MIN_VALUE) -1L else -kotlin.math.abs(hash)
            return if (negative == 0L) -1L else negative
        }

        fun extractReadableTreeName(treeUri: Uri, rootDocId: String = ""): String {
            val id = rootDocId.ifBlank {
                runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrDefault("")
            }
            val segment = id.substringAfter(':', id).trimEnd('/').substringAfterLast('/')
            return segment.ifBlank { treeUri.lastPathSegment.orEmpty().substringAfterLast('/') }
                .ifBlank { "Hidden" }
        }
    }
}
