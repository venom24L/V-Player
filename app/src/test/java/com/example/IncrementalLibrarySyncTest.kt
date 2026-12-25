package com.example

import com.vplayer.core.data.local.db.TrackEntity
import com.vplayer.core.data.local.mediastore.EmbeddedTrackArtwork
import com.vplayer.core.data.local.mediastore.IncrementalLibrarySync
import com.vplayer.core.data.local.mediastore.IncrementalSyncStats
import com.vplayer.core.data.local.mediastore.MediaStoreTrackFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncrementalLibrarySyncTest {

    private fun entity(
        id: Long,
        duration: Long = 180_000L,
        size: Long = 4_000_000L,
        dateAdded: Long = 1_700_000_000L,
        dateModified: Long = 1_700_000_100L,
        mimeType: String = "audio/mpeg",
        folderPath: String = "Music/Pop",
        uri: String = "content://media/external/audio/media/$id",
        albumArtUri: String? = EmbeddedTrackArtwork.buildUri(id, dateModified, uri),
        isTrashed: Boolean = false,
    ): TrackEntity = TrackEntity(
        id = id,
        title = "Track $id",
        artist = "Artist $id",
        album = "Album",
        folderName = "Pop",
        folderPath = folderPath,
        duration = duration,
        size = size,
        mimeType = mimeType,
        dateAdded = dateAdded,
        uri = uri,
        albumArtUri = albumArtUri,
        dateModified = dateModified,
        isTrashed = isTrashed,
    )

    private fun fingerprint(
        id: Long,
        duration: Long = 180_000L,
        size: Long = 4_000_000L,
        dateAdded: Long = 1_700_000_000L,
        dateModified: Long = 1_700_000_100L,
        mimeType: String = "audio/mpeg",
        folderPath: String = "Music/Pop",
        uri: String = "content://media/external/audio/media/$id",
    ): MediaStoreTrackFingerprint = MediaStoreTrackFingerprint(
        id = id,
        duration = duration,
        size = size,
        dateAdded = dateAdded,
        dateModified = dateModified,
        mimeType = mimeType,
        folderPath = folderPath,
        contentUri = uri,
    )

    @Test
    fun `unchanged tracks are skipped and never marked for full read`() {
        val existing = mapOf(
            1L to entity(1L),
            2L to entity(2L),
        )
        val scanned = listOf(
            fingerprint(1L),
            fingerprint(2L),
        )

        val plan = IncrementalLibrarySync.computePlan(existing, scanned)

        assertTrue(plan.newItems.isEmpty())
        assertTrue(plan.changedItems.isEmpty())
        assertTrue(plan.deletedIds.isEmpty())
        assertEquals(listOf(1L, 2L), plan.unchangedIds)
        assertEquals(0, plan.itemsToRead.size)
        assertFalse(IncrementalLibrarySync.needsFullRead(existing[1L], scanned[0]))
    }

    @Test
    fun `detects new changed and deleted files accurately in one pass`() {
        val existing = mapOf(
            1L to entity(1L), // unchanged
            2L to entity(2L, dateModified = 1_700_000_100L), // changed timestamp
            3L to entity(3L, size = 4_000_000L), // changed size
            4L to entity(4L), // deleted from device
            5L to entity(5L, isTrashed = true), // already trashed, must not be flagged deleted
        )
        val scanned = listOf(
            fingerprint(1L),
            fingerprint(2L, dateModified = 1_700_000_999L),
            fingerprint(3L, size = 4_500_000L),
            fingerprint(6L), // brand new track
        )

        val plan = IncrementalLibrarySync.computePlan(existing, scanned)

        assertEquals(listOf(6L), plan.newItems.map { it.id })
        assertEquals(listOf(2L, 3L), plan.changedItems.map { it.id })
        assertEquals(listOf(1L), plan.unchangedIds)
        assertEquals(listOf(4L), plan.deletedIds)
        assertEquals(3, plan.itemsToRead.size)
    }

    @Test
    fun `legacy shared albumart URI triggers refresh for per-track embedded art migration`() {
        val legacyRow = entity(
            id = 10L,
            albumArtUri = "content://media/external/audio/albumart/99",
        )
        assertTrue(IncrementalLibrarySync.needsFullRead(legacyRow, fingerprint(10L)))
    }

    @Test
    fun `sync stats formats timing and file counts for error log`() {
        val stats = IncrementalSyncStats(
            durationMs = 42L,
            scannedCount = 120,
            metadataReadsCount = 3,
            addedCount = 2,
            updatedCount = 1,
            deletedCount = 4,
            unchangedCount = 117,
        )
        val msg = stats.toLogMessage()
        assertTrue(msg.contains("durationMs=42"))
        assertTrue(msg.contains("scanned=120"))
        assertTrue(msg.contains("read=3"))
        assertTrue(msg.contains("added=2"))
        assertTrue(msg.contains("updated=1"))
        assertTrue(msg.contains("deleted=4"))
        assertTrue(msg.contains("unchanged=117"))
    }

    @Test
    fun `forceOpaqueRescan re-reads opaque existing titles once while normal sync skips them`() {
        val opaque = entity(id = 42L).copy(
            title = "AUD-20240501-WA0012",
            fileName = "AUD-20240501-WA0012.mp3",
        )
        val fp = fingerprint(id = 42L)

        assertFalse(IncrementalLibrarySync.needsFullRead(opaque, fp, forceOpaqueRescan = false))
        assertTrue(IncrementalLibrarySync.needsFullRead(opaque, fp, forceOpaqueRescan = true))
    }
}
