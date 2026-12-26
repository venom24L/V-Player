package com.vplayer.core.data.local.lyrics

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale

/**
 * Memory-safe, streaming embedded lyrics reader supporting:
 * - MP3 ID3v2.2 (`ULT`)
 * - MP3 ID3v2.3 / ID3v2.4 (`USLT`, `TXXX` with LYRICS/UNSYNCEDLYRICS, and `SYLT`)
 *   including tags with extended headers and large embedded album art (`APIC`) before lyrics
 * - FLAC (`fLaC` `VORBIS_COMMENT`: `LYRICS`, `UNSYNCEDLYRICS`, `UNSYNCED LYRICS`, `SYNCEDLYRICS`)
 *   skipping large `METADATA_BLOCK_PICTURE` blocks without allocating them
 * - MP4 / M4A / AAC (`©lyr` atom inside `moov/udta/meta/ilst`)
 * - OGG Vorbis / Opus (`OggS` comment headers: `\u0003vorbis` and `OpusTags`)
 *
 * Uses bounded streaming skips so low-RAM devices (e.g. 4GB RAM) never buffer full audio files
 * or multi-megabyte cover images into memory.
 */
object EmbeddedLyricsReader {

    private const val MAX_TEXT_BYTES = 512 * 1024
    private const val MAX_METADATA_SCAN_BYTES = 16L * 1024L * 1024L
    private const val MAX_MP4_SCAN_BYTES = 64L * 1024L * 1024L
    private const val MAX_OGG_COMMENT_BYTES = 1024 * 1024
    private const val MAX_VORBIS_COMMENTS_TO_SCAN = 2000
    private const val SKIP_BUFFER_SIZE = 16 * 1024

    private val LYRICS_KEYS = setOf(
        "LYRICS",
        "UNSYNCEDLYRICS",
        "UNSYNCED LYRICS",
        "SYNCEDLYRICS",
        "SYNCED LYRICS",
    )

    private val MP4_LYR_ATOM = byteArrayOf(
        0xA9.toByte(),
        'l'.code.toByte(),
        'y'.code.toByte(),
        'r'.code.toByte(),
    )

    fun readEmbeddedLyrics(input: InputStream): String? {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input, SKIP_BUFFER_SIZE)
        val sniff = ByteArray(12)
        val sniffed = readUpTo(buffered, sniff, sniff.size)
        if (sniffed < 4) return null

        val header = if (sniffed == sniff.size) sniff else sniff.copyOf(sniffed)

        // ID3v2 ("ID3")
        if (header.size >= 10 &&
            header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        ) {
            return readId3v2Lyrics(header, buffered)
        }

        // FLAC ("fLaC")
        if (header[0] == 'f'.code.toByte() &&
            header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() &&
            header[3] == 'C'.code.toByte()
        ) {
            return readFlacLyrics(header, buffered)
        }

        // OGG Vorbis / Opus ("OggS")
        if (header[0] == 'O'.code.toByte() &&
            header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() &&
            header[3] == 'S'.code.toByte()
        ) {
            return readOggLyrics(header, buffered)
        }

        // MP4 / M4A / AAC ("....ftyp")
        if (header.size >= 8 &&
            header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
        ) {
            return readMp4Lyrics(header, buffered)
        }

        return null
    }

    // -------------------------------------------------------------------------
    // ID3v2.2 / v2.3 / v2.4
    // -------------------------------------------------------------------------

    private fun readId3v2Lyrics(sniff: ByteArray, rest: InputStream): String? {
        val majorVersion = sniff[3].toInt() and 0xFF
        if (majorVersion !in 2..4) return null
        val headerFlags = sniff[5].toInt() and 0xFF
        val tagSize = syncSafeInt(sniff, 6).toLong()
        if (tagSize <= 0L) return null

        val stream = PrependInputStream(sniff.copyOfRange(10, sniff.size), rest)
        val scanLimit = tagSize.coerceAtMost(MAX_METADATA_SCAN_BYTES)
        var consumed = 0L

        // Skip optional extended header (ID3v2.3 / ID3v2.4, flag 0x40).
        if (majorVersion >= 3 && (headerFlags and 0x40) != 0) {
            val extLenBuf = ByteArray(4)
            if (!readFully(stream, extLenBuf, 4)) return null
            consumed += 4L
            val toSkip = if (majorVersion == 4) {
                (syncSafeInt(extLenBuf, 0) - 4).coerceAtLeast(0).toLong()
            } else {
                bigEndianUInt(extLenBuf, 0)
            }
            if (toSkip > scanLimit - consumed || !skipFully(stream, toSkip)) return null
            consumed += toSkip
        }

        var fallbackPlainLyrics: String? = null
        val frameHeaderSize = if (majorVersion == 2) 6 else 10
        val frameHeader = ByteArray(frameHeaderSize)

        while (consumed + frameHeaderSize <= scanLimit) {
            if (!readFully(stream, frameHeader, frameHeaderSize)) break
            consumed += frameHeaderSize

            val idLen = if (majorVersion == 2) 3 else 4
            if ((0 until idLen).all { frameHeader[it] == 0.toByte() }) break
            if ((0 until idLen).any { !isValidId3FrameIdChar(frameHeader[it]) }) break

            val frameId = String(frameHeader, 0, idLen, Charsets.ISO_8859_1)
            val frameSize = when (majorVersion) {
                2 -> threeByteBigEndianInt(frameHeader, 3).toLong()
                4 -> {
                    val sync = syncSafeInt(frameHeader, 4).toLong()
                    // Some older taggers mistakenly write non-syncsafe big-endian sizes in v2.4.
                    if (isSyncSafeEncoded(frameHeader, 4) && sync in 1..(scanLimit - consumed)) {
                        sync
                    } else {
                        val be = bigEndianUInt(frameHeader, 4)
                        if (be in 1..(scanLimit - consumed)) be else sync
                    }
                }
                else -> bigEndianUInt(frameHeader, 4)
            }
            if (frameSize <= 0L || frameSize > scanLimit - consumed) break

            val isCandidate = frameId == "USLT" || frameId == "ULT" || frameId == "SYLT" || frameId == "TXXX"
            if (isCandidate && frameSize <= MAX_TEXT_BYTES.toLong()) {
                val payload = ByteArray(frameSize.toInt())
                if (!readFully(stream, payload, payload.size)) break
                consumed += frameSize

                val extracted = when (frameId) {
                    "USLT", "ULT" -> parseUsltPayload(payload)
                    "SYLT" -> parseSyltPayload(payload)
                    "TXXX" -> parseTxxxLyricsPayload(payload)
                    else -> null
                }?.takeIf { it.isNotBlank() }

                if (extracted != null) {
                    // Prefer synced lyrics (SYLT or LRC-formatted text) over plain fallback if encountered later.
                    if (frameId == "SYLT" || looksSyncedLrc(extracted)) {
                        return extracted
                    }
                    if (fallbackPlainLyrics == null) {
                        fallbackPlainLyrics = extracted
                    }
                }
            } else {
                if (!skipFully(stream, frameSize)) break
                consumed += frameSize
            }
        }

        return fallbackPlainLyrics
    }

    private fun parseUsltPayload(bytes: ByteArray): String? {
        if (bytes.size < 4) return null
        val encoding = bytes[0].toInt() and 0xFF
        // Skip 1 byte encoding + 3 bytes ISO-639 language code.
        return decodeId3TextAfterDescriptor(bytes, start = 4, end = bytes.size, encoding = encoding)
    }

    private fun parseTxxxLyricsPayload(bytes: ByteArray): String? {
        if (bytes.size < 2) return null
        val encoding = bytes[0].toInt() and 0xFF
        val sep = findDescriptorEnd(bytes, start = 1, end = bytes.size, encoding = encoding) ?: return null
        val charset = id3Charset(encoding)
        val descEnd = if (encoding == 1 || encoding == 2) sep - 2 else sep - 1
        if (descEnd < 1) return null
        val description = String(bytes, 1, descEnd - 1, charset)
            .trim('\u0000', '\uFEFF', ' ')
            .uppercase(Locale.ROOT)
        if (description !in LYRICS_KEYS) return null
        if (sep >= bytes.size) return null
        return decodeTextClean(bytes, sep, bytes.size - sep, charset)
    }

    private fun parseSyltPayload(bytes: ByteArray): String? {
        if (bytes.size < 7) return null
        val encoding = bytes[0].toInt() and 0xFF
        val timestampFormat = bytes[4].toInt() and 0xFF // 2 = milliseconds
        val charset = id3Charset(encoding)
        val isTwoByte = encoding == 1 || encoding == 2
        var pos = findDescriptorEnd(bytes, start = 6, end = bytes.size, encoding = encoding) ?: return null
        val lines = ArrayList<String>()

        while (pos < bytes.size) {
            val textEnd = findNullTerminator(bytes, pos, bytes.size, isTwoByte) ?: break
            val lineText = decodeTextClean(bytes, pos, textEnd - pos, charset)
                ?.replace("\r", "")
                ?.replace("\n", " ")
                ?.trim()
                .orEmpty()
            val nextAfterNull = textEnd + if (isTwoByte) 2 else 1
            if (nextAfterNull + 4 > bytes.size) break
            val stamp = bigEndianUInt(bytes, nextAfterNull)
            pos = nextAfterNull + 4
            if (lineText.isNotEmpty()) {
                if (timestampFormat == 2) {
                    val minutes = stamp / 60_000L
                    val seconds = (stamp % 60_000L) / 1_000L
                    val millis = stamp % 1_000L
                    lines.add(String.format(Locale.US, "[%02d:%02d.%03d]%s", minutes, seconds, millis, lineText))
                } else {
                    lines.add(lineText)
                }
            }
        }
        return if (lines.isNotEmpty()) lines.joinToString("\n") else null
    }

    private fun decodeId3TextAfterDescriptor(
        bytes: ByteArray,
        start: Int,
        end: Int,
        encoding: Int,
    ): String? {
        val textStart = findDescriptorEnd(bytes, start, end, encoding) ?: start
        if (textStart >= end) return null
        return decodeTextClean(bytes, textStart, end - textStart, id3Charset(encoding))
    }

    private fun findDescriptorEnd(bytes: ByteArray, start: Int, end: Int, encoding: Int): Int? {
        val isTwoByte = encoding == 1 || encoding == 2
        val nullPos = findNullTerminator(bytes, start, end, isTwoByte) ?: return null
        return nullPos + if (isTwoByte) 2 else 1
    }

    private fun findNullTerminator(bytes: ByteArray, start: Int, end: Int, isTwoByte: Boolean): Int? {
        var pos = start
        if (isTwoByte) {
            while (pos + 1 < end) {
                if (bytes[pos] == 0.toByte() && bytes[pos + 1] == 0.toByte()) return pos
                pos += 2
            }
        } else {
            while (pos < end) {
                if (bytes[pos] == 0.toByte()) return pos
                pos++
            }
        }
        return null
    }

    private fun id3Charset(encoding: Int): Charset = when (encoding) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    private fun decodeTextClean(bytes: ByteArray, offset: Int, length: Int, charset: Charset): String? {
        if (length <= 0) return null
        return String(bytes, offset, length, charset)
            .removePrefix("\uFEFF")
            .trim('\u0000', ' ', '\r', '\n')
            .takeIf { it.isNotBlank() }
    }

    private fun isValidId3FrameIdChar(b: Byte): Boolean {
        val c = b.toInt() and 0xFF
        return c in 'A'.code..'Z'.code || c in '0'.code..'9'.code
    }

    private fun isSyncSafeEncoded(bytes: ByteArray, offset: Int): Boolean =
        (bytes[offset].toInt() and 0x80) == 0 &&
            (bytes[offset + 1].toInt() and 0x80) == 0 &&
            (bytes[offset + 2].toInt() and 0x80) == 0 &&
            (bytes[offset + 3].toInt() and 0x80) == 0

    // -------------------------------------------------------------------------
    // FLAC (VORBIS_COMMENT)
    // -------------------------------------------------------------------------

    private fun readFlacLyrics(sniff: ByteArray, rest: InputStream): String? {
        val stream = PrependInputStream(sniff.copyOfRange(4, sniff.size), rest)
        val blockHeader = ByteArray(4)
        var consumed = 0L

        while (consumed + 4L <= MAX_METADATA_SCAN_BYTES) {
            if (!readFully(stream, blockHeader, 4)) break
            consumed += 4L

            val flags = blockHeader[0].toInt() and 0xFF
            val isLast = (flags and 0x80) != 0
            val blockType = flags and 0x7F
            val blockSize = threeByteBigEndianInt(blockHeader, 1).toLong()
            if (blockSize < 0L || blockSize > MAX_METADATA_SCAN_BYTES - consumed) break

            if (blockType == 4 && blockSize in 8L..MAX_OGG_COMMENT_BYTES.toLong()) {
                val payload = ByteArray(blockSize.toInt())
                if (!readFully(stream, payload, payload.size)) break
                consumed += blockSize
                val found = parseVorbisCommentPayload(payload, 0, payload.size)
                if (!found.isNullOrBlank()) return found
            } else {
                if (!skipFully(stream, blockSize)) break
                consumed += blockSize
            }
            if (isLast) break
        }
        return null
    }

    private fun parseVorbisCommentPayload(bytes: ByteArray, start: Int, length: Int): String? {
        val end = (start + length).coerceAtMost(bytes.size)
        var pos = start
        if (pos + 4 > end) return null
        val vendorLen = littleEndianInt(bytes, pos)
        if (vendorLen < 0) return null
        pos += 4 + vendorLen
        if (pos + 4 > end) return null
        val count = littleEndianInt(bytes, pos).coerceIn(0, MAX_VORBIS_COMMENTS_TO_SCAN)
        pos += 4

        var fallbackPlain: String? = null
        for (i in 0 until count) {
            if (pos + 4 > end) break
            val len = littleEndianInt(bytes, pos)
            pos += 4
            if (len < 0 || pos + len > end) break
            if (len <= MAX_TEXT_BYTES) {
                val comment = String(bytes, pos, len, Charsets.UTF_8)
                val eq = comment.indexOf('=')
                if (eq > 0) {
                    val key = comment.substring(0, eq).trim().uppercase(Locale.ROOT)
                    if (key in LYRICS_KEYS) {
                        val value = comment.substring(eq + 1)
                            .removePrefix("\uFEFF")
                            .trim('\u0000', ' ', '\r', '\n')
                        if (value.isNotBlank()) {
                            if (looksSyncedLrc(value)) return value
                            if (fallbackPlain == null) fallbackPlain = value
                        }
                    }
                }
            }
            pos += len
        }
        return fallbackPlain
    }

    // -------------------------------------------------------------------------
    // OGG Vorbis / Opus (OggS)
    // -------------------------------------------------------------------------

    private fun readOggLyrics(sniff: ByteArray, rest: InputStream): String? {
        val stream = PrependInputStream(sniff, rest)
        val packetBuffer = ByteArrayOutputStream()
        var collectingPacket = false
        var headerPacketsRead = 0
        var pagesRead = 0
        val pageHeader = ByteArray(27)

        // Vorbis/Opus comments live in the 2nd logical packet across the first few Ogg pages.
        while (pagesRead < 64 && packetBuffer.size() < MAX_OGG_COMMENT_BYTES) {
            if (!readFully(stream, pageHeader, 27)) break
            if (pageHeader[0] != 'O'.code.toByte() ||
                pageHeader[1] != 'g'.code.toByte() ||
                pageHeader[2] != 'g'.code.toByte() ||
                pageHeader[3] != 'S'.code.toByte()
            ) {
                break
            }
            pagesRead++
            val segmentCount = pageHeader[26].toInt() and 0xFF
            val segmentTable = ByteArray(segmentCount)
            if (!readFully(stream, segmentTable, segmentCount)) break

            for (seg in segmentTable) {
                val segLen = seg.toInt() and 0xFF
                if (headerPacketsRead == 1) {
                    collectingPacket = true
                    if (segLen > 0) {
                        val chunk = ByteArray(segLen)
                        if (!readFully(stream, chunk, segLen)) return null
                        if (packetBuffer.size() + segLen <= MAX_OGG_COMMENT_BYTES) {
                            packetBuffer.write(chunk)
                        } else {
                            return null
                        }
                    }
                } else {
                    if (segLen > 0 && !skipFully(stream, segLen.toLong())) return null
                }

                // A segment length < 255 terminates the current Ogg packet.
                if (segLen < 255) {
                    if (collectingPacket) {
                        val packet = packetBuffer.toByteArray()
                        val commentStart = when {
                            packet.size > 7 &&
                                packet[0] == 3.toByte() &&
                                packet.matchesAsciiAt(1, "vorbis") -> 7
                            packet.size > 8 &&
                                packet.matchesAsciiAt(0, "OpusTags") -> 8
                            else -> -1
                        }
                        if (commentStart >= 0) {
                            return parseVorbisCommentPayload(packet, commentStart, packet.size - commentStart)
                        }
                        return null
                    }
                    headerPacketsRead++
                    if (headerPacketsRead > 2) return null
                }
            }
        }
        return null
    }

    // -------------------------------------------------------------------------
    // MP4 / M4A / AAC (©lyr atom)
    // -------------------------------------------------------------------------

    private fun readMp4Lyrics(sniff: ByteArray, rest: InputStream): String? {
        val stream = PrependInputStream(sniff, rest)
        return scanMp4Container(stream, maxBytes = MAX_MP4_SCAN_BYTES, depth = 0)
    }

    private fun scanMp4Container(stream: InputStream, maxBytes: Long, depth: Int): String? {
        if (depth > 8 || maxBytes < 8L) return null
        val header = ByteArray(8)
        val extSize = ByteArray(8)
        var consumed = 0L

        while (consumed + 8L <= maxBytes) {
            if (!readFully(stream, header, 8)) break
            val size32 = bigEndianUInt(header, 0)
            var headerBytes = 8L
            val boxSize = when (size32) {
                0L -> maxBytes - consumed // extends to end of container
                1L -> {
                    if (consumed + 16L > maxBytes || !readFully(stream, extSize, 8)) return null
                    headerBytes = 16L
                    bigEndianLong(extSize, 0)
                }
                else -> size32
            }
            if (boxSize < headerBytes || boxSize > maxBytes - consumed) break
            val payloadSize = boxSize - headerBytes
            consumed += boxSize

            val isLyr = header[4] == MP4_LYR_ATOM[0] &&
                header[5] == MP4_LYR_ATOM[1] &&
                header[6] == MP4_LYR_ATOM[2] &&
                header[7] == MP4_LYR_ATOM[3]

            val isContainer = matchesFourCc(header, 4, "moov") ||
                matchesFourCc(header, 4, "udta") ||
                matchesFourCc(header, 4, "meta") ||
                matchesFourCc(header, 4, "ilst")

            when {
                isLyr && payloadSize in 16L..MAX_TEXT_BYTES.toLong() -> {
                    val payload = ByteArray(payloadSize.toInt())
                    if (!readFully(stream, payload, payload.size)) return null
                    val parsed = parseMp4LyricsAtom(payload)
                    if (!parsed.isNullOrBlank()) return parsed
                }
                matchesFourCc(header, 4, "meta") && payloadSize >= 4L -> {
                    // MP4 `meta` FullBox starts with 4 bytes of version + flags.
                    if (!skipFully(stream, 4L)) return null
                    val found = scanMp4Container(stream, payloadSize - 4L, depth + 1)
                    if (!found.isNullOrBlank()) return found
                }
                isContainer -> {
                    val found = scanMp4Container(stream, payloadSize, depth + 1)
                    if (!found.isNullOrBlank()) return found
                }
                else -> {
                    if (!skipFully(stream, payloadSize)) return null
                }
            }
        }
        return null
    }

    private fun parseMp4LyricsAtom(payload: ByteArray): String? {
        var pos = 0
        while (pos + 8 <= payload.size) {
            val childSize = bigEndianUInt(payload, pos).toInt()
            if (childSize < 8 || pos + childSize > payload.size) break
            if (matchesFourCc(payload, pos + 4, "data") && childSize >= 16) {
                val typeIndicator = bigEndianUInt(payload, pos + 8)
                val textStart = pos + 16
                val textLen = childSize - 16
                val charset = if (typeIndicator == 2L) Charsets.UTF_16BE else Charsets.UTF_8
                return decodeTextClean(payload, textStart, textLen, charset)
            }
            pos += childSize
        }
        return null
    }

    private fun matchesFourCc(bytes: ByteArray, offset: Int, tag: String): Boolean =
        bytes[offset] == tag[0].code.toByte() &&
            bytes[offset + 1] == tag[1].code.toByte() &&
            bytes[offset + 2] == tag[2].code.toByte() &&
            bytes[offset + 3] == tag[3].code.toByte()

    private fun ByteArray.matchesAsciiAt(offset: Int, text: String): Boolean {
        if (offset + text.length > size) return false
        for (i in text.indices) {
            if (this[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun looksSyncedLrc(text: String): Boolean =
        text.contains('[') && SYNCED_TIMESTAMP_HINT.containsMatchIn(text)

    private val SYNCED_TIMESTAMP_HINT = Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]""")

    // -------------------------------------------------------------------------
    // Stream & integer helpers
    // -------------------------------------------------------------------------

    private class PrependInputStream(
        private val prefix: ByteArray,
        private val delegate: InputStream,
    ) : InputStream() {
        private var pos = 0

        override fun read(): Int {
            return if (pos < prefix.size) {
                prefix[pos++].toInt() and 0xFF
            } else {
                delegate.read()
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos < prefix.size) {
                val toCopy = minOf(len, prefix.size - pos)
                System.arraycopy(prefix, pos, b, off, toCopy)
                pos += toCopy
                return toCopy
            }
            return delegate.read(b, off, len)
        }

        override fun skip(n: Long): Long {
            if (n <= 0L) return 0L
            val prefixRemaining = (prefix.size - pos).toLong()
            if (prefixRemaining > 0L) {
                val take = minOf(n, prefixRemaining)
                pos += take.toInt()
                return take
            }
            return delegate.skip(n)
        }
    }

    private fun readUpTo(input: InputStream, dest: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = input.read(dest, total, length - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun readFully(input: InputStream, dest: ByteArray, length: Int): Boolean =
        readUpTo(input, dest, length) == length

    private fun skipFully(input: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        var scratch: ByteArray? = null
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                // InputStream.skip may return 0 even when bytes remain; consume via bounded scratch buffer.
                val buf = scratch ?: ByteArray(SKIP_BUFFER_SIZE).also { scratch = it }
                val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (read <= 0) return false
                remaining -= read
            }
        }
        return true
    }

    private fun syncSafeInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun threeByteBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)

    private fun bigEndianUInt(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)

    private fun bigEndianLong(bytes: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 8) {
            result = (result shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        }
        return result
    }

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
