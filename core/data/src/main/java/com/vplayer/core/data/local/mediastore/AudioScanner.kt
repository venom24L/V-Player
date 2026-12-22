package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.vplayer.core.data.R as DataR
import com.vplayer.core.data.di.IoDispatcher
import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result returned by [AudioScanner.scanAudioTracks].
 * Keeps failure and permission-denied cases distinct so Room cache is never cleared on error.
 */
sealed interface AudioScanResult {
    data class Success(val tracks: List<TrackEntity>) : AudioScanResult
    data object PermissionDenied : AudioScanResult
    data class Failure(val message: String, val cause: Throwable? = null) : AudioScanResult
}

/**
 * Safe, IO-bound MediaStore scanner that indexes local audio files into [TrackEntity] rows.
 * - Filters out clips shorter than 15 seconds (notifications, UI chimes, short voice clips).
 * - Uses RELATIVE_PATH on Android 10+ (API 29+) and DATA only on older versions.
 * - Sanitizes long names, control characters, and mixed Arabic/English strings without crashing.
 */
@Singleton
class AudioScanner @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val contentResolver: ContentResolver,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun scanAudioTracks(includeShortAudio: Boolean = false): AudioScanResult = withContext(ioDispatcher) {
        if (!MediaPermissionHelper.hasAudioReadPermission(context)) {
            return@withContext AudioScanResult.PermissionDenied
        }

        val minDurationMs = if (includeShortAudio) 0L else MIN_AUDIO_DURATION_MS

        val collectionUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val folderColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Audio.Media.DATA
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_ADDED,
            folderColumn,
        )

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        val selectionArgs = arrayOf(minDurationMs.toString())
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        try {
            val scanned = mutableListOf<TrackEntity>()
            val cursor = contentResolver.query(
                collectionUri,
                projection,
                selection,
                selectionArgs,
                sortOrder,
            ) ?: return@withContext AudioScanResult.Failure(
                message = context.getString(DataR.string.error_mediastore_unavailable),
            )

            cursor.use { c ->
                val idIdx = c.getColumnIndex(MediaStore.Audio.Media._ID)
                val displayNameIdx = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val albumIdIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val durationIdx = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeIdx = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val mimeTypeIdx = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val dateAddedIdx = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val folderColIdx = c.getColumnIndex(folderColumn)

                if (idIdx < 0 || durationIdx < 0) {
                    return@withContext AudioScanResult.Failure(
                        message = context.getString(DataR.string.error_mediastore_columns_missing),
                    )
                }

                while (c.moveToNext()) {
                    // Guard each row individually so a corrupted tag never aborts the whole scan.
                    runCatching {
                        val id = c.getLong(idIdx)
                        val duration = c.getLong(durationIdx).coerceAtLeast(0L)
                        if (id <= 0L || duration < minDurationMs) return@runCatching

                        val displayName = safeString(c, displayNameIdx)
                            .substringBeforeLast('.')
                        val rawTitle = safeString(c, titleIdx)
                        val rawArtist = safeString(c, artistIdx)
                        val rawAlbum = safeString(c, albumIdx)
                        val unknownTitle = context.getString(DataR.string.fallback_unknown_title)
                        val unknownArtist = context.getString(DataR.string.fallback_unknown_artist)

                        val contentUriObj = ContentUris.withAppendedId(collectionUri, id)
                        val artistNeedsLookup = rawArtist != MediaStore.UNKNOWN_STRING &&
                            rawArtist.isNotBlank() &&
                            AudioTagEncodingFixer.needsRawTagLookup(rawArtist)
                        val albumNeedsLookup = rawAlbum != MediaStore.UNKNOWN_STRING &&
                            rawAlbum.isNotBlank() &&
                            AudioTagEncodingFixer.needsRawTagLookup(rawAlbum)
                        val titleNeedsLookup = AudioTagEncodingFixer.needsRawTagLookup(rawTitle)

                        val rawId3 = if (titleNeedsLookup || artistNeedsLookup || albumNeedsLookup) {
                            AudioTagEncodingFixer.readId3Tags(contentResolver, contentUriObj)
                        } else {
                            null
                        }

                        val title = AudioTagEncodingFixer.resolveCleanTag(
                            mediaStoreValue = rawTitle,
                            rawId3Value = rawId3?.title,
                            fallback = displayName.ifBlank { unknownTitle },
                            maxLength = MAX_TITLE_LENGTH,
                        )

                        val artist = if (rawArtist == MediaStore.UNKNOWN_STRING) {
                            unknownArtist
                        } else {
                            AudioTagEncodingFixer.resolveCleanTag(
                                mediaStoreValue = rawArtist,
                                rawId3Value = rawId3?.artist,
                                fallback = unknownArtist,
                                maxLength = MAX_METADATA_LENGTH,
                                unknownSentinel = MediaStore.UNKNOWN_STRING,
                            )
                        }

                        val album = if (rawAlbum == MediaStore.UNKNOWN_STRING) {
                            ""
                        } else {
                            AudioTagEncodingFixer.resolveCleanTag(
                                mediaStoreValue = rawAlbum,
                                rawId3Value = rawId3?.album,
                                fallback = "",
                                maxLength = MAX_METADATA_LENGTH,
                                unknownSentinel = MediaStore.UNKNOWN_STRING,
                            )
                        }

                        val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                        val mimeType = sanitizeText(
                            raw = safeString(c, mimeTypeIdx),
                            fallback = DEFAULT_MIME_TYPE,
                            maxLength = 64,
                        )
                        val dateAdded = if (dateAddedIdx >= 0 && !c.isNull(dateAddedIdx)) {
                            c.getLong(dateAddedIdx).coerceAtLeast(0L)
                        } else {
                            0L
                        }

                        val rawFolder = safeString(c, folderColIdx)
                        val folderPath = extractFolderPath(rawFolder)
                        val folderName = extractFolderName(folderPath)

                        val contentUri = ContentUris.withAppendedId(collectionUri, id).toString()
                        val albumArtUri = if (albumIdIdx >= 0 && !c.isNull(albumIdIdx)) {
                            val albumId = c.getLong(albumIdIdx)
                            if (albumId > 0L) {
                                ContentUris.withAppendedId(ALBUM_ART_BASE_URI, albumId).toString()
                            } else {
                                null
                            }
                        } else {
                            null
                        }

                        scanned.add(
                            TrackEntity(
                                id = id,
                                title = title,
                                artist = artist,
                                album = album,
                                folderName = folderName,
                                folderPath = folderPath,
                                duration = duration,
                                size = size,
                                mimeType = mimeType,
                                dateAdded = dateAdded,
                                uri = contentUri,
                                albumArtUri = albumArtUri,
                                mediaType = MediaType.AUDIO.name,
                                source = com.vplayer.core.data.model.MediaTrackSource.MEDIASTORE.name,
                            ),
                        )
                    }
                }
            }
            AudioScanResult.Success(scanned)
        } catch (securityException: SecurityException) {
            AppErrorLog.warn("AudioScanner", "SecurityException querying MediaStore", securityException)
            AudioScanResult.PermissionDenied
        } catch (throwable: Throwable) {
            AppErrorLog.record("AudioScanner", "Unexpected AudioScanner failure", throwable)
            AudioScanResult.Failure(
                message = throwable.localizedMessage ?: context.getString(DataR.string.error_audio_scan_unexpected),
                cause = throwable,
            )
        }
    }

    private fun safeString(cursor: android.database.Cursor, columnIndex: Int): String {
        if (columnIndex < 0 || cursor.isNull(columnIndex)) return ""
        return runCatching { cursor.getString(columnIndex).orEmpty() }.getOrDefault("")
    }

    /**
     * Strips control characters (preserving Unicode Arabic/Latin/punctuation) and caps length
     * so corrupted ID3 tags never trigger UI overflow or rendering crashes.
     */
    private fun sanitizeText(raw: String, fallback: String, maxLength: Int): String {
        val cleaned = buildString(raw.length.coerceAtMost(maxLength)) {
            for (ch in raw) {
                if (length >= maxLength) break
                val isControl = ch.code in 0x00..0x1F || ch.code == 0x7F
                if (!isControl) append(ch)
            }
        }.trim()
        return cleaned.ifBlank { fallback }
    }

    private fun extractFolderPath(rawPath: String): String {
        val sanitized = sanitizeText(rawPath, fallback = "", maxLength = MAX_PATH_LENGTH)
        if (sanitized.isBlank()) return DEFAULT_FOLDER
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            sanitized.replace('\\', '/').trimEnd('/').ifBlank { DEFAULT_FOLDER }
        } else {
            runCatching { File(sanitized).parent.orEmpty() }
                .getOrDefault("")
                .replace('\\', '/')
                .trimEnd('/')
                .ifBlank { DEFAULT_FOLDER }
        }
    }

    private fun extractFolderName(folderPath: String): String {
        val segment = folderPath.trimEnd('/').substringAfterLast('/')
        return sanitizeText(segment, fallback = DEFAULT_FOLDER, maxLength = MAX_METADATA_LENGTH)
    }

    companion object {
        const val MIN_AUDIO_DURATION_MS = 15_000L
        private const val MAX_TITLE_LENGTH = 240
        private const val MAX_METADATA_LENGTH = 160
        private const val MAX_PATH_LENGTH = 512
        private const val DEFAULT_MIME_TYPE = "audio/*"
        private const val DEFAULT_FOLDER = "Music"
        private val ALBUM_ART_BASE_URI: Uri = Uri.parse("content://media/external/audio/albumart")
    }
}
