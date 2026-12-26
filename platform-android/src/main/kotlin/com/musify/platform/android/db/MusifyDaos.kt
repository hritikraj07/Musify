package com.musify.platform.android.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface LikedTrackDao {
    @Query("SELECT * FROM liked_tracks ORDER BY likedAtMs DESC")
    fun observeAll(): Flow<List<LikedTrackEntity>>

    @Query("SELECT trackId FROM liked_tracks")
    fun observeIds(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM liked_tracks WHERE trackId = :trackId)")
    suspend fun exists(trackId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LikedTrackEntity)

    @Query("DELETE FROM liked_tracks WHERE trackId = :trackId")
    suspend fun delete(trackId: String)
}

@Dao
interface PlayHistoryDao {
    @Query("SELECT * FROM play_history ORDER BY playedAtMs DESC LIMIT 50")
    fun observeRecent(): Flow<List<PlayHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PlayHistoryEntity)
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY updatedAtMs DESC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists WHERE id = :playlistId")
    suspend fun getPlaylist(playlistId: String): PlaylistEntity?

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId, position ASC")
    fun observeAllPlaylistTracks(): Flow<List<PlaylistTrackEntity>>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC")
    suspend fun getTracksForPlaylist(playlistId: String): List<PlaylistTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(entity: PlaylistEntity)

    @Query("UPDATE playlists SET name = :newName, updatedAtMs = :updatedAtMs WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: String, newName: String, updatedAtMs: Long)

    @Query("UPDATE playlists SET customArtworkUri = :artworkUri, updatedAtMs = :updatedAtMs WHERE id = :playlistId")
    suspend fun updateArtwork(playlistId: String, artworkUri: String?, updatedAtMs: Long)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: String)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteTracksForPlaylist(playlistId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrack(entity: PlaylistTrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(entities: List<PlaylistTrackEntity>)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrack(playlistId: String, trackId: String)

    @Query("UPDATE playlists SET updatedAtMs = :updatedAtMs WHERE id = :playlistId")
    suspend fun touchPlaylist(playlistId: String, updatedAtMs: Long)

    @Transaction
    suspend fun deletePlaylistWithTracks(playlistId: String) {
        deleteTracksForPlaylist(playlistId)
        deletePlaylistPlaybackState(playlistId)
        deletePlaylist(playlistId)
    }

    @Transaction
    suspend fun replaceTracksAtomically(
        playlistId: String,
        tracks: List<PlaylistTrackEntity>,
        updatedAtMs: Long
    ) {
        deleteTracksForPlaylist(playlistId)
        if (tracks.isNotEmpty()) {
            upsertTracks(tracks)
        }
        touchPlaylist(playlistId, updatedAtMs)
    }

    @Transaction
    suspend fun addTrackIfAbsentAtomically(
        playlistId: String,
        trackId: String,
        entryId: String,
        trackJson: String,
        updatedAtMs: Long
    ): Boolean {
        val existing = getTracksForPlaylist(playlistId)
        if (existing.any { it.trackId == trackId }) return false
        val nextPos = (existing.maxOfOrNull { it.position } ?: -1) + 1
        upsertTrack(
            PlaylistTrackEntity(
                playlistId = playlistId,
                entryId = entryId,
                trackId = trackId,
                position = nextPos,
                trackJson = trackJson
            )
        )
        touchPlaylist(playlistId, updatedAtMs)
        return true
    }

    @Transaction
    suspend fun prependTrackAtomically(
        playlistId: String,
        trackId: String,
        entryId: String,
        trackJson: String,
        updatedAtMs: Long
    ) {
        val existing = getTracksForPlaylist(playlistId)
            .filterNot { it.trackId == trackId }
            .sortedBy { it.position }
            .mapIndexed { idx, item -> item.copy(position = idx + 1) }
        val newHead = PlaylistTrackEntity(
            playlistId = playlistId,
            entryId = entryId,
            trackId = trackId,
            position = 0,
            trackJson = trackJson
        )
        deleteTracksForPlaylist(playlistId)
        upsertTracks(listOf(newHead) + existing)
        touchPlaylist(playlistId, updatedAtMs)
    }

    @Transaction
    suspend fun removeTrackAndReindexAtomically(
        playlistId: String,
        trackId: String,
        updatedAtMs: Long
    ) {
        removeTrack(playlistId, trackId)
        val remaining = getTracksForPlaylist(playlistId)
            .sortedBy { it.position }
            .mapIndexed { idx, item -> item.copy(position = idx) }
        deleteTracksForPlaylist(playlistId)
        if (remaining.isNotEmpty()) {
            upsertTracks(remaining)
        }
        touchPlaylist(playlistId, updatedAtMs)
    }

    @Transaction
    suspend fun reorderTracksAtomically(
        playlistId: String,
        fromIndex: Int,
        toIndex: Int,
        updatedAtMs: Long
    ) {
        val current = getTracksForPlaylist(playlistId).sortedBy { it.position }.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) {
            return
        }
        val moved = current.removeAt(fromIndex)
        current.add(toIndex, moved)
        val reindexed = current.mapIndexed { index, item -> item.copy(position = index) }
        deleteTracksForPlaylist(playlistId)
        upsertTracks(reindexed)
        touchPlaylist(playlistId, updatedAtMs)
    }

    @Query("SELECT * FROM playlist_playback_state WHERE playlistId = :playlistId")
    fun observePlaybackState(playlistId: String): Flow<PlaylistPlaybackStateEntity?>

    @Query("SELECT * FROM playlist_playback_state WHERE playlistId = :playlistId")
    suspend fun getPlaybackState(playlistId: String): PlaylistPlaybackStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaybackState(entity: PlaylistPlaybackStateEntity)

    @Query("DELETE FROM playlist_playback_state WHERE playlistId = :playlistId")
    suspend fun deletePlaylistPlaybackState(playlistId: String)
}

@Dao
interface ArtistAlbumDao {
    @Query("SELECT * FROM followed_artists ORDER BY followedAtMs DESC")
    fun observeArtists(): Flow<List<FollowedArtistEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM followed_artists WHERE artistId = :artistId)")
    suspend fun isArtistFollowed(artistId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun followArtist(entity: FollowedArtistEntity)

    @Query("DELETE FROM followed_artists WHERE artistId = :artistId")
    suspend fun unfollowArtist(artistId: String)

    @Query("SELECT * FROM saved_albums ORDER BY savedAtMs DESC")
    fun observeAlbums(): Flow<List<SavedAlbumEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM saved_albums WHERE albumId = :albumId)")
    suspend fun isAlbumSaved(albumId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAlbum(entity: SavedAlbumEntity)

    @Query("DELETE FROM saved_albums WHERE albumId = :albumId")
    suspend fun unsaveAlbum(albumId: String)
}

@Dao
interface SearchHistoryDao {
    @Query("SELECT * FROM search_history ORDER BY searchedAtMs DESC LIMIT 20")
    fun observeHistory(): Flow<List<SearchHistoryEntity>>

    @Query("SELECT COUNT(*) FROM search_history")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE queryKey = :queryKey")
    suspend fun delete(queryKey: String)

    @Query("DELETE FROM search_history")
    suspend fun clearAll()
}

@Dao
interface CatalogCacheDao {
    @Query("SELECT * FROM catalog_cache WHERE cacheKey = :key")
    suspend fun get(key: String): CatalogCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: CatalogCacheEntity)

    @Query("SELECT COUNT(*) FROM catalog_cache")
    suspend fun count(): Int

    @Query("DELETE FROM catalog_cache WHERE cachedAtMs < :olderThanMs")
    suspend fun pruneOlderThan(olderThanMs: Long)

    @Query("DELETE FROM catalog_cache WHERE cacheKey NOT IN (SELECT cacheKey FROM catalog_cache ORDER BY cachedAtMs DESC LIMIT :maxEntries)")
    suspend fun pruneToMaxEntries(maxEntries: Int)

    @Query("DELETE FROM catalog_cache")
    suspend fun clearAll()
}

@Dao
interface LyricsCacheDao {
    @Query("SELECT * FROM lyrics_cache WHERE cacheKey = :key")
    suspend fun get(key: String): LyricsCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: LyricsCacheEntity)

    @Query("DELETE FROM lyrics_cache WHERE cacheKey NOT IN (SELECT cacheKey FROM lyrics_cache ORDER BY cachedAtMs DESC LIMIT :maxEntries)")
    suspend fun pruneToMaxEntries(maxEntries: Int)

    @Query("DELETE FROM lyrics_cache")
    suspend fun clearAll()
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloaded_tracks ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<DownloadedTrackEntity>>

    @Query("SELECT * FROM downloaded_tracks ORDER BY updatedAtMs DESC")
    suspend fun getAllSnapshot(): List<DownloadedTrackEntity>

    @Query("SELECT * FROM downloaded_tracks WHERE trackId = :trackId")
    suspend fun getById(trackId: String): DownloadedTrackEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadedTrackEntity)

    @Query("DELETE FROM downloaded_tracks WHERE trackId = :trackId")
    suspend fun delete(trackId: String)
}

@Dao
interface ListeningTelemetryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(entity: ListeningEventEntity)

    @Query("SELECT * FROM listening_events ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentEvents(limit: Int): List<ListeningEventEntity>

    @Query("SELECT * FROM listening_events WHERE timestampMs >= :fromMs AND timestampMs <= :toMs ORDER BY timestampMs ASC")
    suspend fun getEventsInRange(fromMs: Long, toMs: Long): List<ListeningEventEntity>

    @Query("SELECT * FROM listening_events ORDER BY timestampMs ASC")
    suspend fun getAllEvents(): List<ListeningEventEntity>

    @Query("DELETE FROM listening_events")
    suspend fun clearAllEvents()

    @Query("DELETE FROM listening_events WHERE timestampMs < :olderThanMs")
    suspend fun pruneEventsOlderThan(olderThanMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecommended(entities: List<RecommendationHistoryEntity>)

    @Query("SELECT canonicalKey FROM recommendation_history WHERE recommendedAtMs >= :sinceMs")
    suspend fun getRecentlyRecommendedKeys(sinceMs: Long): List<String>

    @Query("DELETE FROM recommendation_history WHERE recommendedAtMs < :olderThanMs")
    suspend fun pruneRecommendedOlderThan(olderThanMs: Long)

    @Query("SELECT * FROM chart_snapshots WHERE chartKey = :chartKey")
    suspend fun getChartSnapshot(chartKey: String): ChartSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChartSnapshot(entity: ChartSnapshotEntity)

    @Query("SELECT * FROM taste_profile_cache WHERE profileKey = :profileKey")
    suspend fun getTasteProfile(profileKey: String): TasteProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTasteProfile(entity: TasteProfileEntity)
}
