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
        TrackStatsEntity::class,
        TrackOverrideEntity::class,
        BookmarkEntity::class,
    ],
    version = 10,
    exportSchema = false,
)
abstract class VPlayerDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun trackLyricsDao(): TrackLyricsDao
    abstract fun trackStatsDao(): TrackStatsDao
    abstract fun trackOverrideDao(): TrackOverrideDao
    abstract fun bookmarkDao(): BookmarkDao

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

        /**
         * Creates `track_stats`, `track_overrides`, and `bookmarks` tables without cascading FK
         * deletes on `tracks.id` so user records survive MediaStore ID re-indexing and can be
         * re-linked via `fingerprint` (`sizeBytes|durationMs|normalized fileName`).
         * Seeds `track_stats.hasLyrics = 1` from existing `track_lyrics` rows while keeping
         * `manualPlayCount = 0` and `lastManualPlayedAt = 0` (legacy `tracks.playCount` included
         * automatic/shuffle/skip plays).
         */
        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS track_stats (
                        trackId INTEGER NOT NULL,
                        fingerprint TEXT NOT NULL,
                        manualPlayCount INTEGER NOT NULL DEFAULT 0,
                        lastManualPlayedAt INTEGER NOT NULL DEFAULT 0,
                        hasLyrics INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(trackId)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_track_stats_fingerprint ON track_stats(fingerprint)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_track_stats_manualPlayCount_lastManualPlayedAt ON track_stats(manualPlayCount, lastManualPlayedAt)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS track_overrides (
                        trackId INTEGER NOT NULL,
                        fingerprint TEXT NOT NULL,
                        customTitle TEXT,
                        fontKey TEXT,
                        coverPath TEXT,
                        edgeSoftness REAL,
                        PRIMARY KEY(trackId)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_track_overrides_fingerprint ON track_overrides(fingerprint)",
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS bookmarks (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        trackId INTEGER NOT NULL,
                        fingerprint TEXT NOT NULL,
                        positionMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_bookmarks_trackId ON bookmarks(trackId)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_bookmarks_fingerprint ON bookmarks(fingerprint)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_bookmarks_trackId_positionMs ON bookmarks(trackId, positionMs)",
                )

                db.execSQL(
                    """
                    INSERT OR IGNORE INTO track_stats (trackId, fingerprint, manualPlayCount, lastManualPlayedAt, hasLyrics)
                    SELECT
                        l.trackId,
                        COALESCE(MAX(t.size, 0), 0) || '|' ||
                        COALESCE(MAX(t.duration, 0), 0) || '|' ||
                        lower(trim(CASE WHEN COALESCE(t.fileName, '') != '' THEN t.fileName ELSE COALESCE(t.title, '') END)),
                        0,
                        0,
                        1
                    FROM track_lyrics l
                    LEFT JOIN tracks t ON t.id = l.trackId
                    """.trimIndent(),
                )
            }
        }

        /**
         * Adds incremental lyrics-scan metadata columns (`lyricsScannedDateModified`,
         * `lyricsDismissed`) to `track_stats` plus indexes for the "Tracks with Lyrics" and
         * "Recently Played" smart playlists, preserving all existing stats, overrides, bookmarks,
         * lyrics, playlists, and library records.
         */
        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE track_stats ADD COLUMN lyricsScannedDateModified INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE track_stats ADD COLUMN lyricsDismissed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_track_stats_hasLyrics ON track_stats(hasLyrics)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_track_stats_lastManualPlayedAt ON track_stats(lastManualPlayedAt)")
            }
        }
    }
}
