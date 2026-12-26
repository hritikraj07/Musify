package com.musify.domain.repository

import com.musify.core.result.AppResult
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.CacheStats
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.HomeFeed
import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.LyricsState
import com.musify.domain.model.OtpChallengeInfo
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.Playlist
import com.musify.domain.model.PlaylistPlaybackState
import com.musify.domain.model.PlaylistSortOption
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.SearchResults
import com.musify.domain.model.ThemeMode
import com.musify.domain.model.Track
import com.musify.domain.model.UserAccount
import com.musify.domain.model.UserTasteProfile
import com.musify.domain.provider.ProviderCapabilities
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface MusicCatalogRepository {
    fun getProviderCapabilities(): List<ProviderCapabilities>
    suspend fun loadHomeFeed(forceRefresh: Boolean = false): AppResult<HomeFeed>
    suspend fun loadTrendingHindiChart(forceRefresh: Boolean = false): AppResult<ChartSnapshot>
    suspend fun search(
        query: String,
        category: SearchCategory = SearchCategory.ALL,
        offset: Int = 0,
        limit: Int = 20,
        seenDedupeKeys: Set<String> = emptySet()
    ): AppResult<SearchResults>
    suspend fun getSearchSuggestions(query: String): List<String>
    suspend fun getRelatedTracks(track: Track, limit: Int = 15): AppResult<List<Track>>
    suspend fun getPlaylistOrAlbumDetails(playlistId: String): AppResult<Playlist>
    suspend fun getArtistTracks(artistId: String): AppResult<List<Track>>
    suspend fun getLocalTracks(): AppResult<List<Track>>
    suspend fun hasLocalAudioPermission(): Boolean
}

interface ListeningTelemetryRepository {
    suspend fun recordEvent(event: ListeningEvent)
    suspend fun getRecentEvents(limit: Int = 250): List<ListeningEvent>
    suspend fun getEventsInRange(fromMs: Long, toMs: Long): List<ListeningEvent> =
        getRecentEvents(limit = 500).filter { it.timestampMs in fromMs..toMs }
    suspend fun getAllEvents(): List<ListeningEvent> = getRecentEvents(limit = 500)
    suspend fun clearListeningHistory() {}
    suspend fun getTasteProfile(): UserTasteProfile?
    suspend fun saveTasteProfile(profile: UserTasteProfile)
    suspend fun getRecentlyRecommendedKeys(sinceMs: Long): Set<String>
    suspend fun markRecommended(canonicalKeys: Collection<String>, recommendedAtMs: Long)
    suspend fun getChartSnapshot(chartKey: String): ChartSnapshot?
    suspend fun saveChartSnapshot(snapshot: ChartSnapshot)
}

interface LyricsRepository {
    suspend fun getLyricsForTrack(track: Track, forceRefresh: Boolean = false): LyricsState
}

interface LibraryRepository {
    fun observeLikedTracks(): Flow<List<Track>>
    fun observeLikedTrackIds(): Flow<Set<String>>
    fun observeRecentlyPlayed(): Flow<List<Track>>
    fun observeUserPlaylists(): Flow<List<Playlist>>
    fun observeFollowedArtists(): Flow<List<Artist>>
    fun observeSavedAlbums(): Flow<List<Album>>
    fun observeSearchHistory(): Flow<List<String>>

    suspend fun toggleLike(track: Track): Boolean
    suspend fun recordPlayHistory(track: Track)
    suspend fun createPlaylist(name: String, description: String? = null, isLocalOnly: Boolean = false): AppResult<Playlist>
    suspend fun renamePlaylist(playlistId: String, newName: String): AppResult<Unit>
    suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?): AppResult<Unit>
    suspend fun deletePlaylist(playlistId: String): AppResult<Unit>
    suspend fun addTrackToPlaylist(playlistId: String, track: Track): AppResult<Unit>
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): AppResult<Unit>
    suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int): AppResult<Unit>
    suspend fun getPlaylistById(playlistId: String): Playlist?
    suspend fun ensureDownloadedPlaylistExists() {}
    suspend fun prependTrackToDownloadedPlaylist(track: Track) {}
    suspend fun removeTrackFromDownloadedPlaylist(trackId: String) {}
    suspend fun ensureCachedPlaylistExists() {}
    suspend fun prependTrackToCachedPlaylist(track: Track) {}
    fun observePlaylistPlaybackState(playlistId: String): Flow<PlaylistPlaybackState?> = kotlinx.coroutines.flow.flowOf(null)
    suspend fun savePlaylistPlaybackPosition(playlistId: String, trackId: String?, positionMs: Long) {}
    suspend fun savePlaylistSortOption(playlistId: String, sortOption: PlaylistSortOption) {}

    suspend fun toggleFollowArtist(artist: Artist): Boolean
    suspend fun toggleSaveAlbum(album: Album): Boolean
    suspend fun recordSearchQuery(query: String)
    suspend fun removeSearchQuery(query: String)
    suspend fun clearSearchHistory()
}

interface DownloadRepository {
    fun observeDownloads(): Flow<List<DownloadRecord>>
    suspend fun getDownloadedTrack(trackId: String): DownloadRecord?
    fun getStatusForTrack(track: Track, currentDownloads: List<DownloadRecord>): DownloadStatus
    suspend fun downloadTrack(track: Track): AppResult<Unit>
    suspend fun pauseDownload(trackId: String) {}
    suspend fun resumeDownload(trackId: String): AppResult<Unit> = retryDownload(trackId)
    suspend fun cancelDownload(trackId: String)
    suspend fun retryDownload(trackId: String): AppResult<Unit>
    suspend fun retryAllFailed(): Int = 0
    suspend fun verifyAllDownloads(): com.musify.domain.model.DownloadIntegrityReport =
        com.musify.domain.model.DownloadIntegrityReport()
    suspend fun deleteDownload(trackId: String)
    suspend fun getTotalDownloadedBytes(): Long
}

interface PlaybackController {
    val playbackState: StateFlow<PlaybackState>

    suspend fun playTrack(track: Track, contextTracks: List<Track> = listOf(track))
    suspend fun playPlaylist(
        tracks: List<Track>,
        shuffle: Boolean = false,
        startIndex: Int = 0
    )
    suspend fun playPlaylistWithContext(
        tracks: List<Track>,
        shuffle: Boolean = false,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
        sourcePlaylistId: String? = null,
        sourcePlaylistName: String? = null
    ) = playPlaylist(tracks, shuffle, startIndex)
    suspend fun startPlaylistRadio(
        playlistId: String,
        playlistName: String,
        tracks: List<Track>
    ) {}
    suspend fun togglePlaylistRadio() {}
    suspend fun disablePlaylistRadio() {}
    suspend fun addPlaylistToQueue(tracks: List<Track>): Int = 0
    suspend fun togglePlayPause()
    suspend fun pause()
    suspend fun seekTo(positionMs: Long)
    suspend fun skipNext()
    suspend fun skipPrevious()
    suspend fun skipToQueueIndex(index: Int)
    suspend fun playNext(track: Track)
    suspend fun addToQueue(track: Track)
    suspend fun removeFromQueue(queueItemId: String)
    suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int)
    suspend fun clearUpcomingQueue()
    suspend fun toggleShuffle()
    suspend fun cycleRepeatMode()
    suspend fun setAutoplayRadioEnabled(enabled: Boolean) {}
    suspend fun setVolume(volume: Float)
    suspend fun restorePreviousSessionIfEnabled()
}

interface AccountAndEntitlementRepository {
    val currentUser: StateFlow<UserAccount?>

    suspend fun requestRegistrationOtp(
        email: String,
        password: String,
        confirmPassword: String,
        displayName: String
    ): AppResult<OtpChallengeInfo>

    suspend fun verifyRegistrationOtp(
        challengeId: String,
        otpCode: String
    ): AppResult<UserAccount>

    suspend fun resendRegistrationOtp(challengeId: String): AppResult<OtpChallengeInfo>

    suspend fun signIn(email: String, password: String): AppResult<UserAccount>
    suspend fun signOut()
    suspend fun deleteAccount(): AppResult<Unit>
}

interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setAudioQualityPreference(preference: AudioQualityPreference)
    suspend fun setResumeLastSession(enabled: Boolean)
    suspend fun setAutoplayRadioEnabled(enabled: Boolean) {}
    suspend fun setCrossfadeSeconds(seconds: Int)
    suspend fun setSkipSilenceEnabled(enabled: Boolean) {}
    suspend fun setListenTogetherServerUrl(url: String) {}
    suspend fun updateProviderCredentials(
        jamendoClientId: String,
        audiusApiKey: String,
        musixmatchApiKey: String = "",
        youlyPlusBaseUrl: String = ""
    )
    suspend fun getCacheStats(): CacheStats
    suspend fun clearPermittedCache(): AppResult<Unit>
}
