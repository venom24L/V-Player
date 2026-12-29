package com.vplayer.core.data.local.mediastore

import com.vplayer.core.data.logging.AppErrorLog
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Direct ISO BMFF (MP4/M4A) reader/writer for the freeform `----` atom with
 * `mean="com.apple.iTunes"` and `name="CUSTOM1"`.
 *
 * Needed because TagLib's `PropertyMap` wrapper (`io.github.kyant0:taglib`) does not expose
 * arbitrary `----:com.apple.iTunes:*` freeform atoms, so edits made through `TagLib.savePropertyMap`
 * leave `metaLastModified` / `metaCoverLastModified` unchanged.
 *
 * Never adds the atom when missing, preserves every other JSON key and MP4 box, updates ancestor
 * box sizes and `stco`/`co64` chunk offsets whenever the payload byte length changes (or absorbs
 * the delta into an adjacent trailing `free`/`skip` box), and verifies the reread value changed.
 */
object Mp4Custom1AtomEditor {
    private const val TAG = "Mp4Custom1AtomEditor"
    internal const val TARGET_MEAN = "com.apple.iTunes"
    internal const val TARGET_NAME = "CUSTOM1"
    internal const val KEY_META_LAST_MODIFIED = "metaLastModified"
    internal const val KEY_META_COVER_LAST_MODIFIED = "metaCoverLastModified"

    private const val COPY_BUFFER_SIZE = 64 * 1024

    private val KNOWN_META_CHILD_TYPES = setOf("hdlr", "ilst", "keys", "free", "skip", "iloc", "iinf", "pitm", "ipro")

    data class BoxHeader(
        val offset: Long,
        val type: String,
        val headerSize: Int,
        val size: Long,
        val isExtendedSize: Boolean,
        val isSizeZero: Boolean,
    ) {
        val end: Long get() = offset + size
        val contentStart: Long get() = offset + headerSize
    }

    data class Custom1AtomSnapshot(
        val mean: String,
        val name: String,
        val rawJson: String,
        val dataTypeIndicator: Int,
        val dataLocale: Int,
        val dataPayloadOffset: Long,
        val dataPayloadSize: Long,
        val ancestors: List<BoxHeader>, // [data, ----, ilst, meta, udta, moov]
        val moovBox: BoxHeader,
    ) {
        val metaLastModified: String?
            get() = runCatching {
                val json = JSONObject(rawJson.trim())
                if (json.has(KEY_META_LAST_MODIFIED) && !json.isNull(KEY_META_LAST_MODIFIED)) {
                    json.opt(KEY_META_LAST_MODIFIED)?.toString()
                } else {
                    null
                }
            }.getOrNull()

        val metaCoverLastModified: String?
            get() = runCatching {
                val json = JSONObject(rawJson.trim())
                if (json.has(KEY_META_COVER_LAST_MODIFIED) && !json.isNull(KEY_META_COVER_LAST_MODIFIED)) {
                    json.opt(KEY_META_COVER_LAST_MODIFIED)?.toString()
                } else {
                    null
                }
            }.getOrNull()
    }

    sealed interface UpdateResult {
        data object NotApplicableOrMissing : UpdateResult

        data class Updated(
            val mean: String,
            val name: String,
            val oldMetaLastModified: String?,
            val newMetaLastModified: Long,
            val oldMetaCoverLastModified: String?,
            val newMetaCoverLastModified: Long?,
            val coverChanged: Boolean,
            val oldJson: String,
            val newJson: String,
        ) : UpdateResult

        data class Failed(
            val reason: String,
            val cause: Throwable? = null,
        ) : UpdateResult
    }

    /**
     * Reads the `moov -> udta -> meta -> ilst -> ----` atom matching `mean="com.apple.iTunes"` and
     * `name="CUSTOM1"` from [file], or returns `null` if [file] is not an MP4/M4A container or the
     * atom does not exist.
     */
    fun read(file: File): Custom1AtomSnapshot? {
        if (!file.exists() || file.length() < 16L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                findCustom1Atom(raf, file.length(), logOtherFreeforms = false)?.snapshot
            }
        }.onFailure { t ->
            AppErrorLog.warn(TAG, "Failed scanning MP4 atoms in '${file.name}'", t)
        }.getOrNull()
    }

    /**
     * Reads the existing `mean="com.apple.iTunes"` `name="CUSTOM1"` atom in [file], updates
     * `metaLastModified` to [nowMs] (and `metaCoverLastModified` when [coverChanged] is `true`),
     * writes the updated JSON back into the atom (preserving all other keys and boxes), re-reads
     * the file, and fails if verification detects that the reread value did not change.
     *
     * When [expectedOldSnapshot] is provided (captured before TagLib ran), verifies the atom was
     * not lost and that the reread value changed relative to [expectedOldSnapshot] as well as the
     * pre-write snapshot.
     */
    fun updateAndVerify(
        file: File,
        coverChanged: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        expectedOldSnapshot: Custom1AtomSnapshot? = null,
    ): UpdateResult {
        if (!file.exists() || file.length() < 16L) {
            return if (expectedOldSnapshot != null) {
                UpdateResult.Failed("MP4 file missing or truncated before CUSTOM1 update")
            } else {
                UpdateResult.NotApplicableOrMissing
            }
        }

        val currentSnapshot: Custom1AtomSnapshot = try {
            RandomAccessFile(file, "r").use { raf ->
                val found = findCustom1Atom(raf, file.length(), logOtherFreeforms = true)
                if (found == null) {
                    if (expectedOldSnapshot != null) {
                        val msg = "MP4 freeform atom mean='$TARGET_MEAN' name='$TARGET_NAME' disappeared after tag write"
                        AppErrorLog.record(TAG, msg)
                        return UpdateResult.Failed(msg)
                    }
                    return UpdateResult.NotApplicableOrMissing
                }
                found.snapshot
            }
        } catch (t: Throwable) {
            val msg = "Failed reading MP4 CUSTOM1 atom: ${t.localizedMessage ?: t.javaClass.simpleName}"
            AppErrorLog.record(TAG, msg, t)
            return UpdateResult.Failed(msg, t)
        }

        val rawTrimmed = currentSnapshot.rawJson.trim()
        val parsedJson = try {
            JSONObject(rawTrimmed)
        } catch (t: Throwable) {
            val msg = "Existing MP4 CUSTOM1 atom (mean='${currentSnapshot.mean}' name='${currentSnapshot.name}') is not valid JSON: '$rawTrimmed'"
            AppErrorLog.record(TAG, msg, t)
            return UpdateResult.Failed(msg, t)
        }

        val baselineSnapshot = expectedOldSnapshot ?: currentSnapshot
        val oldMetaLong = parseOptionalLong(baselineSnapshot.metaLastModified)
        val oldCoverLong = parseOptionalLong(baselineSnapshot.metaCoverLastModified)
        val currentMetaLong = parseOptionalLong(currentSnapshot.metaLastModified)
        val currentCoverLong = parseOptionalLong(currentSnapshot.metaCoverLastModified)

        val oldMetaDisplay = baselineSnapshot.metaLastModified
        val oldCoverDisplay = baselineSnapshot.metaCoverLastModified

        var targetTimestampMs = nowMs
        if (oldMetaLong != null && targetTimestampMs == oldMetaLong) {
            targetTimestampMs = oldMetaLong + 1L
        }
        if (currentMetaLong != null && targetTimestampMs == currentMetaLong) {
            targetTimestampMs = currentMetaLong + 1L
        }
        if (coverChanged) {
            if (oldCoverLong != null && targetTimestampMs == oldCoverLong) {
                targetTimestampMs = oldCoverLong + 1L
            }
            if (currentCoverLong != null && targetTimestampMs == currentCoverLong) {
                targetTimestampMs = currentCoverLong + 1L
            }
        }

        parsedJson.put(KEY_META_LAST_MODIFIED, targetTimestampMs)
        if (coverChanged) {
            parsedJson.put(KEY_META_COVER_LAST_MODIFIED, targetTimestampMs)
        }
        val newJsonString = parsedJson.toString()
        val newJsonBytes = newJsonString.toByteArray(StandardCharsets.UTF_8)
        val delta = newJsonBytes.size.toLong() - currentSnapshot.dataPayloadSize

        AppErrorLog.info(
            tag = TAG,
            message = "CUSTOM1 write start mean='${currentSnapshot.mean}' name='${currentSnapshot.name}' " +
                "coverChanged=$coverChanged oldMetaLastModified=$oldMetaDisplay newMetaLastModified=$targetTimestampMs " +
                "oldMetaCoverLastModified=$oldCoverDisplay newMetaCoverLastModified=${if (coverChanged) targetTimestampMs else oldCoverDisplay} " +
                "oldLen=${currentSnapshot.dataPayloadSize} newLen=${newJsonBytes.size} delta=$delta " +
                "oldJson='${currentSnapshot.rawJson}' newJson='$newJsonString'",
        )

        val adjustmentMode = try {
            writeUpdatedPayload(file, currentSnapshot, newJsonBytes, delta)
        } catch (t: Throwable) {
            val msg = "Failed writing MP4 CUSTOM1 atom: ${t.localizedMessage ?: t.javaClass.simpleName}"
            AppErrorLog.record(TAG, msg, t)
            return UpdateResult.Failed(msg, t)
        }

        // Re-read directly from the updated file and verify the value actually changed.
        val rereadSnapshot = try {
            RandomAccessFile(file, "r").use { raf ->
                findCustom1Atom(raf, file.length(), logOtherFreeforms = false)?.snapshot
            }
        } catch (t: Throwable) {
            val msg = "Failed re-reading MP4 CUSTOM1 atom for verification: ${t.localizedMessage ?: t.javaClass.simpleName}"
            AppErrorLog.record(TAG, msg, t)
            return UpdateResult.Failed(msg, t)
        }

        if (rereadSnapshot == null) {
            val msg = "MP4 CUSTOM1 verification failed: atom missing on reread after write"
            AppErrorLog.record(TAG, msg)
            return UpdateResult.Failed(msg)
        }

        val rereadJson = try {
            JSONObject(rereadSnapshot.rawJson.trim())
        } catch (t: Throwable) {
            val msg = "MP4 CUSTOM1 verification failed: reread JSON invalid ('${rereadSnapshot.rawJson}')"
            AppErrorLog.record(TAG, msg, t)
            return UpdateResult.Failed(msg, t)
        }

        val rereadMetaLong = if (rereadJson.has(KEY_META_LAST_MODIFIED) && !rereadJson.isNull(KEY_META_LAST_MODIFIED)) {
            runCatching { rereadJson.getLong(KEY_META_LAST_MODIFIED) }.getOrNull()
        } else {
            null
        }
        val rereadCoverLong = if (rereadJson.has(KEY_META_COVER_LAST_MODIFIED) && !rereadJson.isNull(KEY_META_COVER_LAST_MODIFIED)) {
            runCatching { rereadJson.getLong(KEY_META_COVER_LAST_MODIFIED) }.getOrNull()
        } else {
            null
        }

        val metaChanged = rereadMetaLong != null &&
            rereadMetaLong == targetTimestampMs &&
            (oldMetaLong == null || rereadMetaLong != oldMetaLong) &&
            (currentMetaLong == null || rereadMetaLong != currentMetaLong)

        val coverValid = !coverChanged || (
            rereadCoverLong != null &&
                rereadCoverLong == targetTimestampMs &&
                (oldCoverLong == null || rereadCoverLong != oldCoverLong) &&
                (currentCoverLong == null || rereadCoverLong != currentCoverLong)
            )

        if (!metaChanged || !coverValid) {
            val msg = "MP4 CUSTOM1 verification failed: reread value did not change as expected " +
                "(oldMeta=$oldMetaDisplay targetMeta=$targetTimestampMs rereadMeta=$rereadMetaLong " +
                "coverChanged=$coverChanged oldCover=$oldCoverDisplay rereadCover=$rereadCoverLong)"
            AppErrorLog.record(TAG, msg)
            return UpdateResult.Failed(msg)
        }

        AppErrorLog.info(
            tag = TAG,
            message = "CUSTOM1 verify OK mean='${rereadSnapshot.mean}' name='${rereadSnapshot.name}' " +
                "mode=$adjustmentMode oldMetaLastModified=$oldMetaDisplay rereadMetaLastModified=$rereadMetaLong " +
                "oldMetaCoverLastModified=$oldCoverDisplay rereadMetaCoverLastModified=$rereadCoverLong " +
                "coverChanged=$coverChanged rereadJson='${rereadSnapshot.rawJson}'",
        )

        return UpdateResult.Updated(
            mean = rereadSnapshot.mean,
            name = rereadSnapshot.name,
            oldMetaLastModified = oldMetaDisplay,
            newMetaLastModified = rereadMetaLong,
            oldMetaCoverLastModified = oldCoverDisplay,
            newMetaCoverLastModified = if (coverChanged) rereadCoverLong else oldCoverLong,
            coverChanged = coverChanged,
            oldJson = baselineSnapshot.rawJson,
            newJson = rereadSnapshot.rawJson,
        )
    }

    private fun parseOptionalLong(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return raw.trim().toLongOrNull()
    }

    private fun writeUpdatedPayload(
        file: File,
        snapshot: Custom1AtomSnapshot,
        newJsonBytes: ByteArray,
        delta: Long,
    ): String {
        if (delta == 0L) {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(snapshot.dataPayloadOffset)
                raf.write(newJsonBytes)
                raf.fd.sync()
            }
            return "in_place_same_size"
        }

        val fileLength = file.length()
        val oldMoovEnd = snapshot.moovBox.end

        // Validate ancestor size bounds BEFORE modifying anything.
        for (ancestor in snapshot.ancestors) {
            if (!ancestor.isSizeZero) {
                val newSize = ancestor.size + delta
                if (newSize < ancestor.headerSize) {
                    throw IllegalStateException("Box '${ancestor.type}' would shrink below its header size ($newSize)")
                }
                if (!ancestor.isExtendedSize && newSize > 0xFFFFFFFFL) {
                    throw IllegalStateException("Box '${ancestor.type}' exceeds 32-bit size limit ($newSize)")
                }
            }
        }

        // Check if an adjacent top-level `free`/`skip` box right after `moov` can absorb `delta`
        // so that `mdat` and every `stco`/`co64` offset stay completely untouched.
        val trailingFreeBox: BoxHeader? = RandomAccessFile(file, "r").use { raf ->
            if (oldMoovEnd + 8L <= fileLength) {
                val candidate = readBoxHeader(raf, oldMoovEnd, fileLength)
                if (candidate != null &&
                    (candidate.type == "free" || candidate.type == "skip") &&
                    !candidate.isSizeZero
                ) {
                    val newFreeSize = candidate.size - delta
                    val fitsBounds = newFreeSize >= candidate.headerSize &&
                        (candidate.isExtendedSize || newFreeSize <= 0xFFFFFFFFL)
                    if (fitsBounds) candidate else null
                } else {
                    null
                }
            } else {
                null
            }
        }

        val tempFile = File(file.parentFile ?: file.absoluteFile.parentFile, ".${file.name}.custom1_${System.nanoTime()}.tmp")
        try {
            FileInputStream(file).use { input ->
                FileOutputStream(tempFile).use { output ->
                    copyExactBytes(input, output, snapshot.dataPayloadOffset)
                    output.write(newJsonBytes)
                    skipExactBytes(input, snapshot.dataPayloadSize)
                    if (trailingFreeBox != null) {
                        val bytesToFreeHeader = trailingFreeBox.offset - (snapshot.dataPayloadOffset + snapshot.dataPayloadSize)
                        copyExactBytes(input, output, bytesToFreeHeader)
                        // Skip original free/skip header and emit adjusted free/skip header.
                        skipExactBytes(input, trailingFreeBox.headerSize.toLong())
                        val newFreeSize = trailingFreeBox.size - delta
                        writeBoxHeaderBytes(output, trailingFreeBox, newFreeSize)
                        // Skip original free/skip payload and emit adjusted payload size (zeros).
                        val oldFreePayload = trailingFreeBox.size - trailingFreeBox.headerSize
                        val newFreePayload = newFreeSize - trailingFreeBox.headerSize
                        skipExactBytes(input, oldFreePayload)
                        writeZeroBytes(output, newFreePayload)
                    }
                    copyRemainingBytes(input, output)
                    output.flush()
                    output.fd.sync()
                }
            }

            val mode = RandomAccessFile(tempFile, "rw").use { raf ->
                for (ancestor in snapshot.ancestors) {
                    if (!ancestor.isSizeZero) {
                        writeBoxSizeAt(raf, ancestor, ancestor.size + delta)
                    }
                }
                if (trailingFreeBox != null) {
                    raf.fd.sync()
                    "absorbed_by_trailing_${trailingFreeBox.type}"
                } else {
                    val newMoovEnd = if (snapshot.moovBox.isSizeZero) {
                        tempFile.length()
                    } else {
                        snapshot.moovBox.offset + snapshot.moovBox.size + delta
                    }
                    val patchedEntries = patchChunkOffsetsInMoov(
                        raf = raf,
                        moovOffset = snapshot.moovBox.offset,
                        moovEnd = newMoovEnd,
                        oldMoovEnd = oldMoovEnd,
                        delta = delta,
                    )
                    raf.fd.sync()
                    "shifted_delta_${delta}_patched_stco_co64=$patchedEntries"
                }
            }

            // Replace working file contents safely.
            if (!tempFile.renameTo(file)) {
                FileInputStream(tempFile).use { input ->
                    FileOutputStream(file, false).use { output ->
                        copyRemainingBytes(input, output)
                        output.flush()
                        output.fd.sync()
                    }
                }
            }
            return mode
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    private fun patchChunkOffsetsInMoov(
        raf: RandomAccessFile,
        moovOffset: Long,
        moovEnd: Long,
        oldMoovEnd: Long,
        delta: Long,
    ): Int {
        val moovHeader = readBoxHeader(raf, moovOffset, moovEnd)
            ?: throw IllegalStateException("Cannot re-read updated moov header")
        return patchChunkOffsetsRecursive(
            raf = raf,
            startOffset = moovHeader.contentStart,
            endOffset = moovEnd,
            oldMoovEnd = oldMoovEnd,
            delta = delta,
        )
    }

    private fun patchChunkOffsetsRecursive(
        raf: RandomAccessFile,
        startOffset: Long,
        endOffset: Long,
        oldMoovEnd: Long,
        delta: Long,
    ): Int {
        var patched = 0
        var pos = startOffset
        while (pos + 8L <= endOffset) {
            val box = readBoxHeader(raf, pos, endOffset) ?: break
            when (box.type) {
                "trak", "mdia", "minf", "stbl" -> {
                    patched += patchChunkOffsetsRecursive(
                        raf = raf,
                        startOffset = box.contentStart,
                        endOffset = box.end,
                        oldMoovEnd = oldMoovEnd,
                        delta = delta,
                    )
                }
                "stco" -> {
                    val bodyStart = box.contentStart
                    if (bodyStart + 8L <= box.end) {
                        raf.seek(bodyStart + 4L) // skip version/flags
                        val entryCount = raf.readInt().toLong() and 0xFFFFFFFFL
                        val tableStart = bodyStart + 8L
                        if (tableStart + entryCount * 4L > box.end) {
                            throw IllegalStateException("Malformed stco table exceeds box boundary")
                        }
                        for (i in 0L until entryCount) {
                            val entryPos = tableStart + i * 4L
                            raf.seek(entryPos)
                            val chunkOffset = raf.readInt().toLong() and 0xFFFFFFFFL
                            if (chunkOffset >= oldMoovEnd) {
                                val updated = chunkOffset + delta
                                if (updated < 0L || updated > 0xFFFFFFFFL) {
                                    throw IllegalStateException("stco offset overflow/underflow: $chunkOffset + $delta")
                                }
                                raf.seek(entryPos)
                                raf.writeInt(updated.toInt())
                                patched++
                            }
                        }
                    }
                }
                "co64" -> {
                    val bodyStart = box.contentStart
                    if (bodyStart + 8L <= box.end) {
                        raf.seek(bodyStart + 4L) // skip version/flags
                        val entryCount = raf.readInt().toLong() and 0xFFFFFFFFL
                        val tableStart = bodyStart + 8L
                        if (tableStart + entryCount * 8L > box.end) {
                            throw IllegalStateException("Malformed co64 table exceeds box boundary")
                        }
                        for (i in 0L until entryCount) {
                            val entryPos = tableStart + i * 8L
                            raf.seek(entryPos)
                            val chunkOffset = raf.readLong()
                            if (chunkOffset >= oldMoovEnd) {
                                val updated = chunkOffset + delta
                                if (updated < 0L) {
                                    throw IllegalStateException("co64 offset underflow: $chunkOffset + $delta")
                                }
                                raf.seek(entryPos)
                                raf.writeLong(updated)
                                patched++
                            }
                        }
                    }
                }
            }
            pos = box.end
        }
        return patched
    }

    private data class FindResult(val snapshot: Custom1AtomSnapshot)

    private fun findCustom1Atom(
        raf: RandomAccessFile,
        fileLength: Long,
        logOtherFreeforms: Boolean,
    ): FindResult? {
        val moovBox = findChildBox(raf, 0L, fileLength, "moov") ?: return null
        val udtaBox = findChildBox(raf, moovBox.contentStart, moovBox.end, "udta") ?: return null
        val metaBox = findChildBox(raf, udtaBox.contentStart, udtaBox.end, "meta") ?: return null
        val metaChildrenStart = resolveMetaChildrenStart(raf, metaBox)
        val ilstBox = findChildBox(raf, metaChildrenStart, metaBox.end, "ilst") ?: return null

        val seenFreeforms = if (logOtherFreeforms) mutableListOf<String>() else null
        var pos = ilstBox.contentStart
        while (pos + 8L <= ilstBox.end) {
            val child = readBoxHeader(raf, pos, ilstBox.end) ?: break
            if (child.type == "----") {
                val parsed = parseFreeformAtom(raf, child, ilstBox, metaBox, udtaBox, moovBox)
                if (parsed != null) {
                    val isTarget = parsed.mean.trim().equals(TARGET_MEAN, ignoreCase = true) &&
                        parsed.name.trim().equals(TARGET_NAME, ignoreCase = true)
                    if (isTarget) {
                        return FindResult(parsed)
                    }
                    seenFreeforms?.add("mean='${parsed.mean}' name='${parsed.name}'")
                }
            }
            pos = child.end
        }

        if (!seenFreeforms.isNullOrEmpty()) {
            AppErrorLog.info(
                tag = TAG,
                message = "Target freeform atom mean='$TARGET_MEAN' name='$TARGET_NAME' not found; present atoms: ${seenFreeforms.joinToString()}",
            )
        }
        return null
    }

    private fun parseFreeformAtom(
        raf: RandomAccessFile,
        freeformBox: BoxHeader,
        ilstBox: BoxHeader,
        metaBox: BoxHeader,
        udtaBox: BoxHeader,
        moovBox: BoxHeader,
    ): Custom1AtomSnapshot? {
        var mean: String? = null
        var name: String? = null
        var dataBox: BoxHeader? = null
        var dataTypeIndicator = 1
        var dataLocale = 0
        var dataPayloadOffset = -1L
        var dataPayloadSize = -1L

        var pos = freeformBox.contentStart
        while (pos + 8L <= freeformBox.end) {
            val child = readBoxHeader(raf, pos, freeformBox.end) ?: break
            when (child.type) {
                "mean" -> {
                    val textStart = child.contentStart + 4L
                    if (textStart <= child.end) {
                        val len = (child.end - textStart).toInt()
                        if (len in 0..4096) {
                            val buf = ByteArray(len)
                            raf.seek(textStart)
                            raf.readFully(buf)
                            mean = String(buf, StandardCharsets.UTF_8)
                        }
                    }
                }
                "name" -> {
                    val textStart = child.contentStart + 4L
                    if (textStart <= child.end) {
                        val len = (child.end - textStart).toInt()
                        if (len in 0..4096) {
                            val buf = ByteArray(len)
                            raf.seek(textStart)
                            raf.readFully(buf)
                            name = String(buf, StandardCharsets.UTF_8)
                        }
                    }
                }
                "data" -> {
                    if (dataBox == null && child.contentStart + 8L <= child.end) {
                        raf.seek(child.contentStart)
                        dataTypeIndicator = raf.readInt()
                        dataLocale = raf.readInt()
                        dataPayloadOffset = child.contentStart + 8L
                        dataPayloadSize = child.end - dataPayloadOffset
                        dataBox = child
                    }
                }
            }
            pos = child.end
        }

        val resolvedMean = mean ?: return null
        val resolvedName = name ?: return null
        val resolvedDataBox = dataBox ?: return null
        if (dataPayloadSize < 0L || dataPayloadSize > 10L * 1024L * 1024L) return null

        val payloadBytes = ByteArray(dataPayloadSize.toInt())
        raf.seek(dataPayloadOffset)
        raf.readFully(payloadBytes)

        return Custom1AtomSnapshot(
            mean = resolvedMean,
            name = resolvedName,
            rawJson = String(payloadBytes, StandardCharsets.UTF_8),
            dataTypeIndicator = dataTypeIndicator,
            dataLocale = dataLocale,
            dataPayloadOffset = dataPayloadOffset,
            dataPayloadSize = dataPayloadSize,
            ancestors = listOf(resolvedDataBox, freeformBox, ilstBox, metaBox, udtaBox, moovBox),
            moovBox = moovBox,
        )
    }

    private fun resolveMetaChildrenStart(raf: RandomAccessFile, metaBox: BoxHeader): Long {
        val base = metaBox.contentStart
        if (base + 12L <= metaBox.end) {
            raf.seek(base)
            val versionFlags = raf.readInt()
            if (versionFlags == 0) return base + 4L
            val typeAt4 = readTypeString(raf, base + 4L)
            if (typeAt4 in KNOWN_META_CHILD_TYPES) return base
            val typeAt8 = readTypeString(raf, base + 8L)
            if (typeAt8 in KNOWN_META_CHILD_TYPES) return base + 4L
        }
        return (base + 4L).coerceAtMost(metaBox.end)
    }

    private fun readTypeString(raf: RandomAccessFile, offset: Long): String {
        val typeBytes = ByteArray(4)
        raf.seek(offset)
        raf.readFully(typeBytes)
        return String(typeBytes, StandardCharsets.US_ASCII)
    }

    private fun findChildBox(
        raf: RandomAccessFile,
        startOffset: Long,
        endOffset: Long,
        targetType: String,
    ): BoxHeader? {
        var pos = startOffset
        while (pos + 8L <= endOffset) {
            val box = readBoxHeader(raf, pos, endOffset) ?: return null
            if (box.type == targetType) return box
            pos = box.end
        }
        return null
    }

    @androidx.annotation.VisibleForTesting
    fun readBoxHeader(
        raf: RandomAccessFile,
        offset: Long,
        parentEnd: Long,
    ): BoxHeader? {
        if (offset < 0L || offset + 8L > parentEnd) return null
        raf.seek(offset)
        val rawSize = raf.readInt().toLong() and 0xFFFFFFFFL
        val typeBytes = ByteArray(4)
        raf.readFully(typeBytes)
        // Reject clearly non-MP4 data (e.g. MP3 frames, ID3 headers, FLAC, OGG).
        if (typeBytes.any { b -> b !in 0x20..0x7E }) return null
        val type = String(typeBytes, StandardCharsets.US_ASCII)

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
        return BoxHeader(
            offset = offset,
            type = type,
            headerSize = headerSize,
            size = size,
            isExtendedSize = isExtended,
            isSizeZero = isSizeZero,
        )
    }

    private fun writeBoxSizeAt(raf: RandomAccessFile, box: BoxHeader, newSize: Long) {
        if (box.isExtendedSize) {
            raf.seek(box.offset + 8L)
            raf.writeLong(newSize)
        } else {
            raf.seek(box.offset)
            raf.writeInt(newSize.toInt())
        }
    }

    private fun writeBoxHeaderBytes(output: FileOutputStream, box: BoxHeader, newSize: Long) {
        val header = ByteArray(box.headerSize)
        if (box.isExtendedSize) {
            // rawSize = 1
            header[0] = 0
            header[1] = 0
            header[2] = 0
            header[3] = 1
            writeAsciiType(header, 4, box.type)
            for (i in 0 until 8) {
                header[8 + i] = ((newSize ushr ((7 - i) * 8)) and 0xFFL).toByte()
            }
        } else {
            val s = newSize.toInt()
            header[0] = ((s ushr 24) and 0xFF).toByte()
            header[1] = ((s ushr 16) and 0xFF).toByte()
            header[2] = ((s ushr 8) and 0xFF).toByte()
            header[3] = (s and 0xFF).toByte()
            writeAsciiType(header, 4, box.type)
        }
        output.write(header)
    }

    private fun writeAsciiType(dest: ByteArray, offset: Int, type: String) {
        for (i in 0 until 4) {
            dest[offset + i] = type[i].code.toByte()
        }
    }

    private fun copyExactBytes(input: FileInputStream, output: FileOutputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) throw IllegalStateException("Unexpected EOF while copying MP4 bytes (remaining=$remaining)")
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
                if (read <= 0) throw IllegalStateException("Unexpected EOF while skipping MP4 bytes (remaining=$remaining)")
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
}
