package com.example

import com.vplayer.core.data.logging.AppErrorLog
import org.junit.Assert.assertTrue
import org.junit.Test

class AppErrorLogTest {

    @Test
    fun `buildShareReport includes header and recorded entries`() {
        val report = AppErrorLog.buildShareReport(
            currentLog = "[2026-12-22 10:00:00.000] [ERROR] [MediaController] Connection failed",
        )
        assertTrue(report.contains("V-Player Error Log"))
        assertTrue(report.contains("Connection failed"))
    }

    @Test
    fun `buildShareReport marks empty log explicitly`() {
        val report = AppErrorLog.buildShareReport(currentLog = "")
        assertTrue(report.contains("(empty)"))
    }
}
