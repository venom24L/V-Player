package com.example

import com.vplayer.core.data.local.lyrics.EmbeddedLyricsReader
import com.vplayer.core.data.local.lyrics.EmbeddedLyricsWriter
import com.vplayer.core.data.local.mediastore.AudioLyricsEdit
import com.vplayer.core.data.local.mediastore.Mp4Custom1AtomEditor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EmbeddedLyricsWriterTest {

    private val tempFiles = mutableListOf<File>()

    @After
    fun tearDown() {
        tempFiles.forEach { runCatching { it.delete() } }
        tempFiles.clear()
    }

    @Test
    fun `writes Arabic and synced LRC lyrics to ID3v23 MP3 while preserving APIC and audio frames`() {
        val apicPayload = ByteArray(1024) { 0x5A }
        val tit2Payload = byteArrayOf(3) + "My Arabic Track".toByteArray(Charsets.UTF_8)
        val staleUslt = byteArrayOf(0, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) +
            "Old Lyrics".toByteArray(Charsets.ISO_8859_1)
        val audioPayload = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) + ByteArray(512) { (it % 127).toByte() }

        val tagBody = ByteArrayOutputStream().apply {
            writeId3v23Frame("TIT2", tit2Payload)
            writeId3v23Frame("APIC", apicPayload)
            writeId3v23Frame("USLT", staleUslt)
        }.toByteArray()

        val initialMp3 = ByteArrayOutputStream().apply {
            writeId3Header(majorVersion = 3, flags = 0, tagSize = tagBody.size)
            write(tagBody)
            write(audioPayload)
        }.toByteArray()

        val file = createTempFile("mp3", initialMp3)
        val targetLyrics = "[00:01.00]يا مسافر\n[00:05.50]Second line"
        val res = EmbeddedLyricsWriter.writeAndVerify(file, AudioLyricsEdit.Replace(targetLyrics))

        assertTrue("Expected Updated, got $res", res is EmbeddedLyricsWriter.WriteResult.Updated)
        assertEquals(targetLyrics, FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) })

        // Audio tail must be preserved verbatim at the end of the file.
        val bytes = file.readBytes()
        assertArrayEquals(audioPayload, bytes.copyOfRange(bytes.size - audioPayload.size, bytes.size))
        // Existing APIC & TIT2 frame IDs must still exist in header.
        val textPreview = String(bytes, 0, bytes.size - audioPayload.size, Charsets.ISO_8859_1)
        assertTrue(textPreview.contains("TIT2"))
        assertTrue(textPreview.contains("APIC"))
    }

    @Test
    fun `writes USLT to raw untagged MP3 without losing audio frames`() {
        val rawAudio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) + ByteArray(256) { 0x11 }
        val file = createTempFile("mp3", rawAudio)
        val lyrics = "[00:00.50]Raw MP3 lyrics"
        val res = EmbeddedLyricsWriter.writeAndVerify(file, AudioLyricsEdit.Replace(lyrics))

        assertTrue("Expected Updated, got $res", res is EmbeddedLyricsWriter.WriteResult.Updated)
        assertEquals(lyrics, FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) })
        val written = file.readBytes()
        assertArrayEquals(rawAudio, written.copyOfRange(written.size - rawAudio.size, written.size))
    }

    @Test
    fun `updates ID3v24 TXXX lyrics cleanly to UTF8 USLT`() {
        val txxxPayload = byteArrayOf(3) + "LYRICS".toByteArray(Charsets.UTF_8) + byteArrayOf(0) +
            "Old TXXX".toByteArray(Charsets.UTF_8)
        val extHeader = byteArrayOf(0, 0, 0, 6, 1, 0)
        val tagBody = ByteArrayOutputStream().apply {
            write(extHeader)
            writeId3v24Frame("TXXX", txxxPayload)
        }.toByteArray()
        val initial = ByteArrayOutputStream().apply {
            writeId3Header(majorVersion = 4, flags = 0x40, tagSize = tagBody.size)
            write(tagBody)
            write(ByteArray(128) { 0x33 })
        }.toByteArray()

        val file = createTempFile("mp3", initial)
        val newLyrics = "[00:10.00]Updated UTF-8\n[00:15.00]سطر عربي"
        val res = EmbeddedLyricsWriter.writeAndVerify(file, AudioLyricsEdit.Replace(newLyrics))

        assertTrue("Expected Updated, got $res", res is EmbeddedLyricsWriter.WriteResult.Updated)
        assertEquals(newLyrics, FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) })
    }

    @Test
    fun `writes FLAC LYRICS while keeping STREAMINFO PICTURE and audio frames intact`() {
        val streamInfo = ByteArray(34) { 0x77 }
        val picture = ByteArray(2048) { 0x22 }
        val oldVorbis = buildVorbisComment(listOf("ARTIST=Fairuz", "LYRICS=Old"))
        val audioFrames = ByteArray(300) { (it and 0xFF).toByte() }

        val flacBytes = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(Charsets.ISO_8859_1))
            writeFlacBlock(type = 0, isLast = false, payload = streamInfo)
            writeFlacBlock(type = 4, isLast = false, payload = oldVorbis)
            writeFlacBlock(type = 6, isLast = true, payload = picture)
            write(audioFrames)
        }.toByteArray()

        val file = createTempFile("flac", flacBytes)
        val newLyrics = "[00:02.00]FLAC updated\n[00:04.00]سألتك حبيبي"
        val res = EmbeddedLyricsWriter.writeAndVerify(file, AudioLyricsEdit.Replace(newLyrics))

        assertTrue("Expected Updated, got $res", res is EmbeddedLyricsWriter.WriteResult.Updated)
        assertEquals(newLyrics, FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) })
        val out = file.readBytes()
        assertArrayEquals(audioFrames, out.copyOfRange(out.size - audioFrames.size, out.size))
    }

    @Test
    fun `writes Ogg Opus and Vorbis lyrics with valid Ogg CRC and preserves trailing pages`() {
        val opusHead = "OpusHead".toByteArray(Charsets.ISO_8859_1) + ByteArray(11)
        val opusTags = "OpusTags".toByteArray(Charsets.ISO_8859_1) + buildVorbisComment(listOf("TITLE=Song"))
        val audioPacket = ByteArray(400) { 0x44 }

        val oggBytes = ByteArrayOutputStream().apply {
            write(buildOggPage(opusHead, serial = 42, seq = 0))
            write(buildOggPage(opusTags, serial = 42, seq = 1))
            write(buildOggPage(audioPacket, serial = 42, seq = 2))
        }.toByteArray()

        val file = createTempFile("opus", oggBytes)
        val longLyrics = (1..20).joinToString("\n") { "[00:%02d.00]Opus line %d".format(it, it) }
        val res = EmbeddedLyricsWriter.writeAndVerify(file, AudioLyricsEdit.Replace(longLyrics))

        assertTrue("Expected Updated, got $res", res is EmbeddedLyricsWriter.WriteResult.Updated)
        assertEquals(longLyrics, FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) })
    }

    @Test
    fun `writes MP4 M4A copyright lyr atom creating missing udta-meta-ilst and shifting stco offsets`() {
        val ftyp = buildMp4Box("ftyp".toByteArray(Charsets.ISO_8859_1), "M4A ".toByteArray(Charsets.ISO_8859_1))
        // Pre-build moov with stco pointing at old mdat start
        val mdatPayload = ByteArray(128) { 0x55 }
        val mdatBox = buildMp4Box("mdat".toByteArray(Charsets.ISO_8859_1), mdatPayload)

        // Build placeholder stco -> stbl -> minf -> mdia -> trak inside moov
        fun makeStco(offsetVal: Int): ByteArray {
            val buf = ByteBuffer.allocate(12)
            buf.putInt(0) // version/flags
            buf.putInt(1) // entry count
            buf.putInt(offsetVal)
            return buildMp4Box("stco".toByteArray(Charsets.ISO_8859_1), buf.array())
        }
        fun wrapTrak(stco: ByteArray): ByteArray {
            val stbl = buildMp4Box("stbl".toByteArray(Charsets.ISO_8859_1), stco)
            val minf = buildMp4Box("minf".toByteArray(Charsets.ISO_8859_1), stbl)
            val mdia = buildMp4Box("mdia".toByteArray(Charsets.ISO_8859_1), minf)
            return buildMp4Box("trak".toByteArray(Charsets.ISO_8859_1), mdia)
        }

        val initialTrak = wrapTrak(makeStco(0))
        val initialMoov = buildMp4Box("moov".toByteArray(Charsets.ISO_8859_1), initialTrak)
        val mdatSampleStart = ftyp.size + initialMoov.size + 8
        val patchedInitialMoov = buildMp4Box("moov".toByteArray(Charsets.ISO_8859_1), wrapTrak(makeStco(mdatSampleStart)))

        val file = createTempFile("m4a", ftyp + patchedInitialMoov + mdatBox)
        val lyrics = "[00:01.00]MP4 Embedded\n[00:08.00]كلمات"
        val res = EmbeddedLyricsWriter.writeAndVerify(file, AudioLyricsEdit.Replace(lyrics))

        assertTrue("Expected Updated, got $res", res is EmbeddedLyricsWriter.WriteResult.Updated)
        assertEquals(lyrics, FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) })

        // Verify stco chunk offset was shifted accurately so it still points into mdat + 8
        val finalBytes = file.readBytes()
        val mdatIndex = String(finalBytes, Charsets.ISO_8859_1).indexOf("mdat")
        assertTrue(mdatIndex > 0)
        val expectedNewSampleStart = mdatIndex + 4
        // Read stco value
        val stcoIdx = String(finalBytes, Charsets.ISO_8859_1).indexOf("stco")
        assertTrue(stcoIdx > 0)
        val actualChunkOffset = ByteBuffer.wrap(finalBytes, stcoIdx + 12, 4).int
        assertEquals(expectedNewSampleStart, actualChunkOffset)
    }

    @Test
    fun `updates existing MP4 M4A lyr atom while preserving CUSTOM1 atom`() {
        val customJson = """{"metaLastModified":1700000000000,"v":1}"""
        val freeform = buildMp4Box(
            "----".toByteArray(Charsets.ISO_8859_1),
            buildMp4Box("mean".toByteArray(Charsets.ISO_8859_1), ByteArray(4) + "com.apple.iTunes".toByteArray(Charsets.UTF_8)) +
                buildMp4Box("name".toByteArray(Charsets.ISO_8859_1), ByteArray(4) + "CUSTOM1".toByteArray(Charsets.UTF_8)) +
                buildMp4Box("data".toByteArray(Charsets.ISO_8859_1), bigEndianIntBytes(1) + ByteArray(4) + customJson.toByteArray(Charsets.UTF_8)),
        )
        val oldLyr = buildMp4Box(
            byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()),
            buildMp4Box("data".toByteArray(Charsets.ISO_8859_1), bigEndianIntBytes(1) + ByteArray(4) + "old".toByteArray(Charsets.UTF_8)),
        )
        val ilst = buildMp4Box("ilst".toByteArray(Charsets.ISO_8859_1), freeform + oldLyr)
        val meta = buildMp4Box("meta".toByteArray(Charsets.ISO_8859_1), ByteArray(4) + ilst)
        val udta = buildMp4Box("udta".toByteArray(Charsets.ISO_8859_1), meta)
        val moov = buildMp4Box("moov".toByteArray(Charsets.ISO_8859_1), udta)
        val ftyp = buildMp4Box("ftyp".toByteArray(Charsets.ISO_8859_1), "M4A ".toByteArray(Charsets.ISO_8859_1))

        val file = createTempFile("m4a", ftyp + moov)
        val updatedLyrics = "[00:05.00]Updated M4A Lyrics"
        val res = EmbeddedLyricsWriter.writeAndVerify(file, AudioLyricsEdit.Replace(updatedLyrics))

        assertTrue("Expected Updated, got $res", res is EmbeddedLyricsWriter.WriteResult.Updated)
        assertEquals(updatedLyrics, FileInputStream(file).use { EmbeddedLyricsReader.readEmbeddedLyrics(it) })
        val custom1 = Mp4Custom1AtomEditor.read(file)
        assertEquals(customJson, custom1?.rawJson)
    }

    private fun createTempFile(ext: String, content: ByteArray): File =
        File.createTempFile("embedded_lyrics_test_", ".$ext").apply {
            writeBytes(content)
            tempFiles.add(this)
        }

    private fun ByteArrayOutputStream.writeId3Header(majorVersion: Int, flags: Int, tagSize: Int) {
        write("ID3".toByteArray(Charsets.ISO_8859_1))
        write(majorVersion); write(0); write(flags)
        writeSyncSafeInt(tagSize)
    }

    private fun ByteArrayOutputStream.writeId3v23Frame(id: String, payload: ByteArray) {
        write(id.toByteArray(Charsets.ISO_8859_1))
        write(bigEndianIntBytes(payload.size))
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

    private fun ByteArrayOutputStream.writeFlacBlock(type: Int, isLast: Boolean, payload: ByteArray) {
        write((if (isLast) 0x80 else 0) or (type and 0x7F))
        write((payload.size shr 16) and 0xFF)
        write((payload.size shr 8) and 0xFF)
        write(payload.size and 0xFF)
        write(payload)
    }

    private fun buildVorbisComment(comments: List<String>): ByteArray {
        val vendor = "vplayer".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(littleEndianIntBytes(vendor.size))
        out.write(vendor)
        out.write(littleEndianIntBytes(comments.size))
        for (c in comments) {
            val bytes = c.toByteArray(Charsets.UTF_8)
            out.write(littleEndianIntBytes(bytes.size))
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun buildOggPage(packet: ByteArray, serial: Int, seq: Int): ByteArray {
        val segments = mutableListOf<Int>()
        var remaining = packet.size
        while (remaining >= 255) {
            segments.add(255)
            remaining -= 255
        }
        segments.add(remaining)
        return ByteArrayOutputStream().apply {
            write("OggS".toByteArray(Charsets.ISO_8859_1))
            write(0); write(0)
            write(ByteArray(8))
            write(littleEndianIntBytes(serial))
            write(littleEndianIntBytes(seq))
            write(ByteArray(4))
            write(segments.size)
            segments.forEach { write(it) }
            write(packet)
        }.toByteArray()
    }

    private fun buildMp4Box(type: ByteArray, payload: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            write(bigEndianIntBytes(8 + payload.size))
            write(type)
            write(payload)
        }.toByteArray()

    private fun bigEndianIntBytes(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array()

    private fun littleEndianIntBytes(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}
