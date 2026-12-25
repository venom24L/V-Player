package com.example

import com.vplayer.core.data.local.mediastore.AudioTagEncodingFixer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

class AudioTagEncodingFixerTest {

    private val win1256 = Charset.forName("windows-1256")

    @Test
    fun `isUnreadableTag detects replacement chars and question marks`() {
        assertTrue(AudioTagEncodingFixer.isUnreadableTag(""))
        assertTrue(AudioTagEncodingFixer.isUnreadableTag("   "))
        assertTrue(AudioTagEncodingFixer.isUnreadableTag("???"))
        assertTrue(AudioTagEncodingFixer.isUnreadableTag("?? ??"))
        assertTrue(AudioTagEncodingFixer.isUnreadableTag("Track ???"))
        assertTrue(AudioTagEncodingFixer.isUnreadableTag("أغنية \uFFFD"))

        assertFalse(AudioTagEncodingFixer.isUnreadableTag("أغنية المساء"))
        assertFalse(AudioTagEncodingFixer.isUnreadableTag("Midnight Echo"))
        assertFalse(AudioTagEncodingFixer.isUnreadableTag("Why?"))
    }

    @Test
    fun `repairMojibake recovers Arabic encoded as Windows-1256 marked ISO-8859-1`() {
        val original = "عمرو دياب"
        val cp1256Bytes = original.toByteArray(win1256)
        val mojibake = String(cp1256Bytes, Charsets.ISO_8859_1)

        assertTrue(AudioTagEncodingFixer.looksLikeMojibake(mojibake))
        assertEquals(original, AudioTagEncodingFixer.repairMojibake(mojibake))
    }

    @Test
    fun `repairMojibake recovers UTF-8 Arabic misdecoded as ISO-8859-1`() {
        val original = "فيروز"
        val utf8Bytes = original.toByteArray(Charsets.UTF_8)
        val mojibake = String(utf8Bytes, Charsets.ISO_8859_1)

        assertTrue(AudioTagEncodingFixer.looksLikeMojibake(mojibake))
        assertEquals(original, AudioTagEncodingFixer.repairMojibake(mojibake))
    }

    @Test
    fun `decodeId3Bytes handles Windows-1256 UTF-8 and UTF-16 frames`() {
        val arabic = "يا ليل"
        assertEquals(
            arabic,
            AudioTagEncodingFixer.decodeId3Bytes(arabic.toByteArray(win1256), encodingByte = 0x00),
        )
        assertEquals(
            arabic,
            AudioTagEncodingFixer.decodeId3Bytes(arabic.toByteArray(Charsets.UTF_8), encodingByte = 0x03),
        )
        assertEquals(
            arabic,
            AudioTagEncodingFixer.decodeId3Bytes(arabic.toByteArray(Charsets.UTF_16), encodingByte = 0x01),
        )
    }

    @Test
    fun `parseId3v2 extracts Windows-1256 TIT2 and TPE1 frames`() {
        val title = "ساعات"
        val artist = "كاظم الساهر"
        val bytes = buildId3v23Stream(
            mapOf(
                "TIT2" to (byteArrayOf(0x00) + title.toByteArray(win1256)),
                "TPE1" to (byteArrayOf(0x00) + artist.toByteArray(win1256)),
            ),
        )

        val parsed = AudioTagEncodingFixer.parseId3v2(ByteArrayInputStream(bytes))
        assertEquals(title, parsed?.title)
        assertEquals(artist, parsed?.artist)
    }

    @Test
    fun `parseId3v1 extracts Windows-1256 title artist and album`() {
        val title = "أنت عمري"
        val artist = "أم كلثوم"
        val album = "كلاسيكيات"

        val footer = ByteArray(128)
        "TAG".toByteArray(Charsets.ISO_8859_1).copyInto(footer, 0)
        title.toByteArray(win1256).copyInto(footer, 3)
        artist.toByteArray(win1256).copyInto(footer, 33)
        album.toByteArray(win1256).copyInto(footer, 63)

        val parsed = AudioTagEncodingFixer.parseId3v1(footer)
        assertEquals(title, parsed?.title)
        assertEquals(artist, parsed?.artist)
        assertEquals(album, parsed?.album)
    }

    @Test
    fun `resolveCleanTag falls back to filename when tags remain unreadable`() {
        val resolved = AudioTagEncodingFixer.resolveCleanTag(
            mediaStoreValue = "?????",
            rawId3Value = "\uFFFD\uFFFD\uFFFD",
            fallback = "01_fairuz_track",
            maxLength = 120,
        )
        assertEquals("01_fairuz_track", resolved)
    }

    @Test
    fun `repairMojibake recovers UTF-8 Arabic misdecoded as Windows-1252 punctuation chars`() {
        val win1252 = Charset.forName("windows-1252")
        val original = "الأغنية"
        val mojibake = String(original.toByteArray(Charsets.UTF_8), win1252)

        assertTrue(AudioTagEncodingFixer.looksLikeMojibake(mojibake))
        assertEquals(original, AudioTagEncodingFixer.repairMojibake(mojibake))
    }

    @Test
    fun `repairMojibake recovers mixed Arabic-English and non-Arabic UTF-8 mojibake`() {
        val win1252 = Charset.forName("windows-1252")

        val mixed = "Remix بس"
        val mixedMojibake = String(mixed.toByteArray(Charsets.UTF_8), win1252)
        assertTrue(AudioTagEncodingFixer.looksLikeMojibake(mixedMojibake))
        assertEquals(mixed, AudioTagEncodingFixer.repairMojibake(mixedMojibake))

        val cyrillic = "Привет"
        val cyrillicMojibake = String(cyrillic.toByteArray(Charsets.UTF_8), win1252)
        assertTrue(AudioTagEncodingFixer.looksLikeMojibake(cyrillicMojibake))
        assertEquals(cyrillic, AudioTagEncodingFixer.repairMojibake(cyrillicMojibake))

        val french = "Café"
        val frenchMojibake = String(french.toByteArray(Charsets.UTF_8), win1252)
        assertTrue(AudioTagEncodingFixer.looksLikeMojibake(frenchMojibake))
        assertEquals(french, AudioTagEncodingFixer.repairMojibake(frenchMojibake))
    }

    @Test
    fun `looksLikeMojibake ignores normal accented Latin names`() {
        assertFalse(AudioTagEncodingFixer.looksLikeMojibake("Café"))
        assertFalse(AudioTagEncodingFixer.looksLikeMojibake("Beyoncé"))
        assertFalse(AudioTagEncodingFixer.looksLikeMojibake("Noël & Café"))
    }

    @Test
    fun `resolveCleanTag prefers clean filename fallback over persistent mojibake`() {
        val persistentMojibake = "\u00D7\u00F7\u00B1\u00B5" // high bytes invalid as UTF-8 and non-Arabic in Windows-1256
        val resolved = AudioTagEncodingFixer.resolveCleanTag(
            mediaStoreValue = persistentMojibake,
            rawId3Value = persistentMojibake,
            fallback = "Clean Song Name",
            maxLength = 120,
        )
        assertEquals("Clean Song Name", resolved)
    }

    @Test
    fun `decodeId3Bytes handles UTF-16LE without BOM`() {
        val original = "مرحبا"
        val noBomLe = original.toByteArray(Charsets.UTF_16LE)
        assertEquals(
            original,
            AudioTagEncodingFixer.decodeId3Bytes(noBomLe, encodingByte = 0x01),
        )
    }

    @Test
    fun `parseId3v2 skips APIC frame larger than 512KB and still reads TIT2`() {
        val title = "أغنية بعد الغلاف"
        val bigCover = ByteArray(600 * 1024) { 0x11 }
        val bytes = buildId3v23Stream(
            linkedMapOf(
                "APIC" to bigCover,
                "TIT2" to (byteArrayOf(0x03) + title.toByteArray(Charsets.UTF_8)),
            ),
        )

        val parsed = AudioTagEncodingFixer.parseId3v2(ByteArrayInputStream(bytes))
        assertEquals(title, parsed?.title)
    }

    @Test
    fun `opaque title detection flags random codes and filename matches without flagging normal songs`() {
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("AUD-20240501-WA0012"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("AUD-20240501-WA0012 (1)"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("1709283746123 (2)"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("8f3a92c1b0d4 - Copy"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("a3f9c2"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("a1b2c3d4-e5f6-7890-abcd-ef1234567890"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("8f3a92c1b0d4"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("1709283746123"))
        assertTrue(AudioTagEncodingFixer.isRandomCodeOnly("y2mate_ab12cd34"))
        assertTrue(AudioTagEncodingFixer.isLikelyOpaqueTitle("Hello", "Hello.mp3"))

        assertFalse(AudioTagEncodingFixer.isRandomCodeOnly("Hello"))
        assertFalse(AudioTagEncodingFixer.isRandomCodeOnly("1989"))
        assertFalse(AudioTagEncodingFixer.isRandomCodeOnly("808"))
        assertFalse(AudioTagEncodingFixer.isRandomCodeOnly("Midnight Echo"))
        assertFalse(AudioTagEncodingFixer.isRandomCodeOnly("Track 1"))
        assertFalse(AudioTagEncodingFixer.isLikelyOpaqueTitle("سهر الليالي", "AUD-20240501-WA0012.mp3"))
    }

    @Test
    fun `resolveCleanTag prefers readable embedded tag over opaque MediaStore code`() {
        assertEquals(
            "سهر الليالي",
            AudioTagEncodingFixer.resolveCleanTag(
                mediaStoreValue = "AUD-20240501-WA0012",
                rawId3Value = "سهر الليالي",
                fallback = "AUD-20240501-WA0012",
                maxLength = 120,
                fileDisplayName = "AUD-20240501-WA0012.mp3",
            ),
        )
        assertEquals(
            "Midnight Echo",
            AudioTagEncodingFixer.resolveCleanTag(
                mediaStoreValue = "8f3a92c1b0d4",
                rawId3Value = "Midnight Echo",
                fallback = "8f3a92c1b0d4",
                maxLength = 120,
                fileDisplayName = "8f3a92c1b0d4.m4a",
            ),
        )
    }

    @Test
    fun `resolveCleanTag decodes percent-encoded UTF-8 titles and filenames`() {
        val encoded = "%D8%B3%D9%87%D8%B1%20%D8%A7%D9%84%D9%84%D9%8A%D8%A7%D9%84%D9%8A"
        assertTrue(AudioTagEncodingFixer.containsPercentEncoding(encoded))
        assertEquals(
            "سهر الليالي",
            AudioTagEncodingFixer.resolveCleanTag(
                mediaStoreValue = "",
                rawId3Value = null,
                fallback = encoded,
                maxLength = 120,
            ),
        )
    }

    @Test
    fun `decodeId3Bytes stops at first null separator`() {
        val bytes = "Real Title\u0000garbage_extra".toByteArray(Charsets.UTF_8)
        assertEquals(
            "Real Title",
            AudioTagEncodingFixer.decodeId3Bytes(bytes, encodingByte = 0x03),
        )
    }

    @Test
    fun `parseId3v2 handles v2_4 non-syncsafe big-endian frame sizes`() {
        val title = "A".repeat(200)
        val payload = byteArrayOf(0x03) + title.toByteArray(Charsets.UTF_8)
        val size = payload.size // 201 = 0x000000C9 (non-syncsafe because bit 7 is set!)
        val body = ByteArrayOutputStream().apply {
            write("TIT2".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(0, 0, ((size ushr 8) and 0xFF).toByte(), (size and 0xFF).toByte()))
            write(byteArrayOf(0, 0))
            write(payload)
        }.toByteArray()
        val tagSize = body.size
        val stream = ByteArrayOutputStream().apply {
            write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0))
            write(
                byteArrayOf(
                    ((tagSize ushr 21) and 0x7F).toByte(),
                    ((tagSize ushr 14) and 0x7F).toByte(),
                    ((tagSize ushr 7) and 0x7F).toByte(),
                    (tagSize and 0x7F).toByte(),
                ),
            )
            write(body)
        }.toByteArray()

        val parsed = AudioTagEncodingFixer.parseId3v2(ByteArrayInputStream(stream))
        assertEquals(title, parsed?.title)
    }

    private fun buildId3v23Stream(frames: Map<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        for ((id, payload) in frames) {
            body.write(id.toByteArray(Charsets.ISO_8859_1))
            val size = payload.size
            body.write(byteArrayOf(((size ushr 24) and 0xFF).toByte(), ((size ushr 16) and 0xFF).toByte(), ((size ushr 8) and 0xFF).toByte(), (size and 0xFF).toByte()))
            body.write(byteArrayOf(0, 0)) // flags
            body.write(payload)
        }
        val bodyBytes = body.toByteArray()
        val tagSize = bodyBytes.size
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0))
        out.write(
            byteArrayOf(
                ((tagSize ushr 21) and 0x7F).toByte(),
                ((tagSize ushr 14) and 0x7F).toByte(),
                ((tagSize ushr 7) and 0x7F).toByte(),
                (tagSize and 0x7F).toByte(),
            ),
        )
        out.write(bodyBytes)
        return out.toByteArray()
    }
}
