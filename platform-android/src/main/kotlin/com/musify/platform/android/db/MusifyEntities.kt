package com.musify.platform.android.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "liked_tracks")
data class LikedTrackEntity(
    @PrimaryKey val trackId: String,
    val trackJson: String,
    val likedAtMs: Long
)

@Entity(tableName = "play_history")
data class PlayHistoryEntity(
    @PrimaryKey val trackId: String,
    val trackJson: String,
    val playedAtMs: Long
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    @ColumnInfo(defaultValue = "0")
    val isLocalOnly: Boolean = false,
    val customArtworkUri: String? = null
)

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "entryId"],
    indices = [Index("playlistId"), Index("position")]
)
data class PlaylistTrackEntity(
    val playlistId: String,
    val entryId: String,
    val trackId: String,
    val position: Int,
    val trackJson: String
)

@Entity(tableName = "followed_artists")
data class FollowedArtistEntity(
    @PrimaryKey val artistId: String,
    val artistJson: String,
    val followedAtMs: Long
)

@Entity(tableName = "saved_albums")
data class SavedAlbumEntity(
    @PrimaryKey val albumId: String,
    val albumJson: String,
    val savedAtMs: Long
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey val queryKey: String,
    val displayQuery: String,
    val searchedAtMs: Long
)

@Entity(tableName = "catalog_cache")
data class CatalogCacheEntity(
    @PrimaryKey val cacheKey: String,
    val payloadJson: String,
    val cachedAtMs: Long
)

@Entity(tableName = "lyrics_cache")
data class LyricsCacheEntity(
    @PrimaryKey val cacheKey: String,
    val payloadJson: String,
    val cachedAtMs: Long
)

@Entity(tableName = "downloaded_tracks")
data class DownloadedTrackEntity(
    @PrimaryKey val trackId: String,
    val status: String,
    val progressPercent: Int,
    val localFilePath: String?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val errorMessage: String?,
    val trackJson: String,
    val updatedAtMs: Long
)

@Entity(
    tableName = "listening_events",
    indices = [Index("timestampMs"), Index("canonicalKey")]
)
data class ListeningEventEntity(
    @PrimaryKey val eventId: String,
    val trackId: String,
    val canonicalKey: String,
    val eventType: String,
    val listenDurationMs: Long,
    val completionFraction: Float,
    val artistName: String,
    val language: String?,
    val genre: String?,
    val timestampMs: Long,
    val payloadJson: String
)

@Entity(tableName = "recommendation_history")
data class RecommendationHistoryEntity(
    @PrimaryKey val canonicalKey: String,
    val recommendedAtMs: Long
)

@Entity(tableName = "chart_snapshots")
data class ChartSnapshotEntity(
    @PrimaryKey val chartKey: String,
    val payloadJson: String,
    val sourceLabel: String,
    val fetchedAtMs: Long
)

@Entity(tableName = "taste_profile_cache")
data class TasteProfileEntity(
    @PrimaryKey val profileKey: String,
    val payloadJson: String,
    val updatedAtMs: Long
)

@Entity(tableName = "playlist_playback_state")
data class PlaylistPlaybackStateEntity(
    @PrimaryKey val playlistId: String,
    val lastTrackId: String?,
    val lastPositionMs: Long,
    val sortOption: String,
    val updatedAtMs: Long
)
