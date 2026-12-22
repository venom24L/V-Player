package com.vplayer.core.player.engine

import com.vplayer.core.player.model.EqualizerPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioControlsMathTest {

    @Test
    fun `flat preset produces zero on any device band count`() {
        for (bandCount in listOf(1, 3, 5, 7, 10)) {
            val levels = EqualizerPresetMapper.computeBandLevels(
                preset = EqualizerPreset.FLAT,
                bandCount = bandCount,
                minLevelMb = -1500,
                maxLevelMb = 1500,
            )
            assertEquals(bandCount, levels.size)
            assertTrue(levels.all { it == 0.toShort() })
        }
    }

    @Test
    fun `presets adapt safely to different hardware band counts and clamp levels`() {
        val presets = listOf(
            EqualizerPreset.BASS_BOOST,
            EqualizerPreset.ROCK,
            EqualizerPreset.POP,
            EqualizerPreset.VOCAL,
            EqualizerPreset.NIGHT,
        )
        for (preset in presets) {
            for (bandCount in listOf(1, 3, 5, 8, 10)) {
                val levels = EqualizerPresetMapper.computeBandLevels(
                    preset = preset,
                    bandCount = bandCount,
                    minLevelMb = -1200,
                    maxLevelMb = 1200,
                )
                assertEquals(bandCount, levels.size)
                assertTrue(levels.all { it in -1200..1200 })
            }
        }
    }

    @Test
    fun `bass boost lifts lowest band higher than highest band`() {
        val levels = EqualizerPresetMapper.computeBandLevels(
            preset = EqualizerPreset.BASS_BOOST,
            bandCount = 8,
            minLevelMb = -1500,
            maxLevelMb = 1500,
        )
        assertTrue(levels.first() > levels.last())
    }

    @Test
    fun `fade out volume interpolates linearly during final 10 seconds`() {
        assertEquals(1.0f, PlaybackTuningMath.computeFadeVolume(15_000L), 0.001f)
        assertEquals(1.0f, PlaybackTuningMath.computeFadeVolume(10_000L), 0.001f)
        assertEquals(0.5f, PlaybackTuningMath.computeFadeVolume(5_000L), 0.001f)
        assertEquals(0.1f, PlaybackTuningMath.computeFadeVolume(1_000L), 0.001f)
        assertEquals(0.0f, PlaybackTuningMath.computeFadeVolume(0L), 0.001f)
        assertEquals(0.0f, PlaybackTuningMath.computeFadeVolume(-500L), 0.001f)
    }

    @Test
    fun `playback speed normalizes to supported steps`() {
        assertEquals(0.5f, PlaybackTuningMath.normalizePlaybackSpeed(0.2f), 0.001f)
        assertEquals(0.75f, PlaybackTuningMath.normalizePlaybackSpeed(0.75f), 0.001f)
        assertEquals(1.0f, PlaybackTuningMath.normalizePlaybackSpeed(Float.NaN), 0.001f)
        assertEquals(1.25f, PlaybackTuningMath.normalizePlaybackSpeed(1.28f), 0.001f)
        assertEquals(1.5f, PlaybackTuningMath.normalizePlaybackSpeed(1.5f), 0.001f)
        assertEquals(2.0f, PlaybackTuningMath.normalizePlaybackSpeed(3.0f), 0.001f)
    }
}
