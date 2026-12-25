package com.example

import android.app.ApplicationExitInfo
import com.vplayer.core.data.logging.AppErrorLog
import com.vplayer.core.data.logging.LogShareRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class AppErrorLogTest {

    private fun ts(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(ms))

    private fun fixedTime(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `buildShareReport includes header system exits and recorded entries`() {
        val report = AppErrorLog.buildShareReport(
            currentLog = "[2026-12-22 10:00:00.000] [ERROR] [MediaController] Connection failed",
            range = LogShareRange.ALL,
            systemExitsReport = "[2026-12-22 09:58:00.000] [WARN] Process 'com.example' exited: reason=LOW_MEMORY_KILL (3)",
        )
        assertTrue(report.contains("V-Player Diagnostic Log"))
        assertTrue(report.contains("Range: Full log"))
        assertTrue(report.contains("LOW_MEMORY_KILL"))
        assertTrue(report.contains("Connection failed"))
    }

    @Test
    fun `buildShareReport marks empty log explicitly`() {
        val report = AppErrorLog.buildShareReport(currentLog = "")
        assertTrue(report.contains("(empty)"))
    }

    @Test
    fun `filterLogByRange filters last hour today and full log preserving stack traces`() {
        val nowMs = fixedTime(2026, Calendar.DECEMBER, 25, 14, 30)
        val recentMs = nowMs - 20L * 60L * 1000L // 14:10 today (in last hour)
        val earlierTodayMs = fixedTime(2026, Calendar.DECEMBER, 25, 9, 15) // 09:15 today
        val yesterdayMs = fixedTime(2026, Calendar.DECEMBER, 24, 22, 0) // yesterday

        val rawLog = buildString {
            appendLine("[${ts(yesterdayMs)}] [WARN] [SYSTEM_EXIT] Process killed yesterday")
            appendLine()
            appendLine("[${ts(earlierTodayMs)}] [ERROR] [PlaybackService] Earlier today error")
            appendLine("java.lang.IllegalStateException: Boom")
            appendLine("    at com.vplayer.Test.run(Test.kt:12)")
            appendLine()
            appendLine("[${ts(recentMs)}] [INFO] [AppLifecycle] Recent startup")
        }

        val lastHour = AppErrorLog.filterLogByRange(rawLog, LogShareRange.LAST_HOUR, nowMs)
        assertTrue(lastHour.contains("Recent startup"))
        assertFalse(lastHour.contains("Earlier today error"))
        assertFalse(lastHour.contains("killed yesterday"))
        assertEquals(1, AppErrorLog.countEntriesInRange(rawLog, LogShareRange.LAST_HOUR, nowMs))

        val today = AppErrorLog.filterLogByRange(rawLog, LogShareRange.TODAY, nowMs)
        assertTrue(today.contains("Recent startup"))
        assertTrue(today.contains("Earlier today error"))
        assertTrue(today.contains("IllegalStateException: Boom"))
        assertFalse(today.contains("killed yesterday"))
        assertEquals(2, AppErrorLog.countEntriesInRange(rawLog, LogShareRange.TODAY, nowMs))

        val all = AppErrorLog.filterLogByRange(rawLog, LogShareRange.ALL, nowMs)
        assertTrue(all.contains("Recent startup"))
        assertTrue(all.contains("Earlier today error"))
        assertTrue(all.contains("killed yesterday"))
        assertEquals(3, AppErrorLog.countEntriesInRange(rawLog, LogShareRange.ALL, nowMs))
    }

    @Test
    fun `exitReasonLabel and level map background kills and crashes accurately`() {
        assertEquals("LOW_MEMORY_KILL", AppErrorLog.exitReasonLabel(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals("WARN", AppErrorLog.exitReasonLevel(ApplicationExitInfo.REASON_LOW_MEMORY))

        assertEquals("FREEZER_KILL", AppErrorLog.exitReasonLabel(ApplicationExitInfo.REASON_FREEZER))
        assertEquals("WARN", AppErrorLog.exitReasonLevel(ApplicationExitInfo.REASON_FREEZER))

        assertEquals("ANR", AppErrorLog.exitReasonLabel(ApplicationExitInfo.REASON_ANR))
        assertEquals("FATAL", AppErrorLog.exitReasonLevel(ApplicationExitInfo.REASON_ANR))

        assertEquals("CRASH", AppErrorLog.exitReasonLabel(ApplicationExitInfo.REASON_CRASH))
        assertEquals("FATAL", AppErrorLog.exitReasonLevel(ApplicationExitInfo.REASON_CRASH))

        assertEquals("USER_REQUESTED", AppErrorLog.exitReasonLabel(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertEquals("INFO", AppErrorLog.exitReasonLevel(ApplicationExitInfo.REASON_USER_REQUESTED))
    }
}
