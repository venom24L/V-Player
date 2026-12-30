package com.example

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.designsystem.theme.VPlayerTheme
import com.vplayer.core.player.engine.AppLanguage
import com.vplayer.core.player.engine.AppPreferences
import com.vplayer.core.player.engine.AppPreferencesStore
import com.vplayer.core.player.engine.DailyPlayTimeEntry
import com.vplayer.core.player.engine.PlayTimeDailyHistory
import com.vplayer.feature.library.SettingsScreen
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class PlayTimeDailyHistoryTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `daily history parse serialize retention and malformed input safety`() {
        val raw = """
            2026-12-28|120000|60000
            bad-line
            2026-12-29|-5|1000
            2026-12-29|300000|90000
            2026-12-30|0|0
            not-a-date|10|10
        """.trimIndent()
        val parsed = PlayTimeDailyHistory.parse(raw)
        assertEquals(2, parsed.size)
        assertEquals(DailyPlayTimeEntry("2026-12-28", 120_000L, 60_000L), parsed["2026-12-28"])
        assertEquals(DailyPlayTimeEntry("2026-12-29", 300_000L, 91_000L), parsed["2026-12-29"])

        val roundTrip = PlayTimeDailyHistory.parse(PlayTimeDailyHistory.serialize(parsed))
        assertEquals(parsed, roundTrip)

        // Retention enforces a true 400-day rolling calendar window (today + prior 399 days),
        // even when only a few sparse entries exist.
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val nowCal = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.DECEMBER, 30, 12, 0, 0)
        }
        val nowMs = nowCal.timeInMillis
        val cutoffKey = PlayTimeDailyHistory.retentionCutoffDateKey(nowMs, utc) // 399 days before 2026-12-30
        val tooOldCal = Calendar.getInstance(utc).apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, -400)
        }
        val tooOldKey = PlayTimeDailyHistory.dateKeyForCalendar(tooOldCal)
        val todayKey = PlayTimeDailyHistory.todayDateKey(nowMs, utc)

        val sparse = mapOf(
            tooOldKey to DailyPlayTimeEntry(tooOldKey, 50_000L, 10_000L),
            cutoffKey to DailyPlayTimeEntry(cutoffKey, 20_000L, 5_000L),
            todayKey to DailyPlayTimeEntry(todayKey, 15_000L, 0L),
            "2026-02-30" to DailyPlayTimeEntry("2026-02-30", 1_000L, 1_000L), // impossible date
            "2026-13-01" to DailyPlayTimeEntry("2026-13-01", 1_000L, 1_000L), // invalid month
        )
        val pruned = PlayTimeDailyHistory.pruneToRollingWindow(sparse, nowMs, utc)
        assertEquals(setOf(cutoffKey, todayKey), pruned.keys)

        // Local timezone boundary: 2026-12-30 22:30 UTC is 2026-12-31 01:30 in Asia/Riyadh (UTC+3)
        val lateUtcMs = Calendar.getInstance(utc).apply {
            clear()
            set(2026, Calendar.DECEMBER, 30, 22, 30, 0)
        }.timeInMillis
        assertEquals("2026-12-30", PlayTimeDailyHistory.todayDateKey(lateUtcMs, utc))
        assertEquals(
            "2026-12-31",
            PlayTimeDailyHistory.todayDateKey(lateUtcMs, java.util.TimeZone.getTimeZone("Asia/Riyadh")),
        )

        // Snapshot consistency across single timestamp
        val snap = PlayTimeDailyHistory.snapshot(pruned, nowMs, utc)
        assertEquals(todayKey, snap.todayKey)
        assertEquals(15_000L, snap.todayEntry?.musicMs)
        assertEquals(snap.weekMusicMs + snap.weekVideoMs, snap.weeklyTotalsMs.sum())

        // Overflow safety
        val saturated = PlayTimeDailyHistory.addDelta(
            current = mapOf(todayKey to DailyPlayTimeEntry(todayKey, Long.MAX_VALUE - 10L, 0L)),
            dateKey = todayKey,
            musicDeltaMs = 1_000L,
            videoDeltaMs = 0L,
            nowMs = nowMs,
            timeZone = utc,
        )
        assertEquals(Long.MAX_VALUE, saturated[todayKey]?.musicMs)
    }

    @Test
    fun `pruning rows older than 400 days never drops cumulative totals`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val store = AppPreferencesStore(app, Dispatchers.IO)
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val newMs = System.currentTimeMillis()
        val oldCal = Calendar.getInstance(utc).apply {
            timeInMillis = newMs
            add(Calendar.DAY_OF_YEAR, -450)
        }
        val oldMs = oldCal.timeInMillis
        val oldKey = PlayTimeDailyHistory.todayDateKey(oldMs, utc)
        val newKey = PlayTimeDailyHistory.todayDateKey(newMs, utc)
        val before = store.preferencesFlow.first()

        // Write an old session (450 days ago)
        store.addPlayTime(musicDeltaMs = 500_000L, videoDeltaMs = 200_000L, nowMs = oldMs, timeZone = utc)

        // Write a current session today, pruning oldKey from dailyPlayTime
        store.addPlayTime(musicDeltaMs = 100_000L, videoDeltaMs = 50_000L, nowMs = newMs, timeZone = utc)

        val after = store.preferencesFlow.first()
        // Cumulative Music, Video, and Total keep ALL historical playback intact
        assertEquals(before.musicPlayTimeMs + 600_000L, after.musicPlayTimeMs)
        assertEquals(before.videoPlayTimeMs + 250_000L, after.videoPlayTimeMs)
        assertEquals(before.totalPlayTimeMs + 850_000L, after.totalPlayTimeMs)
        // Old row > 400 days is pruned from daily buckets
        assertTrue(!after.dailyPlayTime.containsKey(oldKey))
        // New row reflects only its own delta on top of any prior baseline for today
        val beforeNew = before.dailyPlayTime[newKey]
        assertEquals(
            DailyPlayTimeEntry(
                dateKey = newKey,
                musicMs = (beforeNew?.musicMs ?: 0L) + 100_000L,
                videoMs = (beforeNew?.videoMs ?: 0L) + 50_000L,
            ),
            after.dailyPlayTime[newKey],
        )
    }

    @Test
    fun `addPlayTime updates cumulative totals and daily buckets across restarts`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val today = PlayTimeDailyHistory.todayDateKey()
        val yesterday = PlayTimeDailyHistory.yesterdayDateKey()

        val store1 = AppPreferencesStore(app, Dispatchers.IO)
        val before = store1.preferencesFlow.first()
        store1.addPlayTime(musicDeltaMs = 600_000L, videoDeltaMs = 120_000L, dateKey = today)
        store1.addPlayTime(musicDeltaMs = 300_000L, videoDeltaMs = 0L, dateKey = yesterday)

        val store2 = AppPreferencesStore(app, Dispatchers.IO)
        val prefs = store2.preferencesFlow.first()
        assertEquals(before.musicPlayTimeMs + 900_000L, prefs.musicPlayTimeMs)
        assertEquals(before.videoPlayTimeMs + 120_000L, prefs.videoPlayTimeMs)
        val beforeToday = before.dailyPlayTime[today]
        val beforeYesterday = before.dailyPlayTime[yesterday]
        assertEquals(
            DailyPlayTimeEntry(
                dateKey = today,
                musicMs = (beforeToday?.musicMs ?: 0L) + 600_000L,
                videoMs = (beforeToday?.videoMs ?: 0L) + 120_000L,
            ),
            prefs.dailyPlayTime[today],
        )
        assertEquals(
            DailyPlayTimeEntry(
                dateKey = yesterday,
                musicMs = (beforeYesterday?.musicMs ?: 0L) + 300_000L,
                videoMs = beforeYesterday?.videoMs ?: 0L,
            ),
            prefs.dailyPlayTime[yesterday],
        )
    }

    @Test
    fun `play time screen displays real daily history in activity card and history dialog`() {
        val today = PlayTimeDailyHistory.todayDateKey()
        val daily = mapOf(
            today to DailyPlayTimeEntry(
                dateKey = today,
                musicMs = 3_600_000L, // 1h
                videoMs = 1_800_000L, // 30m
            ),
        )

        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = false,
                        language = AppLanguage.ENGLISH,
                        musicPlayTimeMs = 7_200_000L,
                        videoPlayTimeMs = 1_800_000L,
                        dailyPlayTime = daily,
                    ),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_playtime_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("playtime_activity_card").assertIsDisplayed()
        // Real today bucket is shown when switching to Today filter
        composeRule.onNodeWithText("Today").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("01:00:00").assertIsDisplayed()
        composeRule.onNodeWithText("00:30:00").assertIsDisplayed()

        // History details dialog displays real Daily History section with today's date
        composeRule.onNodeWithText("View History Details").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playtime_history_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Daily History").assertIsDisplayed()
        composeRule.onNodeWithText(today).assertIsDisplayed()
        assertTrue(PlayTimeDailyHistory.weeklyTotalsMs(daily).sum() == 5_400_000L)
    }

    @Test
    fun `play time screen works in arabic rtl with real daily data`() {
        val today = PlayTimeDailyHistory.todayDateKey()
        val daily = mapOf(
            today to DailyPlayTimeEntry(
                dateKey = today,
                musicMs = 1_800_000L,
                videoMs = 600_000L,
            ),
        )
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = true,
                        language = AppLanguage.ARABIC,
                        musicPlayTimeMs = 1_800_000L,
                        videoPlayTimeMs = 600_000L,
                        dailyPlayTime = daily,
                    ),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_playtime_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("النشاط والإحصائيات").assertIsDisplayed()
        composeRule.onNodeWithText("عرض تفاصيل السجل").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("السجل اليومي").assertIsDisplayed()
        composeRule.onNodeWithText(today).assertIsDisplayed()
    }

    @Test
    fun `empty play time screen displays intentional empty hint and consistent insight placeholders`() {
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Ltr,
                languageTag = "en",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = false,
                        language = AppLanguage.ENGLISH,
                        musicPlayTimeMs = 0L,
                        videoPlayTimeMs = 0L,
                        dailyPlayTime = emptyMap(),
                    ),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_playtime_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("playtime_weekly_bars").assertIsDisplayed()
        composeRule.onNodeWithTag("playtime_insights_empty_hint").assertIsDisplayed()
        composeRule.onNodeWithText("Weekly activity and insights appear after active playback.").assertIsDisplayed()
        val avgBounds = composeRule.onNodeWithTag("playtime_daily_average_card").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val peakBounds = composeRule.onNodeWithTag("playtime_peak_day_card").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(avgBounds.height, peakBounds.height, 1f)
        composeRule.onNodeWithTag("playtime_view_history_button").assertIsDisplayed()
    }

    @Test
    fun `empty play time screen works cleanly in arabic rtl`() {
        composeRule.setContent {
            VPlayerTheme(
                darkTheme = true,
                layoutDirection = LayoutDirection.Rtl,
                languageTag = "ar",
            ) {
                SettingsScreen(
                    appPreferences = AppPreferences(
                        isRtl = true,
                        language = AppLanguage.ARABIC,
                        musicPlayTimeMs = 0L,
                        videoPlayTimeMs = 0L,
                        dailyPlayTime = emptyMap(),
                    ),
                    onSelectLayoutDirection = {},
                    onSelectLanguage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_playtime_row").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("playtime_weekly_bars").assertIsDisplayed()
        composeRule.onNodeWithTag("playtime_insights_empty_hint").assertIsDisplayed()
        composeRule.onNodeWithText("تظهر بيانات النشاط الأسبوعي والإحصائيات بعد التشغيل الفعلي.").assertIsDisplayed()
        val avgBounds = composeRule.onNodeWithTag("playtime_daily_average_card").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val peakBounds = composeRule.onNodeWithTag("playtime_peak_day_card").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(avgBounds.height, peakBounds.height, 1f)
        composeRule.onNodeWithTag("playtime_view_history_button").assertIsDisplayed()
    }
}
