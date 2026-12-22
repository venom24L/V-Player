package com.vplayer.feature.player

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.vplayer.core.data.model.MediaTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset

/**
 * Single parsed lyric line.
 * When [isSynced] is true, [timeMs] holds the exact offset-adjusted display timestamp for auto-scroll & tap-to-seek.
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val isSynced: Boolean = true,
)

/**
 * Parsed lyric lines together with the original raw UTF-8 text so the user can edit saved lyrics
 * without losing timestamps, metadata tags, or formatting.
 */
data class LoadedLyrics(
    val rawText: String,
    val lines: List<LyricLine>,
)

/**
 * Lightweight, UTF-8-aware local lyrics resolver and LRC parser.
 *
 * Lookup order (executed strictly on [Dispatchers.IO]):
 * 1. User-selected manual `.lrc` / `.txt` file URI persisted for this track (legacy fallback).
 * 2. Matching `<audioBaseName>.lrc` inside persisted Storage Access Framework (SAF) folders.
 * 3. Legacy direct `File` lookup beside the track folder (for API <= 29 / accessible paths).
 * 4. Embedded lyrics tags inside the audio file (MP3 ID3v2 `USLT` / FLAC Vorbis `LYRICS`).
 */
object LrcParser {

    private const val MAX_LRC_BYTES = 512 * 1024
    private const val MAX_TAG_HEADER_BYTES = 512 * 1024

    private val TIMESTAMP_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET_REGEX = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val METADATA_TAG_REGEX = Regex("""^\[[a-zA-Z]+:.*]$""")

    /**
     * Parses raw UTF-8 LRC or plain text content into a list of [LyricLine].
     * - Strips optional UTF-8 BOM.
     * - Supports `[offset:±ms]` (positive values advance lyrics earlier, negative values delay them).
     * - Supports multiple timestamps on a single line (e.g. `[00:12.00][01:05.50]Chorus`).
     * - Falls back cleanly to plain unsynced lines if no timestamps exist anywhere in the text.
     */
    fun parse(rawText: String): List<LyricLine> {
        val cleaned = rawText.removePrefix("\uFEFF")
        if (cleaned.isBlank()) return emptyList()

        // Extract global [offset:±ms] tag if present.
        val offsetMs = OFFSET_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L

        val syncedLines = mutableListOf<LyricLine>()
        val plainLines = mutableListOf<LyricLine>()

        cleaned.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEach

            val timestampMatches = TIMESTAMP_REGEX.findAll(trimmed).toList()
            if (timestampMatches.isEmpty()) {
                if (!METADATA_TAG_REGEX.matches(trimmed)) {
                    plainLines.add(LyricLine(timeMs = 0L, text = trimmed, isSynced = false))
                }
                return@forEach
            }

            val lyricText = trimmed.replace(TIMESTAMP_REGEX, "").trim()
            if (lyricText.isEmpty()) return@forEach

            timestampMatches.forEach { match ->
                val minutes = match.groupValues[1].toLongOrNull() ?: 0L
                val seconds = match.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = match.groupValues.getOrNull(3).orEmpty()
                val fractionMs = when (fracRaw.length) {
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    3 -> fracRaw.toLongOrNull() ?: 0L
                    else -> 0L
                }
                val rawTimeMs = (minutes * 60_000L) + (seconds * 1_000L) + fractionMs
                val adjustedTimeMs = (rawTimeMs - offsetMs).coerceAtLeast(0L)
                syncedLines.add(LyricLine(timeMs = adjustedTimeMs, text = lyricText, isSynced = true))
            }
        }

        return if (syncedLines.isNotEmpty()) {
            syncedLines.sortedBy { it.timeMs }
        } else {
            plainLines
        }
    }

    /**
     * Resolves local lyrics for [track] using manual URI, persisted SAF folder URIs,
     * legacy path check, and embedded ID3v2/FLAC tags. Never fabricates mock lyrics.
     */
    suspend fun loadLyricsForTrack(
        context: Context,
        track: MediaTrack,
        manualLrcUri: String?,
        safFolderUris: Set<String>,
    ): List<LyricLine> = loadLyricsTextForTrack(context, track, manualLrcUri, safFolderUris)?.lines.orEmpty()

    /**
     * Resolves local lyrics along with the raw UTF-8 text so it can be edited and saved inside the app.
     */
    suspend fun loadLyricsTextForTrack(
        context: Context,
        track: MediaTrack,
        manualLrcUri: String?,
        safFolderUris: Set<String>,
    ): LoadedLyrics? = withContext(Dispatchers.IO) {
        // 1. User-selected legacy manual .lrc/.txt file URI
        if (!manualLrcUri.isNullOrBlank()) {
            val manualText = readUtf8TextBounded(context, Uri.parse(manualLrcUri))?.removePrefix("\uFEFF")
            val parsedManual = manualText?.let(::parse).orEmpty()
            if (manualText != null && parsedManual.isNotEmpty()) {
                return@withContext LoadedLyrics(rawText = manualText, lines = parsedManual)
            }
        }

        val candidateBaseNames = resolveAudioBaseNames(context, track)

        // 2. Persisted Storage Access Framework folders (required on Android 11+ for .lrc files)
        for (folderUriStr in safFolderUris) {
            val treeUri = runCatching { Uri.parse(folderUriStr) }.getOrNull() ?: continue
            val matchedLrcUri = findMatchingLrcUriInTree(context, treeUri, candidateBaseNames) ?: continue
            val rawText = readUtf8TextBounded(context, matchedLrcUri)?.removePrefix("\uFEFF")
            val parsed = rawText?.let(::parse).orEmpty()
            if (rawText != null && parsed.isNotEmpty()) {
                return@withContext LoadedLyrics(rawText = rawText, lines = parsed)
            }
        }

        // 3. Direct File fallback (Android <= 10 or app-accessible storage)
        val directLyrics = loadTextFromDirectFolder(track, candidateBaseNames)
        if (directLyrics != null) return@withContext directLyrics

        // 4. Embedded lyrics tag inside audio file (ID3v2 USLT / FLAC Vorbis LYRICS)
        val audioUri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
        if (audioUri != null && track.contentUri.isNotBlank()) {
            val embeddedText = runCatching {
                context.contentResolver.openInputStream(audioUri)?.use(::extractEmbeddedLyrics)
            }.getOrNull()?.removePrefix("\uFEFF")
            if (!embeddedText.isNullOrBlank()) {
                val parsedEmbedded = parse(embeddedText)
                if (parsedEmbedded.isNotEmpty()) {
                    return@withContext LoadedLyrics(rawText = embeddedText, lines = parsedEmbedded)
                }
            }
        }

        null
    }

    /**
     * Reads and parses a user-selected `.lrc` or `.txt` document URI on [Dispatchers.IO].
     */
    suspend fun readAndParseUri(context: Context, uri: Uri): List<LyricLine> =
        readAndParseTextUri(context, uri)?.lines.orEmpty()

    /**
     * Reads and validates a user-selected `.lrc` or `.txt` file as UTF-8, returning both the raw text
     * and parsed lines (or null if unsupported, binary, unreadable, or blank).
     */
    suspend fun readAndParseTextUri(context: Context, uri: Uri): LoadedLyrics? =
        withContext(Dispatchers.IO) {
            val displayName = queryDisplayName(context, uri)
            val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            if (!isSupportedLyricsFile(displayName = displayName, mimeType = mimeType)) {
                return@withContext null
            }
            val text = readUtf8TextBounded(context, uri)?.removePrefix("\uFEFF") ?: return@withContext null
            if (text.isBlank() || '\u0000' in text) return@withContext null
            val parsed = parse(text)
            if (parsed.isEmpty()) return@withContext null
            LoadedLyrics(rawText = text, lines = parsed)
        }

    internal fun isSupportedLyricsFile(displayName: String?, mimeType: String?): Boolean {
        val trimmedName = displayName?.trim().orEmpty()
        if (trimmedName.contains('.')) {
            val ext = trimmedName.substringAfterLast('.').lowercase()
            if (ext.isNotEmpty()) {
                return ext == "lrc" || ext == "txt"
            }
        }
        val normalizedMime = mimeType?.lowercase().orEmpty()
        return normalizedMime.isEmpty() ||
            normalizedMime.startsWith("text/") ||
            normalizedMime == "application/octet-stream"
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun resolveAudioBaseNames(context: Context, track: MediaTrack): Set<String> {
        val names = linkedSetOf<String>()
        val uri = runCatching { Uri.parse(track.contentUri) }.getOrNull()
        if (uri != null && track.contentUri.isNotBlank()) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val displayName = cursor.getString(0).orEmpty()
                        val base = displayName.substringBeforeLast('.').trim()
                        if (base.isNotEmpty()) names.add(base)
                    }
                }
            }
        }
        val titleBase = track.title.substringBeforeLast('.').trim()
        if (titleBase.isNotEmpty()) names.add(titleBase)
        return names
    }

    private fun findMatchingLrcUriInTree(
        context: Context,
        treeUri: Uri,
        baseNames: Set<String>,
    ): Uri? {
        if (baseNames.isEmpty()) return null
        val lowerTargets = baseNames.map { "${it.lowercase()}.lrc" }.toSet()
        return runCatching {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                if (idCol < 0 || nameCol < 0) return@use null
                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(nameCol)?.trim().orEmpty()
                    if (displayName.lowercase() in lowerTargets) {
                        val docId = cursor.getString(idCol) ?: continue
                        return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun loadTextFromDirectFolder(
        track: MediaTrack,
        baseNames: Set<String>,
    ): LoadedLyrics? {
        if (track.folderPath.isBlank() || baseNames.isEmpty()) return null
        val candidateDirs = buildList {
            val directDir = File(track.folderPath)
            if (directDir.isDirectory) add(directDir)
            @Suppress("DEPRECATION")
            val extRoot = Environment.getExternalStorageDirectory()
            val relDir = File(extRoot, track.folderPath.trimStart('/'))
            if (relDir.isDirectory && relDir != directDir) add(relDir)
        }
        for (dir in candidateDirs) {
            for (baseName in baseNames) {
                val lrcFile = File(dir, "$baseName.lrc")
                if (lrcFile.isFile && lrcFile.canRead() && lrcFile.length() in 1..MAX_LRC_BYTES.toLong()) {
                    val raw = runCatching { lrcFile.readText(Charsets.UTF_8) }.getOrNull()
                        ?.removePrefix("\uFEFF")
                        .orEmpty()
                    val parsed = parse(raw)
                    if (parsed.isNotEmpty()) return LoadedLyrics(rawText = raw, lines = parsed)
                }
            }
        }
        return null
    }

    private fun readUtf8TextBounded(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(8 * 1024)
            val output = java.io.ByteArrayOutputStream()
            var total = 0
            while (total < MAX_LRC_BYTES) {
                val remaining = MAX_LRC_BYTES - total
                val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (read <= 0) break
                output.write(buffer, 0, read)
                total += read
            }
            output.toByteArray().toString(Charsets.UTF_8)
        }
    }.getOrNull()

    /**
     * Lightweight bounded embedded lyrics extractor supporting:
     * - MP3 ID3v2.3 / ID3v2.4 `USLT` frames (UTF-8, UTF-16, ISO-8859-1)
     * - FLAC Vorbis comment blocks (`LYRICS=` / `UNSYNCEDLYRICS=`)
     */
    internal fun extractEmbeddedLyrics(input: InputStream): String? {
        val header = ByteArray(MAX_TAG_HEADER_BYTES)
        var totalRead = 0
        while (totalRead < header.size) {
            val read = input.read(header, totalRead, header.size - totalRead)
            if (read <= 0) break
            totalRead += read
        }
        if (totalRead < 10) return null

        // Check ID3v2 header ("ID3")
        if (header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        ) {
            return parseId3v2Uslt(header, totalRead)
        }

        // Check FLAC header ("fLaC")
        if (header[0] == 'f'.code.toByte() &&
            header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() &&
            header[3] == 'C'.code.toByte()
        ) {
            return parseFlacVorbisLyrics(header, totalRead)
        }

        return null
    }

    private fun parseId3v2Uslt(bytes: ByteArray, length: Int): String? {
        val majorVersion = bytes[3].toInt() and 0xFF
        if (majorVersion !in 3..4) return null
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
                if (contentEnd - contentStart < 4) return null
                val encoding = bytes[contentStart].toInt() and 0xFF
                // Skip 1 byte encoding + 3 bytes ISO-639 language code
                val descStart = contentStart + 4
                val lyricsText = decodeId3TextAfterDescriptor(bytes, descStart, contentEnd, encoding)
                if (!lyricsText.isNullOrBlank()) return lyricsText
            }
            pos += 10 + frameSize
        }
        return null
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

    private fun parseFlacVorbisLyrics(bytes: ByteArray, length: Int): String? {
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

            // Block type 4 = VORBIS_COMMENT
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
                        val upper = comment.uppercase()
                        if (upper.startsWith("LYRICS=")) {
                            return comment.substring(7).trim()
                        } else if (upper.startsWith("UNSYNCEDLYRICS=")) {
                            return comment.substring(15).trim()
                        }
                    }
                }
            }
            pos += blockSize
            if (isLast) break
        }
        return null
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
