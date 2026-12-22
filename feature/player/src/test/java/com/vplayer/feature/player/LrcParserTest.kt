package com.vplayer.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class LrcParserTest {

    @Test
    fun parse_supportsUtf8BomMetadataAndSorting() {
        val raw = "\uFEFF" + """
            [ar:فنان]
            [ti:عنوان]
            [00:15.50]سطر ثاني
            [00:05.20]أول سطر
        """.trimIndent()

        val result = LrcParser.parse(raw)
        assertEquals(2, result.size)
        assertEquals(5_200L, result[0].timeMs)
        assertEquals("أول سطر", result[0].text)
        assertEquals(15_500L, result[1].timeMs)
        assertEquals("سطر ثاني", result[1].text)
        assertTrue(result.all { it.isSynced })
    }

    @Test
    fun parse_expandsMultipleTimestampsPerLine() {
        val raw = """
            [00:10.00][01:02.50]لازمة متكررة
            [00:30.00]مقطع وسط
        """.trimIndent()

        val result = LrcParser.parse(raw)
        assertEquals(3, result.size)
        assertEquals(10_000L, result[0].timeMs)
        assertEquals("لازمة متكررة", result[0].text)
        assertEquals(30_000L, result[1].timeMs)
        assertEquals(62_500L, result[2].timeMs)
        assertEquals("لازمة متكررة", result[2].text)
    }

    @Test
    fun parse_appliesPositiveAndNegativeOffsetWithZeroClamp() {
        val positiveOffset = """
            [offset:+1000]
            [00:00.50]قريب من البداية
            [00:05.00]سطر لاحق
        """.trimIndent()

        val posResult = LrcParser.parse(positiveOffset)
        assertEquals(0L, posResult[0].timeMs)
        assertEquals(4_000L, posResult[1].timeMs)

        val negativeOffset = """
            [offset:-500]
            [00:02.00]متأخر قليلاً
        """.trimIndent()

        val negResult = LrcParser.parse(negativeOffset)
        assertEquals(2_500L, negResult[0].timeMs)
    }

    @Test
    fun parse_fallsBackToPlainUnsyncedLinesWhenNoTimestampsExist() {
        val raw = "سطر أول\nسطر ثاني"
        val result = LrcParser.parse(raw)
        assertEquals(2, result.size)
        assertFalse(result[0].isSynced)
        assertEquals("سطر أول", result[0].text)
    }

    @Test
    fun extractEmbeddedLyrics_readsId3v23UsltUtf8Frame() {
        val lyrics = "[00:01.00]كلمات مدمجة\n[00:04.00]السطر الثاني"
        val lyricsBytes = lyrics.toByteArray(Charsets.UTF_8)

        // Frame payload: encoding(1=3 UTF-8) + lang(3="ara") + descriptor terminator(1=0) + text
        val framePayload = ByteArrayOutputStream().apply {
            write(3)
            write("ara".toByteArray(Charsets.ISO_8859_1))
            write(0)
            write(lyricsBytes)
        }.toByteArray()

        val tagPayload = ByteArrayOutputStream().apply {
            write("USLT".toByteArray(Charsets.ISO_8859_1))
            write((framePayload.size shr 24) and 0xFF)
            write((framePayload.size shr 16) and 0xFF)
            write((framePayload.size shr 8) and 0xFF)
            write(framePayload.size and 0xFF)
            write(0); write(0) // flags
            write(framePayload)
        }.toByteArray()

        val id3 = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(3); write(0); write(0) // v2.3.0 flags=0
            val sz = tagPayload.size
            write((sz shr 21) and 0x7F)
            write((sz shr 14) and 0x7F)
            write((sz shr 7) and 0x7F)
            write(sz and 0x7F)
            write(tagPayload)
        }.toByteArray()

        val extracted = LrcParser.extractEmbeddedLyrics(ByteArrayInputStream(id3))
        assertEquals(lyrics, extracted)
    }

    @Test
    fun isSupportedLyricsFile_acceptsLrcAndTxtAndRejectsBinaryExtensions() {
        assertTrue(LrcParser.isSupportedLyricsFile("أغنية.lrc", "application/octet-stream"))
        assertTrue(LrcParser.isSupportedLyricsFile("LYRICS.TXT", "text/plain"))
        assertTrue(LrcParser.isSupportedLyricsFile("no_extension", "text/plain"))
        assertTrue(LrcParser.isSupportedLyricsFile("no_extension", null))
        assertFalse(LrcParser.isSupportedLyricsFile("song.mp3", "audio/mpeg"))
        assertFalse(LrcParser.isSupportedLyricsFile("cover.jpg", "image/jpeg"))
        assertFalse(LrcParser.isSupportedLyricsFile("doc.pdf", "application/pdf"))
    }

    @Test
    fun parse_handlesArabicPlainTextWithUtf8BomAndBlankLines() {
        val raw = "\uFEFFمرحباً يا ليل\n\nالسطر الثاني من الأغنية\n  السطر الثالث  "
        val result = LrcParser.parse(raw)
        assertEquals(3, result.size)
        assertTrue(result.none { it.isSynced })
        assertEquals("مرحباً يا ليل", result[0].text)
        assertEquals("السطر الثاني من الأغنية", result[1].text)
        assertEquals("السطر الثالث", result[2].text)
    }
}
