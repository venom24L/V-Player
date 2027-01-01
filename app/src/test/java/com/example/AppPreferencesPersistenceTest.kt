package com.example

import androidx.test.core.app.ApplicationProvider
import com.vplayer.core.player.engine.AppPreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppPreferencesPersistenceTest {

    @Test
    fun `sort option selected tab and shuffle state persist across new AppPreferencesStore instance`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val writer = AppPreferencesStore(context, Dispatchers.IO)
        try {
            writer.setSortOption(sortByKey = "DURATION", sortDirectionKey = "DESC")
            writer.setSelectedTabKey("ALBUMS")
            writer.setShuffleEnabled(true)
            writer.setMiniPlayerShowTotalDuration(true)

            val reader = AppPreferencesStore(context, Dispatchers.IO)
            val restored = reader.preferencesFlow.first()

            assertEquals("DURATION", restored.sortByKey)
            assertEquals("DESC", restored.sortDirectionKey)
            assertEquals("ALBUMS", restored.selectedTabKey)
            assertTrue(restored.isShuffleEnabled)
            assertTrue(restored.showMiniPlayerTotalDuration)
        } finally {
            writer.setShuffleEnabled(false)
            writer.setMiniPlayerShowTotalDuration(false)
            writer.setSortOption(sortByKey = "DATE_ADDED", sortDirectionKey = "DESC")
            writer.setSelectedTabKey("TRACKS")
        }
    }

    @Test
    fun `defaults are English and DATE_ADDED DESC while preserving explicit user choice`() = runBlocking {
        val defaults = com.vplayer.core.player.engine.AppPreferences()
        assertEquals(com.vplayer.core.player.engine.AppLanguage.ENGLISH, defaults.language)
        assertEquals("DATE_ADDED", defaults.sortByKey)
        assertEquals("DESC", defaults.sortDirectionKey)

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = AppPreferencesStore(context, Dispatchers.IO)
        try {
            store.setLanguage(com.vplayer.core.player.engine.AppLanguage.ARABIC)
            store.setSortOption(sortByKey = "NAME", sortDirectionKey = "ASC")

            val restored = AppPreferencesStore(context, Dispatchers.IO).preferencesFlow.first()
            assertEquals(com.vplayer.core.player.engine.AppLanguage.ARABIC, restored.language)
            assertEquals("NAME", restored.sortByKey)
            assertEquals("ASC", restored.sortDirectionKey)
        } finally {
            store.setLanguage(com.vplayer.core.player.engine.AppLanguage.ENGLISH)
            store.setSortOption(sortByKey = "DATE_ADDED", sortDirectionKey = "DESC")
        }
    }

    @Test
    fun `custom home title defaults to null persists trimmed value and resets on blank`() = runBlocking {
        val defaults = com.vplayer.core.player.engine.AppPreferences()
        org.junit.Assert.assertNull(defaults.customHomeTitle)

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val writer = AppPreferencesStore(context, Dispatchers.IO)
        try {
            writer.setCustomHomeTitle("  My Studio  ")
            val restored = AppPreferencesStore(context, Dispatchers.IO).preferencesFlow.first()
            assertEquals("My Studio", restored.customHomeTitle)

            writer.setCustomHomeTitle("   ")
            val reset = AppPreferencesStore(context, Dispatchers.IO).preferencesFlow.first()
            org.junit.Assert.assertNull(reset.customHomeTitle)
        } finally {
            writer.setCustomHomeTitle(null)
        }
    }

    @Test
    fun `switching between VelvetDusk and NothingDot preserves each templates independent edits and heart setting`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = AppPreferencesStore(context, Dispatchers.IO)
        try {
            // 1. Customize VelvetDusk
            store.setThemeStyle(com.vplayer.core.designsystem.theme.VPlayerThemeStyle.VELVET_DUSK.key)
            store.setCustomAccentColor(0xFF42A5F5L)
            store.setCustomBackgroundColor(0xFF101820L)
            store.setCustomCardColor(0xFF1B2836L)
            store.setThemeCornerStyle(com.vplayer.core.designsystem.theme.VPlayerCornerStyle.ROUNDED.key)
            store.setThemeFontScale(1.15f)
            store.setVelvetMiniPlayerHeartEnabled(false)

            val velvetAfterEdit = AppPreferencesStore(context, Dispatchers.IO).preferencesFlow.first().theme
            assertEquals(0xFF42A5F5L, velvetAfterEdit.customAccentArgb)
            assertEquals(0xFF101820L, velvetAfterEdit.customBackgroundArgb)
            assertEquals(0xFF1B2836L, velvetAfterEdit.customCardArgb)
            assertEquals(com.vplayer.core.designsystem.theme.VPlayerCornerStyle.ROUNDED.key, velvetAfterEdit.cornerStyleKey)
            assertEquals(1.15f, velvetAfterEdit.fontScale, 0.001f)
            assertEquals(false, velvetAfterEdit.showMiniPlayerHeart)

            // 2. Switch to NothingDot and make distinct edits
            store.setThemeStyle(com.vplayer.core.designsystem.theme.VPlayerThemeStyle.NOTHING_DOT.key)
            store.setCustomAccentColor(0xFFFFCA28L)
            store.setCustomBackgroundColor(0xFF0A1220L)
            store.setThemeCornerStyle(com.vplayer.core.designsystem.theme.VPlayerCornerStyle.SHARP.key)
            store.setThemeFontScale(0.95f)

            val nothingAfterEdit = AppPreferencesStore(context, Dispatchers.IO).preferencesFlow.first().theme
            assertEquals(0xFFFFCA28L, nothingAfterEdit.customAccentArgb)
            assertEquals(0xFF0A1220L, nothingAfterEdit.customBackgroundArgb)
            assertEquals(com.vplayer.core.designsystem.theme.VPlayerCornerStyle.SHARP.key, nothingAfterEdit.cornerStyleKey)
            assertEquals(0.95f, nothingAfterEdit.fontScale, 0.001f)

            // 3. Switch back to VelvetDusk -> original Velvet edits must remain intact!
            store.setThemeStyle(com.vplayer.core.designsystem.theme.VPlayerThemeStyle.VELVET_DUSK.key)
            val velvetRestored = AppPreferencesStore(context, Dispatchers.IO).preferencesFlow.first().theme
            assertEquals(0xFF42A5F5L, velvetRestored.customAccentArgb)
            assertEquals(0xFF101820L, velvetRestored.customBackgroundArgb)
            assertEquals(0xFF1B2836L, velvetRestored.customCardArgb)
            assertEquals(com.vplayer.core.designsystem.theme.VPlayerCornerStyle.ROUNDED.key, velvetRestored.cornerStyleKey)
            assertEquals(1.15f, velvetRestored.fontScale, 0.001f)
            assertEquals(false, velvetRestored.showMiniPlayerHeart)

            // 4. Switch back to NothingDot -> original Nothing edits must remain intact!
            store.setThemeStyle(com.vplayer.core.designsystem.theme.VPlayerThemeStyle.NOTHING_DOT.key)
            val nothingRestored = AppPreferencesStore(context, Dispatchers.IO).preferencesFlow.first().theme
            assertEquals(0xFFFFCA28L, nothingRestored.customAccentArgb)
            assertEquals(0xFF0A1220L, nothingRestored.customBackgroundArgb)
            assertEquals(com.vplayer.core.designsystem.theme.VPlayerCornerStyle.SHARP.key, nothingRestored.cornerStyleKey)
            assertEquals(0.95f, nothingRestored.fontScale, 0.001f)
        } finally {
            store.setThemeStyle(com.vplayer.core.designsystem.theme.VPlayerThemeStyle.VELVET_DUSK.key)
            store.resetThemeToDefault()
            store.setThemeStyle(com.vplayer.core.designsystem.theme.VPlayerThemeStyle.NOTHING_DOT.key)
            store.resetThemeToDefault()
        }
    }
}
