package com.musify.platform.android.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        LikedTrackEntity::class,
        PlayHistoryEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class,
        FollowedArtistEntity::class,
        SavedAlbumEntity::class,
        SearchHistoryEntity::class,
        CatalogCacheEntity::class,
        LyricsCacheEntity::class,
        DownloadedTrackEntity::class,
        ListeningEventEntity::class,
        RecommendationHistoryEntity::class,
        ChartSnapshotEntity::class,
        TasteProfileEntity::class,
        PlaylistPlaybackStateEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class MusifyDatabase : RoomDatabase() {
    abstract fun likedTrackDao(): LikedTrackDao
    abstract fun playHistoryDao(): PlayHistoryDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun artistAlbumDao(): ArtistAlbumDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun catalogCacheDao(): CatalogCacheDao
    abstract fun lyricsCacheDao(): LyricsCacheDao
    abstract fun downloadDao(): DownloadDao
    abstract fun listeningTelemetryDao(): ListeningTelemetryDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE playlists ADD COLUMN isLocalOnly INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE playlists ADD COLUMN customArtworkUri TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lyrics_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `cachedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `downloaded_tracks` (
                        `trackId` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `progressPercent` INTEGER NOT NULL,
                        `localFilePath` TEXT,
                        `bytesDownloaded` INTEGER NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `errorMessage` TEXT,
                        `trackJson` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `listening_events` (
                        `eventId` TEXT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `canonicalKey` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `listenDurationMs` INTEGER NOT NULL,
                        `completionFraction` REAL NOT NULL,
                        `artistName` TEXT NOT NULL,
                        `language` TEXT,
                        `genre` TEXT,
                        `timestampMs` INTEGER NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        PRIMARY KEY(`eventId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_timestampMs` ON `listening_events` (`timestampMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_canonicalKey` ON `listening_events` (`canonicalKey`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `recommendation_history` (
                        `canonicalKey` TEXT NOT NULL,
                        `recommendedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`canonicalKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chart_snapshots` (
                        `chartKey` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `sourceLabel` TEXT NOT NULL,
                        `fetchedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`chartKey`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `taste_profile_cache` (
                        `profileKey` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`profileKey`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlist_playback_state` (
                        `playlistId` TEXT NOT NULL,
                        `lastTrackId` TEXT,
                        `lastPositionMs` INTEGER NOT NULL,
                        `sortOption` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`playlistId`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun create(context: Context): MusifyDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                MusifyDatabase::class.java,
                "musify_local.db"
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
