package com.vplayer.core.data.logging

import android.content.Context
import android.os.Build
import android.util.Log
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
import java.util.Date
import java.util.Locale

/**
 * Lightweight, local-only persistent error and crash logger saved inside app-internal storage
 * (`filesDir/vplayer_error_log.txt`). No permissions required, bounded to [MAX_LOG_BYTES] so it
 * stays tiny on low-memory devices like Galaxy A06 (4GB RAM).
 */
object AppErrorLog {
    private const val LOG_FILE_NAME = "vplayer_error_log.txt"
    private const val MAX_LOG_BYTES = 192 * 1024 // 192 KB rolling cap
    private const val TRIM_TARGET_BYTES = 128 * 1024
    private const val ANDROID_TAG = "VPlayerError"

    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var appVersionLabel: String = "unknown"

    @Volatile
    private var isInitialized: Boolean = false

    private val _logText = MutableStateFlow("")
    val logText: StateFlow<String> = _logText.asStateFlow()

    fun init(context: Context, versionName: String = "", versionCode: Long = 0L) {
        val appContext = context.applicationContext
        val file = File(appContext.filesDir, LOG_FILE_NAME)
        val version = buildString {
            append(versionName.ifBlank { "?" })
            if (versionCode > 0L) {
                append(" (")
                append(versionCode)
                append(')')
            }
        }
        synchronized(lock) {
            logFile = file
            appVersionLabel = version
            isInitialized = true
            _logText.value = readFileSafe(file)
        }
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
    }

    /**
     * Reloads the log file from disk into [logText]. Useful when opening the Error Log screen.
     */
    fun refresh() {
        ioScope.launch {
            val file = logFile ?: return@launch
            val text = synchronized(lock) { readFileSafe(file) }
            _logText.value = text
        }
    }

    /**
     * Deletes the persisted error log file and clears [logText].
     */
    fun clear() {
        synchronized(lock) {
            runCatching { logFile?.delete() }
            _logText.value = ""
        }
    }

    /**
     * Returns the full shareable report including device info header.
     */
    fun buildShareReport(currentLog: String = _logText.value): String = buildString {
        appendLine("V-Player Error Log")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("App: $appVersionLabel")
        appendLine("Exported: ${formatTimestamp(System.currentTimeMillis())}")
        appendLine("----------------------------------------")
        if (currentLog.isBlank()) {
            appendLine("(empty)")
        } else {
            append(currentLog.trimEnd())
            appendLine()
        }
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

    private fun readFileSafe(file: File): String = runCatching {
        if (file.exists()) file.readText(Charsets.UTF_8) else ""
    }.getOrDefault("")

    private fun formatTimestamp(ms: Long): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return formatter.format(Date(ms))
    }
}
