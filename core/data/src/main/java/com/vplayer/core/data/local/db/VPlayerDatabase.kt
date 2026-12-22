package com.vplayer.core.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Local SQLite database storing indexed MediaStore metadata cache and user playlists.
 * Kept strictly local for offline-first performance and privacy.
 */
@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class VPlayerDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
}
