package com.vplayer.core.data.local.lyrics

import com.vplayer.core.data.local.mediastore.AudioLyricsEdit
import com.vplayer.core.data.local.mediastore.Mp4Custom1AtomEditor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure-Kotlin, container-preserving embedded lyrics writer supporting:
 * - MP3 ID3v2.2 (`ULT`), ID3v2.3 / ID3v2.4 (`USLT`, stripping stale `USLT`/`ULT`/`SYLT`/`TXXX:LYRICS`),
 *   as well as prepending an ID3v2.3 tag onto raw untagged MP3 frames.
 * - FLAC (`fLaC` `VORBIS_COMMENT`: updates/adds `LYRICS`, preserves `STREAMINFO`, `PICTURE`, and audio frames).
 * - OGG Vorbis / Opus (`OggS`: updates/adds `LYRICS` in `\u0003vorbis` / `OpusTags`, rebuilds Ogg pages,
 *   re-sequences subsequent pages when page count changes, and updates Ogg CRC-32 checksums).
 * - MP4 / M4A / AAC (`©lyr` atom inside `moov/udta/meta/ilst`, creating `udta/meta/hdlr/ilst` if missing,
 *   updating ancestor sizes, absorbing size deltas into trailing `free`/`skip` boxes or shifting `stco`/`co64`).
 *
 * Always writes atomically via a temporary sibling file, preserves all existing tags and artwork,
 * and verifies the result using [EmbeddedLyricsReader.readEmbeddedLyrics].
 */
object EmbeddedLyricsWriter {

    sealed interface WriteResult {
        data class Updated(val verifiedLyrics: String?) : WriteResult
        data class UnsupportedFormat(val reason: String) : WriteResult
        data class Failed(val reason: String, val cause: Throwable? = null) : WriteResult
    }

    private const val COPY_BUFFER_SIZE = 64 * 1024
    private const val MAX_METADATA_SIZE = 32 * 1024 * 1024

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

    private val KNOWN_META_CHILD_TYPES = setOf("hdlr", "ilst", "keys", "free", "skip", "iloc", "iinf", "pitm", "ipro")

    private val OGG_CRC_TABLE: IntArray by lazy {
        IntArray(256).apply {
            val poly = 0x04C11DB7
            for (i in 0 until 256) {
                var r = i shl 24
                for (bit in 0 until 8) {
                    r = if ((r and Int.MIN_VALUE) != 0) (r shl 1) xor poly else (r shl 1)
                }
                this[i] = r
            }
        }
    }

    fun writeAndVerify(file: File, edit: AudioLyricsEdit): WriteResult {
        if (edit is AudioLyricsEdit.Keep) {
            return WriteResult.Updated(null)
        }
        if (!file.exists() || file.length() < 4L) {
            return WriteResult.Failed("Audio file missing or empty")
        }

        val targetLyrics = when (edit) {
            is AudioLyricsEdit.Replace -> edit.lyricsText.removePrefix("\uFEFF").trim()
            AudioLyricsEdit.Remove -> null
            AudioLyricsEdit.Keep -> return WriteResult.Updated(null)
        }
        if (edit is AudioLyricsEdit.Replace && targetLyrics.isNullOrEmpty()) {
            return WriteResult.Failed("Lyrics text is blank")
        }

        val sniff = ByteArray(12)
        val sniffLen = runCatching {
            FileInputStream(file).use { it.read(sniff) }
        }.getOrElse { t ->
            return WriteResult.Failed("Failed reading file header: ${t.localizedMessage}", t)
        }
        if (sniffLen < 4) {
            return WriteResult.Failed("Audio file too small")
        }

        val writeAttempt = try {
            when {
                sniffLen >= 10 &&
                    sniff[0] == 'I'.code.toByte() &&
                    sniff[1] == 'D'.code.toByte() &&
                    sniff[2] == '3'.code.toByte() -> writeId3v2Lyrics(file, targetLyrics)

                sniff[0] == 'f'.code.toByte() &&
                    sniff[1] == 'L'.code.toByte() &&
                    sniff[2] == 'a'.code.toByte() &&
                    sniff[3] == 'C'.code.toByte() -> writeFlacLyrics(file, targetLyrics)

                sniff[0] == 'O'.code.toByte() &&
                    sniff[1] == 'g'.code.toByte() &&
                    sniff[2] == 'g'.code.toByte() &&
                    sniff[3] == 'S'.code.toByte() -> writeOggLyrics(file, targetLyrics)

                sniffLen >= 8 &&
                    sniff[4] == 'f'.code.toByte() &&
                    sniff[5] == 't'.code.toByte() &&
                    sniff[6] == 'y'.code.toByte() &&
                    sniff[7] == 'p'.code.toByte() -> writeMp4Lyrics(file, targetLyrics)

                // Raw MP3 frames without an ID3 header (MPEG frame sync 0xFF 0xE0..0xFF) or
                // explicit .mp3 extension.
                isRawMp3Header(sniff, sniffLen, file.name) -> prependId3v23ToRawMp3(file, targetLyrics)

                else -> WriteResult.UnsupportedFormat("Container does not support embedded lyrics writing")
            }
        } catch (t: Throwable) {
            return WriteResult.Failed(
                reason = "Failed embedding lyrics: ${t.localizedMessage ?: t.javaClass.simpleName}",
                cause = t,
            )
        }

        if (writeAttempt !is WriteResult.Updated) {
            return writeAttempt
        }

        val verified = runCatching {
            FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) }
        }.getOrElse { t ->
            return WriteResult.Failed("Failed reading back embedded lyrics: ${t.localizedMessage}", t)
        }?.trim()

        return when (targetLyrics) {
            null -> {
                if (!verified.isNullOrBlank()) {
                    WriteResult.Failed("Embedded lyrics still present after removal")
                } else {
                    WriteResult.Updated(null)
                }
            }
            else -> {
                if (verified != targetLyrics) {
                    WriteResult.Failed("Embedded lyrics read-back mismatch after write")
                } else {
                    WriteResult.Updated(verified)
                }
            }
        }
    }

    private fun isRawMp3Header(sniff: ByteArray, sniffLen: Int, fileName: String): Boolean {
        if (sniffLen >= 2 && (sniff[0].toInt() and 0xFF) == 0xFF && (sniff[1].toInt() and 0xE0) == 0xE0) {
            return true
        }
        return fileName.lowercase(Locale.ROOT).endsWith(".mp3")
    }

    // -------------------------------------------------------------------------
    // MP3 ID3v2.2 / v2.3 / v2.4
    // -------------------------------------------------------------------------

    private data class RawId3Frame(
        val id: String,
        val flagsByte0: Int,
        val flagsByte1: Int,
        val payload: ByteArray,
    )

    private fun prependId3v23ToRawMp3(file: File, targetLyrics: String?): WriteResult {
        if (targetLyrics == null) return WriteResult.Updated(null)
        val usltFrame = buildUsltFrame(majorVersion = 3, lyricsText = targetLyrics)
        val body = ByteArrayOutputStream().apply {
            writeId3v23Frame(usltFrame)
        }.toByteArray()
        val header = buildId3Header(majorVersion = 3, minorVersion = 0, flags = 0, bodySize = body.size)
        rewriteFileTail(file = file, newPrefix = header + body, tailStartOffset = 0L)
        return WriteResult.Updated(targetLyrics)
    }

    private fun writeId3v2Lyrics(file: File, targetLyrics: String?): WriteResult {
        val fileLen = file.length()
        if (fileLen < 10L) return WriteResult.Failed("Invalid ID3v2 header")

        val header = ByteArray(10)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(0L)
            raf.readFully(header)
        }
        val majorVersion = header[3].toInt() and 0xFF
        val minorVersion = header[4].toInt() and 0xFF
        val headerFlags = header[5].toInt() and 0xFF
        if (majorVersion !in 2..4) {
            return WriteResult.UnsupportedFormat("Unsupported ID3 version 2.$majorVersion")
        }
        val tagSize = syncSafeInt(header, 6)
        if (tagSize < 0 || tagSize > MAX_METADATA_SIZE || 10L + tagSize > fileLen) {
            return WriteResult.Failed("ID3v2 tag size out of bounds ($tagSize)")
        }
        val rawBody = ByteArray(tagSize)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(10L)
            raf.readFully(rawBody)
        }

        val hasGlobalUnsync = (headerFlags and 0x80) != 0
        val decodedBody = if (hasGlobalUnsync && majorVersion <= 3) {
            removeUnsync(rawBody)
        } else {
            rawBody
        }

        var pos = 0
        var preservedExtHeader: ByteArray? = null
        if (majorVersion >= 3 && (headerFlags and 0x40) != 0) {
            if (pos + 4 > decodedBody.size) {
                return WriteResult.Failed("Malformed ID3 extended header")
            }
            val extLen = if (majorVersion == 4) {
                syncSafeInt(decodedBody, pos)
            } else {
                4 + bigEndianUInt(decodedBody, pos).toInt()
            }
            if (extLen < 4 || pos + extLen > decodedBody.size) {
                return WriteResult.Failed("ID3 extended header out of bounds")
            }
            // Strip extended header CRC if present because tag size/CRC changes.
            if (majorVersion == 3) {
                // In v2.3, clearing extended header cleanly is safest unless needed; all standard frames follow.
                preservedExtHeader = null
            } else {
                preservedExtHeader = null
            }
            pos += extLen
        }

        val frameHeaderSize = if (majorVersion == 2) 6 else 10
        val idLen = if (majorVersion == 2) 3 else 4
        val retainedFrames = ArrayList<RawId3Frame>()

        while (pos + frameHeaderSize <= decodedBody.size) {
            if ((0 until idLen).all { decodedBody[pos + it] == 0.toByte() }) break
            if ((0 until idLen).any { !isValidId3FrameIdChar(decodedBody[pos + it]) }) break

            val frameId = String(decodedBody, pos, idLen, StandardCharsets.ISO_8859_1)
            val flags0: Int
            val flags1: Int
            val frameSize: Int
            if (majorVersion == 2) {
                flags0 = 0
                flags1 = 0
                frameSize = threeByteBigEndianInt(decodedBody, pos + 3)
            } else {
                flags0 = decodedBody[pos + 8].toInt() and 0xFF
                flags1 = decodedBody[pos + 9].toInt() and 0xFF
                frameSize = if (majorVersion == 4) {
                    val sync = syncSafeInt(decodedBody, pos + 4)
                    val remaining = decodedBody.size - (pos + frameHeaderSize)
                    if (isSyncSafeEncoded(decodedBody, pos + 4) && sync in 0..remaining) {
                        sync
                    } else {
                        val be = bigEndianUInt(decodedBody, pos + 4).toInt()
                        if (be in 0..remaining) be else sync
                    }
                } else {
                    bigEndianUInt(decodedBody, pos + 4).toInt()
                }
            }
            pos += frameHeaderSize
            if (frameSize < 0 || pos + frameSize > decodedBody.size) break

            var payload = decodedBody.copyOfRange(pos, pos + frameSize)
            pos += frameSize

            // If v2.4 had frame-level unsynchronisation (0x02) or global unsync, normalise payload.
            var normFlags1 = flags1
            if (majorVersion == 4 && ((flags1 and 0x02) != 0 || hasGlobalUnsync)) {
                payload = removeUnsync(payload)
                normFlags1 = normFlags1 and 0x02.inv()
                // Note: if data length indicator (0x01) was set alongside unsync, clear unsync bit cleanly.
            }

            val shouldDrop = when (frameId) {
                "USLT", "ULT", "SYLT" -> true
                "TXXX" -> isTxxxLyricsFrame(payload)
                else -> false
            }
            if (!shouldDrop) {
                retainedFrames.add(RawId3Frame(frameId, flags0, normFlags1, payload))
            }
        }

        if (targetLyrics != null) {
            retainedFrames.add(buildUsltFrame(majorVersion = majorVersion, lyricsText = targetLyrics))
        }

        val outBody = ByteArrayOutputStream()
        if (preservedExtHeader != null) {
            outBody.write(preservedExtHeader)
        }
        for (frame in retainedFrames) {
            when (majorVersion) {
                2 -> outBody.writeId3v22Frame(frame)
                3 -> outBody.writeId3v23Frame(frame)
                4 -> outBody.writeId3v24Frame(frame)
            }
        }
        val bodyBytes = outBody.toByteArray()
        // Clear unsynchronisation (0x80), extended header (0x40), and footer (0x10) flags cleanly.
        val outFlags = headerFlags and (0x80 or 0x40 or 0x10).inv()
        val outHeader = buildId3Header(
            majorVersion = majorVersion,
            minorVersion = minorVersion,
            flags = outFlags,
            bodySize = bodyBytes.size,
        )
        rewriteFileTail(
            file = file,
            newPrefix = outHeader + bodyBytes,
            tailStartOffset = 10L + tagSize.toLong(),
        )
        return WriteResult.Updated(targetLyrics)
    }

    private fun buildUsltFrame(majorVersion: Int, lyricsText: String): RawId3Frame {
        val payload = ByteArrayOutputStream()
        if (majorVersion == 4) {
            // ID3v2.4 natively specifies encoding 3 (UTF-8).
            payload.write(3)
            payload.write("eng".toByteArray(StandardCharsets.ISO_8859_1))
            payload.write(0) // empty content descriptor + null terminator
            payload.write(lyricsText.toByteArray(StandardCharsets.UTF_8))
        } else {
            // ID3v2.2 / v2.3 specify encoding 1 (UTF-16 with BOM) for full Unicode support.
            payload.write(1)
            payload.write("eng".toByteArray(StandardCharsets.ISO_8859_1))
            payload.write(0)
            payload.write(0) // empty UTF-16 null terminator
            // UTF-16LE with BOM (0xFF 0xFE) for universal compatibility across Windows/Android/TagLib.
            payload.write(0xFF)
            payload.write(0xFE)
            payload.write(lyricsText.toByteArray(StandardCharsets.UTF_16LE))
        }
        val frameId = if (majorVersion == 2) "ULT" else "USLT"
        return RawId3Frame(frameId, 0, 0, payload.toByteArray())
    }

    private fun isTxxxLyricsFrame(payload: ByteArray): Boolean {
        if (payload.size < 2) return false
        val encoding = payload[0].toInt() and 0xFF
        val isTwoByte = encoding == 1 || encoding == 2
        val nullPos = findNullTerminator(payload, start = 1, end = payload.size, isTwoByte = isTwoByte) ?: return false
        val desc = String(payload, 1, nullPos - 1, id3Charset(encoding))
            .removePrefix("\uFEFF")
            .trim('\u0000', '\uFEFF', ' ')
            .uppercase(Locale.ROOT)
        return desc in LYRICS_KEYS
    }

    private fun removeUnsync(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i]
            out.write(b.toInt() and 0xFF)
            if ((b.toInt() and 0xFF) == 0xFF && i + 1 < bytes.size && bytes[i + 1] == 0.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun buildId3Header(
        majorVersion: Int,
        minorVersion: Int,
        flags: Int,
        bodySize: Int,
    ): ByteArray {
        val out = ByteArray(10)
        out[0] = 'I'.code.toByte()
        out[1] = 'D'.code.toByte()
        out[2] = '3'.code.toByte()
        out[3] = majorVersion.toByte()
        out[4] = minorVersion.toByte()
        out[5] = flags.toByte()
        writeSyncSafeInt(out, 6, bodySize)
        return out
    }

    private fun ByteArrayOutputStream.writeId3v22Frame(frame: RawId3Frame) {
        val idBytes = frame.id.padEnd(3, ' ').substring(0, 3).toByteArray(StandardCharsets.ISO_8859_1)
        write(idBytes)
        val size = frame.payload.size
        write((size ushr 16) and 0xFF)
        write((size ushr 8) and 0xFF)
        write(size and 0xFF)
        write(frame.payload)
    }

    private fun ByteArrayOutputStream.writeId3v23Frame(frame: RawId3Frame) {
        val idBytes = frame.id.padEnd(4, ' ').substring(0, 4).toByteArray(StandardCharsets.ISO_8859_1)
        write(idBytes)
        val size = frame.payload.size
        write((size ushr 24) and 0xFF)
        write((size ushr 16) and 0xFF)
        write((size ushr 8) and 0xFF)
        write(size and 0xFF)
        write(frame.flagsByte0 and 0xFF)
        write(frame.flagsByte1 and 0xFF)
        write(frame.payload)
    }

    private fun ByteArrayOutputStream.writeId3v24Frame(frame: RawId3Frame) {
        val idBytes = frame.id.padEnd(4, ' ').substring(0, 4).toByteArray(StandardCharsets.ISO_8859_1)
        write(idBytes)
        val size = frame.payload.size
        write((size ushr 21) and 0x7F)
        write((size ushr 14) and 0x7F)
        write((size ushr 7) and 0x7F)
        write(size and 0x7F)
        write(frame.flagsByte0 and 0xFF)
        write(frame.flagsByte1 and 0xFF)
        write(frame.payload)
    }

    // -------------------------------------------------------------------------
    // FLAC (fLaC VORBIS_COMMENT)
    // -------------------------------------------------------------------------

    private data class FlacBlock(
        val type: Int,
        val headerOffset: Long,
        val payloadSize: Int,
    )

    private fun writeFlacLyrics(file: File, targetLyrics: String?): WriteResult {
        val fileLen = file.length()
        if (fileLen < 8L) return WriteResult.Failed("Invalid FLAC header")

        val blocks = ArrayList<FlacBlock>()
        var pos = 4L
        var audioStart = -1L

        RandomAccessFile(file, "r").use { raf ->
            val hdr = ByteArray(4)
            while (pos + 4L <= fileLen && pos < MAX_METADATA_SIZE.toLong()) {
                raf.seek(pos)
                raf.readFully(hdr)
                val flags = hdr[0].toInt() and 0xFF
                val isLast = (flags and 0x80) != 0
                val blockType = flags and 0x7F
                val blockSize = threeByteBigEndianInt(hdr, 1)
                if (blockSize < 0 || pos + 4L + blockSize > fileLen) {
                    return WriteResult.Failed("Malformed FLAC metadata block")
                }
                blocks.add(FlacBlock(type = blockType, headerOffset = pos, payloadSize = blockSize))
                pos += 4L + blockSize
                if (isLast) {
                    audioStart = pos
                    break
                }
            }
        }
        if (audioStart < 0L || blocks.isEmpty()) {
            return WriteResult.Failed("Could not locate FLAC metadata boundary")
        }

        val existingCommentBlock = blocks.firstOrNull { it.type == 4 }
        val existingCommentBytes = existingCommentBlock?.let { block ->
            ByteArray(block.payloadSize).also { buf ->
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(block.headerOffset + 4L)
                    raf.readFully(buf)
                }
            }
        }

        val newCommentPayload = updateVorbisCommentPayload(
            existing = existingCommentBytes,
            targetLyrics = targetLyrics,
            includeFramingBit = false,
        )

        val retainedOriginalBlocks = blocks.filter { it.type != 4 && it.type != 1 }
        val hasCommentToWrite = existingCommentBlock != null || targetLyrics != null

        // Measure metadata size to optionally preserve clean padding if non-negative.
        val blockEntries = ArrayList<Pair<Int, Any>>() // Pair(type, FlacBlock or ByteArray)
        for (orig in retainedOriginalBlocks) {
            blockEntries.add(orig.type to orig)
        }
        if (hasCommentToWrite) {
            blockEntries.add(4 to newCommentPayload)
        }

        // Write prefix chunks directly to temp file without holding large PICTURE blocks in RAM.
        val tempFile = createSiblingTempFile(file, "flac")
        try {
            RandomAccessFile(file, "r").use { srcRaf ->
                FileOutputStream(tempFile).use { output ->
                    output.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
                    for (idx in blockEntries.indices) {
                        val (blockType, source) = blockEntries[idx]
                        val isLast = idx == blockEntries.lastIndex
                        val lastMask = if (isLast) 0x80 else 0x00
                        when (source) {
                            is FlacBlock -> {
                                writeFlacBlockHeader(output, blockType or lastMask, source.payloadSize)
                                copyRafRange(srcRaf, source.headerOffset + 4L, source.payloadSize.toLong(), output)
                            }
                            is ByteArray -> {
                                writeFlacBlockHeader(output, blockType or lastMask, source.size)
                                output.write(source)
                            }
                        }
                    }
                    copyRafRange(srcRaf, audioStart, fileLen - audioStart, output)
                    output.flush()
                    output.fd.sync()
                }
            }
            replaceOriginalWithTemp(tempFile, file)
            return WriteResult.Updated(targetLyrics)
        } finally {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
    }

    private fun writeFlacBlockHeader(output: FileOutputStream, firstByte: Int, size: Int) {
        output.write(firstByte and 0xFF)
        output.write((size ushr 16) and 0xFF)
        output.write((size ushr 8) and 0xFF)
        output.write(size and 0xFF)
    }

    // -------------------------------------------------------------------------
    // OGG Vorbis / Opus (OggS)
    // -------------------------------------------------------------------------

    private data class OggPageMeta(
        val offset: Long,
        val totalSize: Int,
        val headerType: Int,
        val granulePosition: Long,
        val bitstreamSerial: Int,
        val pageSequence: Int,
        val segmentTable: ByteArray,
        val payloadOffset: Long,
        val payloadSize: Int,
    )

    private fun writeOggLyrics(file: File, targetLyrics: String?): WriteResult {
        val fileLen = file.length()
        if (fileLen < 28L) return WriteResult.Failed("Invalid Ogg stream")

        val headerPages = ArrayList<OggPageMeta>()
        val packetBuffer = ByteArrayOutputStream()
        var collectingPacket = false
        var headerPacketsRead = 0
        var commentStartPageIdx = -1
        var commentEndPageIdx = -1
        var trailingPayloadAfterComment = ByteArray(0)
        var afterCommentOffset = -1L

        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            while (pos + 27L <= fileLen && headerPages.size < 128) {
                val page = readOggPageMeta(raf, pos, fileLen) ?: break
                val pageIdx = headerPages.size
                headerPages.add(page)

                val pagePayload = ByteArray(page.payloadSize)
                if (page.payloadSize > 0) {
                    raf.seek(page.payloadOffset)
                    raf.readFully(pagePayload)
                }

                var payloadCursor = 0
                for (seg in page.segmentTable) {
                    val segLen = seg.toInt() and 0xFF
                    if (headerPacketsRead == 1) {
                        if (!collectingPacket) {
                            collectingPacket = true
                            commentStartPageIdx = pageIdx
                        }
                        if (segLen > 0) {
                            packetBuffer.write(pagePayload, payloadCursor, segLen)
                        }
                    }
                    payloadCursor += segLen

                    if (segLen < 255) {
                        if (collectingPacket) {
                            commentEndPageIdx = pageIdx
                            collectingPacket = false
                            if (payloadCursor < pagePayload.size) {
                                trailingPayloadAfterComment = pagePayload.copyOfRange(payloadCursor, pagePayload.size)
                            }
                            headerPacketsRead++
                            break
                        }
                        headerPacketsRead++
                    }
                }

                pos += page.totalSize.toLong()
                if (commentEndPageIdx >= 0) {
                    afterCommentOffset = pos
                    break
                }
            }
        }

        if (commentStartPageIdx < 0 || commentEndPageIdx < commentStartPageIdx || afterCommentOffset < 0L) {
            return WriteResult.Failed("Could not locate OGG Vorbis/Opus comment packet")
        }

        val originalPacket = packetBuffer.toByteArray()
        val headerPrefix: ByteArray
        val includeFramingBit: Boolean
        when {
            originalPacket.size > 7 &&
                originalPacket[0] == 3.toByte() &&
                originalPacket.matchesAsciiAt(1, "vorbis") -> {
                headerPrefix = originalPacket.copyOfRange(0, 7)
                includeFramingBit = true
            }
            originalPacket.size > 8 &&
                originalPacket.matchesAsciiAt(0, "OpusTags") -> {
                headerPrefix = originalPacket.copyOfRange(0, 8)
                includeFramingBit = false
            }
            else -> return WriteResult.UnsupportedFormat("Unsupported OGG codec header")
        }

        val existingComments = originalPacket.copyOfRange(headerPrefix.size, originalPacket.size)
        val updatedComments = updateVorbisCommentPayload(
            existing = existingComments,
            targetLyrics = targetLyrics,
            includeFramingBit = includeFramingBit,
        )
        val newCommentPacket = headerPrefix + updatedComments

        val firstCommentPage = headerPages[commentStartPageIdx]
        val serial = firstCommentPage.bitstreamSerial
        var nextSequence = firstCommentPage.pageSequence

        // Build replacement Ogg pages for packet #2 (and any trailing packet if one shared commentEndPageIdx).
        val packetsToFrame = ArrayList<ByteArray>().apply {
            add(newCommentPacket)
            if (trailingPayloadAfterComment.isNotEmpty()) {
                add(trailingPayloadAfterComment)
            }
        }
        val replacementPages = buildOggPagesForPackets(
            packets = packetsToFrame,
            bitstreamSerial = serial,
            startPageSequence = nextSequence,
            lastPacketGranule = headerPages[commentEndPageIdx].granulePosition,
        )
        nextSequence += replacementPages.size
        val oldCommentPageCount = (commentEndPageIdx - commentStartPageIdx) + 1
        val pageCountChanged = replacementPages.size != oldCommentPageCount

        val tempFile = createSiblingTempFile(file, "ogg")
        try {
            RandomAccessFile(file, "r").use { srcRaf ->
                FileOutputStream(tempFile).use { output ->
                    // 1. Copy pages before comment packet untouched.
                    val prefixBytesEnd = firstCommentPage.offset
                    if (prefixBytesEnd > 0L) {
                        copyRafRange(srcRaf, 0L, prefixBytesEnd, output)
                    }
                    // 2. Write replacement comment page(s).
                    for (pageBytes in replacementPages) {
                        output.write(pageBytes)
                    }
                    // 3. Copy remaining pages; if page sequence count shifted, update pageSequence & Ogg CRC on trailing pages.
                    if (!pageCountChanged) {
                        copyRafRange(srcRaf, afterCommentOffset, fileLen - afterCommentOffset, output)
                    } else {
                        var streamPos = afterCommentOffset
                        var seq = nextSequence
                        while (streamPos + 27L <= fileLen) {
                            val pageMeta = readOggPageMeta(srcRaf, streamPos, fileLen)
                            if (pageMeta == null) {
                                // Copy trailing raw bytes if any
                                copyRafRange(srcRaf, streamPos, fileLen - streamPos, output)
                                break
                            }
                            val rawPage = ByteArray(pageMeta.totalSize)
                            srcRaf.seek(streamPos)
                            srcRaf.readFully(rawPage)
                            writeLittleEndianInt(rawPage, 18, seq++)
                            writeLittleEndianInt(rawPage, 22, 0)
                            val crc = computeOggCrc(rawPage)
                            writeLittleEndianInt(rawPage, 22, crc)
                            output.write(rawPage)
                            streamPos += pageMeta.totalSize.toLong()
                        }
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            replaceOriginalWithTemp(tempFile, file)
            return WriteResult.Updated(targetLyrics)
        } finally {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
    }

    private fun readOggPageMeta(raf: RandomAccessFile, offset: Long, fileLen: Long): OggPageMeta? {
        if (offset + 27L > fileLen) return null
        val hdr = ByteArray(27)
        raf.seek(offset)
        raf.readFully(hdr)
        if (hdr[0] != 'O'.code.toByte() ||
            hdr[1] != 'g'.code.toByte() ||
            hdr[2] != 'g'.code.toByte() ||
            hdr[3] != 'S'.code.toByte()
        ) {
            return null
        }
        val headerType = hdr[5].toInt() and 0xFF
        val granule = littleEndianLong(hdr, 6)
        val serial = littleEndianInt(hdr, 14)
        val seq = littleEndianInt(hdr, 18)
        val segCount = hdr[26].toInt() and 0xFF
        if (offset + 27L + segCount > fileLen) return null
        val segTable = ByteArray(segCount)
        if (segCount > 0) raf.readFully(segTable)
        val payloadSize = segTable.sumOf { it.toInt() and 0xFF }
        val totalSize = 27 + segCount + payloadSize
        if (offset + totalSize.toLong() > fileLen) return null
        return OggPageMeta(
            offset = offset,
            totalSize = totalSize,
            headerType = headerType,
            granulePosition = granule,
            bitstreamSerial = serial,
            pageSequence = seq,
            segmentTable = segTable,
            payloadOffset = offset + 27L + segCount,
            payloadSize = payloadSize,
        )
    }

    private fun buildOggPagesForPackets(
        packets: List<ByteArray>,
        bitstreamSerial: Int,
        startPageSequence: Int,
        lastPacketGranule: Long,
    ): List<ByteArray> {
        val result = ArrayList<ByteArray>()
        var seq = startPageSequence
        val maxPagePayload = 255 * 255 // 65025 bytes

        for ((packetIndex, packet) in packets.withIndex()) {
            var offset = 0
            var firstPageOfPacket = true
            val isLastPacket = packetIndex == packets.lastIndex
            do {
                val remaining = packet.size - offset
                val chunkLen = minOf(remaining, maxPagePayload)
                val isFinalChunkOfPacket = (offset + chunkLen) >= packet.size

                val segments = ArrayList<Int>(255)
                var segRemaining = chunkLen
                while (segRemaining >= 255) {
                    segments.add(255)
                    segRemaining -= 255
                }
                if (isFinalChunkOfPacket) {
                    // Terminating lace (< 255), including 0 when packet length is a multiple of 255.
                    segments.add(segRemaining)
                }

                val headerType = if (!firstPageOfPacket) 0x01 else 0x00
                val granule = if (isFinalChunkOfPacket) {
                    if (isLastPacket) lastPacketGranule else 0L
                } else {
                    -1L
                }

                val page = ByteArrayOutputStream(27 + segments.size + chunkLen)
                page.write("OggS".toByteArray(StandardCharsets.ISO_8859_1))
                page.write(0) // stream structure version
                page.write(headerType)
                page.write(littleEndianLongBytes(granule))
                page.write(littleEndianIntBytes(bitstreamSerial))
                page.write(littleEndianIntBytes(seq++))
                page.write(ByteArray(4)) // placeholder CRC
                page.write(segments.size)
                for (s in segments) page.write(s)
                if (chunkLen > 0) page.write(packet, offset, chunkLen)

                val pageBytes = page.toByteArray()
                val crc = computeOggCrc(pageBytes)
                writeLittleEndianInt(pageBytes, 22, crc)
                result.add(pageBytes)

                offset += chunkLen
                firstPageOfPacket = false
            } while (offset < packet.size)
        }
        return result
    }

    private fun computeOggCrc(page: ByteArray): Int {
        var crc = 0
        for (b in page) {
            val idx = ((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF
            crc = (crc shl 8) xor OGG_CRC_TABLE[idx]
        }
        return crc
    }

    // -------------------------------------------------------------------------
    // MP4 / M4A / AAC (©lyr atom inside moov/udta/meta/ilst)
    // -------------------------------------------------------------------------

    private fun writeMp4Lyrics(file: File, targetLyrics: String?): WriteResult {
        val fileLen = file.length()
        if (fileLen < 16L) return WriteResult.Failed("Invalid MP4 file")

        RandomAccessFile(file, "r").use { raf ->
            val moovBox = findChildBox(raf, 0L, fileLen, "moov")
                ?: return WriteResult.UnsupportedFormat("MP4 container missing moov atom")

            val udtaBox = findChildBox(raf, moovBox.contentStart, moovBox.end, "udta")
            val metaBox = udtaBox?.let { findChildBox(raf, it.contentStart, it.end, "meta") }
            val metaChildrenStart = metaBox?.let { resolveMetaChildrenStart(raf, it) }
            val ilstBox = if (metaBox != null && metaChildrenStart != null) {
                findChildBox(raf, metaChildrenStart, metaBox.end, "ilst")
            } else {
                null
            }
            val existingLyrBox = ilstBox?.let { findLyrBox(raf, it.contentStart, it.end) }

            val newLyrAtom = targetLyrics?.let(::buildMp4LyrAtom)

            if (targetLyrics == null && existingLyrBox == null) {
                return WriteResult.Updated(null)
            }

            // Determine splice site (offset..oldEnd), replacement bytes, and list of enclosing boxes to resize.
            val spliceStart: Long
            val spliceEnd: Long
            val replacementBytes: ByteArray
            val ancestorsToResize: List<Mp4Custom1AtomEditor.BoxHeader>

            when {
                existingLyrBox != null -> {
                    spliceStart = existingLyrBox.offset
                    spliceEnd = existingLyrBox.end
                    replacementBytes = newLyrAtom ?: ByteArray(0)
                    ancestorsToResize = listOfNotNull(ilstBox, metaBox, udtaBox, moovBox)
                }
                ilstBox != null && metaBox != null && udtaBox != null -> {
                    // Insert at end of ilst.
                    spliceStart = ilstBox.end
                    spliceEnd = ilstBox.end
                    replacementBytes = newLyrAtom!!
                    ancestorsToResize = listOf(ilstBox, metaBox, udtaBox, moovBox)
                }
                metaBox != null && udtaBox != null -> {
                    // Create ilst inside existing meta.
                    spliceStart = metaBox.end
                    spliceEnd = metaBox.end
                    replacementBytes = buildMp4Box("ilst".toByteArray(StandardCharsets.ISO_8859_1), newLyrAtom!!)
                    ancestorsToResize = listOf(metaBox, udtaBox, moovBox)
                }
                udtaBox != null -> {
                    // Create meta (FullBox + hdlr + ilst) inside existing udta.
                    spliceStart = udtaBox.end
                    spliceEnd = udtaBox.end
                    replacementBytes = buildMetaBoxWithLyr(newLyrAtom!!)
                    ancestorsToResize = listOf(udtaBox, moovBox)
                }
                else -> {
                    // Create udta (containing meta + hdlr + ilst + ©lyr) at end of moov.
                    spliceStart = moovBox.end
                    spliceEnd = moovBox.end
                    replacementBytes = buildMp4Box(
                        "udta".toByteArray(StandardCharsets.ISO_8859_1),
                        buildMetaBoxWithLyr(newLyrAtom!!),
                    )
                    ancestorsToResize = listOf(moovBox)
                }
            }

            val oldSpan = spliceEnd - spliceStart
            val delta = replacementBytes.size.toLong() - oldSpan

            // Validate ancestor size limits.
            for (ancestor in ancestorsToResize) {
                if (!ancestor.isSizeZero) {
                    val newSize = ancestor.size + delta
                    if (newSize < ancestor.headerSize) {
                        return WriteResult.Failed("MP4 box '${ancestor.type}' underflow ($newSize)")
                    }
                    if (!ancestor.isExtendedSize && newSize > 0xFFFFFFFFL) {
                        return WriteResult.Failed("MP4 box '${ancestor.type}' exceeds 32-bit size limit")
                    }
                }
            }

            val oldMoovEnd = moovBox.end
            val trailingFreeBox: Mp4Custom1AtomEditor.BoxHeader? = if (delta != 0L && oldMoovEnd + 8L <= fileLen) {
                val candidate = readMp4BoxHeader(raf, oldMoovEnd, fileLen)
                if (candidate != null &&
                    (candidate.type == "free" || candidate.type == "skip") &&
                    !candidate.isSizeZero
                ) {
                    val newFreeSize = candidate.size - delta
                    val fits = newFreeSize >= candidate.headerSize &&
                        (candidate.isExtendedSize || newFreeSize <= 0xFFFFFFFFL)
                    if (fits) candidate else null
                } else {
                    null
                }
            } else {
                null
            }

            val tempFile = createSiblingTempFile(file, "mp4")
            try {
                FileInputStream(file).use { input ->
                    FileOutputStream(tempFile).use { output ->
                        copyExactBytes(input, output, spliceStart)
                        if (replacementBytes.isNotEmpty()) {
                            output.write(replacementBytes)
                        }
                        if (oldSpan > 0L) {
                            skipExactBytes(input, oldSpan)
                        }
                        if (trailingFreeBox != null) {
                            val toFreeHeader = trailingFreeBox.offset - spliceEnd
                            if (toFreeHeader > 0L) {
                                copyExactBytes(input, output, toFreeHeader)
                            }
                            skipExactBytes(input, trailingFreeBox.headerSize.toLong())
                            val newFreeSize = trailingFreeBox.size - delta
                            writeMp4BoxHeaderBytes(output, trailingFreeBox, newFreeSize)
                            val oldFreePayload = trailingFreeBox.size - trailingFreeBox.headerSize
                            val newFreePayload = newFreeSize - trailingFreeBox.headerSize
                            if (oldFreePayload > 0L) {
                                skipExactBytes(input, oldFreePayload)
                            }
                            if (newFreePayload > 0L) {
                                writeZeroBytes(output, newFreePayload)
                            }
                        }
                        copyRemainingBytes(input, output)
                        output.flush()
                        output.fd.sync()
                    }
                }

                if (delta != 0L) {
                    RandomAccessFile(tempFile, "rw").use { outRaf ->
                        for (ancestor in ancestorsToResize) {
                            if (!ancestor.isSizeZero) {
                                writeMp4BoxSizeAt(outRaf, ancestor, ancestor.size + delta)
                            }
                        }
                        if (trailingFreeBox == null) {
                            val newMoovEnd = if (moovBox.isSizeZero) {
                                tempFile.length()
                            } else {
                                moovBox.offset + moovBox.size + delta
                            }
                            patchMp4ChunkOffsetsInMoov(
                                raf = outRaf,
                                moovOffset = moovBox.offset,
                                moovEnd = newMoovEnd,
                                oldMoovEnd = oldMoovEnd,
                                delta = delta,
                            )
                        }
                        outRaf.fd.sync()
                    }
                }

                replaceOriginalWithTemp(tempFile, file)
                return WriteResult.Updated(targetLyrics)
            } finally {
                if (tempFile.exists()) runCatching { tempFile.delete() }
            }
        }
    }

    private fun buildMp4LyrAtom(lyricsText: String): ByteArray {
        val textBytes = lyricsText.toByteArray(StandardCharsets.UTF_8)
        val dataPayload = ByteArrayOutputStream(8 + textBytes.size).apply {
            write(bigEndianIntBytes(1)) // type indicator: UTF-8
            write(bigEndianIntBytes(0)) // locale
            write(textBytes)
        }.toByteArray()
        val dataBox = buildMp4Box("data".toByteArray(StandardCharsets.ISO_8859_1), dataPayload)
        return buildMp4Box(MP4_LYR_ATOM, dataBox)
    }

    private fun buildMetaBoxWithLyr(lyrAtom: ByteArray): ByteArray {
        val hdlrPayload = ByteArrayOutputStream(25).apply {
            write(ByteArray(4)) // version/flags
            write(ByteArray(4)) // pre_defined
            write("mdir".toByteArray(StandardCharsets.ISO_8859_1))
            write("appl".toByteArray(StandardCharsets.ISO_8859_1))
            write(ByteArray(12)) // reserved (8 bytes) + null-terminated name (at least 1 byte; 4 bytes keeps alignment clean)
        }.toByteArray()
        val hdlrBox = buildMp4Box("hdlr".toByteArray(StandardCharsets.ISO_8859_1), hdlrPayload)
        val ilstBox = buildMp4Box("ilst".toByteArray(StandardCharsets.ISO_8859_1), lyrAtom)
        val metaPayload = ByteArrayOutputStream(4 + hdlrBox.size + ilstBox.size).apply {
            write(ByteArray(4)) // FullBox version + flags
            write(hdlrBox)
            write(ilstBox)
        }.toByteArray()
        return buildMp4Box("meta".toByteArray(StandardCharsets.ISO_8859_1), metaPayload)
    }

    private fun buildMp4Box(type: ByteArray, payload: ByteArray): ByteArray =
        ByteArrayOutputStream(8 + payload.size).apply {
            write(bigEndianIntBytes(8 + payload.size))
            write(type)
            write(payload)
        }.toByteArray()

    private fun readMp4BoxHeader(
        raf: RandomAccessFile,
        offset: Long,
        parentEnd: Long,
    ): Mp4Custom1AtomEditor.BoxHeader? {
        if (offset < 0L || offset + 8L > parentEnd) return null
        raf.seek(offset)
        val rawSize = raf.readInt().toLong() and 0xFFFFFFFFL
        val typeBytes = ByteArray(4)
        raf.readFully(typeBytes)
        // Accept standard printable ASCII 4CC plus QuickTime/iTunes © (0xA9) prefix atoms (©lyr, ©nam, etc.).
        if (typeBytes.any { b ->
                val c = b.toInt() and 0xFF
                c !in 0x20..0x7E && c != 0xA9
            }
        ) {
            return null
        }
        val type = String(typeBytes, StandardCharsets.ISO_8859_1)

        val headerSize: Int
        val size: Long
        val isExtended: Boolean
        val isSizeZero: Boolean
        when (rawSize) {
            0L -> {
                headerSize = 8
                size = parentEnd - offset
                isExtended = false
                isSizeZero = true
            }
            1L -> {
                if (offset + 16L > parentEnd) return null
                headerSize = 16
                size = raf.readLong()
                isExtended = true
                isSizeZero = false
            }
            else -> {
                headerSize = 8
                size = rawSize
                isExtended = false
                isSizeZero = false
            }
        }
        if (size < headerSize || offset + size > parentEnd) return null
        return Mp4Custom1AtomEditor.BoxHeader(
            offset = offset,
            type = type,
            headerSize = headerSize,
            size = size,
            isExtendedSize = isExtended,
            isSizeZero = isSizeZero,
        )
    }

    private fun findLyrBox(
        raf: RandomAccessFile,
        startOffset: Long,
        endOffset: Long,
    ): Mp4Custom1AtomEditor.BoxHeader? {
        var pos = startOffset
        while (pos + 8L <= endOffset) {
            val box = readMp4BoxHeader(raf, pos, endOffset) ?: return null
            if (isLyrBoxType(raf, box)) return box
            pos = box.end
        }
        return null
    }

    private fun isLyrBoxType(raf: RandomAccessFile, box: Mp4Custom1AtomEditor.BoxHeader): Boolean {
        val buf = ByteArray(4)
        raf.seek(box.offset + 4L)
        raf.readFully(buf)
        return buf.contentEquals(MP4_LYR_ATOM)
    }

    private fun findChildBox(
        raf: RandomAccessFile,
        startOffset: Long,
        endOffset: Long,
        targetType: String,
    ): Mp4Custom1AtomEditor.BoxHeader? {
        var pos = startOffset
        while (pos + 8L <= endOffset) {
            val box = readMp4BoxHeader(raf, pos, endOffset) ?: return null
            if (box.type == targetType) return box
            pos = box.end
        }
        return null
    }

    private fun resolveMetaChildrenStart(
        raf: RandomAccessFile,
        metaBox: Mp4Custom1AtomEditor.BoxHeader,
    ): Long {
        val base = metaBox.contentStart
        if (base + 12L <= metaBox.end) {
            raf.seek(base)
            val versionFlags = raf.readInt()
            if (versionFlags == 0) return base + 4L
            val typeAt4 = ByteArray(4).also {
                raf.seek(base + 4L)
                raf.readFully(it)
            }.let { String(it, StandardCharsets.US_ASCII) }
            if (typeAt4 in KNOWN_META_CHILD_TYPES) return base
            val typeAt8 = ByteArray(4).also {
                raf.seek(base + 8L)
                raf.readFully(it)
            }.let { String(it, StandardCharsets.US_ASCII) }
            if (typeAt8 in KNOWN_META_CHILD_TYPES) return base + 4L
        }
        return (base + 4L).coerceAtMost(metaBox.end)
    }

    private fun patchMp4ChunkOffsetsInMoov(
        raf: RandomAccessFile,
        moovOffset: Long,
        moovEnd: Long,
        oldMoovEnd: Long,
        delta: Long,
    ) {
        val moovHeader = readMp4BoxHeader(raf, moovOffset, moovEnd) ?: return
        patchMp4ChunkOffsetsRecursive(
            raf = raf,
            startOffset = moovHeader.contentStart,
            endOffset = moovEnd,
            oldMoovEnd = oldMoovEnd,
            delta = delta,
        )
    }

    private fun patchMp4ChunkOffsetsRecursive(
        raf: RandomAccessFile,
        startOffset: Long,
        endOffset: Long,
        oldMoovEnd: Long,
        delta: Long,
    ) {
        var pos = startOffset
        while (pos + 8L <= endOffset) {
            val box = readMp4BoxHeader(raf, pos, endOffset) ?: break
            when (box.type) {
                "trak", "mdia", "minf", "stbl" -> {
                    patchMp4ChunkOffsetsRecursive(raf, box.contentStart, box.end, oldMoovEnd, delta)
                }
                "stco" -> {
                    val bodyStart = box.contentStart
                    if (bodyStart + 8L <= box.end) {
                        raf.seek(bodyStart + 4L)
                        val entryCount = raf.readInt().toLong() and 0xFFFFFFFFL
                        val tableStart = bodyStart + 8L
                        if (tableStart + entryCount * 4L <= box.end) {
                            for (i in 0L until entryCount) {
                                val entryPos = tableStart + i * 4L
                                raf.seek(entryPos)
                                val chunkOffset = raf.readInt().toLong() and 0xFFFFFFFFL
                                if (chunkOffset >= oldMoovEnd) {
                                    val updated = chunkOffset + delta
                                    if (updated in 0L..0xFFFFFFFFL) {
                                        raf.seek(entryPos)
                                        raf.writeInt(updated.toInt())
                                    }
                                }
                            }
                        }
                    }
                }
                "co64" -> {
                    val bodyStart = box.contentStart
                    if (bodyStart + 8L <= box.end) {
                        raf.seek(bodyStart + 4L)
                        val entryCount = raf.readInt().toLong() and 0xFFFFFFFFL
                        val tableStart = bodyStart + 8L
                        if (tableStart + entryCount * 8L <= box.end) {
                            for (i in 0L until entryCount) {
                                val entryPos = tableStart + i * 8L
                                raf.seek(entryPos)
                                val chunkOffset = raf.readLong()
                                if (chunkOffset >= oldMoovEnd) {
                                    val updated = chunkOffset + delta
                                    if (updated >= 0L) {
                                        raf.seek(entryPos)
                                        raf.writeLong(updated)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            pos = box.end
        }
    }

    private fun writeMp4BoxSizeAt(
        raf: RandomAccessFile,
        box: Mp4Custom1AtomEditor.BoxHeader,
        newSize: Long,
    ) {
        if (box.isExtendedSize) {
            raf.seek(box.offset + 8L)
            raf.writeLong(newSize)
        } else {
            raf.seek(box.offset)
            raf.writeInt(newSize.toInt())
        }
    }

    private fun writeMp4BoxHeaderBytes(
        output: FileOutputStream,
        box: Mp4Custom1AtomEditor.BoxHeader,
        newSize: Long,
    ) {
        val header = ByteArray(box.headerSize)
        if (box.isExtendedSize) {
            header[3] = 1
            for (i in 0 until 4) header[4 + i] = box.type[i].code.toByte()
            for (i in 0 until 8) header[8 + i] = ((newSize ushr ((7 - i) * 8)) and 0xFFL).toByte()
        } else {
            val s = newSize.toInt()
            header[0] = ((s ushr 24) and 0xFF).toByte()
            header[1] = ((s ushr 16) and 0xFF).toByte()
            header[2] = ((s ushr 8) and 0xFF).toByte()
            header[3] = (s and 0xFF).toByte()
            for (i in 0 until 4) header[4 + i] = box.type[i].code.toByte()
        }
        output.write(header)
    }

    // -------------------------------------------------------------------------
    // Shared VorbisComment updater (FLAC & OGG)
    // -------------------------------------------------------------------------

    private fun updateVorbisCommentPayload(
        existing: ByteArray?,
        targetLyrics: String?,
        includeFramingBit: Boolean,
    ): ByteArray {
        var vendorBytes = "vplayer".toByteArray(StandardCharsets.UTF_8)
        val retainedComments = ArrayList<ByteArray>()

        if (existing != null && existing.size >= 8) {
            var pos = 0
            val vendorLen = littleEndianInt(existing, pos)
            pos += 4
            if (vendorLen in 0..(existing.size - pos - 4)) {
                vendorBytes = existing.copyOfRange(pos, pos + vendorLen)
                pos += vendorLen
                val count = littleEndianInt(existing, pos).coerceIn(0, 4096)
                pos += 4
                for (i in 0 until count) {
                    if (pos + 4 > existing.size) break
                    val len = littleEndianInt(existing, pos)
                    pos += 4
                    if (len < 0 || pos + len > existing.size) break
                    val rawComment = existing.copyOfRange(pos, pos + len)
                    pos += len
                    val commentStr = String(rawComment, StandardCharsets.UTF_8)
                    val eq = commentStr.indexOf('=')
                    val key = if (eq > 0) commentStr.substring(0, eq).trim().uppercase(Locale.ROOT) else ""
                    if (key !in LYRICS_KEYS) {
                        retainedComments.add(rawComment)
                    }
                }
            }
        }

        if (targetLyrics != null) {
            retainedComments.add("LYRICS=$targetLyrics".toByteArray(StandardCharsets.UTF_8))
        }

        val out = ByteArrayOutputStream()
        out.write(littleEndianIntBytes(vendorBytes.size))
        out.write(vendorBytes)
        out.write(littleEndianIntBytes(retainedComments.size))
        for (comment in retainedComments) {
            out.write(littleEndianIntBytes(comment.size))
            out.write(comment)
        }
        if (includeFramingBit) {
            out.write(1)
        }
        return out.toByteArray()
    }

    // -------------------------------------------------------------------------
    // File & byte helpers
    // -------------------------------------------------------------------------

    private fun rewriteFileTail(file: File, newPrefix: ByteArray, tailStartOffset: Long) {
        val tempFile = createSiblingTempFile(file, "id3")
        val tailLength = (file.length() - tailStartOffset).coerceAtLeast(0L)
        try {
            RandomAccessFile(file, "r").use { srcRaf ->
                FileOutputStream(tempFile).use { output ->
                    output.write(newPrefix)
                    if (tailLength > 0L) {
                        copyRafRange(srcRaf, tailStartOffset, tailLength, output)
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            replaceOriginalWithTemp(tempFile, file)
        } finally {
            if (tempFile.exists()) runCatching { tempFile.delete() }
        }
    }

    private fun createSiblingTempFile(target: File, tag: String): File {
        val parent = target.parentFile ?: target.absoluteFile.parentFile
        return File(parent, ".${target.name}.${tag}_${System.nanoTime()}.tmp")
    }

    private fun replaceOriginalWithTemp(tempFile: File, target: File) {
        if (!tempFile.renameTo(target)) {
            FileInputStream(tempFile).use { input ->
                FileOutputStream(target, false).use { output ->
                    copyRemainingBytes(input, output)
                    output.flush()
                    output.fd.sync()
                }
            }
        }
    }

    private fun copyRafRange(
        raf: RandomAccessFile,
        startOffset: Long,
        count: Long,
        output: FileOutputStream,
    ) {
        if (count <= 0L) return
        raf.seek(startOffset)
        var remaining = count
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = raf.read(buffer, 0, toRead)
            if (read <= 0) throw IllegalStateException("Unexpected EOF copying range ($remaining remaining)")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun copyExactBytes(input: FileInputStream, output: FileOutputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) throw IllegalStateException("Unexpected EOF copying bytes ($remaining remaining)")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun skipExactBytes(input: FileInputStream, count: Long) {
        var remaining = count
        val discard = ByteArray(COPY_BUFFER_SIZE)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(discard, 0, minOf(remaining, discard.size.toLong()).toInt())
                if (read <= 0) throw IllegalStateException("Unexpected EOF skipping bytes ($remaining remaining)")
                remaining -= read
            }
        }
    }

    private fun writeZeroBytes(output: FileOutputStream, count: Long) {
        var remaining = count
        val zeros = ByteArray(COPY_BUFFER_SIZE)
        while (remaining > 0L) {
            val toWrite = minOf(remaining, zeros.size.toLong()).toInt()
            output.write(zeros, 0, toWrite)
            remaining -= toWrite
        }
    }

    private fun copyRemainingBytes(input: FileInputStream, output: FileOutputStream) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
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

    private fun id3Charset(encoding: Int) = when (encoding) {
        1 -> StandardCharsets.UTF_16
        2 -> StandardCharsets.UTF_16BE
        3 -> StandardCharsets.UTF_8
        else -> StandardCharsets.ISO_8859_1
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

    private fun syncSafeInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun writeSyncSafeInt(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = ((value ushr 21) and 0x7F).toByte()
        dest[offset + 1] = ((value ushr 14) and 0x7F).toByte()
        dest[offset + 2] = ((value ushr 7) and 0x7F).toByte()
        dest[offset + 3] = (value and 0x7F).toByte()
    }

    private fun threeByteBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)

    private fun bigEndianUInt(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)

    private fun bigEndianIntBytes(value: Int): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte(),
    )

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun writeLittleEndianInt(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun littleEndianIntBytes(value: Int): ByteArray = ByteArray(4).also {
        writeLittleEndianInt(it, 0, value)
    }

    private fun littleEndianLong(bytes: ByteArray, offset: Int): Long {
        var r = 0L
        for (i in 0 until 8) {
            r = r or ((bytes[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return r
    }

    private fun littleEndianLongBytes(value: Long): ByteArray = ByteArray(8).apply {
        for (i in 0 until 8) {
            this[i] = ((value ushr (i * 8)) and 0xFFL).toByte()
        }
    }

    private fun ByteArray.matchesAsciiAt(offset: Int, text: String): Boolean {
        if (offset + text.length > size) return false
        for (i in text.indices) {
            if (this[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }
}
