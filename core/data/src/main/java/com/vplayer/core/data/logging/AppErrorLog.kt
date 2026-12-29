package com.vplayer.core.data.logging

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class LogShareRange(val fileSlug: String, val displayLabelEn: String) {
    LAST_HOUR("last_hour", "Last hour"),
    TODAY("today", "Today"),
    ALL("all", "Full log"),
}

internal data class LogEntry(
    val timestampMs: Long?,
    val rawText: String,
)

/**
 * Lightweight, local-only persistent error and crash logger saved inside app-internal storage
 * (`filesDir/vplayer_error_log.txt`). Also records Android background process exits (API 30+),
 * filters logs by time range, and exports shareable `.txt` files via FileProvider.
 */
object AppErrorLog {
    private const val LOG_FILE_NAME = "vplayer_error_log.txt"
    private const val LAST_CRASH_FILE_NAME = "vplayer_last_crash.txt"
    private const val SHARED_LOGS_DIR = "shared_logs"
    private const val PREFS_NAME = "vplayer_error_log_prefs"
    private const val KEY_LAST_EXIT_TS = "last_recorded_exit_timestamp_ms"
    private const val MAX_LOG_BYTES = 192 * 1024 // 192 KB rolling cap
    private const val TRIM_TARGET_BYTES = 128 * 1024
    private const val MAX_EXPORT_FILES_KEPT = 5
    private const val MAX_EXIT_REASONS = 20
    private const val MAX_EXIT_TRACE_BYTES = 2 * 1024
    private const val ONE_HOUR_MS = 60L * 60L * 1000L
    private const val ONE_DAY_MS = 24L * ONE_HOUR_MS
    private const val ANDROID_TAG = "VPlayerError"

    private val entryHeaderRegex = Regex(
        """^\[(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})] \[""",
    )

    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var lastCrashFile: File? = null

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var appVersionLabel: String = "unknown"

    @Volatile
    private var isInitialized: Boolean = false

    private val _logText = MutableStateFlow("")
    val logText: StateFlow<String> = _logText.asStateFlow()

    private val _lastCrashText = MutableStateFlow("")
    val lastCrashText: StateFlow<String> = _lastCrashText.asStateFlow()

    fun init(context: Context, versionName: String = "", versionCode: Long = 0L) {
        val appContext = context.applicationContext
        val file = File(appContext.filesDir, LOG_FILE_NAME)
        val crashFile = File(appContext.filesDir, LAST_CRASH_FILE_NAME)
        val version = buildString {
            append(versionName.ifBlank { "?" })
            if (versionCode > 0L) {
                append(" (")
                append(versionCode)
                append(')')
            }
        }
        synchronized(lock) {
            appContextRef = appContext
            logFile = file
            lastCrashFile = crashFile
            appVersionLabel = version
            isInitialized = true
            _logText.value = readFileSafe(file)
            _lastCrashText.value = readFileSafe(crashFile)
        }
        recordHistoricalProcessExits(appContext)
    }

    /**
     * Installs an uncaught-exception handler that records the crash synchronously to disk
     * before delegating to Android's previous default handler.
     */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                logFatalSync(
                    tag = "CRASH:${thread.name}",
                    message = throwable.message ?: throwable.javaClass.simpleName,
                    throwable = throwable,
                )
            } catch (_: Throwable) {
                // Never mask the original crash inside the handler itself.
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    /**
     * Appends a non-fatal error asynchronously on [Dispatchers.IO] and logs to Logcat.
     */
    fun record(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (throwable != null) {
            Log.e(ANDROID_TAG, "[$tag] $message", throwable)
        } else {
            Log.e(ANDROID_TAG, "[$tag] $message")
        }
        val entry = formatEntry(level = "ERROR", tag = tag, message = message, throwable = throwable)
        ioScope.launch {
            appendEntrySync(entry)
        }
    }

    /**
     * Appends a diagnostic warning asynchronously on [Dispatchers.IO].
     */
    fun warn(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        if (throwable != null) {
            Log.w(ANDROID_TAG, "[$tag] $message", throwable)
        } else {
            Log.w(ANDROID_TAG, "[$tag] $message")
        }
        val entry = formatEntry(level = "WARN", tag = tag, message = message, throwable = throwable)
        ioScope.launch {
            appendEntrySync(entry)
        }
    }

    /**
     * Appends a concise lifecycle/trace info entry asynchronously on [Dispatchers.IO].
     */
    fun info(
        tag: String,
        message: String,
    ) {
        Log.i(ANDROID_TAG, "[$tag] $message")
        val entry = formatEntry(level = "INFO", tag = tag, message = message, throwable = null)
        ioScope.launch {
            appendEntrySync(entry)
        }
    }

    /**
     * Writes a fatal crash entry synchronously so it survives immediate process termination.
     */
    fun logFatalSync(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        Log.e(ANDROID_TAG, "[$tag] $message", throwable)
        val entry = formatEntry(level = "FATAL", tag = tag, message = message, throwable = throwable)
        appendEntrySync(entry)
        writeLastCrashSync(entry)
    }

    /**
     * Records any newly observed Android process exits (e.g. LMK / background kill / ANR /
     * crash / user swipe) into the persistent log using each exit's actual timestamp.
     * Safe no-op below Android 11 (API 30).
     */
    fun recordHistoricalProcessExits(context: Context? = appContextRef) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appContext = context?.applicationContext ?: return
        runCatching {
            val activityManager = appContext.getSystemService(ActivityManager::class.java) ?: return
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastRecordedTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            val exits = activityManager.getHistoricalProcessExitReasons(
                appContext.packageName,
                0,
                MAX_EXIT_REASONS,
            )
            val newExits = exits
                .filter { it.timestamp > lastRecordedTs }
                .sortedBy { it.timestamp }
            if (newExits.isEmpty()) return

            var maxTs = lastRecordedTs
            val formattedEntries = buildString {
                for (exitInfo in newExits) {
                    val level = exitReasonLevel(exitInfo.reason)
                    val message = formatExitInfoMessage(exitInfo)
                    append(
                        formatEntry(
                            level = level,
                            tag = "SYSTEM_EXIT",
                            message = message,
                            throwable = null,
                            timestampMs = exitInfo.timestamp,
                        ),
                    )
                    if (exitInfo.timestamp > maxTs) {
                        maxTs = exitInfo.timestamp
                    }
                }
            }
            if (formattedEntries.isNotEmpty()) {
                appendEntrySync(formattedEntries)
                prefs.edit().putLong(KEY_LAST_EXIT_TS, maxTs).apply()
            }
        }.onFailure { throwable ->
            Log.w(ANDROID_TAG, "[SYSTEM_EXIT] Failed reading historical process exit reasons", throwable)
        }
    }

    /**
     * Reloads the log file from disk into [logText], pulling any fresh system exit records first.
     */
    fun refresh() {
        ioScope.launch {
            recordHistoricalProcessExits()
            val file = logFile
            val crashFile = lastCrashFile
            val text = synchronized(lock) {
                if (file != null) readFileSafe(file) else ""
            }
            val crashText = synchronized(lock) {
                if (crashFile != null) readFileSafe(crashFile) else ""
            }
            _logText.value = text
            _lastCrashText.value = crashText
        }
    }

    /**
     * Deletes the persisted error log file and clears [logText] and [lastCrashText].
     */
    fun clear() {
        synchronized(lock) {
            runCatching { logFile?.delete() }
            runCatching { lastCrashFile?.delete() }
            _logText.value = ""
            _lastCrashText.value = ""
        }
    }

    /**
     * Computes the inclusive start timestamp for [range], or `null` for [LogShareRange.ALL].
     */
    fun computeRangeCutoffMs(
        range: LogShareRange,
        nowMs: Long = System.currentTimeMillis(),
    ): Long? = when (range) {
        LogShareRange.LAST_HOUR -> nowMs - ONE_HOUR_MS
        LogShareRange.TODAY -> Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        LogShareRange.ALL -> null
    }

    /**
     * Filters raw log text down to entries belonging to [range].
     */
    fun filterLogByRange(
        rawLog: String,
        range: LogShareRange,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        if (rawLog.isBlank()) return ""
        val cutoffMs = computeRangeCutoffMs(range, nowMs) ?: return rawLog.trimEnd()
        val matching = parseEntries(rawLog).filter { entry ->
            entry.timestampMs != null && entry.timestampMs >= cutoffMs
        }
        return matching.joinToString(separator = "\n\n") { it.rawText.trimEnd() }
    }

    /**
     * Counts log entries falling within [range] for UI display inside the share range picker.
     */
    fun countEntriesInRange(
        rawLog: String,
        range: LogShareRange,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        if (rawLog.isBlank()) return 0
        val entries = parseEntries(rawLog)
        val cutoffMs = computeRangeCutoffMs(range, nowMs) ?: return entries.size
        return entries.count { it.timestampMs != null && it.timestampMs >= cutoffMs }
    }

    /**
     * Returns the full shareable report including device info header, system process exit summary,
     * and log entries filtered by [range].
     */
    fun buildShareReport(
        currentLog: String = _logText.value,
        range: LogShareRange = LogShareRange.ALL,
        nowMs: Long = System.currentTimeMillis(),
        systemExitsReport: String? = null,
    ): String = buildString {
        val filteredLog = filterLogByRange(currentLog, range, nowMs)
        val cutoffMs = computeRangeCutoffMs(range, nowMs)

        appendLine("V-Player Diagnostic Log")
        appendLine("Range: ${range.displayLabelEn}")
        if (cutoffMs != null) {
            appendLine("From: ${formatTimestamp(cutoffMs)}")
        }
        appendLine("Exported: ${formatTimestamp(nowMs)}")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("App: $appVersionLabel")
        appendLine("----------------------------------------")
        val lastCrash = synchronized(lock) { _lastCrashText.value }
        if (lastCrash.isNotBlank()) {
            appendLine("Last Fatal Crash:")
            appendLine(lastCrash.trimEnd())
            appendLine("----------------------------------------")
        }
        if (!systemExitsReport.isNullOrBlank()) {
            appendLine("System Process Exits (Background Kills / Crashes / ANR):")
            appendLine(systemExitsReport.trimEnd())
            appendLine("----------------------------------------")
        }
        appendLine("Application Events:")
        if (filteredLog.isBlank()) {
            appendLine("(empty)")
        } else {
            append(filteredLog.trimEnd())
            appendLine()
        }
    }

    /**
     * Generates a `.txt` report file in `cacheDir/shared_logs/` containing the selected [range]
     * plus Android historical process exit records (API 30+), ready for sharing.
     */
    fun createShareLogFile(
        context: Context,
        range: LogShareRange,
        nowMs: Long = System.currentTimeMillis(),
    ): File {
        val appContext = context.applicationContext
        recordHistoricalProcessExits(appContext)
        val currentLog = synchronized(lock) {
            val file = logFile
            if (file != null && file.exists()) readFileSafe(file) else _logText.value
        }
        val exitsSummary = readSystemExitsReport(appContext, range, nowMs)
        val report = buildShareReport(
            currentLog = currentLog,
            range = range,
            nowMs = nowMs,
            systemExitsReport = exitsSummary,
        )

        val dir = File(appContext.cacheDir, SHARED_LOGS_DIR).apply { mkdirs() }
        pruneOldExportFiles(dir, nowMs)

        val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val targetFile = File(dir, "vplayer_log_${range.fileSlug}_${fileStamp}.txt")
        targetFile.writeText(report, Charsets.UTF_8)
        return targetFile
    }

    /**
     * Creates a `.txt` report file for [range] and returns its `FileProvider` content URI.
     */
    fun exportShareLogUri(
        context: Context,
        range: LogShareRange,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<Uri> = runCatching {
        val file = createShareLogFile(context, range, nowMs)
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
    }

    /**
     * Creates a dedicated `.txt` file containing only device metadata and the last recorded fatal crash.
     */
    fun createLastCrashShareFile(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): File {
        val appContext = context.applicationContext
        val crash = synchronized(lock) {
            val file = lastCrashFile
            if (file != null && file.exists()) readFileSafe(file) else _lastCrashText.value
        }
        val report = buildString {
            appendLine("V-Player Last Crash Report")
            appendLine("Exported: ${formatTimestamp(nowMs)}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("App: $appVersionLabel")
            appendLine("----------------------------------------")
            if (crash.isBlank()) {
                appendLine("(no fatal crash recorded)")
            } else {
                appendLine(crash.trimEnd())
            }
        }
        val dir = File(appContext.cacheDir, SHARED_LOGS_DIR).apply { mkdirs() }
        pruneOldExportFiles(dir, nowMs)
        val fileStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val targetFile = File(dir, "vplayer_last_crash_${fileStamp}.txt")
        targetFile.writeText(report, Charsets.UTF_8)
        return targetFile
    }

    fun exportLastCrashUri(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<Uri> = runCatching {
        val file = createLastCrashShareFile(context, nowMs)
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
    }

    /**
     * Builds a summary of Android's historical process exits for [range] so background kills
     * always appear in the exported `.txt` even if the app log was previously cleared.
     */
    internal fun readSystemExitsReport(
        context: Context,
        range: LogShareRange,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "(Not available on Android versions below 11 / API 30)"
        }
        return runCatching {
            val activityManager = context.getSystemService(ActivityManager::class.java)
                ?: return "(ActivityManager unavailable)"
            val cutoffMs = computeRangeCutoffMs(range, nowMs)
            val exits = activityManager.getHistoricalProcessExitReasons(
                context.packageName,
                0,
                MAX_EXIT_REASONS,
            )
            val filtered = exits
                .filter { cutoffMs == null || it.timestamp >= cutoffMs }
                .sortedBy { it.timestamp }
            if (filtered.isEmpty()) {
                return "(No system process exits recorded in this range)"
            }
            buildString {
                for (exitInfo in filtered) {
                    append('[')
                    append(formatTimestamp(exitInfo.timestamp))
                    append("] [")
                    append(exitReasonLevel(exitInfo.reason))
                    append("] ")
                    appendLine(formatExitInfoMessage(exitInfo))
                }
            }
        }.getOrElse { throwable ->
            "(Failed to query system process exits: ${throwable.javaClass.simpleName})"
        }
    }

    /**
     * Pure parser exposed for JVM unit tests.
     */
    internal fun parseEntries(rawLog: String): List<LogEntry> {
        if (rawLog.isBlank()) return emptyList()
        val entries = mutableListOf<LogEntry>()
        var currentTimestamp: Long? = null
        val currentLines = mutableListOf<String>()
        var hasContent = false

        fun flushCurrent() {
            if (!hasContent) return
            val block = currentLines.joinToString("\n").trimEnd()
            if (block.isNotEmpty()) {
                entries.add(LogEntry(timestampMs = currentTimestamp, rawText = block))
            }
            currentLines.clear()
            hasContent = false
        }

        for (line in rawLog.lineSequence()) {
            val match = entryHeaderRegex.find(line)
            if (match != null) {
                flushCurrent()
                currentTimestamp = parseTimestamp(match.groupValues[1])
                currentLines.add(line)
                hasContent = true
            } else if (hasContent || line.isNotBlank()) {
                currentLines.add(line)
                hasContent = true
            }
        }
        flushCurrent()
        return entries
    }

    /**
     * Pure formatter exposed for JVM unit tests.
     */
    internal fun formatEntry(
        level: String,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ): String = buildString {
        append('[')
        append(formatTimestamp(timestampMs))
        append("] [")
        append(level)
        append("] [")
        append(tag)
        append("] ")
        appendLine(message.ifBlank { "(no message)" })
        if (throwable != null) {
            val sw = StringWriter()
            PrintWriter(sw).use { pw -> throwable.printStackTrace(pw) }
            val stack = sw.toString().trimEnd()
            appendLine(if (stack.length > 4_000) stack.take(4_000) + "\n... (truncated)" else stack)
        }
        appendLine()
    }

    private fun pruneOldExportFiles(dir: File, nowMs: Long) {
        runCatching {
            val files = dir.listFiles { file ->
                file.isFile && file.name.startsWith("vplayer_log_") && file.name.endsWith(".txt")
            } ?: return
            val expired = files.filter { nowMs - it.lastModified() > ONE_DAY_MS }
            expired.forEach { runCatching { it.delete() } }

            val remaining = dir.listFiles { file ->
                file.isFile && file.name.startsWith("vplayer_log_") && file.name.endsWith(".txt")
            }?.sortedByDescending { it.lastModified() } ?: return
            if (remaining.size > MAX_EXPORT_FILES_KEPT) {
                remaining.drop(MAX_EXPORT_FILES_KEPT).forEach { runCatching { it.delete() } }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun formatExitInfoMessage(exitInfo: ApplicationExitInfo): String {
        val reasonLabel = exitReasonLabel(exitInfo.reason)
        val importanceLabel = importanceLabel(exitInfo.importance)
        val pssMb = if (exitInfo.pss > 0L) String.format(Locale.US, "%.1fMB", exitInfo.pss / 1024.0) else "n/a"
        val rssMb = if (exitInfo.rss > 0L) String.format(Locale.US, "%.1fMB", exitInfo.rss / 1024.0) else "n/a"
        val desc = exitInfo.description?.trim()?.takeIf { it.isNotEmpty() } ?: "none"
        val base = "Process '${exitInfo.processName}' exited: reason=$reasonLabel (${exitInfo.reason}), " +
            "importance=$importanceLabel (${exitInfo.importance}), status=${exitInfo.status}, " +
            "pss=$pssMb, rss=$rssMb, desc=$desc"
        val traceSnippet = runCatching {
            exitInfo.traceInputStream?.use { stream ->
                val buffer = ByteArray(MAX_EXIT_TRACE_BYTES)
                val read = stream.read(buffer)
                if (read > 0) String(buffer, 0, read, Charsets.UTF_8).trim() else ""
            }.orEmpty()
        }.getOrDefault("")
        return if (traceSnippet.isNotEmpty()) {
            "$base\nTrace snippet:\n$traceSnippet"
        } else {
            base
        }
    }

    fun exitReasonLabel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER_KILL"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY_KILL"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        else -> "REASON_$reason"
    }

    fun exitReasonLevel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        -> "FATAL"

        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_FREEZER,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_PERMISSION_CHANGE,
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        -> "WARN"

        else -> "INFO"
    }

    private fun importanceLabel(importance: Int): String = when (importance) {
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "FOREGROUND"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "FOREGROUND_SERVICE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "VISIBLE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "PERCEPTIBLE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE_PRE_26 -> "PERCEPTIBLE_PRE_26"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_CANT_SAVE_STATE -> "CANT_SAVE_STATE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "SERVICE"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "CACHED_BACKGROUND"
        ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE -> "GONE"
        else -> "IMPORTANCE_$importance"
    }

    private fun appendEntrySync(entry: String) {
        synchronized(lock) {
            val file = logFile ?: return
            if (!isInitialized) return
            runCatching {
                file.parentFile?.mkdirs()
                val existing = if (file.exists()) file.readText(Charsets.UTF_8) else ""
                val combined = if (existing.toByteArray(Charsets.UTF_8).size + entry.toByteArray(Charsets.UTF_8).size > MAX_LOG_BYTES) {
                    val trimmed = existing.takeLast(TRIM_TARGET_BYTES)
                    val nextBreak = trimmed.indexOf("\n[")
                    val aligned = if (nextBreak >= 0) trimmed.substring(nextBreak + 1) else trimmed
                    aligned + entry
                } else {
                    existing + entry
                }
                file.writeText(combined, Charsets.UTF_8)
                _logText.value = combined
            }
        }
    }

    private fun writeLastCrashSync(entry: String) {
        synchronized(lock) {
            val crashFile = lastCrashFile ?: return
            if (!isInitialized) return
            runCatching {
                crashFile.parentFile?.mkdirs()
                crashFile.writeText(entry, Charsets.UTF_8)
                _lastCrashText.value = entry
            }
        }
    }

    private fun readFileSafe(file: File): String = runCatching {
        if (file.exists()) file.readText(Charsets.UTF_8) else ""
    }.getOrDefault("")

    private fun formatTimestamp(ms: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return formatter.format(Date(ms))
    }

    private fun parseTimestamp(raw: String): Long? = runCatching {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        formatter.isLenient = false
        formatter.parse(raw)?.time
    }.getOrNull()
}
