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
        TrackLyricsEntity::class,
        HiddenTrackKeyEntity::class,
    ],
    version = 8,
    exportSchema = false,
)
abstract class VPlayerDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun trackLyricsDao(): TrackLyricsDao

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

        /**
         * Creates dedicated `track_lyrics` table for in-app per-track UTF-8 lyrics (LRC or plain text)
         * without modifying or wiping any existing tracks, playlists, or user data.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS track_lyrics (
                        trackId INTEGER NOT NULL,
                        content TEXT NOT NULL,
                        updatedAtMs INTEGER NOT NULL,
                        PRIMARY KEY(trackId),
                        FOREIGN KEY(trackId) REFERENCES tracks(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
            }
        }

        /**
         * Adds SmartShuffle history columns (`lastPlayedAtMs`, `skipCount`) without modifying or
         * wiping any existing tracks, favorites, playlists, lyrics, or playback positions.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN lastPlayedAtMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE tracks ADD COLUMN skipCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Adds `dateModified` for fast incremental sync and per-track embedded artwork cache keys,
         * and clears legacy shared `content://media/external/audio/albumart/...` URIs for audio
         * rows so unrelated songs never display each other's artwork. Preserves all user data.
         */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN dateModified INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    UPDATE tracks
                    SET albumArtUri = NULL
                    WHERE mediaType = 'AUDIO'
                      AND albumArtUri LIKE 'content://media/external/audio/albumart%'
                    """.trimIndent(),
                )
            }
        }

        /**
         * Adds `fileName` column to `tracks` and creates `hidden_track_keys` to persist user-hidden
         * files by stable identity (`relative path + file name + size`) across MediaStore ID changes.
         * Seeds all currently hidden rows from `tracks` so no previously hidden track is lost.
         */
        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN fileName TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS hidden_track_keys (
                        stableKey TEXT NOT NULL,
                        folderPath TEXT NOT NULL,
                        fileName TEXT NOT NULL,
                        sizeBytes INTEGER NOT NULL,
                        hiddenAtMs INTEGER NOT NULL,
                        PRIMARY KEY(stableKey)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO hidden_track_keys (stableKey, folderPath, fileName, sizeBytes, hiddenAtMs)
                    SELECT
                        lower(trim(replace(folderPath, '\', '/'), '/ ')) || '|' ||
                        lower(trim(CASE WHEN fileName != '' THEN fileName ELSE title END)) || '|' ||
                        size,
                        folderPath,
                        CASE WHEN fileName != '' THEN fileName ELSE title END,
                        size,
                        0
                    FROM tracks
                    WHERE isHidden = 1
                    """.trimIndent(),
                )
            }
        }
    }
}
