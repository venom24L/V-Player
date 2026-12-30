package com.vplayer.core.player.engine

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Real per-day active playback totals stored locally in DataStore.
 * [dateKey] uses local calendar format `yyyy-MM-dd`.
 */
data class DailyPlayTimeEntry(
    val dateKey: String,
    val musicMs: Long = 0L,
    val videoMs: Long = 0L,
) {
    val totalMs: Long
        get() = safeAddNonNegative(musicMs, videoMs)
}

/**
 * Single consistent snapshot of all Play Time aggregations computed from one [nowMs] instant
 * and one [timeZone], ensuring Today, Yesterday, This Week, This Month, Daily Average, Peak Day,
 * and Calendar/History details never disagree across midnight boundaries.
 */
data class PlayTimeSummarySnapshot(
    val todayKey: String,
    val yesterdayKey: String,
    val weekDateKeys: List<String>,
    val elapsedDaysInWeek: Int,
    val todayEntry: DailyPlayTimeEntry?,
    val yesterdayEntry: DailyPlayTimeEntry?,
    val weekMusicMs: Long,
    val weekVideoMs: Long,
    val monthMusicMs: Long,
    val monthVideoMs: Long,
    val weeklyTotalsMs: List<Long>,
    val recentEntries: List<DailyPlayTimeEntry>,
    val todayYear: Int,
    val todayMonthZeroBased: Int,
    val todayDayOfMonth: Int,
) {
    val hasWeeklyData: Boolean
        get() = weeklyTotalsMs.any { it > 0L }
}

private fun safeAddNonNegative(a: Long, b: Long): Long {
    val sa = a.coerceAtLeast(0L)
    val sb = b.coerceAtLeast(0L)
    return if (Long.MAX_VALUE - sa < sb) Long.MAX_VALUE else sa + sb
}

/**
 * Pure Kotlin helper for encoding, validating, pruning, and aggregating daily playback buckets.
 * Uses [Calendar] so it stays safe across Android API 24+ without desugaring dependencies.
 *
 * Retention policy:
 * - Rolling **calendar** window of [MAX_RETENTION_DAYS] (400) days inclusive (today + prior 399 days)
 *   computed in the device's local timezone.
 * - Pruning runs on write (inside `AppPreferencesStore.addPlayTime`) and in-memory on read
 *   (`parse`) — zero startup scans and zero periodic background I/O.
 * - Lifetime cumulative Music/Video/Total counters live in separate DataStore keys and are never
 *   reduced or reset when daily rows older than 400 days are pruned.
 */
object PlayTimeDailyHistory {
    const val MAX_RETENTION_DAYS: Int = 400
    const val MAX_RECENT_HISTORY_ROWS: Int = 30
    private const val FIELD_SEPARATOR = '|'
    private const val LINE_SEPARATOR = '\n'
    // Defensive cap in case a device clock briefly jumped far into the future.
    private const val MAX_STORED_ENTRIES_SAFETY_CAP: Int = MAX_RETENTION_DAYS + 2

    fun dateKeyFor(year: Int, monthZeroBased: Int, dayOfMonth: Int): String =
        String.format(Locale.US, "%04d-%02d-%02d", year, monthZeroBased + 1, dayOfMonth)

    fun dateKeyForCalendar(calendar: Calendar): String =
        dateKeyFor(
            year = calendar.get(Calendar.YEAR),
            monthZeroBased = calendar.get(Calendar.MONTH),
            dayOfMonth = calendar.get(Calendar.DAY_OF_MONTH),
        )

    private fun calendarAt(nowMs: Long, timeZone: TimeZone): Calendar =
        Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }

    fun todayDateKey(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String = dateKeyForCalendar(calendarAt(nowMs, timeZone))

    fun yesterdayDateKey(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val cal = calendarAt(nowMs, timeZone).apply { add(Calendar.DAY_OF_YEAR, -1) }
        return dateKeyForCalendar(cal)
    }

    /**
     * Oldest date key retained in the rolling 400-day inclusive calendar window
     * (today minus 399 days in [timeZone]).
     */
    fun retentionCutoffDateKey(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val cal = calendarAt(nowMs, timeZone).apply {
            add(Calendar.DAY_OF_YEAR, -(MAX_RETENTION_DAYS - 1))
        }
        return dateKeyForCalendar(cal)
    }

    fun monthPrefix(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val cal = calendarAt(nowMs, timeZone)
        return String.format(Locale.US, "%04d-%02d-", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
    }

    /**
     * Returns 7 date keys for the current week ordered Sunday (index 0) .. Saturday (index 6).
     */
    fun currentWeekDateKeys(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<String> {
        val cal = calendarAt(nowMs, timeZone).apply {
            val offsetFromSunday = get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY
            add(Calendar.DAY_OF_YEAR, -offsetFromSunday)
        }
        return List(7) { idx ->
            val key = dateKeyForCalendar(cal)
            if (idx < 6) cal.add(Calendar.DAY_OF_YEAR, 1)
            key
        }
    }

    /**
     * Number of elapsed days in the current Sunday..Saturday week (1 on Sunday .. 7 on Saturday).
     */
    fun elapsedDaysInCurrentWeek(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Int {
        val cal = calendarAt(nowMs, timeZone)
        return (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY + 1).coerceIn(1, 7)
    }

    fun parse(
        raw: String?,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Map<String, DailyPlayTimeEntry> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, DailyPlayTimeEntry>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split(FIELD_SEPARATOR)
            if (parts.size != 3) continue
            val key = parts[0].trim()
            if (!isValidDateKey(key)) continue
            val music = parts[1].toLongOrNull()?.coerceAtLeast(0L) ?: continue
            val video = parts[2].toLongOrNull()?.coerceAtLeast(0L) ?: continue
            if (music == 0L && video == 0L) continue
            val existing = result[key]
            result[key] = if (existing == null) {
                DailyPlayTimeEntry(dateKey = key, musicMs = music, videoMs = video)
            } else {
                existing.copy(
                    musicMs = safeAddNonNegative(existing.musicMs, music),
                    videoMs = safeAddNonNegative(existing.videoMs, video),
                )
            }
        }
        return pruneToRollingWindow(result, nowMs = nowMs, timeZone = timeZone)
    }

    fun serialize(
        entries: Map<String, DailyPlayTimeEntry>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        if (entries.isEmpty()) return ""
        val pruned = pruneToRollingWindow(entries, nowMs = nowMs, timeZone = timeZone)
        return pruned.values
            .filter { it.totalMs > 0L }
            .sortedBy { it.dateKey }
            .joinToString(separator = LINE_SEPARATOR.toString()) { entry ->
                "${entry.dateKey}$FIELD_SEPARATOR${entry.musicMs}$FIELD_SEPARATOR${entry.videoMs}"
            }
    }

    fun addDelta(
        current: Map<String, DailyPlayTimeEntry>,
        dateKey: String,
        musicDeltaMs: Long,
        videoDeltaMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Map<String, DailyPlayTimeEntry> {
        val safeMusic = musicDeltaMs.coerceAtLeast(0L)
        val safeVideo = videoDeltaMs.coerceAtLeast(0L)
        if ((safeMusic == 0L && safeVideo == 0L) || !isValidDateKey(dateKey)) {
            return pruneToRollingWindow(current, nowMs = nowMs, timeZone = timeZone)
        }
        val mutable = LinkedHashMap(current)
        val existing = mutable[dateKey]
        mutable[dateKey] = DailyPlayTimeEntry(
            dateKey = dateKey,
            musicMs = safeAddNonNegative(existing?.musicMs ?: 0L, safeMusic),
            videoMs = safeAddNonNegative(existing?.videoMs ?: 0L, safeVideo),
        )
        return pruneToRollingWindow(mutable, nowMs = nowMs, timeZone = timeZone)
    }

    /**
     * Builds a single consistent snapshot from [entries] using one timestamp and timezone.
     * Any out-of-window entries (older than 400 calendar days) are ignored cleanly.
     */
    fun snapshot(
        entries: Map<String, DailyPlayTimeEntry>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): PlayTimeSummarySnapshot {
        val pruned = pruneToRollingWindow(entries, nowMs = nowMs, timeZone = timeZone)
        val todayCal = calendarAt(nowMs, timeZone)
        val todayKey = dateKeyForCalendar(todayCal)
        val yesterdayKey = yesterdayDateKey(nowMs, timeZone)
        val weekKeys = currentWeekDateKeys(nowMs, timeZone)
        val monthPrefix = monthPrefix(nowMs, timeZone)
        val elapsedDays = elapsedDaysInCurrentWeek(nowMs, timeZone)

        var weekMusic = 0L
        var weekVideo = 0L
        val weeklyTotals = List(7) { idx ->
            val entry = pruned[weekKeys[idx]]
            if (entry != null) {
                weekMusic = safeAddNonNegative(weekMusic, entry.musicMs)
                weekVideo = safeAddNonNegative(weekVideo, entry.videoMs)
                entry.totalMs
            } else {
                0L
            }
        }

        var monthMusic = 0L
        var monthVideo = 0L
        for ((key, entry) in pruned) {
            if (key.startsWith(monthPrefix)) {
                monthMusic = safeAddNonNegative(monthMusic, entry.musicMs)
                monthVideo = safeAddNonNegative(monthVideo, entry.videoMs)
            }
        }

        val recent = pruned.values
            .filter { it.totalMs > 0L }
            .sortedByDescending { it.dateKey }
            .take(MAX_RECENT_HISTORY_ROWS)

        return PlayTimeSummarySnapshot(
            todayKey = todayKey,
            yesterdayKey = yesterdayKey,
            weekDateKeys = weekKeys,
            elapsedDaysInWeek = elapsedDays,
            todayEntry = pruned[todayKey],
            yesterdayEntry = pruned[yesterdayKey],
            weekMusicMs = weekMusic,
            weekVideoMs = weekVideo,
            monthMusicMs = monthMusic,
            monthVideoMs = monthVideo,
            weeklyTotalsMs = weeklyTotals,
            recentEntries = recent,
            todayYear = todayCal.get(Calendar.YEAR),
            todayMonthZeroBased = todayCal.get(Calendar.MONTH),
            todayDayOfMonth = todayCal.get(Calendar.DAY_OF_MONTH),
        )
    }

    fun totalsForWeek(
        entries: Map<String, DailyPlayTimeEntry>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Pair<Long, Long> {
        val snap = snapshot(entries, nowMs, timeZone)
        return snap.weekMusicMs to snap.weekVideoMs
    }

    fun totalsForMonth(
        entries: Map<String, DailyPlayTimeEntry>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Pair<Long, Long> {
        val snap = snapshot(entries, nowMs, timeZone)
        return snap.monthMusicMs to snap.monthVideoMs
    }

    fun weeklyTotalsMs(
        entries: Map<String, DailyPlayTimeEntry>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<Long> = snapshot(entries, nowMs, timeZone).weeklyTotalsMs

    /**
     * Validates strict `yyyy-MM-dd` format AND real Gregorian calendar bounds
     * (rejects invalid months like 13 and invalid days like Feb 30).
     */
    fun isValidDateKey(key: String): Boolean {
        if (key.length != 10 || key[4] != '-' || key[7] != '-') return false
        val year = key.substring(0, 4).toIntOrNull() ?: return false
        val month = key.substring(5, 7).toIntOrNull() ?: return false
        val day = key.substring(8, 10).toIntOrNull() ?: return false
        if (year !in 1970..9999 || month !in 1..12) return false
        val maxDay = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            isLenient = false
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, 1)
        }.getActualMaximum(Calendar.DAY_OF_MONTH)
        return day in 1..maxDay
    }

    /**
     * Drops invalid keys, zero-duration rows, and any row strictly older than the 400-day rolling
     * calendar cutoff in [timeZone]. Also applies a defensive entry-count cap for clock skew.
     */
    fun pruneToRollingWindow(
        entries: Map<String, DailyPlayTimeEntry>,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Map<String, DailyPlayTimeEntry> {
        if (entries.isEmpty()) return emptyMap()
        val cutoffKey = retentionCutoffDateKey(nowMs = nowMs, timeZone = timeZone)
        val validInWindow = entries.entries
            .asSequence()
            .filter { (key, entry) ->
                isValidDateKey(key) && key >= cutoffKey && entry.totalMs > 0L
            }
            .sortedByDescending { it.key }
            .take(MAX_STORED_ENTRIES_SAFETY_CAP)
            .toList()
        if (validInWindow.isEmpty()) return emptyMap()
        val pruned = LinkedHashMap<String, DailyPlayTimeEntry>(validInWindow.size)
        for ((key, entry) in validInWindow.asReversed()) {
            pruned[key] = entry.copy(
                dateKey = key,
                musicMs = entry.musicMs.coerceAtLeast(0L),
                videoMs = entry.videoMs.coerceAtLeast(0L),
            )
        }
        return pruned
    }
}
