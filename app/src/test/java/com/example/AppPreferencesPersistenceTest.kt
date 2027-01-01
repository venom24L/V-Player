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
}
