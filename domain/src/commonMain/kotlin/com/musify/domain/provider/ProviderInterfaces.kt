package com.musify.domain.provider

import com.musify.core.result.AppResult
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.LyricsState
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import kotlinx.coroutines.flow.StateFlow

data class ProviderCapabilities(
    val source: ProviderSource,
    val isConfigured: Boolean,
    val supportsTrackSearch: Boolean,
    val supportsArtistSearch: Boolean,
    val supportsAlbumSearch: Boolean,
    val supportsPlaylistSearch: Boolean,
    val supportsPopularCharts: Boolean,
    val supportsNewReleases: Boolean,
    val supportsRelatedTracks: Boolean,
    val supportsFullStreaming: Boolean,
    val notes: String
)

/**
 * Enriched factual recording/release metadata returned by encyclopedic databases
 * (MusicBrainz, Cover Art Archive, Discogs). Never includes fabricated values.
 */
data class EnrichedTrackMetadata(
    val source: ProviderSource,
    val recordingId: String? = null,
    val releaseId: String? = null,
    val isrc: String? = null,
    val albumName: String? = null,
    val releaseDate: String? = null,
    val durationMs: Long? = null,
    val artwork: ArtworkUrls? = null,
    val genres: List<String> = emptyList(),
    val artistAliases: List<String> = emptyList()
)

interface SearchProvider {
    val source: ProviderSource
    fun capabilities(): ProviderCapabilities

    suspend fun searchTracks(
        query: String,
        category: SearchCategory = SearchCategory.ALL,
        offset: Int = 0,
        limit: Int = 20
    ): AppResult<List<Track>>

    suspend fun searchArtists(query: String, limit: Int = 10): AppResult<List<Artist>>
    suspend fun searchAlbums(query: String, limit: Int = 10): AppResult<List<Album>>
    suspend fun searchPlaylists(query: String, limit: Int = 10): AppResult<List<Playlist>>
    suspend fun fetchSuggestions(query: String): AppResult<List<String>>
}

interface MetadataProvider {
    val source: ProviderSource
    suspend fun fetchPopularTracks(genre: String? = null, limit: Int = 20): AppResult<List<Track>>
    suspend fun fetchNewReleases(limit: Int = 20): AppResult<List<Track>>
    suspend fun fetchTrendingPlaylists(limit: Int = 10): AppResult<List<Playlist>>
    suspend fun fetchTrackById(providerId: String): AppResult<Track>
    suspend fun fetchArtistTracks(artistProviderId: String, limit: Int = 25): AppResult<List<Track>>
    suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist>
    suspend fun fetchRelatedTracks(track: Track, limit: Int = 15): AppResult<List<Track>>
}

interface MusicMetadataEnricher {
    val source: ProviderSource
    fun isConfigured(): Boolean = true
    suspend fun enrichTrack(track: Track): AppResult<EnrichedTrackMetadata>
}

interface RecommendationProvider {
    val source: ProviderSource
    fun isConfigured(): Boolean = true
    suspend fun fetchFreshReleases(days: Int = 14, limit: Int = 20): AppResult<List<Track>>
    suspend fun fetchSimilarArtistMbids(artistMbid: String, limit: Int = 10): AppResult<List<String>>
    suspend fun fetchTopRecordingsForArtist(artistMbid: String, limit: Int = 15): AppResult<List<Track>>
}

interface TrendingProvider {
    val source: ProviderSource
    suspend fun fetchTrendingSnapshot(limit: Int = 40): AppResult<ChartSnapshot>
}

interface RadioStationProvider {
    val source: ProviderSource
    suspend fun searchStations(query: String, countryCode: String = "IN", limit: Int = 15): AppResult<List<Track>>
    suspend fun fetchPopularStations(countryCode: String = "IN", tag: String? = null, limit: Int = 15): AppResult<List<Track>>
}

interface PlaybackStreamProvider {
    val source: ProviderSource
    suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String>
}

interface ArtworkProvider {
    val source: ProviderSource
    fun resolveArtwork(track: Track): ArtworkUrls = track.artwork
    suspend fun fetchArtworkForRelease(releaseMbid: String): AppResult<ArtworkUrls> =
        AppResult.Success(ArtworkUrls())
}

interface LyricsProvider {
    suspend fun fetchLyrics(track: Track): LyricsState
}

interface LocalMusicProvider {
    suspend fun hasPermission(): Boolean
    suspend fun scanLocalTracks(): AppResult<List<Track>>
}

/**
 * Shared multiplatform playback engine abstraction.
 * Implemented by Media3PlaybackEngine (Android) and AVFoundationPlaybackEngine (iOS).
 */
interface PlaybackEngine {
    val state: StateFlow<PlaybackState>

    suspend fun setQueueAndPlay(
        tracks: List<Track>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
        autoPlay: Boolean = true
    )

    suspend fun play()
    suspend fun pause()
    suspend fun togglePlayPause()
    suspend fun seekTo(positionMs: Long)
    suspend fun skipNext()
    suspend fun skipPrevious()
    suspend fun skipToQueueIndex(index: Int)
    suspend fun playNext(track: Track)
    suspend fun addToQueue(track: Track)
    suspend fun removeFromQueue(queueItemId: String)
    suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int)
    suspend fun clearUpcoming()
    suspend fun toggleShuffle()
    suspend fun setRepeatMode(mode: RepeatMode)
    suspend fun setVolume(volume: Float)
    suspend fun setCrossfadeSeconds(seconds: Int) {}
    suspend fun setSkipSilenceEnabled(enabled: Boolean) {}
    suspend fun replaceQueueItem(index: Int, updatedTrack: Track) {}
    suspend fun replaceCurrentTrackAndResume(queueItemId: String, updatedTrack: Track, positionMs: Long) {}
    suspend fun appendRadioTracks(tracks: List<Track>) {}
    suspend fun clearRadioUpcoming() {}
    suspend fun setAutoplayRadioState(enabled: Boolean, fetching: Boolean = false) {}
    suspend fun setPlaylistContext(playlistId: String?, playlistName: String?, playlistRadioEnabled: Boolean) {}
    suspend fun addTracksToManualQueue(tracks: List<Track>): Int = 0
    fun attachExternalVideoDelegate(delegate: ExternalVideoPlaybackDelegate?) {}
    fun reportExternalVideoState(
        status: PlaybackStatus,
        positionMs: Long? = null,
        durationMs: Long? = null,
        errorMessage: String? = null
    ) {}
    suspend fun restoreSession(
        tracks: List<Track>,
        currentIndex: Int,
        positionMs: Long,
        shuffleEnabled: Boolean,
        repeatMode: RepeatMode
    )
}

/**
 * Visible embedded video playback delegate (implemented by Android's `YouTubePlayerView`
 * inside the Now Playing screen) so YouTube tracks reuse Musify's shared queue, controls,
 * seekbar, lyrics sync, and auto-advance without replacing Media3 ExoPlayer for local/open audio.
 */
interface ExternalVideoPlaybackDelegate {
    fun loadAndPlay(videoId: String)
    fun play()
    fun pause()
    fun seekToSeconds(seconds: Float)
    fun release()
}
