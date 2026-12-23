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
            writer.setSortOption(sortByKey = "NAME", sortDirectionKey = "ASC")
            writer.setSelectedTabKey("TRACKS")
        }
    }
}
