package com.vplayer.core.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
    version = 4,
    exportSchema = false,
)
abstract class VPlayerDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao

    companion object {
        /**
         * Adds user-managed visibility ([TrackEntity.isHidden]) and origin tracking
         * ([TrackEntity.source]) without wiping playlists, favorites, play counts, or positions.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN isHidden INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN source TEXT NOT NULL DEFAULT 'MEDIASTORE'")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isHidden ON tracks(isHidden)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_source ON tracks(source)")
            }
        }

        /**
         * Adds soft-delete / Recently Deleted tracking columns without wiping any user data
         * (favorites, playlists, play counts, playback positions, hidden state, or source).
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN isTrashed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN trashedAtMs INTEGER")
                db.execSQL("ALTER TABLE tracks ADD COLUMN trashExpiresAtMs INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tracks_isTrashed ON tracks(isTrashed)")
            }
        }
    }
}
