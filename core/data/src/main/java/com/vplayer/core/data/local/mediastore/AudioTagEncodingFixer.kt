package com.vplayer.core.data.local.mediastore

import android.content.ContentResolver
import android.net.Uri
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Raw text tags extracted directly from ID3v2 / ID3v1 headers with Windows-1256 & UTF-8 support.
 */
data class RawId3TextTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
)

/**
 * Fixes unreadable (`???`, `\uFFFD`) and mojibake Arabic/Windows-1256 audio tags commonly
 * produced by Android MediaStore on legacy MP3 files.
 *
 * Designed for low overhead on Galaxy A06 (4GB RAM):
 * - Clean tags never open the file stream at all.
 * - Suspect/unreadable tags read only ID3v2 text frames (skipping embedded `APIC` images,
 *   capped at [MAX_ID3V2_READ_BYTES]) and trailing 128-byte ID3v1 tags.
 * - Falls back cleanly to the filename when a tag remains unreadable.
 */
object AudioTagEncodingFixer {

    private val WINDOWS_1252: Charset = runCatching { Charset.forName("windows-1252") }
        .getOrDefault(Charsets.ISO_8859_1)

    private val WINDOWS_1256: Charset = runCatching { Charset.forName("windows-1256") }
        .getOrDefault(Charsets.ISO_8859_1)

    private val CP1252_EXTRA_CHARS: Set<Char> = hashSetOf(
        '\u20AC', '\u201A', '\u0192', '\u201E', '\u2026', '\u2020', '\u2021',
        '\u02C6', '\u2030', '\u0160', '\u2039', '\u0152', '\u017D', '\u2018',
        '\u2019', '\u201C', '\u201D', '\u2022', '\u2013', '\u2014', '\u02DC',
        '\u2122', '\u0161', '\u203A', '\u0153', '\u017E', '\u0178',
    )

    private const val MAX_ID3V2_READ_BYTES = 4 * 1024 * 1024 // 4 MB cap (APIC frames are skipped without allocating)
    private const val ID3V1_SIZE_BYTES = 128

    /**
     * Returns `true` when [raw] is blank, contains Unicode replacement characters (`\uFFFD`),
     * or consists largely of `?` placeholders (e.g. `"???"`, `"?? ??"`).
     */
    fun isUnreadableTag(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains('\uFFFD')) return true

        var questionMarks = 0
        var nonSpaceChars = 0
        var consecutiveQuestions = 0
        var maxConsecutiveQuestions = 0
        for (ch in trimmed) {
            if (!ch.isWhitespace()) nonSpaceChars++
            if (ch == '?') {
                questionMarks++
                consecutiveQuestions++
                if (consecutiveQuestions > maxConsecutiveQuestions) {
                    maxConsecutiveQuestions = consecutiveQuestions
                }
            } else {
                consecutiveQuestions = 0
            }
        }
        if (nonSpaceChars == 0) return true
        if (questionMarks == nonSpaceChars) return true
        if (maxConsecutiveQuestions >= 3) return true
        if (questionMarks >= 2 && questionMarks.toFloat() / nonSpaceChars.toFloat() >= 0.4f) return true
        return false
    }

    /**
     * Returns `true` when [raw] looks like ISO-8859-1 / Windows-1252 mojibake that
     * may represent mis-decoded UTF-8 (any script) or legacy Arabic Windows-1256.
     * Avoids flagging valid accented Latin names like `"Café"` or `"Beyoncé"`.
     */
    fun looksLikeMojibake(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        var highCount = 0
        var nonSpaceCount = 0
        var consecutiveHigh = 0
        var maxConsecutiveHigh = 0
        var hasCp1252Extra = false

        for (ch in raw) {
            if (ch.code == 0x200F || ch.code == 0x200E || ch == '\uFFFD') continue
            if (!ch.isWhitespace()) nonSpaceCount++

            val isHigh = ch.code in 0x0080..0x00FF || ch in CP1252_EXTRA_CHARS
            if (ch in CP1252_EXTRA_CHARS) hasCp1252Extra = true

            // Any char outside Latin-1 / CP1252 extra range (e.g., already-decoded Arabic, Cyrillic, CJK)
            // means this string is not pure single-byte mojibake.
            if (ch.code > 0x00FF && ch !in CP1252_EXTRA_CHARS) {
                return false
            }

            if (isHigh) {
                highCount++
                consecutiveHigh++
                if (consecutiveHigh > maxConsecutiveHigh) {
                    maxConsecutiveHigh = consecutiveHigh
                }
            } else {
                consecutiveHigh = 0
            }
        }
        if (highCount == 0 || nonSpaceCount == 0) return false

        // Definite UTF-8 mojibake (e.g., "Ø§Ù„Ø£ØºÙ†ÙŠØ©", "CafÃ©", "ÐŸÑ€Ð¸Ð²ÐµÑ‚", "Remix Ø¨Ø³").
        if (tryRecoverUtf8FromSingleByte(raw) != null) return true

        // Possible legacy Windows-1256 Arabic mojibake (avoid flagging single accented Latin letters).
        if (highCount == 1 && !hasCp1252Extra) return false
        if (maxConsecutiveHigh >= 2) return true
        return highCount >= 2 && highCount.toFloat() / nonSpaceCount.toFloat() >= 0.35f
    }

    /**
     * Returns `true` if MediaStore returned a tag worth double-checking against raw ID3 bytes.
     */
    fun needsRawTagLookup(raw: String?): Boolean =
        isUnreadableTag(raw) || looksLikeMojibake(raw)

    /**
     * Attempts to recover UTF-8 (any script) or Windows-1256 Arabic text from ISO-8859-1 /
     * Windows-1252 mojibake. Leaves clean ASCII, valid Arabic, and normal accented Latin untouched.
     */
    fun repairMojibake(raw: String): String {
        val cleaned = stripControlChars(raw).trim()
        if (cleaned.isEmpty() || !looksLikeMojibake(cleaned)) return cleaned

        // 1. Try strict UTF-8 decoding over Windows-1252 (then ISO-8859-1) bytes first.
        tryRecoverUtf8FromSingleByte(cleaned)?.let { return it }

        val rawBytes = encodeWithCharset(cleaned, WINDOWS_1252)
            ?: encodeWithCharset(cleaned, Charsets.ISO_8859_1)
            ?: return cleaned

        // 2. Try Windows-1256 (recovers legacy Arabic ID3 tags saved as CP1256 bytes marked ISO-8859-1).
        val win1256Candidate = decodeStrict(rawBytes, WINDOWS_1256)?.let(::stripControlChars)?.trim()
        if (!win1256Candidate.isNullOrEmpty() &&
            !isUnreadableTag(win1256Candidate) &&
            (hasStrongArabic(win1256Candidate) || hasArabicMojibakeToken(cleaned, win1256Candidate))
        ) {
            return win1256Candidate
        }

        return cleaned
    }

    /**
     * Decodes a raw ID3 text frame byte payload according to the frame's encoding indicator.
     */
    fun decodeId3Bytes(bytes: ByteArray, encodingByte: Int): String? {
        if (bytes.isEmpty()) return null
        val decoded = when (encodingByte) {
            0x01 -> decodeUtf16WithBomFallback(bytes)
            0x02 -> decodeSafe(bytes, Charsets.UTF_16BE)
            0x03 -> decodeStrict(bytes, Charsets.UTF_8) ?: decodeSafe(bytes, WINDOWS_1256)
            else -> {
                // 0x00 (ISO-8859-1): many Arabic/non-Latin MP3s store UTF-8 or Windows-1256 bytes with flag 0x00.
                val hasHighByte = bytes.any { (it.toInt() and 0xFF) >= 0x80 }
                if (!hasHighByte) {
                    decodeSafe(bytes, Charsets.ISO_8859_1)
                } else {
                    val utf8 = decodeStrict(bytes, Charsets.UTF_8)
                    when {
                        utf8 != null && hasMeaningfulText(utf8) -> utf8
                        else -> decodeStrict(bytes, WINDOWS_1256)
                            ?: decodeSafe(bytes, Charsets.ISO_8859_1)
                    }
                }
            }
        } ?: return null

        val cleaned = stripControlChars(decoded.trim('\u0000', '\uFEFF', ' ', '\t', '\r', '\n'))
        return cleaned.takeIf { it.isNotBlank() }
    }

    /**
     * Picks the best readable value across MediaStore, raw ID3 tags, and [fallback] (usually filename).
     */
    fun resolveCleanTag(
        mediaStoreValue: String?,
        rawId3Value: String?,
        fallback: String,
        maxLength: Int,
        unknownSentinel: String? = null,
    ): String {
        val msNormalized = mediaStoreValue?.takeUnless { unknownSentinel != null && it == unknownSentinel }
        val repairedMs = msNormalized?.let { repairMojibake(it) }?.take(maxLength)?.trim()
        if (!repairedMs.isNullOrEmpty() && !isUnreadableTag(repairedMs) && !looksLikeMojibake(repairedMs)) {
            return repairedMs
        }

        val repairedId3 = rawId3Value?.let { repairMojibake(it) }?.take(maxLength)?.trim()
        if (!repairedId3.isNullOrEmpty() && !isUnreadableTag(repairedId3) && !looksLikeMojibake(repairedId3)) {
            return repairedId3
        }

        val cleanFallback = stripControlChars(fallback).take(maxLength).trim()
        if (cleanFallback.isNotEmpty() && !isUnreadableTag(cleanFallback)) {
            return cleanFallback
        }

        if (!repairedId3.isNullOrEmpty() && !isUnreadableTag(repairedId3)) {
            return repairedId3
        }
        if (!repairedMs.isNullOrEmpty() && !isUnreadableTag(repairedMs)) {
            return repairedMs
        }

        return cleanFallback
    }

    /**
     * Reads raw ID3v2 and (if needed) ID3v1 tags from a content URI off the main thread.
     */
    fun readId3Tags(contentResolver: ContentResolver, uri: Uri): RawId3TextTags? {
        var id3v2: RawId3TextTags? = null
        runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                id3v2 = parseId3v2(input)
            }
        }

        val hasAllV2 = id3v2 != null &&
            !isUnreadableTag(id3v2?.title) &&
            !isUnreadableTag(id3v2?.artist) &&
            !isUnreadableTag(id3v2?.album)
        if (hasAllV2) return id3v2

        var id3v1: RawId3TextTags? = null
        runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val size = pfd.statSize
                if (size >= ID3V1_SIZE_BYTES) {
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        fis.channel.position(size - ID3V1_SIZE_BYTES)
                        val tail = ByteArray(ID3V1_SIZE_BYTES)
                        var offset = 0
                        while (offset < ID3V1_SIZE_BYTES) {
                            val read = fis.read(tail, offset, ID3V1_SIZE_BYTES - offset)
                            if (read <= 0) break
                            offset += read
                        }
                        if (offset == ID3V1_SIZE_BYTES) {
                            id3v1 = parseId3v1(tail)
                        }
                    }
                }
            }
        }

        if (id3v2 == null && id3v1 == null) return null
        return RawId3TextTags(
            title = id3v2?.title?.takeUnless(::isUnreadableTag) ?: id3v1?.title,
            artist = id3v2?.artist?.takeUnless(::isUnreadableTag) ?: id3v1?.artist,
            album = id3v2?.album?.takeUnless(::isUnreadableTag) ?: id3v1?.album,
        )
    }

    /**
     * Parses ID3v2.2 / v2.3 / v2.4 text frames from the start of [input], capped to [MAX_ID3V2_READ_BYTES].
     */
    fun parseId3v2(input: InputStream): RawId3TextTags? {
        val header = readExact(input, 10) ?: return null
        if (header[0] != 'I'.code.toByte() ||
            header[1] != 'D'.code.toByte() ||
            header[2] != '3'.code.toByte()
        ) {
            return null
        }

        val majorVersion = header[3].toInt() and 0xFF
        if (majorVersion !in 2..4) return null

        val flags = header[5].toInt() and 0xFF
        val hasExtendedHeader = (flags and 0x40) != 0
        val tagSize = readSyncSafeInt(header, 6)
        if (tagSize <= 0) return null

        var remaining = tagSize.coerceAtMost(MAX_ID3V2_READ_BYTES)
        if (hasExtendedHeader && majorVersion >= 3) {
            val extHeader = readExact(input, 4) ?: return null
            remaining -= 4
            val extSize = if (majorVersion == 4) {
                (readSyncSafeInt(extHeader, 0) - 4).coerceAtLeast(0)
            } else {
                readBigEndianInt(extHeader, 0).coerceAtLeast(0)
            }
            if (!skipFully(input, extSize.toLong().coerceAtMost(remaining.toLong()))) return null
            remaining -= extSize
        }

        var title: String? = null
        var artist: String? = null
        var album: String? = null

        val frameHeaderSize = if (majorVersion == 2) 6 else 10
        while (remaining > frameHeaderSize) {
            val frameHeader = readExact(input, frameHeaderSize) ?: break
            remaining -= frameHeaderSize
            if (frameHeader[0] == 0.toByte()) break // Padding

            val frameId: String
            val frameSize: Int
            if (majorVersion == 2) {
                frameId = String(frameHeader, 0, 3, Charsets.ISO_8859_1)
                frameSize = ((frameHeader[3].toInt() and 0xFF) shl 16) or
                    ((frameHeader[4].toInt() and 0xFF) shl 8) or
                    (frameHeader[5].toInt() and 0xFF)
            } else {
                frameId = String(frameHeader, 0, 4, Charsets.ISO_8859_1)
                frameSize = if (majorVersion == 4) {
                    readSyncSafeInt(frameHeader, 4)
                } else {
                    readBigEndianInt(frameHeader, 4)
                }
            }

            if (frameSize <= 0 || frameSize > remaining) break
            val isTarget = when (frameId) {
                "TIT2", "TT2", "TPE1", "TP1", "TALB", "TAL" -> true
                else -> false
            }

            if (isTarget && frameSize <= 16_384) {
                val data = readExact(input, frameSize) ?: break
                remaining -= frameSize
                val encoding = data[0].toInt() and 0xFF
                val textBytes = if (data.size > 1) data.copyOfRange(1, data.size) else ByteArray(0)
                val decoded = decodeId3Bytes(textBytes, encoding)
                when (frameId) {
                    "TIT2", "TT2" -> if (title == null) title = decoded
                    "TPE1", "TP1" -> if (artist == null) artist = decoded
                    "TALB", "TAL" -> if (album == null) album = decoded
                }
                if (title != null && artist != null && album != null) break
            } else {
                if (!skipFully(input, frameSize.toLong())) break
                remaining -= frameSize
            }
        }

        return if (title != null || artist != null || album != null) {
            RawId3TextTags(title = title, artist = artist, album = album)
        } else {
            null
        }
    }

    /**
     * Parses a 128-byte ID3v1 footer block using Windows-1256 / UTF-8 fallback decoding.
     */
    fun parseId3v1(footer: ByteArray): RawId3TextTags? {
        if (footer.size < ID3V1_SIZE_BYTES) return null
        if (footer[0] != 'T'.code.toByte() ||
            footer[1] != 'A'.code.toByte() ||
            footer[2] != 'G'.code.toByte()
        ) {
            return null
        }

        fun field(start: Int, length: Int): String? {
            val end = (start + length).coerceAtMost(footer.size)
            val slice = footer.copyOfRange(start, end)
            val nullIdx = slice.indexOf(0.toByte())
            val trimmed = if (nullIdx >= 0) slice.copyOfRange(0, nullIdx) else slice
            return decodeId3Bytes(trimmed, encodingByte = 0x00)
        }

        val title = field(3, 30)
        val artist = field(33, 30)
        val album = field(63, 30)
        return if (title != null || artist != null || album != null) {
            RawId3TextTags(title = title, artist = artist, album = album)
        } else {
            null
        }
    }

    fun stripControlChars(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            val isControl = ch.code in 0x00..0x1F || ch.code == 0x7F
            if (!isControl) append(ch)
        }
    }

    private fun tryRecoverUtf8FromSingleByte(text: String): String? {
        tryDecodeUtf8(encodeWithCharset(text, WINDOWS_1252), text)?.let { return it }
        return tryDecodeUtf8(encodeWithCharset(text, Charsets.ISO_8859_1), text)
    }

    private fun tryDecodeUtf8(rawBytes: ByteArray?, originalText: String): String? {
        if (rawBytes == null) return null
        val utf8Candidate = decodeStrict(rawBytes, Charsets.UTF_8)
            ?.let(::stripControlChars)
            ?.trim()
            ?: return null
        if (utf8Candidate.isEmpty() || utf8Candidate.length >= originalText.length) return null
        if (isUnreadableTag(utf8Candidate) || !hasMeaningfulText(utf8Candidate)) return null
        if (!hasNonAsciiLetter(utf8Candidate)) return null
        return utf8Candidate
    }

    private fun encodeWithCharset(text: String, charset: Charset): ByteArray? = runCatching {
        val encoder = charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val buffer = encoder.encode(java.nio.CharBuffer.wrap(text))
        ByteArray(buffer.remaining()).also { buffer.get(it) }
    }.getOrNull()

    private fun decodeUtf16WithBomFallback(bytes: ByteArray): String? {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return decodeSafe(bytes, Charsets.UTF_16)
            if (b0 == 0xFE && b1 == 0xFF) return decodeSafe(bytes, Charsets.UTF_16)

            // Some Windows taggers emit UTF-16 without BOM: detect byte order via zero-byte parity first.
            var evenZeros = 0
            var oddZeros = 0
            for (i in bytes.indices) {
                if (bytes[i] == 0.toByte()) {
                    if (i % 2 == 0) evenZeros++ else oddZeros++
                }
            }
            if (oddZeros > evenZeros) return decodeSafe(bytes, Charsets.UTF_16LE)
            if (evenZeros > oddZeros) return decodeSafe(bytes, Charsets.UTF_16BE)

            // Non-ASCII scripts (e.g. Arabic 0x06xx, Cyrillic 0x04xx) have no zero bytes in UTF-16.
            val leCandidate = decodeSafe(bytes, Charsets.UTF_16LE)
            val beCandidate = decodeSafe(bytes, Charsets.UTF_16BE)
            if (leCandidate != null && beCandidate != null) {
                return if (utf16ScriptPlausibility(leCandidate) >= utf16ScriptPlausibility(beCandidate)) {
                    leCandidate
                } else {
                    beCandidate
                }
            }
        }
        return decodeSafe(bytes, Charsets.UTF_16)
    }

    private fun utf16ScriptPlausibility(text: String): Int {
        var score = 0
        for (ch in text) {
            val code = ch.code
            when {
                code == 0x0000 -> Unit
                ch == '\uFFFD' || ch.isSurrogate() || code in 0xE000..0xF8FF -> score -= 5
                code < 0x0020 && ch != '\t' && ch != '\n' && ch != '\r' -> score -= 4
                code in 0x0600..0x06FF || code in 0x0750..0x077F || code in 0x08A0..0x08FF -> score += 4
                code in 0x0020..0x024F || code in 0x0370..0x05FF -> score += 3
                code in 0x0900..0x1FFF -> score += 2
                ch.isLetterOrDigit() || ch.isWhitespace() -> score += 1
                else -> score -= 2
            }
        }
        return score
    }

    private fun hasNonAsciiLetter(text: String): Boolean =
        text.any { ch -> ch.code > 0x007F && ch.isLetter() }

    private fun hasArabicMojibakeToken(source: String, win1256Decoded: String): Boolean {
        var consecutiveHigh = 0
        var maxConsecutiveHigh = 0
        for (ch in source) {
            if (ch.code in 0x00C0..0x00FF || ch in CP1252_EXTRA_CHARS) {
                consecutiveHigh++
                if (consecutiveHigh > maxConsecutiveHigh) maxConsecutiveHigh = consecutiveHigh
            } else {
                consecutiveHigh = 0
            }
        }
        if (maxConsecutiveHigh < 3) return false
        var arabicCount = 0
        for (ch in win1256Decoded) {
            if (ch.code in 0x0600..0x06FF || ch.code in 0x0750..0x077F) {
                arabicCount++
            }
        }
        return arabicCount >= 3
    }

    private fun hasStrongArabic(text: String): Boolean {
        var arabicCount = 0
        var letterCount = 0
        for (ch in text) {
            if (ch.isLetter()) {
                letterCount++
                if (ch.code in 0x0600..0x06FF || ch.code in 0x0750..0x077F) {
                    arabicCount++
                }
            }
        }
        return arabicCount >= 2 && letterCount > 0 && arabicCount.toFloat() / letterCount.toFloat() >= 0.45f
    }

    private fun hasMeaningfulText(text: String): Boolean {
        var hasValidLetter = false
        for (ch in text) {
            if (ch == '\uFFFD') return false
            if (ch.code in 0xE000..0xF8FF) return false
            if (ch.isLetterOrDigit()) hasValidLetter = true
        }
        return hasValidLetter
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = runCatching {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    private fun decodeSafe(bytes: ByteArray, charset: Charset): String? = runCatching {
        String(bytes, charset)
    }.getOrNull()

    private fun readSyncSafeInt(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0x7F) shl 21) or
            ((data[offset + 1].toInt() and 0x7F) shl 14) or
            ((data[offset + 2].toInt() and 0x7F) shl 7) or
            (data[offset + 3].toInt() and 0x7F)

    private fun readBigEndianInt(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

    private fun readExact(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read <= 0) return null
            offset += read
        }
        return buffer
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) return false
                remaining -= 1L
            }
        }
        return true
    }
}
