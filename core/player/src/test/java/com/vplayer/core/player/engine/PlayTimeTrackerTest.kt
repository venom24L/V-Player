package com.vplayer.core.player.engine

import com.vplayer.core.data.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTimeTrackerTest {

    @Test
    fun `excludes paused buffering and seek jumps and counts real wall clock time`() {
        var nowMs = 1_000L
        val tracker = PlayTimeTracker(clockMs = { nowMs })

        // Playing music for 10s (even if user plays at 2x speed, clockMs advances 10s -> counts 10s)
        tracker.onPlaybackStateChanged(MediaType.AUDIO, isPlaying = true)
        nowMs += 10_000L

        // User seeks forward 30 minutes instantaneously -> 0ms wall-clock elapsed for seek
        tracker.onSeekOrDiscontinuity(MediaType.AUDIO)

        // Playing 5s more
        nowMs += 5_000L

        // Buffering / paused -> isPlaying = false for 60s (must NOT be counted)
        tracker.onPlaybackStateChanged(MediaType.AUDIO, isPlaying = false)
        nowMs += 60_000L

        val delta = tracker.flushDeltas()
        assertEquals(15_000L, delta.musicDeltaMs)
        assertEquals(0L, delta.videoDeltaMs)
        assertEquals(15_000L, delta.totalDeltaMs)
    }

    @Test
    fun `one real hour at 2x speed counts as exactly one hour`() {
        var nowMs = 0L
        val tracker = PlayTimeTracker(clockMs = { nowMs })
        val oneHourMs = 3_600_000L

        tracker.onPlaybackStateChanged(MediaType.AUDIO, isPlaying = true)
        nowMs += oneHourMs
        tracker.onPlaybackStateChanged(MediaType.AUDIO, isPlaying = false)

        val delta = tracker.flushDeltas()
        assertEquals(oneHourMs, delta.musicDeltaMs)
        assertEquals(oneHourMs, delta.totalDeltaMs)
    }

    @Test
    fun `repeated flushes during active playback never double count`() {
        var nowMs = 0L
        val tracker = PlayTimeTracker(clockMs = { nowMs })

        tracker.onPlaybackStateChanged(MediaType.VIDEO, isPlaying = true)
        nowMs += 5_000L
        val first = tracker.flushDeltas()
        assertEquals(5_000L, first.videoDeltaMs)

        // Flushing again immediately with no elapsed time must be empty
        val immediateSecond = tracker.flushDeltas()
        assertTrue(immediateSecond.isEmpty)

        // Advance 3s more and flush -> only 3s added, not 8s
        nowMs += 3_000L
        val third = tracker.flushDeltas()
        assertEquals(3_000L, third.videoDeltaMs)
        assertEquals(8_000L, first.videoDeltaMs + immediateSecond.videoDeltaMs + third.videoDeltaMs)
    }

    @Test
    fun `switches cleanly between music and video and total equals sum`() {
        var nowMs = 0L
        val tracker = PlayTimeTracker(clockMs = { nowMs })

        tracker.onPlaybackStateChanged(MediaType.AUDIO, isPlaying = true)
        nowMs += 12_000L

        tracker.onPlaybackStateChanged(MediaType.VIDEO, isPlaying = true)
        nowMs += 8_000L

        tracker.onPlaybackStateChanged(null, isPlaying = false)
        nowMs += 10_000L

        val delta = tracker.flushDeltas()
        assertEquals(12_000L, delta.musicDeltaMs)
        assertEquals(8_000L, delta.videoDeltaMs)
        assertEquals(delta.musicDeltaMs + delta.videoDeltaMs, delta.totalDeltaMs)
    }

    @Test
    fun `appPreferences totalPlayTimeMs is always derived from music plus video`() {
        val prefs = AppPreferences(
            isRtl = true,
            musicPlayTimeMs = 1_500_000L,
            videoPlayTimeMs = 500_000L,
        )
        assertEquals(true, prefs.isRtl)
        assertEquals(AppLanguage.ENGLISH, prefs.language)
        assertEquals(2_000_000L, prefs.totalPlayTimeMs)
    }

    @Test
    fun `appLanguage storage key parsing falls back to english`() {
        assertEquals(AppLanguage.ARABIC, AppLanguage.fromStorageKey("ar"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStorageKey("en"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromStorageKey("system"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStorageKey(null))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStorageKey("unknown"))
        assertEquals("ar", AppLanguage.ARABIC.languageTag)
        assertEquals("en", AppLanguage.ENGLISH.languageTag)
        assertEquals(null, AppLanguage.SYSTEM.languageTag)
    }
}
