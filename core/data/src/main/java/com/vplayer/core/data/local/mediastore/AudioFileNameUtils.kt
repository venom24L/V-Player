package com.vplayer.core.data.local.mediastore

import java.util.Locale

/**
 * Pure Kotlin filename sanitization, extension preservation, and collision avoidance utilities.
 * Designed for Android external storage (FUSE / exFAT / FAT32) where filenames are
 * case-insensitive and must not contain reserved filesystem characters.
 */
object AudioFileNameUtils {

    private val FORBIDDEN_CHARS_REGEX = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]")
    private val MULTI_WHITESPACE_REGEX = Regex("\\s+")
    private val EXTENSION_REGEX = Regex("^[A-Za-z0-9]{1,10}$")

    private val WINDOWS_RESERVED_BASES = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )

    private const val MAX_BASE_UTF8_BYTES = 180

    fun extractExtension(fileName: String, mimeType: String = ""): String {
        val trimmed = fileName.trim()
        val dotIdx = trimmed.lastIndexOf('.')
        if (dotIdx > 0 && dotIdx < trimmed.lastIndex) {
            val ext = trimmed.substring(dotIdx + 1)
            if (EXTENSION_REGEX.matches(ext)) {
                return ext
            }
        }
        return when (mimeType.lowercase(Locale.ROOT).substringBefore(';').trim()) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/mp4a-latm", "audio/aac" -> "m4a"
            "audio/opus" -> "opus"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
            else -> ""
        }
    }

    fun isSupportedTagFormat(fileName: String, mimeType: String = ""): Boolean {
        val ext = extractExtension(fileName, mimeType).lowercase(Locale.ROOT)
        if (ext in SUPPORTED_TAG_EXTENSIONS) return true
        val normalizedMime = mimeType.lowercase(Locale.ROOT).substringBefore(';').trim()
        return normalizedMime in SUPPORTED_TAG_MIME_TYPES
    }

    /**
     * Strips forbidden filename characters (`\ / : * ? " < > |` and control chars),
     * collapses whitespace, strips leading/trailing dots, guards reserved names,
     * and caps UTF-8 byte length safely under filesystem limits.
     */
    fun sanitizeFileBaseName(
        rawTitle: String,
        fallback: String = "audio",
    ): String {
        val cleaned = cleanCore(rawTitle)
        if (cleaned.isNotEmpty()) return cleaned
        val fallbackCleaned = cleanCore(fallback)
        return fallbackCleaned.ifEmpty { "audio" }
    }

    private fun cleanCore(input: String): String {
        var s = input
            .replace(FORBIDDEN_CHARS_REGEX, " ")
            .replace(MULTI_WHITESPACE_REGEX, " ")
            .trim()
        // Strip leading and trailing dots/spaces so hidden dotfiles or FAT trailing dots cannot occur.
        s = s.trim('.', ' ')
        if (s.isEmpty() || s == "." || s == "..") return ""
        if (s.uppercase(Locale.ROOT) in WINDOWS_RESERVED_BASES) {
            s = "${s}_"
        }
        return truncateUtf8Bytes(s, MAX_BASE_UTF8_BYTES).trim('.', ' ')
    }

    private fun truncateUtf8Bytes(value: String, maxBytes: Int): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return value
        val sb = StringBuilder(value.length)
        var usedBytes = 0
        var i = 0
        while (i < value.length) {
            val codePoint = value.codePointAt(i)
            val charCount = Character.charCount(codePoint)
            val chunk = value.substring(i, i + charCount)
            val chunkBytes = chunk.toByteArray(Charsets.UTF_8).size
            if (usedBytes + chunkBytes > maxBytes) break
            sb.append(chunk)
            usedBytes += chunkBytes
            i += charCount
        }
        return sb.toString()
    }

    /**
     * Builds a collision-free filename preserving the original extension.
     * [existingSiblingNames] MUST contain filenames of *other* items in the same directory
     * (excluding the file currently being renamed). Comparison is case-insensitive.
     */
    fun resolveUniqueFileName(
        desiredTitle: String,
        currentFileName: String,
        mimeType: String = "",
        existingSiblingNames: Set<String> = emptySet(),
    ): String {
        val ext = extractExtension(currentFileName, mimeType)
        val fallbackBase = currentFileName.substringBeforeLast('.').ifBlank { "audio" }
        val base = sanitizeFileBaseName(desiredTitle, fallback = fallbackBase)
        val normalizedSiblings = existingSiblingNames
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toHashSet()

        fun formatCandidate(suffix: String): String =
            if (ext.isNotEmpty()) "$base$suffix.$ext" else "$base$suffix"

        val primary = formatCandidate("")
        if (primary.lowercase(Locale.ROOT) !in normalizedSiblings) {
            return primary
        }
        var counter = 2
        while (counter < 10_000) {
            val candidate = formatCandidate(" ($counter)")
            if (candidate.lowercase(Locale.ROOT) !in normalizedSiblings) {
                return candidate
            }
            counter++
        }
        return formatCandidate(" (${System.currentTimeMillis()})")
    }

    private val SUPPORTED_TAG_EXTENSIONS = setOf(
        "mp3", "m4a", "mp4", "m4b", "opus", "ogg", "oga", "flac", "wav", "aac", "wma",
    )

    private val SUPPORTED_TAG_MIME_TYPES = setOf(
        "audio/mpeg", "audio/mp3",
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/mp4a-latm", "audio/aac",
        "audio/opus", "audio/ogg", "application/ogg",
        "audio/flac", "audio/x-flac",
        "audio/wav", "audio/x-wav", "audio/wave",
        "audio/x-ms-wma",
    )
}
