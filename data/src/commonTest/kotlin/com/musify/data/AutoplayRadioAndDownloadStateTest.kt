package com.musify.data

import com.musify.core.result.AppResult
import com.musify.core.text.TrackVersionTag
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.QueueItem
import com.musify.domain.model.QueueItemOrigin
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import com.musify.domain.recommendation.RecommendationEngine
import com.musify.domain.repository.LibraryRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AutoplayRadioAndDownloadStateTest {

    @Test
    fun autoplayRadioRanking_keepsMatchingLanguageAndExcludesSessionDuplicates() {
        val engine = RecommendationEngine()
        val seed = Track(
            id = "h0", providerId = "0", provider = ProviderSource.AUDIUS,
            title = "Soniyo", displayTitle = "Soniyo", versionTag = null,
            artistId = "sn", artistName = "Sonu Nigam", albumName = "RAAZ",
            durationMs = 329_000L, streamUrl = "https://cdn/0.mp3",
            language = "Hindi", genre = "Bollywood", mood = "Romantic"
        )
        val hindiRelated = Track(
            id = "h1", providerId = "1", provider = ProviderSource.AUDIUS,
            title = "Mere Bina", displayTitle = "Mere Bina", versionTag = null,
            artistId = "pr", artistName = "Pritam", albumName = "Crook",
            durationMs = 290_000L, streamUrl = "https://cdn/1.mp3",
            language = "Hindi", genre = "Bollywood", mood = "Romantic"
        )
        val englishEdm = Track(
            id = "e1", providerId = "2", provider = ProviderSource.AUDIUS,
            title = "Neon Drop", displayTitle = "Neon Drop", versionTag = null,
            artistId = "dj", artistName = "EDM Guy",
            durationMs = 210_000L, streamUrl = "https://cdn/2.mp3",
            language = "English", genre = "Electronic", mood = "Energetic"
        )
        val alreadyPlayed = Track(
            id = "h2", providerId = "3", provider = ProviderSource.AUDIUS,
            title = "Tum Hi Ho", displayTitle = "Tum Hi Ho", versionTag = null,
            artistId = "ar", artistName = "Arijit Singh",
            durationMs = 260_000L, streamUrl = "https://cdn/3.mp3",
            language = "Hindi", genre = "Bollywood", mood = "Romantic"
        )

        val ranked = engine.rankAutoplayRadioCandidates(
            seedTrack = seed,
            candidates = listOf(englishEdm, alreadyPlayed, hindiRelated),
            providerRelatedIds = setOf("h1"),
            sessionPlayedKeys = setOf("tum hi ho|arijit singh|STD"),
            maxItems = 5
        )
        assertTrue(ranked.isNotEmpty())
        assertEquals("h1", ranked.first().id)
        assertFalse(ranked.any { it.id == "h2" })
    }

    @Test
    fun downloadRecord_reportsIndeterminateWhenServerOmitsContentLength() {
        val track = Track(
            id = "aud:1", providerId = "1", provider = ProviderSource.AUDIUS,
            title = "Track", displayTitle = "Track", versionTag = null,
            artistId = "a", artistName = "Artist", durationMs = 200_000L
        )
        val unknownSize = DownloadRecord(track = track, status = DownloadStatus.DOWNLOADING, bytesDownloaded = 4096L, totalBytes = 0L)
        val knownSize = DownloadRecord(track = track, status = DownloadStatus.DOWNLOADING, bytesDownloaded = 500L, totalBytes = 1000L, progressPercent = 50)
        assertTrue(unknownSize.isIndeterminate)
        assertFalse(knownSize.isIndeterminate)
    }

    @Test
    fun resolver_matchesMultiArtistCreditWhileRejectingRemixSubstitute() = runTest {
        val preview = Track(
            id = "ytm:orig", providerId = "orig", provider = ProviderSource.YOUTUBE_MUSIC,
            title = "Kesariya", displayTitle = "Kesariya", versionTag = null,
            artistId = "a", artistName = "Pritam, Arijit Singh & Amitabh Bhattacharya",
            durationMs = 268_000L, fullDurationMs = 268_000L, isPreviewOnly = false
        )
        val wrongRemix = Track(
            id = "aud:remix", providerId = "remix", provider = ProviderSource.AUDIUS,
            title = "Kesariya (Club Remix)", displayTitle = "Kesariya (Club Remix)", versionTag = TrackVersionTag.REMIX,
            artistId = "dj", artistName = "Arijit Singh",
            durationMs = 268_000L, streamUrl = "https://api.audius.co/v1/tracks/remix/stream",
            isPreviewOnly = false, isDownloadable = true
        )
        val matchingFull = Track(
            id = "aud:full", providerId = "full", provider = ProviderSource.AUDIUS,
            title = "Kesariya", displayTitle = "Kesariya", versionTag = null,
            artistId = "ar", artistName = "Arijit Singh",
            durationMs = 269_000L, streamUrl = "https://api.audius.co/v1/tracks/full/stream",
            isPreviewOnly = false, isDownloadable = true
        )
        val fakeSearch = object : SearchProvider {
            override val source = ProviderSource.AUDIUS
            override fun capabilities() = ProviderCapabilities(
                source = source,
                isConfigured = true,
                supportsTrackSearch = true,
                supportsArtistSearch = false,
                supportsAlbumSearch = false,
                supportsPlaylistSearch = false,
                supportsPopularCharts = true,
                supportsNewReleases = true,
                supportsRelatedTracks = true,
                supportsFullStreaming = true,
                notes = "Test provider"
            )
            override suspend fun searchTracks(query: String, category: SearchCategory, offset: Int, limit: Int) =
                AppResult.Success(listOf(wrongRemix, matchingFull))
            override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<Artist>())
            override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<Album>())
            override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<Playlist>())
            override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
        }
        val fakeStream = object : PlaybackStreamProvider {
            override val source = ProviderSource.AUDIUS
            override suspend fun resolveStreamUrl(track: Track, qualityPreference: AudioQualityPreference) =
                AppResult.Success(track.streamUrl.orEmpty())
        }
        val resolver = AudioSourceResolverImpl(listOf(fakeStream), listOf(fakeSearch))
        val res = resolver.resolveForPlayback(preview, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, res.availability)
        assertEquals("aud:full", res.matchedRecordingId)
        assertFalse(res.isPreview)
    }

    @Test
    fun playbackController_appendsRadioOnEndWhenEnabledAndStopsWhenDisabled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeEngine = TestRadioEngine()
        val settingsState = MutableStateFlow(AppSettings(autoplayRadioEnabled = true))
        val fakeSettings = object : SettingsStore {
            override val settings: StateFlow<AppSettings> = settingsState
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                settingsState.value = transform(settingsState.value)
            }
        }
        val fakeSession = object : PlaybackSessionStore {
            override suspend fun loadSession(): SavedPlaybackSession? = null
            override suspend fun saveSession(session: SavedPlaybackSession) {}
            override suspend fun clearSession() {}
        }
        val fakeLib = object : LibraryRepository {
            override fun observeLikedTracks(): Flow<List<Track>> = emptyFlow()
            override fun observeLikedTrackIds(): Flow<Set<String>> = emptyFlow()
            override fun observeRecentlyPlayed(): Flow<List<Track>> = emptyFlow()
            override fun observeUserPlaylists(): Flow<List<Playlist>> = emptyFlow()
            override fun observeFollowedArtists(): Flow<List<Artist>> = emptyFlow()
            override fun observeSavedAlbums(): Flow<List<Album>> = emptyFlow()
            override fun observeSearchHistory(): Flow<List<String>> = emptyFlow()
            override suspend fun toggleLike(track: Track) = true
            override suspend fun recordPlayHistory(track: Track) {}
            override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean) =
                AppResult.Success(Playlist("p1", "p1", ProviderSource.LOCAL, name, ownerName = "Me"))
            override suspend fun renamePlaylist(playlistId: String, newName: String) = AppResult.Success(Unit)
            override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?) = AppResult.Success(Unit)
            override suspend fun deletePlaylist(playlistId: String) = AppResult.Success(Unit)
            override suspend fun addTrackToPlaylist(playlistId: String, track: Track) = AppResult.Success(Unit)
            override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = AppResult.Success(Unit)
            override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int) = AppResult.Success(Unit)
            override suspend fun getPlaylistById(playlistId: String): Playlist? = null
            override suspend fun toggleFollowArtist(artist: Artist) = true
            override suspend fun toggleSaveAlbum(album: Album) = true
            override suspend fun recordSearchQuery(query: String) {}
            override suspend fun removeSearchQuery(query: String) {}
            override suspend fun clearSearchHistory() {}
        }
        val seed = Track("aud:1", "1", ProviderSource.AUDIUS, "Song 1", "Song 1", null, "a1", "Artist A", durationMs = 200_000L, streamUrl = "https://cdn/1.mp3", language = "Hindi")
        val radioPick = Track("aud:2", "2", ProviderSource.AUDIUS, "Song 2", "Song 2", null, "a2", "Artist B", durationMs = 210_000L, streamUrl = "https://cdn/2.mp3", language = "Hindi")

        var radioCalls = 0
        val controller = PlaybackControllerImpl(
            engine = fakeEngine,
            streamProviders = emptyList(),
            libraryRepository = fakeLib,
            sessionStore = fakeSession,
            settingsStore = fakeSettings,
            radioCandidatesProvider = {
                radioCalls++
                listOf(radioPick)
            },
            backgroundDispatcher = dispatcher
        )

        controller.playTrack(seed, listOf(seed))
        advanceUntilIdle()
        assertTrue(radioCalls >= 1)
        assertTrue(fakeEngine.state.value.upcomingItems.any { it.origin == QueueItemOrigin.RADIO_AUTOPLAY && it.track.id == "aud:2" })

        controller.setAutoplayRadioEnabled(false)
        advanceUntilIdle()
        assertTrue(fakeEngine.state.value.radioUpcomingItems.isEmpty())
        assertFalse(fakeEngine.state.value.autoplayRadioEnabled)
    }

    private class TestRadioEngine : PlaybackEngine {
        private val _state = MutableStateFlow(PlaybackState())
        override val state: StateFlow<PlaybackState> = _state

        override suspend fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
            val items = tracks.mapIndexed { i, t -> QueueItem("q$i", t, QueueItemOrigin.MANUAL) }
            _state.value = _state.value.copy(
                queue = items,
                currentIndex = startIndex,
                currentTrack = tracks.getOrNull(startIndex),
                status = if (autoPlay) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED
            )
        }
        override suspend fun play() {}
        override suspend fun pause() {}
        override suspend fun togglePlayPause() {}
        override suspend fun seekTo(positionMs: Long) {}
        override suspend fun skipNext() {
            val s = _state.value
            val next = s.currentIndex + 1
            if (next in s.queue.indices) {
                _state.value = s.copy(currentIndex = next, currentTrack = s.queue[next].track, status = PlaybackStatus.PLAYING)
            }
        }
        override suspend fun skipPrevious() {}
        override suspend fun skipToQueueIndex(index: Int) {}
        override suspend fun playNext(track: Track) {}
        override suspend fun addToQueue(track: Track) {}
        override suspend fun removeFromQueue(queueItemId: String) {}
        override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {}
        override suspend fun clearUpcoming() {}
        override suspend fun toggleShuffle() {}
        override suspend fun setRepeatMode(mode: RepeatMode) {}
        override suspend fun setVolume(volume: Float) {}
        override suspend fun appendRadioTracks(tracks: List<Track>) {
            val cur = _state.value
            val added = tracks.mapIndexed { i, t -> QueueItem("r${cur.queue.size + i}", t, QueueItemOrigin.RADIO_AUTOPLAY) }
            _state.value = cur.copy(queue = cur.queue + added)
        }
        override suspend fun clearRadioUpcoming() {
            val cur = _state.value
            val kept = cur.queue.filterIndexed { idx, item -> idx <= cur.currentIndex || item.origin != QueueItemOrigin.RADIO_AUTOPLAY }
            _state.value = cur.copy(queue = kept)
        }
        override suspend fun setAutoplayRadioState(enabled: Boolean, fetching: Boolean) {
            _state.value = _state.value.copy(autoplayRadioEnabled = enabled, isRadioFetching = fetching)
        }
        override suspend fun restoreSession(tracks: List<Track>, currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: RepeatMode) {}
    }
}
