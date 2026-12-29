package com.example

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.data.local.mediastore.AudioCoverEdit
import com.vplayer.core.data.local.mediastore.AudioFileTagEditor
import com.vplayer.core.data.local.mediastore.AudioFileTitleUpdater
import com.vplayer.core.data.local.mediastore.AudioFileUpdateResult
import com.vplayer.core.data.local.mediastore.Mp4Custom1AtomEditor
import com.vplayer.core.data.local.mediastore.TagEditResult
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.model.MediaTrack
import com.vplayer.core.data.model.MediaTrackSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Mp4Custom1AtomEditorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `growing JSON updates metaLastModified only and shifts stco offsets when moov precedes mdat`() {
        val mdatPayload = "AUDIO_SAMPLE_PAYLOAD_BYTES_1234567890".toByteArray(StandardCharsets.US_ASCII)
        val initialJson = """{"metaLastModified":1000,"metaCoverLastModified":2000,"custom":"keep"}"""
        val mp4File = tempFolder.newFile("grow_stco.m4a")
        mp4File.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = initialJson,
                mdatPayload = mdatPayload,
                moovBeforeMdat = true,
                useCo64 = false,
                trailingFreePayloadSize = null,
            ),
        )
        val originalStco = readFirstChunkOffset(mp4File, useCo64 = false)
        val oldFileLen = mp4File.length()
        val nowMs = 1_750_000_123_456L

        val result = Mp4Custom1AtomEditor.updateAndVerify(
            file = mp4File,
            coverChanged = false,
            nowMs = nowMs,
        )

        assertTrue("Expected Updated, got $result", result is Mp4Custom1AtomEditor.UpdateResult.Updated)
        val updated = result as Mp4Custom1AtomEditor.UpdateResult.Updated
        assertEquals("1000", updated.oldMetaLastModified)
        assertEquals(nowMs, updated.newMetaLastModified)
        assertEquals("2000", updated.oldMetaCoverLastModified)
        assertEquals(2000L, updated.newMetaCoverLastModified)

        val reread = Mp4Custom1AtomEditor.read(mp4File)
        assertNotNull(reread)
        val json = JSONObject(reread!!.rawJson)
        assertEquals(nowMs, json.getLong("metaLastModified"))
        assertEquals(2000L, json.getLong("metaCoverLastModified"))
        assertEquals("keep", json.getString("custom"))

        // Verify delta shifted stco so the offset still points to the exact mdat payload bytes.
        val delta = mp4File.length() - oldFileLen
        assertTrue("Expected file to grow, delta=$delta", delta > 0L)
        val newStco = readFirstChunkOffset(mp4File, useCo64 = false)
        assertEquals(originalStco + delta, newStco)
        assertArrayEquals(mdatPayload, readBytesAt(mp4File, newStco, mdatPayload.size))
    }

    @Test
    fun `cover edit updates both timestamps and shifts co64 offsets`() {
        val mdatPayload = "CO64_AUDIO_SAMPLES_XYZ".toByteArray(StandardCharsets.US_ASCII)
        val initialJson = """{"metaLastModified":500,"artistNote":"hello"}"""
        val mp4File = tempFolder.newFile("grow_co64.m4a")
        mp4File.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = initialJson,
                mdatPayload = mdatPayload,
                moovBeforeMdat = true,
                useCo64 = true,
                trailingFreePayloadSize = null,
            ),
        )
        val oldCo64 = readFirstChunkOffset(mp4File, useCo64 = true)
        val oldLen = mp4File.length()
        val nowMs = 1_760_000_999_111L

        val result = Mp4Custom1AtomEditor.updateAndVerify(
            file = mp4File,
            coverChanged = true,
            nowMs = nowMs,
        )

        assertTrue("Expected Updated, got $result", result is Mp4Custom1AtomEditor.UpdateResult.Updated)
        val reread = Mp4Custom1AtomEditor.read(mp4File)!!
        val json = JSONObject(reread.rawJson)
        assertEquals(nowMs, json.getLong("metaLastModified"))
        assertEquals(nowMs, json.getLong("metaCoverLastModified"))
        assertEquals("hello", json.getString("artistNote"))

        val delta = mp4File.length() - oldLen
        assertTrue(delta > 0L)
        val newCo64 = readFirstChunkOffset(mp4File, useCo64 = true)
        assertEquals(oldCo64 + delta, newCo64)
        assertArrayEquals(mdatPayload, readBytesAt(mp4File, newCo64, mdatPayload.size))
    }

    @Test
    fun `same size json updates in place without changing file length or stco`() {
        val mdatPayload = "IN_PLACE_SAMPLES".toByteArray(StandardCharsets.US_ASCII)
        val initialJson = """{"metaLastModified":1700000000001,"k":"v"}"""
        val mp4File = tempFolder.newFile("same_size.m4a")
        mp4File.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = initialJson,
                mdatPayload = mdatPayload,
                moovBeforeMdat = true,
                useCo64 = false,
                trailingFreePayloadSize = null,
            ),
        )
        val oldLen = mp4File.length()
        val oldStco = readFirstChunkOffset(mp4File, useCo64 = false)
        val nowMs = 1_750_000_000_002L

        val result = Mp4Custom1AtomEditor.updateAndVerify(
            file = mp4File,
            coverChanged = false,
            nowMs = nowMs,
        )

        assertTrue(result is Mp4Custom1AtomEditor.UpdateResult.Updated)
        assertEquals(oldLen, mp4File.length())
        assertEquals(oldStco, readFirstChunkOffset(mp4File, useCo64 = false))
        assertArrayEquals(mdatPayload, readBytesAt(mp4File, oldStco, mdatPayload.size))
        val reread = Mp4Custom1AtomEditor.read(mp4File)!!
        assertEquals(nowMs, JSONObject(reread.rawJson).getLong("metaLastModified"))
    }

    @Test
    fun `trailing free box absorbs delta so mdat and stco do not move`() {
        val mdatPayload = "FREE_ABSORB_SAMPLES_99".toByteArray(StandardCharsets.US_ASCII)
        val initialJson = """{"metaLastModified":10,"tag":"t"}"""
        val mp4File = tempFolder.newFile("free_absorb.m4a")
        mp4File.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = initialJson,
                mdatPayload = mdatPayload,
                moovBeforeMdat = true,
                useCo64 = false,
                trailingFreePayloadSize = 256,
            ),
        )
        val oldLen = mp4File.length()
        val oldStco = readFirstChunkOffset(mp4File, useCo64 = false)
        val nowMs = 1_750_000_111_222L

        val result = Mp4Custom1AtomEditor.updateAndVerify(
            file = mp4File,
            coverChanged = true,
            nowMs = nowMs,
        )

        assertTrue("Expected Updated, got $result", result is Mp4Custom1AtomEditor.UpdateResult.Updated)
        assertEquals(oldLen, mp4File.length())
        assertEquals(oldStco, readFirstChunkOffset(mp4File, useCo64 = false))
        assertArrayEquals(mdatPayload, readBytesAt(mp4File, oldStco, mdatPayload.size))
        val reread = Mp4Custom1AtomEditor.read(mp4File)!!
        val json = JSONObject(reread.rawJson)
        assertEquals(nowMs, json.getLong("metaLastModified"))
        assertEquals(nowMs, json.getLong("metaCoverLastModified"))
        assertEquals("t", json.getString("tag"))
    }

    @Test
    fun `mdat before moov leaves stco unchanged`() {
        val mdatPayload = "MDAT_FIRST_SAMPLES".toByteArray(StandardCharsets.US_ASCII)
        val initialJson = """{"metaLastModified":1,"note":"ok"}"""
        val mp4File = tempFolder.newFile("mdat_first.m4a")
        mp4File.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = initialJson,
                mdatPayload = mdatPayload,
                moovBeforeMdat = false,
                useCo64 = false,
                trailingFreePayloadSize = null,
            ),
        )
        val oldStco = readFirstChunkOffset(mp4File, useCo64 = false)
        val nowMs = 1_750_000_444_555L

        val result = Mp4Custom1AtomEditor.updateAndVerify(
            file = mp4File,
            coverChanged = false,
            nowMs = nowMs,
        )

        assertTrue(result is Mp4Custom1AtomEditor.UpdateResult.Updated)
        assertEquals(oldStco, readFirstChunkOffset(mp4File, useCo64 = false))
        assertArrayEquals(mdatPayload, readBytesAt(mp4File, oldStco, mdatPayload.size))
        assertEquals(nowMs, JSONObject(Mp4Custom1AtomEditor.read(mp4File)!!.rawJson).getLong("metaLastModified"))
    }

    @Test
    fun `same-millisecond timestamp bumps value so reread always changes`() {
        val mdatPayload = "BUMP".toByteArray(StandardCharsets.US_ASCII)
        val fixedMs = 1_750_000_000_000L
        val mp4File = tempFolder.newFile("same_ms.m4a")
        mp4File.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = """{"metaLastModified":$fixedMs,"metaCoverLastModified":$fixedMs}""",
                mdatPayload = mdatPayload,
                moovBeforeMdat = true,
                useCo64 = false,
                trailingFreePayloadSize = null,
            ),
        )

        val result = Mp4Custom1AtomEditor.updateAndVerify(
            file = mp4File,
            coverChanged = true,
            nowMs = fixedMs,
        )

        assertTrue(result is Mp4Custom1AtomEditor.UpdateResult.Updated)
        val json = JSONObject(Mp4Custom1AtomEditor.read(mp4File)!!.rawJson)
        assertEquals(fixedMs + 1L, json.getLong("metaLastModified"))
        assertEquals(fixedMs + 1L, json.getLong("metaCoverLastModified"))
    }

    @Test
    fun `missing atom or different mean does not modify file`() {
        val mp4File = tempFolder.newFile("other_mean.m4a")
        val bytes = buildMp4WithFreeformAtom(
            mean = "apple.iTunes",
            name = "CUSTOM1",
            json = """{"metaLastModified":100}""",
            mdatPayload = "AUDIO".toByteArray(StandardCharsets.US_ASCII),
            moovBeforeMdat = true,
            useCo64 = false,
            trailingFreePayloadSize = null,
        )
        mp4File.writeBytes(bytes)

        assertNull(Mp4Custom1AtomEditor.read(mp4File))
        val result = Mp4Custom1AtomEditor.updateAndVerify(mp4File, coverChanged = false, nowMs = 9999L)
        assertTrue(result is Mp4Custom1AtomEditor.UpdateResult.NotApplicableOrMissing)
        assertArrayEquals(bytes, mp4File.readBytes())
    }

    @Test
    fun `invalid json fails without corrupting file`() {
        val mp4File = tempFolder.newFile("invalid_json.m4a")
        val bytes = buildMp4WithFreeformAtom(
            mean = "com.apple.iTunes",
            name = "CUSTOM1",
            json = "not-json",
            mdatPayload = "AUDIO".toByteArray(StandardCharsets.US_ASCII),
            moovBeforeMdat = true,
            useCo64 = false,
            trailingFreePayloadSize = null,
        )
        mp4File.writeBytes(bytes)

        val result = Mp4Custom1AtomEditor.updateAndVerify(mp4File, coverChanged = false, nowMs = 9999L)
        assertTrue("Expected Failed, got $result", result is Mp4Custom1AtomEditor.UpdateResult.Failed)
        assertArrayEquals(bytes, mp4File.readBytes())
    }

    @Test
    fun `non-mp4 file returns NotApplicableOrMissing without throwing`() {
        val mp3File = tempFolder.newFile("dummy.mp3")
        val bytes = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000some mp3 data bytes".toByteArray(StandardCharsets.ISO_8859_1)
        mp3File.writeBytes(bytes)

        assertNull(Mp4Custom1AtomEditor.read(mp3File))
        val result = Mp4Custom1AtomEditor.updateAndVerify(mp3File, coverChanged = false, nowMs = 9999L)
        assertTrue(result is Mp4Custom1AtomEditor.UpdateResult.NotApplicableOrMissing)
        assertArrayEquals(bytes, mp3File.readBytes())
    }

    @Test
    fun `missing atom after expectedOldSnapshot fails verification`() {
        val mp4File = tempFolder.newFile("dropped.m4a")
        mp4File.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = """{"metaLastModified":100}""",
                mdatPayload = "AUDIO".toByteArray(StandardCharsets.US_ASCII),
                moovBeforeMdat = true,
                useCo64 = false,
                trailingFreePayloadSize = null,
            ),
        )
        val before = Mp4Custom1AtomEditor.read(mp4File)
        assertNotNull(before)

        // Simulate a tag writer dropping the freeform atom.
        mp4File.writeBytes("ftypisom\u0000\u0000\u0000\u0000isom".toByteArray(StandardCharsets.ISO_8859_1))

        val result = Mp4Custom1AtomEditor.updateAndVerify(
            file = mp4File,
            coverChanged = false,
            nowMs = 9999L,
            expectedOldSnapshot = before,
        )
        assertTrue("Expected Failed, got $result", result is Mp4Custom1AtomEditor.UpdateResult.Failed)
    }

    @Test
    fun `AudioFileTitleUpdater Step 2 updates CUSTOM1 atom in place without rename and fails if tag writer drops atom`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trackId = 777L
        val audioFile = tempFolder.newFile("song.m4a")
        val mdatPayload = "REAL_M4A_SAMPLES_012345".toByteArray(StandardCharsets.US_ASCII)
        audioFile.writeBytes(
            buildMp4WithFreeformAtom(
                mean = "com.apple.iTunes",
                name = "CUSTOM1",
                json = """{"metaLastModified":1000,"metaCoverLastModified":2000,"keepKey":"yes"}""",
                mdatPayload = mdatPayload,
                moovBeforeMdat = true,
                useCo64 = false,
                trailingFreePayloadSize = null,
            ),
        )
        val originalStco = readFirstChunkOffset(audioFile, useCo64 = false)
        val originalLen = audioFile.length()

        val fakeUri = Uri.parse("content://${MediaStore.AUTHORITY}/external_primary/audio/media/$trackId")
        val provider = FakeCustom1MediaStoreProvider(
            trackId = trackId,
            file = audioFile,
            initialTitle = "Old Title",
        )
        provider.attachInfo(
            context,
            android.content.pm.ProviderInfo().apply { authority = MediaStore.AUTHORITY },
        )
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        AppErrorLog.init(context)
        AppErrorLog.clear()
        FakeCustom1MediaStoreProvider.active = provider

        val keepTagEditor = object : AudioFileTagEditor {
            override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                TagEditResult.Success(verifiedTitle = newTitle)

            override fun writeTagsAndVerify(
                tempFile: File,
                newTitle: String?,
                mimeType: String,
                coverEdit: AudioCoverEdit,
            ): TagEditResult = TagEditResult.Success(verifiedTitle = newTitle.orEmpty())
        }

        val updater = AudioFileTitleUpdater(
            context = context,
            contentResolver = context.contentResolver,
            tagEditor = keepTagEditor,
            ioDispatcher = Dispatchers.Unconfined,
        ).apply {
            hasWritePermissionOverride = { true }
            mediaScannerOverride = { _, _ ->
                provider.title = "New Title"
                fakeUri
            }
        }

        val track = MediaTrack(
            id = trackId,
            contentUri = fakeUri.toString(),
            title = "Old Title",
            originalTitle = "Old Title",
            artist = "Artist",
            album = "Album",
            folderName = "Music",
            folderPath = audioFile.parent.orEmpty(),
            albumArtUri = null,
            durationMs = 10_000L,
            sizeBytes = originalLen,
            dateAddedSec = 100L,
            dateModifiedSec = 200L,
            mimeType = "audio/mp4",
            source = MediaTrackSource.MEDIASTORE,
        )

        val successResult = updater.updateTitleAndFileName(
            track = track,
            requestedTitle = "New Title",
            coverEdit = AudioCoverEdit.Keep,
            renameFile = false,
            writePermissionGranted = true,
        )
        assertTrue("Expected Success, got $successResult", successResult is AudioFileUpdateResult.Success)
        assertEquals("song.m4a", (successResult as AudioFileUpdateResult.Success).newFileName)
        assertFalse("Must never set IS_PENDING", provider.touchedPending)

        val afterAtom = Mp4Custom1AtomEditor.read(audioFile)
        assertNotNull(afterAtom)
        val afterJson = JSONObject(afterAtom!!.rawJson)
        val newMetaMs = afterJson.getLong("metaLastModified")
        assertTrue("metaLastModified must advance", newMetaMs > 1000L)
        assertEquals(2000L, afterJson.getLong("metaCoverLastModified"))
        assertEquals("yes", afterJson.getString("keepKey"))
        val delta = audioFile.length() - originalLen
        val newStco = readFirstChunkOffset(audioFile, useCo64 = false)
        assertEquals(originalStco + delta, newStco)
        assertArrayEquals(mdatPayload, readBytesAt(audioFile, newStco, mdatPayload.size))

        // Wait briefly for async FIFO log flush and verify old & new values were logged.
        var logText = ""
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            logText = AppErrorLog.logText.value
            if (logText.contains("Step 2 CUSTOM1 OK") && logText.contains(newMetaMs.toString())) break
            Thread.sleep(20L)
        }
        assertTrue("Expected old metaLastModified=1000 logged, got:\n$logText", logText.contains("oldMetaLastModified=1000"))
        assertTrue("Expected new metaLastModified=$newMetaMs logged, got:\n$logText", logText.contains("newMetaLastModified=$newMetaMs"))

        // Verify Step 2 fails cleanly (without modifying original file) if tag editor drops CUSTOM1.
        val snapshotBeforeDrop = audioFile.readBytes()
        val droppingTagEditor = object : AudioFileTagEditor {
            override fun writeTitleAndVerify(tempFile: File, newTitle: String, mimeType: String): TagEditResult =
                TagEditResult.Success(verifiedTitle = newTitle)

            override fun writeTagsAndVerify(
                tempFile: File,
                newTitle: String?,
                mimeType: String,
                coverEdit: AudioCoverEdit,
            ): TagEditResult {
                tempFile.writeBytes("ftypisom\u0000\u0000\u0000\u0000isom".toByteArray(StandardCharsets.ISO_8859_1))
                return TagEditResult.Success(verifiedTitle = newTitle.orEmpty())
            }
        }
        val droppingUpdater = AudioFileTitleUpdater(
            context = context,
            contentResolver = context.contentResolver,
            tagEditor = droppingTagEditor,
            ioDispatcher = Dispatchers.Unconfined,
        ).apply {
            hasWritePermissionOverride = { true }
        }
        val dropResult = droppingUpdater.updateTitleAndFileName(
            track = track,
            requestedTitle = "Dropped Title",
            renameFile = false,
            writePermissionGranted = true,
        )
        assertTrue("Expected Failure when CUSTOM1 dropped, got $dropResult", dropResult is AudioFileUpdateResult.Failure)
        assertArrayEquals("Original file must remain untouched on Step 2 failure", snapshotBeforeDrop, audioFile.readBytes())
        FakeCustom1MediaStoreProvider.active = null
    }

    // ---- Test MP4/ISO-BMFF builder & inspection helpers ----

    private fun buildMp4WithFreeformAtom(
        mean: String,
        name: String,
        json: String,
        mdatPayload: ByteArray,
        moovBeforeMdat: Boolean,
        useCo64: Boolean,
        trailingFreePayloadSize: Int?,
    ): ByteArray {
        val ftyp = box("ftyp", "M4A ".toByteArray(StandardCharsets.US_ASCII) + intBytes(0) + "isom".toByteArray(StandardCharsets.US_ASCII))
        val freeBytes = trailingFreePayloadSize?.let { box("free", ByteArray(it)) } ?: ByteArray(0)
        val mdat = box("mdat", mdatPayload)

        val meanBox = box("mean", intBytes(0) + mean.toByteArray(StandardCharsets.UTF_8))
        val nameBox = box("name", intBytes(0) + name.toByteArray(StandardCharsets.UTF_8))
        val dataBox = box("data", intBytes(1) + intBytes(0) + json.toByteArray(StandardCharsets.UTF_8))
        val freeformBox = box("----", meanBox + nameBox + dataBox)
        val ilstBox = box("ilst", freeformBox)
        val hdlrBox = box("hdlr", intBytes(0) + intBytes(0) + "mdir".toByteArray(StandardCharsets.US_ASCII) + ByteArray(12))
        val metaBox = box("meta", intBytes(0) + hdlrBox + ilstBox)
        val udtaBox = box("udta", metaBox)

        fun buildMoov(chunkOffset: Long): ByteArray {
            val stcoOrCo64 = if (useCo64) {
                box("co64", intBytes(0) + intBytes(1) + longBytes(chunkOffset))
            } else {
                box("stco", intBytes(0) + intBytes(1) + intBytes(chunkOffset.toInt()))
            }
            val stbl = box("stbl", stcoOrCo64)
            val minf = box("minf", stbl)
            val mdia = box("mdia", minf)
            val trak = box("trak", mdia)
            return box("moov", trak + udtaBox)
        }

        return if (moovBeforeMdat) {
            val placeholderMoov = buildMoov(0L)
            val mdatDataOffset = (ftyp.size + placeholderMoov.size + freeBytes.size + 8).toLong()
            val realMoov = buildMoov(mdatDataOffset)
            ftyp + realMoov + freeBytes + mdat
        } else {
            val mdatDataOffset = (ftyp.size + 8).toLong()
            val realMoov = buildMoov(mdatDataOffset)
            ftyp + mdat + realMoov + freeBytes
        }
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { dos ->
            dos.writeInt(8 + payload.size)
            dos.write(type.toByteArray(StandardCharsets.US_ASCII))
            dos.write(payload)
        }
        return baos.toByteArray()
    }

    private fun intBytes(value: Int): ByteArray = ByteArray(4).apply {
        this[0] = ((value ushr 24) and 0xFF).toByte()
        this[1] = ((value ushr 16) and 0xFF).toByte()
        this[2] = ((value ushr 8) and 0xFF).toByte()
        this[3] = (value and 0xFF).toByte()
    }

    private fun longBytes(value: Long): ByteArray = ByteArray(8).apply {
        for (i in 0 until 8) {
            this[i] = ((value ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
    }

    private fun readFirstChunkOffset(file: File, useCo64: Boolean): Long {
        val targetType = if (useCo64) "co64" else "stco"
        RandomAccessFile(file, "r").use { raf ->
            val len = file.length()
            fun scan(start: Long, end: Long): Long? {
                var pos = start
                while (pos + 8L <= end) {
                    val hdr = Mp4Custom1AtomEditor.readBoxHeader(raf, pos, end) ?: return null
                    if (hdr.type == targetType) {
                        raf.seek(hdr.contentStart + 8L)
                        return if (useCo64) raf.readLong() else (raf.readInt().toLong() and 0xFFFFFFFFL)
                    }
                    if (hdr.type in setOf("moov", "trak", "mdia", "minf", "stbl")) {
                        val found = scan(hdr.contentStart, hdr.end)
                        if (found != null) return found
                    }
                    pos = hdr.end
                }
                return null
            }
            return scan(0L, len) ?: throw AssertionError("$targetType box not found in ${file.name}")
        }
    }

    private fun readBytesAt(file: File, offset: Long, length: Int): ByteArray {
        val buf = ByteArray(length)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            raf.readFully(buf)
        }
        return buf
    }

    class FakeCustom1MediaStoreProvider() : ContentProvider() {
        var trackId: Long = 0L
        lateinit var file: File
        var title: String = ""
        var touchedPending: Boolean = false

        constructor(trackId: Long, file: File, initialTitle: String) : this() {
            this.trackId = trackId
            this.file = file
            this.title = initialTitle
        }

        private val delegate: FakeCustom1MediaStoreProvider
            get() = active ?: this

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = query(uri, projection, null, null)

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            queryArgs: Bundle?,
            cancellationSignal: android.os.CancellationSignal?,
        ): Cursor {
            val d = delegate
            val cols = projection ?: arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_ADDED,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.RELATIVE_PATH,
                MediaStore.Audio.Media.VOLUME_NAME,
                MediaStore.Audio.Media.IS_PENDING,
                MediaStore.MediaColumns.GENERATION_MODIFIED,
            )
            return MatrixCursor(cols).apply {
                addRow(
                    cols.map { col ->
                        when (col) {
                            MediaStore.Audio.Media._ID -> d.trackId
                            MediaStore.Audio.Media.DISPLAY_NAME -> d.file.name
                            MediaStore.Audio.Media.TITLE -> d.title
                            MediaStore.Audio.Media.DATA -> d.file.absolutePath
                            MediaStore.Audio.Media.SIZE -> d.file.length()
                            MediaStore.Audio.Media.DATE_ADDED -> 100L
                            MediaStore.Audio.Media.DATE_MODIFIED -> d.file.lastModified() / 1_000L
                            MediaStore.Audio.Media.ALBUM_ID -> 1L
                            MediaStore.Audio.Media.RELATIVE_PATH -> "Music/"
                            MediaStore.Audio.Media.VOLUME_NAME -> "external_primary"
                            MediaStore.Audio.Media.IS_PENDING -> 0
                            MediaStore.MediaColumns.GENERATION_MODIFIED -> 7L
                            else -> null
                        }
                    },
                )
            }
        }

        override fun getType(uri: Uri): String = "audio/mp4"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            val d = delegate
            if (values?.containsKey(MediaStore.MediaColumns.IS_PENDING) == true) {
                d.touchedPending = true
            }
            values?.getAsString(MediaStore.Audio.Media.TITLE)?.let { d.title = it }
            return 1
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val d = delegate
            val pfdMode = ParcelFileDescriptor.parseMode(mode)
            return ParcelFileDescriptor.open(d.file, pfdMode)
        }

        companion object {
            @Volatile
            var active: FakeCustom1MediaStoreProvider? = null
        }
    }
}
