package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import com.vplayer.core.data.local.lyrics.EmbeddedLyricsReader
import com.vplayer.core.data.local.lyrics.EmbeddedLyricsWriter
import com.vplayer.core.data.logging.AppErrorLog
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@androidx.annotation.VisibleForTesting
data class UpdatedPropertyMapResult(
    val propertyMap: HashMap<String, Array<String>>,
    val updatedCustom1Key: String? = null,
    val updatedCustom1Json: String? = null,
    val metaLastModifiedMs: Long = 0L,
)

/**
 * Updates an existing `apple.iTunes:CUSTOM1` (or equivalent `com.apple.iTunes:CUSTOM1` /
 * `----:*:CUSTOM1`) JSON freeform tag with updated modification timestamps while preserving every
 * other JSON key and audio tag. Never adds the tag when missing.
 */
@androidx.annotation.VisibleForTesting
object Custom1JsonTagUpdater {
    private const val TAG = "Custom1JsonTagUpdater"
    private const val KEY_META_LAST_MODIFIED = "metaLastModified"
    private const val KEY_META_COVER_LAST_MODIFIED = "metaCoverLastModified"

    private val CUSTOM1_KEY_CANDIDATES = setOf(
        "apple.itunes:custom1",
        "com.apple.itunes:custom1",
        "----:apple.itunes:custom1",
        "----:com.apple.itunes:custom1",
    )

    fun findKey(propertyMap: Map<String, Array<String>>?): String? {
        if (propertyMap.isNullOrEmpty()) return null
        return propertyMap.keys.firstOrNull { key ->
            key.trim().lowercase() in CUSTOM1_KEY_CANDIDATES
        }
    }

    fun updateJson(
        rawJson: String,
        nowMs: Long,
        coverChanged: Boolean,
    ): String? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val json = JSONObject(trimmed)
            json.put(KEY_META_LAST_MODIFIED, nowMs)
            if (coverChanged) {
                json.put(KEY_META_COVER_LAST_MODIFIED, nowMs)
            }
            json.toString()
        } catch (t: Throwable) {
            AppErrorLog.warn(
                tag = TAG,
                message = "Existing apple.iTunes:CUSTOM1 tag is not valid JSON; leaving tag untouched",
                throwable = t,
            )
            null
        }
    }

    fun buildUpdatedPropertyMap(
        existingMap: Map<String, Array<String>>?,
        newTitle: String?,
        coverChanged: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): UpdatedPropertyMapResult? {
        if (newTitle == null && !coverChanged) {
            return null
        }
        val custom1Key = findKey(existingMap)
        val existingCustom1Values = custom1Key?.let { existingMap?.get(it) }
        val updatedCustom1Json = existingCustom1Values
            ?.firstOrNull()
            ?.let { raw -> updateJson(rawJson = raw, nowMs = nowMs, coverChanged = coverChanged) }

        if (newTitle == null && updatedCustom1Json == null) {
            return null
        }

        val updatedMap = HashMap<String, Array<String>>((existingMap?.size ?: 0) + 1)
        if (existingMap != null) {
            for ((key, values) in existingMap) {
                if (newTitle != null && key.equals("TITLE", ignoreCase = true)) {
                    continue
                }
                if (custom1Key != null && updatedCustom1Json != null && key == custom1Key) {
                    continue
                }
                updatedMap[key] = values
            }
        }
        if (newTitle != null) {
            updatedMap["TITLE"] = arrayOf(newTitle)
        }
        if (custom1Key != null && updatedCustom1Json != null) {
            val trailingValues = existingCustom1Values.drop(1).toTypedArray()
            updatedMap[custom1Key] = arrayOf(updatedCustom1Json, *trailingValues)
        }
        return UpdatedPropertyMapResult(
            propertyMap = updatedMap,
            updatedCustom1Key = custom1Key?.takeIf { updatedCustom1Json != null },
            updatedCustom1Json = updatedCustom1Json,
            metaLastModifiedMs = nowMs,
        )
    }
}

/**
 * Desired embedded artwork operation when editing an audio file.
 */
sealed interface AudioCoverEdit {
    /** Leave existing embedded pictures untouched (and verify they were not dropped). */
    data object Keep : AudioCoverEdit

    /** Replace embedded front cover picture inside the audio file with [imageBytes]. */
    data class Replace(
        val imageBytes: ByteArray,
        val mimeType: String = "image/jpeg",
        val description: String = "Cover",
    ) : AudioCoverEdit {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Replace) return false
            return mimeType == other.mimeType &&
                description == other.description &&
                imageBytes.contentEquals(other.imageBytes)
        }

        override fun hashCode(): Int {
            var result = imageBytes.contentHashCode()
            result = 31 * result + mimeType.hashCode()
            result = 31 * result + description.hashCode()
            return result
        }
    }

    /** Remove all embedded pictures from the audio file. */
    data object Remove : AudioCoverEdit
}

/**
 * Desired embedded lyrics operation when editing an audio file.
 */
sealed interface AudioLyricsEdit {
    /** Leave existing embedded lyrics untouched. */
    data object Keep : AudioLyricsEdit

    /** Replace or add embedded lyrics inside the audio file with [lyricsText]. */
    data class Replace(val lyricsText: String) : AudioLyricsEdit

    /** Remove embedded lyrics from the audio file. */
    data object Remove : AudioLyricsEdit
}

sealed interface TagEditResult {
    data class Success(
        val verifiedTitle: String,
        val verifiedHasPicture: Boolean? = null,
    ) : TagEditResult

    data class Failure(
        val reason: String,
        val isUnsupportedFormat: Boolean = false,
        val cause: Throwable? = null,
    ) : TagEditResult
}

/**
 * Edits embedded `TITLE` metadata, embedded cover pictures, and/or embedded lyrics on an audio
 * file working copy, and verifies tag persistence, picture integrity, and container playability
 * before the original file is ever modified.
 */
interface AudioFileTagEditor {
    fun writeTitleAndVerify(
        tempFile: File,
        newTitle: String,
        mimeType: String,
    ): TagEditResult

    /**
     * Writes [newTitle] (when non-null) and/or applies [coverEdit] on [tempFile], preserving all
     * other metadata tags and verifying tags + embedded picture + audio container playability.
     */
    fun writeTagsAndVerify(
        tempFile: File,
        newTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit = AudioCoverEdit.Keep,
    ): TagEditResult {
        if (newTitle != null) {
            return writeTitleAndVerify(tempFile, newTitle, mimeType)
        }
        return TagEditResult.Success(verifiedTitle = "")
    }

    /**
     * Writes [newTitle] (when non-null), applies [coverEdit], and/or applies [lyricsEdit] on [tempFile].
     */
    fun writeTagsAndVerify(
        tempFile: File,
        newTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit = AudioCoverEdit.Keep,
        lyricsEdit: AudioLyricsEdit = AudioLyricsEdit.Keep,
    ): TagEditResult {
        val base = if (newTitle != null || coverEdit !is AudioCoverEdit.Keep) {
            writeTagsAndVerify(
                tempFile = tempFile,
                newTitle = newTitle,
                mimeType = mimeType,
                coverEdit = coverEdit,
            )
        } else {
            TagEditResult.Success(verifiedTitle = "")
        }
        if (base is TagEditResult.Failure || lyricsEdit is AudioLyricsEdit.Keep) {
            return base
        }
        return when (val lyricsResult = EmbeddedLyricsWriter.writeAndVerify(tempFile, lyricsEdit)) {
            is EmbeddedLyricsWriter.WriteResult.Updated -> base
            is EmbeddedLyricsWriter.WriteResult.UnsupportedFormat -> TagEditResult.Failure(
                reason = lyricsResult.reason,
                isUnsupportedFormat = true,
            )
            is EmbeddedLyricsWriter.WriteResult.Failed -> TagEditResult.Failure(
                reason = lyricsResult.reason,
                cause = lyricsResult.cause,
            )
        }
    }

    fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String,
        mimeType: String,
    ): TagEditResult = TagEditResult.Success(verifiedTitle = expectedTitle)

    fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit = AudioCoverEdit.Keep,
    ): TagEditResult = verifyDestinationUri(
        context = context,
        contentResolver = contentResolver,
        uri = uri,
        expectedTitle = expectedTitle.orEmpty(),
        mimeType = mimeType,
    )

    fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit = AudioCoverEdit.Keep,
        lyricsEdit: AudioLyricsEdit = AudioLyricsEdit.Keep,
    ): TagEditResult {
        val base = verifyDestinationUri(
            context = context,
            contentResolver = contentResolver,
            uri = uri,
            expectedTitle = expectedTitle,
            mimeType = mimeType,
            coverEdit = coverEdit,
        )
        if (base is TagEditResult.Failure || lyricsEdit is AudioLyricsEdit.Keep) {
            return base
        }
        val readBackLyrics = runCatching {
            contentResolver.openInputStream(uri)?.use { stream ->
                EmbeddedLyricsReader.readEmbeddedLyrics(stream)
            }
        }.getOrNull()?.trim()
        return when (lyricsEdit) {
            AudioLyricsEdit.Keep -> base
            is AudioLyricsEdit.Replace -> {
                val expectedLyrics = lyricsEdit.lyricsText.removePrefix("\uFEFF").trim()
                if (readBackLyrics == expectedLyrics) {
                    base
                } else {
                    TagEditResult.Failure(reason = "Destination embedded lyrics mismatch after write")
                }
            }
            AudioLyricsEdit.Remove -> {
                if (readBackLyrics.isNullOrBlank()) {
                    base
                } else {
                    TagEditResult.Failure(reason = "Destination embedded lyrics still present after removal")
                }
            }
        }
    }

    /**
     * Reads the embedded `TITLE` tag from [file], returning `null` if unavailable or untagged.
     */
    fun readEmbeddedTitle(file: File): String? = null
}

/**
 * Android implementation backed by Kyant's native TagLib wrapper (supports MP3, M4A, MP4, OPUS,
 * OGG, FLAC, WAV) combined with Android [MediaExtractor] + [MediaMetadataRetriever] stream and
 * duration verification.
 */
@Singleton
class TagLibAudioFileTagEditor @Inject constructor() : AudioFileTagEditor {

    override fun readEmbeddedTitle(file: File): String? = runCatching {
        if (!file.exists()) return null
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            val metadata = pfd.dup().use { dupPfd ->
                TagLib.getMetadata(dupPfd.detachFd(), readPictures = false)
            }
            metadata
                ?.propertyMap
                ?.entries
                ?.firstOrNull { it.key.equals("TITLE", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    override fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String,
        mimeType: String,
    ): TagEditResult = verifyDestinationUri(
        context = context,
        contentResolver = contentResolver,
        uri = uri,
        expectedTitle = expectedTitle.takeIf { it.isNotBlank() },
        mimeType = mimeType,
        coverEdit = AudioCoverEdit.Keep,
    )

    override fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit,
    ): TagEditResult = verifyDestinationUri(
        context = context,
        contentResolver = contentResolver,
        uri = uri,
        expectedTitle = expectedTitle,
        mimeType = mimeType,
        coverEdit = coverEdit,
        lyricsEdit = AudioLyricsEdit.Keep,
    )

    override fun verifyDestinationUri(
        context: Context,
        contentResolver: ContentResolver,
        uri: Uri,
        expectedTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit,
        lyricsEdit: AudioLyricsEdit,
    ): TagEditResult {
        return try {
            val cleanExpected = expectedTitle?.trim()?.takeIf { it.isNotEmpty() }
            val pfd = contentResolver.openFileDescriptor(uri, "r")
                ?: return TagEditResult.Failure(reason = "Destination URI could not be opened for verification")
            var verifiedHasPicture: Boolean? = null
            pfd.use { descriptor ->
                val fd = descriptor.fileDescriptor
                val statSize = runCatching { descriptor.statSize }.getOrDefault(-1L)
                if (statSize == 0L) {
                    return TagEditResult.Failure(reason = "Destination URI has 0 bytes after write/rename")
                }

                // Read back metadata & pictures from destination URI FD only when title or cover changed.
                val metadata = if (cleanExpected != null || coverEdit !is AudioCoverEdit.Keep) {
                    runCatching {
                        descriptor.dup().use { dupPfd ->
                            TagLib.getMetadata(
                                dupPfd.detachFd(),
                                readPictures = coverEdit !is AudioCoverEdit.Keep,
                            )
                        }
                    }.getOrNull()
                } else {
                    null
                }

                if (cleanExpected != null) {
                    val readBackTitle = metadata
                        ?.propertyMap
                        ?.entries
                        ?.firstOrNull { it.key.equals("TITLE", ignoreCase = true) }
                        ?.value
                        ?.firstOrNull()
                        ?.trim()
                    if (readBackTitle != null && readBackTitle != cleanExpected) {
                        return TagEditResult.Failure(
                            reason = "Destination tag mismatch after write: expected='$cleanExpected' actual='$readBackTitle'",
                        )
                    }
                }

                when (coverEdit) {
                    AudioCoverEdit.Keep -> Unit
                    is AudioCoverEdit.Replace -> {
                        val pics = metadata?.pictures.orEmpty()
                        if (pics.isEmpty() || pics.none { it.data.isNotEmpty() }) {
                            return TagEditResult.Failure(
                                reason = "Destination embedded cover missing after write",
                            )
                        }
                        verifiedHasPicture = true
                    }
                    AudioCoverEdit.Remove -> {
                        val pics = metadata?.pictures.orEmpty()
                        if (pics.any { it.data.isNotEmpty() }) {
                            return TagEditResult.Failure(
                                reason = "Destination embedded cover was not removed after write",
                            )
                        }
                        verifiedHasPicture = false
                    }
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
                if (coverEdit is AudioCoverEdit.Replace) {
                    val embedded = runCatching { retriever.embeddedPicture }.getOrNull()
                    if (embedded == null || embedded.isEmpty()) {
                        // Do not accept a cover write that Android's own retriever cannot read back.
                        return TagEditResult.Failure(
                            reason = "MediaMetadataRetriever could not read embedded cover from destination URI",
                        )
                    }
                }
            } finally {
                runCatching { retriever.release() }
            }

            if (lyricsEdit !is AudioLyricsEdit.Keep) {
                val readBackLyrics = runCatching {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        EmbeddedLyricsReader.readEmbeddedLyrics(stream)
                    }
                }.getOrNull()?.trim()
                when (lyricsEdit) {
                    is AudioLyricsEdit.Replace -> {
                        val expectedLyrics = lyricsEdit.lyricsText.removePrefix("\uFEFF").trim()
                        if (readBackLyrics != expectedLyrics) {
                            return TagEditResult.Failure(
                                reason = "Destination embedded lyrics mismatch after write",
                            )
                        }
                    }
                    AudioLyricsEdit.Remove -> {
                        if (!readBackLyrics.isNullOrBlank()) {
                            return TagEditResult.Failure(
                                reason = "Destination embedded lyrics still present after removal",
                            )
                        }
                    }
                    AudioLyricsEdit.Keep -> Unit
                }
            }

            TagEditResult.Success(
                verifiedTitle = cleanExpected.orEmpty(),
                verifiedHasPicture = verifiedHasPicture,
            )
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
    ): TagEditResult = writeTagsAndVerify(
        tempFile = tempFile,
        newTitle = newTitle,
        mimeType = mimeType,
        coverEdit = AudioCoverEdit.Keep,
    )

    override fun writeTagsAndVerify(
        tempFile: File,
        newTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit,
    ): TagEditResult = writeTagsAndVerify(
        tempFile = tempFile,
        newTitle = newTitle,
        mimeType = mimeType,
        coverEdit = coverEdit,
        lyricsEdit = AudioLyricsEdit.Keep,
    )

    override fun writeTagsAndVerify(
        tempFile: File,
        newTitle: String?,
        mimeType: String,
        coverEdit: AudioCoverEdit,
        lyricsEdit: AudioLyricsEdit,
    ): TagEditResult {
        val cleanTitle = newTitle?.trim()?.takeIf { it.isNotEmpty() }
        if (newTitle != null && cleanTitle == null) {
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
        if (coverEdit is AudioCoverEdit.Replace && coverEdit.imageBytes.isEmpty()) {
            return TagEditResult.Failure(reason = "Cover image bytes are empty")
        }

        // Capture original duration BEFORE mutating so we catch any truncated/corrupted container rewrite.
        val originalDurationMs = readDurationMs(tempFile)

        return try {
            val needTagLibMutation = cleanTitle != null || coverEdit !is AudioCoverEdit.Keep
            var verifiedHasPicture: Boolean? = null

            if (needTagLibMutation) {
                val existingMetadata = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    TagLib.getMetadata(pfd.dup().detachFd(), readPictures = true)
                }
                val existingMap = existingMetadata?.propertyMap
                val existingPictures = existingMetadata?.pictures.orEmpty()
                    .filter { it.data.isNotEmpty() }
                    .toTypedArray()

                val coverChanged = coverEdit !is AudioCoverEdit.Keep
                val nowMs = System.currentTimeMillis()
                val propertyUpdate = Custom1JsonTagUpdater.buildUpdatedPropertyMap(
                    existingMap = existingMap,
                    newTitle = cleanTitle,
                    coverChanged = coverChanged,
                    nowMs = nowMs,
                )

                // 1. Save updated TITLE and/or existing apple.iTunes:CUSTOM1 JSON while preserving all other tags.
                if (propertyUpdate != null) {
                    val savedProps = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_WRITE).use { rwPfd ->
                        TagLib.savePropertyMap(rwPfd.dup().detachFd(), propertyUpdate.propertyMap)
                    }
                    if (!savedProps) {
                        return TagEditResult.Failure(reason = "TagLib.savePropertyMap returned false")
                    }
                    if (propertyUpdate.updatedCustom1Key != null) {
                        AppErrorLog.info(
                            tag = "TagLibAudioFileTagEditor",
                            message = "Updated existing '${propertyUpdate.updatedCustom1Key}' JSON: metaLastModified=$nowMs coverChanged=$coverChanged",
                        )
                    }
                }

                // 2. Apply cover picture change (or restore existing pictures if savePropertyMap dropped them).
                val targetPictures: Array<Picture>? = when (coverEdit) {
                    AudioCoverEdit.Keep -> {
                        if (existingPictures.isNotEmpty() && propertyUpdate != null) {
                            val afterPropsPics = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { roPfd ->
                                TagLib.getPictures(roPfd.dup().detachFd()).orEmpty().filter { it.data.isNotEmpty() }
                            }
                            if (afterPropsPics.isEmpty()) existingPictures else null
                        } else {
                            null
                        }
                    }
                    is AudioCoverEdit.Replace -> arrayOf(
                        Picture(
                            data = coverEdit.imageBytes,
                            description = coverEdit.description,
                            pictureType = "Front Cover",
                            mimeType = coverEdit.mimeType,
                        ),
                    )
                    AudioCoverEdit.Remove -> emptyArray()
                }

                if (targetPictures != null) {
                    val savedPics = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_WRITE).use { rwPfd ->
                        TagLib.savePictures(rwPfd.dup().detachFd(), targetPictures)
                    }
                    if (!savedPics) {
                        return TagEditResult.Failure(
                            reason = when (coverEdit) {
                                is AudioCoverEdit.Replace -> "TagLib.savePictures returned false while embedding cover"
                                AudioCoverEdit.Remove -> "TagLib.savePictures returned false while removing cover"
                                AudioCoverEdit.Keep -> "TagLib.savePictures failed restoring existing embedded cover"
                            },
                            isUnsupportedFormat = coverEdit !is AudioCoverEdit.Keep,
                        )
                    }
                }

                if (!tempFile.exists() || tempFile.length() <= 0L) {
                    return TagEditResult.Failure(reason = "Modified temp file became empty")
                }

                // Verify 1: Freshly reopen and read back both TITLE tag and pictures.
                val readBackMetadata = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { roPfd ->
                    TagLib.getMetadata(roPfd.dup().detachFd(), readPictures = true)
                }
                if (cleanTitle != null) {
                    val readBackTitle = readBackMetadata
                        ?.propertyMap
                        ?.entries
                        ?.firstOrNull { it.key.equals("TITLE", ignoreCase = true) }
                        ?.value
                        ?.firstOrNull()
                        ?.trim()
                    if (readBackTitle != cleanTitle) {
                        return TagEditResult.Failure(
                            reason = "Tag verification mismatch: expected='$cleanTitle' actual='$readBackTitle'",
                        )
                    }
                }

                if (propertyUpdate?.updatedCustom1Key != null) {
                    val updatedKey = propertyUpdate.updatedCustom1Key
                    val readBackKey = Custom1JsonTagUpdater.findKey(readBackMetadata?.propertyMap) ?: updatedKey
                    val readBackCustom1 = readBackMetadata
                        ?.propertyMap
                        ?.get(readBackKey)
                        ?.firstOrNull()
                        ?.trim()
                    if (readBackCustom1.isNullOrEmpty() || !readBackCustom1.contains(nowMs.toString())) {
                        AppErrorLog.warn(
                            tag = "TagLibAudioFileTagEditor",
                            message = "Read-back check for '$updatedKey' did not reflect metaLastModified=$nowMs (actual='${readBackCustom1.orEmpty()}')",
                        )
                    }
                }

                val readBackPics = readBackMetadata?.pictures.orEmpty().filter { it.data.isNotEmpty() }
                verifiedHasPicture = when (coverEdit) {
                    AudioCoverEdit.Keep -> {
                        if (existingPictures.isNotEmpty() && readBackPics.isEmpty()) {
                            return TagEditResult.Failure(
                                reason = "Existing embedded cover was lost during tag edit",
                            )
                        }
                        readBackPics.isNotEmpty()
                    }
                    is AudioCoverEdit.Replace -> {
                        if (readBackPics.isEmpty()) {
                            return TagEditResult.Failure(
                                reason = "Embedded cover verification failed: no picture found after save",
                            )
                        }
                        true
                    }
                    AudioCoverEdit.Remove -> {
                        if (readBackPics.isNotEmpty()) {
                            return TagEditResult.Failure(
                                reason = "Embedded cover removal verification failed: picture still present",
                            )
                        }
                        false
                    }
                }
            }

            // 3. Apply embedded lyrics write/update directly using pure-Kotlin container editor.
            if (lyricsEdit !is AudioLyricsEdit.Keep) {
                when (val lyricsResult = EmbeddedLyricsWriter.writeAndVerify(tempFile, lyricsEdit)) {
                    is EmbeddedLyricsWriter.WriteResult.Updated -> Unit
                    is EmbeddedLyricsWriter.WriteResult.UnsupportedFormat -> {
                        return TagEditResult.Failure(
                            reason = lyricsResult.reason,
                            isUnsupportedFormat = true,
                        )
                    }
                    is EmbeddedLyricsWriter.WriteResult.Failed -> {
                        return TagEditResult.Failure(
                            reason = lyricsResult.reason,
                            cause = lyricsResult.cause,
                        )
                    }
                }
            }

            // Verify 2: Container, audio track, duration consistency, and Android retriever picture check.
            val containerCheckError = verifyPlayableAudioContainer(
                file = tempFile,
                originalDurationMs = originalDurationMs,
                coverEdit = coverEdit,
            )
            if (containerCheckError != null) {
                return TagEditResult.Failure(reason = containerCheckError)
            }

            TagEditResult.Success(
                verifiedTitle = cleanTitle.orEmpty(),
                verifiedHasPicture = verifiedHasPicture,
            )
        } catch (t: Throwable) {
            TagEditResult.Failure(
                reason = t.localizedMessage ?: t.javaClass.simpleName,
                cause = t,
            )
        }
    }

    private fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun verifyPlayableAudioContainer(
        file: File,
        originalDurationMs: Long,
        coverEdit: AudioCoverEdit,
    ): String? {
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
                return "MediaMetadataRetriever reported invalid duration ($durationMs)"
            }
            if (originalDurationMs > 0L) {
                val allowedDeltaMs = maxOf(2_000L, (originalDurationMs * 0.05).toLong())
                if (abs(durationMs - originalDurationMs) > allowedDeltaMs) {
                    return "Audio duration shifted unexpectedly after edit (before=${originalDurationMs}ms after=${durationMs}ms)"
                }
            }
            when (coverEdit) {
                is AudioCoverEdit.Replace -> {
                    val embedded = runCatching { retriever.embeddedPicture }.getOrNull()
                    if (embedded == null || embedded.isEmpty()) {
                        return "MediaMetadataRetriever could not decode embedded cover on temp copy"
                    }
                }
                AudioCoverEdit.Remove -> {
                    val embedded = runCatching { retriever.embeddedPicture }.getOrNull()
                    if (embedded != null && embedded.isNotEmpty()) {
                        return "MediaMetadataRetriever still sees embedded cover after removal on temp copy"
                    }
                }
                AudioCoverEdit.Keep -> Unit
            }
            null
        } catch (t: Throwable) {
            "MediaMetadataRetriever verification failed: ${t.localizedMessage ?: t.javaClass.simpleName}"
        } finally {
            runCatching { retriever.release() }
        }
    }
}
