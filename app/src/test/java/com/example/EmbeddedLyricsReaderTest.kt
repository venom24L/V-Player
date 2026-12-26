package com.example

import com.vplayer.core.data.local.lyrics.EmbeddedLyricsReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EmbeddedLyricsReaderTest {

    @Test
    fun readsId3v23UsltAfterLargeApicFrameOver512Kb() {
        val lyrics = "[00:01.00]After big cover\n[00:05.00]Second line"
        val apicPayload = ByteArray(700 * 1024) { 0x42 }
        val usltPayload = ByteArrayOutputStream().apply {
            write(3) // UTF-8
            write("eng".toByteArray(Charsets.ISO_8859_1))
            write(0) // empty description terminator
            write(lyrics.toByteArray(Charsets.UTF_8))
        }.toByteArray()

        val tagBody = ByteArrayOutputStream().apply {
            writeId3v23Frame("APIC", apicPayload)
            writeId3v23Frame("USLT", usltPayload)
        }.toByteArray()

        val fileBytes = ByteArrayOutputStream().apply {
            writeId3Header(majorVersion = 3, flags = 0, tagSize = tagBody.size)
            write(tagBody)
        }.toByteArray()

        assertEquals(lyrics, EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(fileBytes)))
    }

    @Test
    fun readsId3v22UltFrame() {
        val lyrics = "Legacy ID3v2.2 lyrics"
        val ultPayload = ByteArrayOutputStream().apply {
            write(0) // ISO-8859-1
            write("eng".toByteArray(Charsets.ISO_8859_1))
            write(0)
            write(lyrics.toByteArray(Charsets.ISO_8859_1))
        }.toByteArray()

        val tagBody = ByteArrayOutputStream().apply {
            write("ULT".toByteArray(Charsets.ISO_8859_1))
            write((ultPayload.size shr 16) and 0xFF)
            write((ultPayload.size shr 8) and 0xFF)
            write(ultPayload.size and 0xFF)
            write(ultPayload)
        }.toByteArray()

        val fileBytes = ByteArrayOutputStream().apply {
            writeId3Header(majorVersion = 2, flags = 0, tagSize = tagBody.size)
            write(tagBody)
        }.toByteArray()

        assertEquals(lyrics, EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(fileBytes)))
    }

    @Test
    fun readsId3v24TxxxLyricsWithExtendedHeader() {
        val lyrics = "[00:02.00]TXXX synced lyrics"
        val txxxPayload = ByteArrayOutputStream().apply {
            write(3) // UTF-8
            write("LYRICS".toByteArray(Charsets.UTF_8))
            write(0)
            write(lyrics.toByteArray(Charsets.UTF_8))
        }.toByteArray()

        // ID3v2.4 extended header: syncsafe size (includes its own 4 bytes) = 6
        val extHeader = byteArrayOf(0, 0, 0, 6, 1, 0)
        val tagBody = ByteArrayOutputStream().apply {
            write(extHeader)
            writeId3v24Frame("TXXX", txxxPayload)
        }.toByteArray()

        val fileBytes = ByteArrayOutputStream().apply {
            writeId3Header(majorVersion = 4, flags = 0x40, tagSize = tagBody.size)
            write(tagBody)
        }.toByteArray()

        assertEquals(lyrics, EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(fileBytes)))
    }

    @Test
    fun readsId3v23SyltFrameAsLrcTimestamps() {
        val syltPayload = ByteArrayOutputStream().apply {
            write(3) // UTF-8
            write("eng".toByteArray(Charsets.ISO_8859_1))
            write(2) // milliseconds
            write(1) // content type: lyrics
            write(0) // empty description terminator
            write("First line".toByteArray(Charsets.UTF_8))
            write(0)
            writeBigEndianInt(1500)
            write("Second line".toByteArray(Charsets.UTF_8))
            write(0)
            writeBigEndianInt(65250)
        }.toByteArray()

        val tagBody = ByteArrayOutputStream().apply {
            writeId3v23Frame("SYLT", syltPayload)
        }.toByteArray()

        val fileBytes = ByteArrayOutputStream().apply {
            writeId3Header(majorVersion = 3, flags = 0, tagSize = tagBody.size)
            write(tagBody)
        }.toByteArray()

        assertEquals(
            "[00:01.500]First line\n[01:05.250]Second line",
            EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(fileBytes)),
        )
    }

    @Test
    fun readsFlacVorbisLyricsAfterLargePictureBlock() {
        val lyrics = "[00:03.00]FLAC lyrics after cover"
        val pictureSize = 650 * 1024
        val vorbisPayload = buildVorbisComment(listOf("ARTIST=Test", "LYRICS=$lyrics"))

        val fileBytes = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.ISO_8859_1))
            // Block type 6 = PICTURE (not last)
            write(6)
            write((pictureSize shr 16) and 0xFF)
            write((pictureSize shr 8) and 0xFF)
            write(pictureSize and 0xFF)
            write(ByteArray(pictureSize))
            // Block type 4 = VORBIS_COMMENT (last)
            write(0x80 or 4)
            write((vorbisPayload.size shr 16) and 0xFF)
            write((vorbisPayload.size shr 8) and 0xFF)
            write(vorbisPayload.size and 0xFF)
            write(vorbisPayload)
        }.toByteArray()

        assertEquals(lyrics, EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(fileBytes)))
    }

    @Test
    fun readsMp4M4aCopyrightLyrAtom() {
        val lyrics = "[00:04.00]M4A lyrics"
        val dataPayload = ByteArrayOutputStream().apply {
            writeBigEndianInt(1) // UTF-8
            writeBigEndianInt(0) // locale
            write(lyrics.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        val dataBox = buildMp4Box("data".toByteArray(Charsets.ISO_8859_1), dataPayload)
        val lyrBox = buildMp4Box(
            byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()),
            dataBox,
        )
        val ilstBox = buildMp4Box("ilst".toByteArray(Charsets.ISO_8859_1), lyrBox)
        val metaPayload = ByteArrayOutputStream().apply {
            writeBigEndianInt(0) // FullBox version + flags
            write(ilstBox)
        }.toByteArray()
        val metaBox = buildMp4Box("meta".toByteArray(Charsets.ISO_8859_1), metaPayload)
        val udtaBox = buildMp4Box("udta".toByteArray(Charsets.ISO_8859_1), metaBox)
        val moovBox = buildMp4Box("moov".toByteArray(Charsets.ISO_8859_1), udtaBox)
        val ftypBox = buildMp4Box("ftyp".toByteArray(Charsets.ISO_8859_1), "M4A ".toByteArray(Charsets.ISO_8859_1))

        val fileBytes = ByteArrayOutputStream().apply {
            write(ftypBox)
            write(moovBox)
        }.toByteArray()

        assertEquals(lyrics, EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(fileBytes)))
    }

    @Test
    fun readsOggOpusCommentLyrics() {
        val lyrics = "Opus embedded lyrics"
        val idPacket = "OpusHead".toByteArray(Charsets.ISO_8859_1) + ByteArray(11)
        val commentPacket = ByteArrayOutputStream().apply {
            write("OpusTags".toByteArray(Charsets.ISO_8859_1))
            write(buildVorbisComment(listOf("UNSYNCEDLYRICS=$lyrics")))
        }.toByteArray()

        val fileBytes = ByteArrayOutputStream().apply {
            write(buildOggPage(idPacket))
            write(buildOggPage(commentPacket))
        }.toByteArray()

        assertEquals(lyrics, EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(fileBytes)))
    }

    @Test
    fun returnsNullForNonAudioBytes() {
        assertNull(EmbeddedLyricsReader.readEmbeddedLyrics(ByteArrayInputStream(byteArrayOf(0, 1, 2, 3, 4, 5))))
    }

    private fun ByteArrayOutputStream.writeId3Header(majorVersion: Int, flags: Int, tagSize: Int) {
        write("ID3".toByteArray(Charsets.ISO_8859_1))
        write(majorVersion)
        write(0)
        write(flags)
        writeSyncSafeInt(tagSize)
    }

    private fun ByteArrayOutputStream.writeId3v23Frame(id: String, payload: ByteArray) {
        write(id.toByteArray(Charsets.ISO_8859_1))
        writeBigEndianInt(payload.size)
        write(0); write(0)
        write(payload)
    }

    private fun ByteArrayOutputStream.writeId3v24Frame(id: String, payload: ByteArray) {
        write(id.toByteArray(Charsets.ISO_8859_1))
        writeSyncSafeInt(payload.size)
        write(0); write(0)
        write(payload)
    }

    private fun ByteArrayOutputStream.writeSyncSafeInt(value: Int) {
        write((value shr 21) and 0x7F)
        write((value shr 14) and 0x7F)
        write((value shr 7) and 0x7F)
        write(value and 0x7F)
    }

    private fun ByteArrayOutputStream.writeBigEndianInt(value: Int) {
        write((value shr 24) and 0xFF)
        write((value shr 16) and 0xFF)
        write((value shr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun buildVorbisComment(comments: List<String>): ByteArray {
        val vendor = "vplayer".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(littleEndianBytes(vendor.size))
        out.write(vendor)
        out.write(littleEndianBytes(comments.size))
        for (c in comments) {
            val bytes = c.toByteArray(Charsets.UTF_8)
            out.write(littleEndianBytes(bytes.size))
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun littleEndianBytes(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun buildMp4Box(type: ByteArray, payload: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            writeBigEndianInt(8 + payload.size)
            write(type)
            write(payload)
        }.toByteArray()

    private fun buildOggPage(packet: ByteArray): ByteArray {
        val segments = mutableListOf<Int>()
        var remaining = packet.size
        while (remaining >= 255) {
            segments.add(255)
            remaining -= 255
        }
        segments.add(remaining)
        return ByteArrayOutputStream().apply {
            write("OggS".toByteArray(Charsets.ISO_8859_1))
            write(0) // version
            write(0) // header type
            write(ByteArray(8)) // granule
            write(ByteArray(4)) // serial
            write(ByteArray(4)) // seq
            write(ByteArray(4)) // crc
            write(segments.size)
            segments.forEach { write(it) }
            write(packet)
        }.toByteArray()
    }
}
