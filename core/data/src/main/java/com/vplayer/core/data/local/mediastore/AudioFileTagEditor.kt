package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.kyant.taglib.TagLib
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

sealed interface TagEditResult {
    data class Success(val verifiedTitle: String) : TagEditResult
    data class Failure(
        val reason: String,
        val isUnsupportedFormat: Boolean = false,
        val cause: Throwable? = null,
    ) : TagEditResult
}

/**
 * Edits the embedded Title metadata tag on an audio file copy and verifies both
 * tag persistence and container playability before the original file is replaced.
 */
interface AudioFileTagEditor {
    fun writeTitleAndVerify(
        tempFile: File,
        newTitle: String,
        mimeType: String,
    ): TagEditResult

    fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String,
        mimeType: String,
    ): TagEditResult = TagEditResult.Success(verifiedTitle = expectedTitle)
}

/**
 * Android implementation backed by Kyant's native TagLib wrapper (supports MP3, M4A, OPUS, OGG, FLAC, WAV)
 * combined with Android [MediaExtractor] + [MediaMetadataRetriever] stream verification.
 */
@Singleton
class TagLibAudioFileTagEditor @Inject constructor() : AudioFileTagEditor {

    override fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String,
        mimeType: String,
    ): TagEditResult {
        return try {
            val cleanExpected = expectedTitle.trim()
            val pfd = contentResolver.openFileDescriptor(uri, "r")
                ?: return TagEditResult.Failure(reason = "Destination URI could not be opened for verification")
            pfd.use { descriptor ->
                val fd = descriptor.fileDescriptor
                val statSize = runCatching { descriptor.statSize }.getOrDefault(-1L)
                if (statSize == 0L) {
                    return TagEditResult.Failure(reason = "Destination URI has 0 bytes after write/rename")
                }

                // Verify readable title tag back from destination URI FD.
                val readBackTitle = runCatching {
                    descriptor.dup().use { dupPfd ->
                        TagLib.getMetadata(dupPfd.detachFd(), readPictures = false)
                            ?.propertyMap
                            ?.entries
                            ?.firstOrNull { it.key.equals("TITLE", ignoreCase = true) }
                            ?.value
                            ?.firstOrNull()
                            ?.trim()
                    }
                }.getOrNull()
                if (readBackTitle != null && cleanExpected.isNotEmpty() && readBackTitle != cleanExpected) {
                    return TagEditResult.Failure(
                        reason = "Destination tag mismatch after write: expected='$cleanExpected' actual='$readBackTitle'",
                    )
                }

                // Reset shared open-file description offset to byte 0 after TagLib read.
                runCatching { android.system.Os.lseek(fd, 0L, android.system.OsConstants.SEEK_SET) }

                // Verify MediaExtractor sees at least one audio track on destination URI.
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(fd)
                    val trackCount = extractor.trackCount
                    if (trackCount <= 0) {
                        return TagEditResult.Failure(reason = "Destination URI has no media tracks")
                    }
                    var hasAudioTrack = false
                    for (i in 0 until trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val trackMime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (trackMime.startsWith("audio/", ignoreCase = true)) {
                            hasAudioTrack = true
                            break
                        }
                    }
                    if (!hasAudioTrack) {
                        return TagEditResult.Failure(reason = "Destination URI contains no audio track")
                    }
                } finally {
                    runCatching { extractor.release() }
                }
            }

            // Second independent check via ContentUri on MediaMetadataRetriever (same API ExoPlayer / MediaStore use).
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                if (durationMs <= 0L) {
                    return TagEditResult.Failure(
                        reason = "Destination URI reported invalid duration ($durationMs) via MediaMetadataRetriever",
                    )
                }
            } finally {
                runCatching { retriever.release() }
            }

            TagEditResult.Success(verifiedTitle = expectedTitle.trim())
        } catch (t: Throwable) {
            TagEditResult.Failure(
                reason = "Destination URI verification failed: ${t.localizedMessage ?: t.javaClass.simpleName}",
                cause = t,
            )
        }
    }

    override fun writeTitleAndVerify(
        tempFile: File,
        newTitle: String,
        mimeType: String,
    ): TagEditResult {
        val cleanTitle = newTitle.trim()
        if (cleanTitle.isEmpty()) {
            return TagEditResult.Failure(reason = "Empty title")
        }
        if (!tempFile.exists() || tempFile.length() <= 0L) {
            return TagEditResult.Failure(reason = "Temp file missing or empty")
        }
        if (!AudioFileNameUtils.isSupportedTagFormat(tempFile.name, mimeType)) {
            return TagEditResult.Failure(
                reason = "Unsupported audio format: ${tempFile.extension} ($mimeType)",
                isUnsupportedFormat = true,
            )
        }

        return try {
            val existingMap = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                TagLib.getMetadata(pfd.dup().detachFd(), readPictures = false)?.propertyMap
            }
            val updatedMap = HashMap<String, Array<String>>((existingMap?.size ?: 0) + 1)
            if (existingMap != null) {
                for ((key, values) in existingMap) {
                    if (!key.equals("TITLE", ignoreCase = true)) {
                        updatedMap[key] = values
                    }
                }
            }
            updatedMap["TITLE"] = arrayOf(cleanTitle)

            val saved = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_WRITE).use { rwPfd ->
                TagLib.savePropertyMap(rwPfd.dup().detachFd(), updatedMap)
            }
            if (!saved) {
                return TagEditResult.Failure(reason = "TagLib.savePropertyMap returned false")
            }

            if (!tempFile.exists() || tempFile.length() <= 0L) {
                return TagEditResult.Failure(reason = "Modified temp file became empty")
            }

            // Verify 1: TagLib reads back the written TITLE tag cleanly.
            val readBackTitle = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { roPfd ->
                TagLib.getMetadata(roPfd.dup().detachFd(), readPictures = false)
                    ?.propertyMap
                    ?.entries
                    ?.firstOrNull { it.key.equals("TITLE", ignoreCase = true) }
                    ?.value
                    ?.firstOrNull()
                    ?.trim()
            }
            if (readBackTitle != cleanTitle) {
                return TagEditResult.Failure(
                    reason = "Tag verification mismatch: expected='$cleanTitle' actual='$readBackTitle'",
                )
            }

            // Verify 2: Container & audio track remain valid/playable according to Android MediaExtractor / Retriever.
            val containerCheckError = verifyPlayableAudioContainer(tempFile)
            if (containerCheckError != null) {
                return TagEditResult.Failure(reason = containerCheckError)
            }

            TagEditResult.Success(verifiedTitle = cleanTitle)
        } catch (t: Throwable) {
            TagEditResult.Failure(
                reason = t.localizedMessage ?: t.javaClass.simpleName,
                cause = t,
            )
        }
    }

    private fun verifyPlayableAudioContainer(file: File): String? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackCount = extractor.trackCount
            if (trackCount <= 0) {
                return "Verified temp file has no media tracks"
            }
            var hasAudioTrack = false
            for (i in 0 until trackCount) {
                val format = extractor.getTrackFormat(i)
                val trackMime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (trackMime.startsWith("audio/", ignoreCase = true)) {
                    hasAudioTrack = true
                    break
                }
            }
            if (!hasAudioTrack) {
                return "Verified temp file contains no audio track"
            }
        } catch (t: Throwable) {
            return "MediaExtractor verification failed: ${t.localizedMessage ?: t.javaClass.simpleName}"
        } finally {
            runCatching { extractor.release() }
        }

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durationMs <= 0L) {
                "MediaMetadataRetriever reported invalid duration ($durationMs)"
            } else {
                null
            }
        } catch (t: Throwable) {
            "MediaMetadataRetriever verification failed: ${t.localizedMessage ?: t.javaClass.simpleName}"
        } finally {
            runCatching { retriever.release() }
        }
    }
}
