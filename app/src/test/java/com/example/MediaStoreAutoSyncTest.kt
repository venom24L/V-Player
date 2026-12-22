package com.example

import com.vplayer.core.data.local.mediastore.ChangeDebouncer
import com.vplayer.feature.library.LibraryTab
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaStoreAutoSyncTest {

    @Test
    fun `changeDebouncer collapses rapid MediaStore bursts into one sync`() = runTest {
        val debouncer = ChangeDebouncer(debounceMs = 800L)
        var syncCalls = 0

        // Simulate burst of 5 MediaStore notifications (download / rename / delete)
        repeat(5) {
            debouncer.trigger(this) { syncCalls++ }
            advanceTimeBy(200L)
            runCurrent()
        }

        // Not enough quiet time has elapsed since the last trigger
        assertEquals(0, syncCalls)

        advanceTimeBy(599L)
        runCurrent()
        assertEquals(0, syncCalls)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, syncCalls)
    }

    @Test
    fun `changeDebouncer cancel prevents queued sync when leaving foreground`() = runTest {
        val debouncer = ChangeDebouncer(debounceMs = 800L)
        var syncCalls = 0

        debouncer.trigger(this) { syncCalls++ }
        advanceTimeBy(300L)
        runCurrent()
        debouncer.cancel()

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(0, syncCalls)
    }

    @Test
    fun `artists and albums tabs are the last two right before videos`() {
        val expected = listOf(
            LibraryTab.TRACKS,
            LibraryTab.PLAYLISTS,
            LibraryTab.FOLDERS,
            LibraryTab.ARTISTS,
            LibraryTab.ALBUMS,
            LibraryTab.VIDEOS,
        )
        assertEquals(expected, LibraryTab.entries)
    }
}
