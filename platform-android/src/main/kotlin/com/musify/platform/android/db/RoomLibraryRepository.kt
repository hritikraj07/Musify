package com.musify.platform.android.db

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.security.PlatformSecureRandom
import com.musify.data.remote.MusifyJson
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.CACHED_PLAYLIST_DESCRIPTION
import com.musify.domain.model.CACHED_PLAYLIST_ID
import com.musify.domain.model.CACHED_PLAYLIST_TITLE
import com.musify.domain.model.DOWNLOADED_PLAYLIST_DESCRIPTION
import com.musify.domain.model.DOWNLOADED_PLAYLIST_ID
import com.musify.domain.model.DOWNLOADED_PLAYLIST_TITLE
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.ListeningEventType
import com.musify.domain.model.Playlist
import com.musify.domain.model.PlaylistPlaybackState
import com.musify.domain.model.PlaylistSortOption
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.ListeningTelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class RoomLibraryRepository(
    private val db: MusifyDatabase,
    private val listeningTelemetry: ListeningTelemetryRepository? = null
) : LibraryRepository {

    private val likedDao = db.likedTrackDao()
    private val historyDao = db.playHistoryDao()
    private val playlistDao = db.playlistDao()
    private val artistAlbumDao = db.artistAlbumDao()
    private val searchHistoryDao = db.searchHistoryDao()
    private val deduplicator = TrackDeduplicator()
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        initScope.launch {
            runCatching { ensureDownloadedPlaylistExists() }
            runCatching { ensureCachedPlaylistExists() }
        }
    }

    override fun observeLikedTracks(): Flow<List<Track>> =
        likedDao.observeAll().map { entities ->
            entities.mapNotNull { runCatching { MusifyJson.decodeFromString<Track>(it.trackJson) }.getOrNull() }
        }

    override fun observeLikedTrackIds(): Flow<Set<String>> =
        likedDao.observeIds().map { it.toSet() }

    override fun observeRecentlyPlayed(): Flow<List<Track>> =
        historyDao.observeRecent().map { entities ->
            entities.mapNotNull { runCatching { MusifyJson.decodeFromString<Track>(it.trackJson) }.getOrNull() }
        }

    override fun observeUserPlaylists(): Flow<List<Playlist>> =
        combine(
            playlistDao.observePlaylists(),
            playlistDao.observeAllPlaylistTracks()
        ) { playlists, allTracks ->
            val grouped = allTracks.groupBy { it.playlistId }
            val mapped = playlists.map { pl ->
                val tracks = grouped[pl.id]
                    .orEmpty()
                    .sortedBy { it.position }
                    .mapNotNull { runCatching { MusifyJson.decodeFromString<Track>(it.trackJson) }.getOrNull() }
                val artUrls = tracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)
                val coverUri = when {
                    !pl.customArtworkUri.isNullOrBlank() -> pl.customArtworkUri
                    artUrls.size >= 4 -> null // Let MusifyArtwork render 2x2 collage
                    else -> artUrls.firstOrNull()
                }
                Playlist(
                    id = pl.id,
                    providerId = null,
                    provider = null,
                    name = pl.name,
                    description = pl.description,
                    ownerName = when {
                        pl.isLocalOnly -> "Local Device"
                        pl.id == DOWNLOADED_PLAYLIST_ID -> "Offline"
                        pl.id == CACHED_PLAYLIST_ID -> "Cache"
                        else -> "You"
                    },
                    isUserCreated = pl.id != DOWNLOADED_PLAYLIST_ID && pl.id != CACHED_PLAYLIST_ID,
                    isAlbum = false,
                    isLocalOnly = pl.isLocalOnly,
                    customArtworkUri = pl.customArtworkUri,
                    artwork = ArtworkUrls(small = coverUri, medium = coverUri, large = coverUri),
                    trackArtworkUrls = if (!pl.customArtworkUri.isNullOrBlank()) emptyList() else artUrls,
                    trackCount = tracks.size,
                    tracks = tracks,
                    updatedAtMs = pl.updatedAtMs
                )
            }
            // Pin "Downloaded" first and "Cached" second at the top of Playlists
            mapped.sortedWith(
                compareByDescending<Playlist> { it.id == DOWNLOADED_PLAYLIST_ID }
                    .thenByDescending { it.id == CACHED_PLAYLIST_ID }
                    .thenByDescending { it.updatedAtMs }
            )
        }

    override fun observeFollowedArtists(): Flow<List<Artist>> =
        artistAlbumDao.observeArtists().map { entities ->
            entities.mapNotNull { runCatching { MusifyJson.decodeFromString<Artist>(it.artistJson) }.getOrNull() }
        }

    override fun observeSavedAlbums(): Flow<List<Album>> =
        artistAlbumDao.observeAlbums().map { entities ->
            entities.mapNotNull { runCatching { MusifyJson.decodeFromString<Album>(it.albumJson) }.getOrNull() }
        }

    override fun observeSearchHistory(): Flow<List<String>> =
        searchHistoryDao.observeHistory().map { list -> list.map { it.displayQuery } }

    override suspend fun toggleLike(track: Track): Boolean {
        val currentlyLiked = likedDao.exists(track.id)
        val now = System.currentTimeMillis()
        return if (currentlyLiked) {
            likedDao.delete(track.id)
            recordPreferenceEvent(track, ListeningEventType.UNLIKED, now)
            false
        } else {
            likedDao.upsert(
                LikedTrackEntity(
                    trackId = track.id,
                    trackJson = MusifyJson.encodeToString(track),
                    likedAtMs = now
                )
            )
            recordPreferenceEvent(track, ListeningEventType.LIKED, now)
            true
        }
    }

    private suspend fun recordPreferenceEvent(track: Track, type: ListeningEventType, nowMs: Long) {
        val repo = listeningTelemetry ?: return
        val lang = track.language ?: LanguageClassifier.classify(
            track.title, track.artistName, track.albumName, track.genre, tags = track.tags
        )
        runCatching {
            repo.recordEvent(
                ListeningEvent(
                    eventId = PlatformSecureRandom.nextHexBytes(8),
                    trackId = track.id,
                    canonicalKey = deduplicator.canonicalKey(track),
                    title = track.displayTitle,
                    artistName = track.artistName,
                    albumName = track.albumName,
                    language = lang,
                    genre = track.genre,
                    durationMs = track.fullDurationMs ?: track.durationMs,
                    eventType = type,
                    timestampMs = nowMs,
                    trackSnapshot = track
                )
            )
        }
    }

    override suspend fun recordPlayHistory(track: Track) {
        historyDao.upsert(
            PlayHistoryEntity(
                trackId = track.id,
                trackJson = MusifyJson.encodeToString(track),
                playedAtMs = System.currentTimeMillis()
            )
        )
    }

    override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean): AppResult<Playlist> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return AppResult.Error(AppError.ValidationError("Playlist name cannot be empty."))
        }
        val now = System.currentTimeMillis()
        val id = "${if (isLocalOnly) "local_pl_" else "user_pl_"}${PlatformSecureRandom.nextHexBytes(8)}"
        val entity = PlaylistEntity(
            id = id,
            name = trimmed,
            description = description?.trim()?.takeIf { it.isNotEmpty() },
            createdAtMs = now,
            updatedAtMs = now,
            isLocalOnly = isLocalOnly
        )
        playlistDao.upsertPlaylist(entity)
        return AppResult.Success(
            Playlist(
                id = id,
                name = entity.name,
                description = entity.description,
                ownerName = if (isLocalOnly) "Local Device" else "You",
                isUserCreated = true,
                isLocalOnly = isLocalOnly,
                trackCount = 0,
                tracks = emptyList(),
                updatedAtMs = now
            )
        )
    }

    override suspend fun renamePlaylist(playlistId: String, newName: String): AppResult<Unit> {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            return AppResult.Error(AppError.ValidationError("Playlist name cannot be empty."))
        }
        if (playlistId == DOWNLOADED_PLAYLIST_ID || playlistId == CACHED_PLAYLIST_ID) {
            return AppResult.Error(AppError.ValidationError("System playlists cannot be renamed."))
        }
        playlistDao.renamePlaylist(playlistId, trimmed, System.currentTimeMillis())
        return AppResult.Success(Unit)
    }

    override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?): AppResult<Unit> {
        playlistDao.updateArtwork(playlistId, artworkUri, System.currentTimeMillis())
        return AppResult.Success(Unit)
    }

    override suspend fun deletePlaylist(playlistId: String): AppResult<Unit> {
        if (playlistId == DOWNLOADED_PLAYLIST_ID || playlistId == CACHED_PLAYLIST_ID) {
            return AppResult.Error(AppError.ValidationError("System playlists cannot be deleted."))
        }
        playlistDao.deletePlaylistWithTracks(playlistId)
        return AppResult.Success(Unit)
    }

    override suspend fun addTrackToPlaylist(playlistId: String, track: Track): AppResult<Unit> {
        val now = System.currentTimeMillis()
        val inserted = playlistDao.addTrackIfAbsentAtomically(
            playlistId = playlistId,
            trackId = track.id,
            entryId = PlatformSecureRandom.nextHexBytes(6),
            trackJson = MusifyJson.encodeToString(track),
            updatedAtMs = now
        )
        if (inserted) {
            recordPreferenceEvent(track, ListeningEventType.ADDED_TO_PLAYLIST, now)
        }
        return AppResult.Success(Unit)
    }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): AppResult<Unit> {
        playlistDao.removeTrackAndReindexAtomically(
            playlistId = playlistId,
            trackId = trackId,
            updatedAtMs = System.currentTimeMillis()
        )
        return AppResult.Success(Unit)
    }

    override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int): AppResult<Unit> {
        playlistDao.reorderTracksAtomically(
            playlistId = playlistId,
            fromIndex = fromIndex,
            toIndex = toIndex,
            updatedAtMs = System.currentTimeMillis()
        )
        return AppResult.Success(Unit)
    }

    override suspend fun ensureDownloadedPlaylistExists() {
        val existing = playlistDao.getPlaylist(DOWNLOADED_PLAYLIST_ID)
        if (existing == null) {
            val now = System.currentTimeMillis()
            playlistDao.upsertPlaylist(
                PlaylistEntity(
                    id = DOWNLOADED_PLAYLIST_ID,
                    name = DOWNLOADED_PLAYLIST_TITLE,
                    description = DOWNLOADED_PLAYLIST_DESCRIPTION,
                    createdAtMs = now,
                    updatedAtMs = now,
                    isLocalOnly = false
                )
            )
        }
    }

    override suspend fun prependTrackToDownloadedPlaylist(track: Track) {
        ensureDownloadedPlaylistExists()
        val offlineUri = track.localFilePath
            ?.takeIf { it.isNotBlank() }
            ?.let { if (it.startsWith("file://")) it else "file://$it" }
            ?: track.streamUrl
        val offlineTrack = track.copy(
            sourceType = TrackSourceType.DOWNLOADED,
            streamUrl = offlineUri,
            isDownloadable = true,
            isPreviewOnly = false
        )
        playlistDao.prependTrackAtomically(
            playlistId = DOWNLOADED_PLAYLIST_ID,
            trackId = offlineTrack.id,
            entryId = "dl_${offlineTrack.id}",
            trackJson = MusifyJson.encodeToString(offlineTrack),
            updatedAtMs = System.currentTimeMillis()
        )
    }

    override suspend fun removeTrackFromDownloadedPlaylist(trackId: String) {
        playlistDao.removeTrackAndReindexAtomically(
            playlistId = DOWNLOADED_PLAYLIST_ID,
            trackId = trackId,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    override suspend fun ensureCachedPlaylistExists() {
        val existing = playlistDao.getPlaylist(CACHED_PLAYLIST_ID)
        if (existing == null) {
            val now = System.currentTimeMillis()
            playlistDao.upsertPlaylist(
                PlaylistEntity(
                    id = CACHED_PLAYLIST_ID,
                    name = CACHED_PLAYLIST_TITLE,
                    description = CACHED_PLAYLIST_DESCRIPTION,
                    createdAtMs = now,
                    updatedAtMs = now,
                    isLocalOnly = false
                )
            )
        }
    }

    override suspend fun prependTrackToCachedPlaylist(track: Track) {
        if (track.isPreviewOnly || track.sourceType == TrackSourceType.LOCAL) return
        ensureCachedPlaylistExists()
        playlistDao.prependTrackAtomically(
            playlistId = CACHED_PLAYLIST_ID,
            trackId = track.id,
            entryId = "cache_${track.id}",
            trackJson = MusifyJson.encodeToString(track),
            updatedAtMs = System.currentTimeMillis()
        )
    }

    override suspend fun getPlaylistById(playlistId: String): Playlist? {
        val entity = playlistDao.getPlaylist(playlistId) ?: return null
        val tracks = playlistDao.getTracksForPlaylist(playlistId)
            .sortedBy { it.position }
            .mapNotNull { runCatching { MusifyJson.decodeFromString<Track>(it.trackJson) }.getOrNull() }
        val artUrls = tracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)
        val coverUri = entity.customArtworkUri ?: artUrls.firstOrNull()
        return Playlist(
            id = entity.id,
            name = entity.name,
            description = entity.description,
            ownerName = when {
                entity.isLocalOnly -> "Local Device"
                entity.id == DOWNLOADED_PLAYLIST_ID -> "Offline"
                entity.id == CACHED_PLAYLIST_ID -> "Cache"
                else -> "You"
            },
            isUserCreated = entity.id != DOWNLOADED_PLAYLIST_ID && entity.id != CACHED_PLAYLIST_ID,
            isLocalOnly = entity.isLocalOnly,
            customArtworkUri = entity.customArtworkUri,
            artwork = ArtworkUrls(small = coverUri, medium = coverUri, large = coverUri),
            trackArtworkUrls = if (entity.customArtworkUri != null) emptyList() else artUrls,
            trackCount = tracks.size,
            tracks = tracks,
            updatedAtMs = entity.updatedAtMs
        )
    }

    override fun observePlaylistPlaybackState(playlistId: String): Flow<PlaylistPlaybackState?> =
        playlistDao.observePlaybackState(playlistId).map { entity ->
            entity?.let {
                val sort = runCatching { PlaylistSortOption.valueOf(it.sortOption) }
                    .getOrElse { PlaylistSortOption.CUSTOM }
                PlaylistPlaybackState(
                    playlistId = it.playlistId,
                    lastTrackId = it.lastTrackId,
                    lastPositionMs = it.lastPositionMs,
                    sortOption = sort,
                    updatedAtMs = it.updatedAtMs
                )
            }
        }

    override suspend fun savePlaylistPlaybackPosition(playlistId: String, trackId: String?, positionMs: Long) {
        val existing = playlistDao.getPlaybackState(playlistId)
        playlistDao.upsertPlaybackState(
            PlaylistPlaybackStateEntity(
                playlistId = playlistId,
                lastTrackId = trackId,
                lastPositionMs = positionMs.coerceAtLeast(0L),
                sortOption = existing?.sortOption ?: PlaylistSortOption.CUSTOM.name,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    override suspend fun savePlaylistSortOption(playlistId: String, sortOption: PlaylistSortOption) {
        val existing = playlistDao.getPlaybackState(playlistId)
        playlistDao.upsertPlaybackState(
            PlaylistPlaybackStateEntity(
                playlistId = playlistId,
                lastTrackId = existing?.lastTrackId,
                lastPositionMs = existing?.lastPositionMs ?: 0L,
                sortOption = sortOption.name,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    override suspend fun toggleFollowArtist(artist: Artist): Boolean {
        val followed = artistAlbumDao.isArtistFollowed(artist.id)
        return if (followed) {
            artistAlbumDao.unfollowArtist(artist.id)
            false
        } else {
            artistAlbumDao.followArtist(
                FollowedArtistEntity(
                    artistId = artist.id,
                    artistJson = MusifyJson.encodeToString(artist),
                    followedAtMs = System.currentTimeMillis()
                )
            )
            true
        }
    }

    override suspend fun toggleSaveAlbum(album: Album): Boolean {
        val saved = artistAlbumDao.isAlbumSaved(album.id)
        return if (saved) {
            artistAlbumDao.unsaveAlbum(album.id)
            false
        } else {
            artistAlbumDao.saveAlbum(
                SavedAlbumEntity(
                    albumId = album.id,
                    albumJson = MusifyJson.encodeToString(album),
                    savedAtMs = System.currentTimeMillis()
                )
            )
            true
        }
    }

    override suspend fun recordSearchQuery(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        searchHistoryDao.upsert(
            SearchHistoryEntity(
                queryKey = clean.lowercase(),
                displayQuery = clean,
                searchedAtMs = System.currentTimeMillis()
            )
        )
    }

    override suspend fun removeSearchQuery(query: String) {
        searchHistoryDao.delete(query.trim().lowercase())
    }

    override suspend fun clearSearchHistory() {
        searchHistoryDao.clearAll()
    }
}
