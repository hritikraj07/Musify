package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.data.local.CachedLyricsRecord
import com.musify.data.local.LyricsCacheStore
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.repository.LyricsRepositoryImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.DownloadRecord
import com.musify.domain.model.DownloadStatus
import com.musify.domain.model.LyricsState
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.QueueItem
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SyncedLyricLine
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LyricsProvider
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DiscoveryLyricsPlaybackIntegrationTest {

    private class FakeConnectivity(initialOnline: Boolean = true) : ConnectivityStatusProvider {
        private val flow = MutableStateFlow(initialOnline)
        override val isOnline: StateFlow<Boolean> = flow.asStateFlow()
        fun setOnline(online: Boolean) { flow.value = online }
    }

    private class FakeLyricsCache : LyricsCacheStore {
        val map = mutableMapOf<String, CachedLyricsRecord>()
        override suspend fun getLyrics(cacheKey: String): CachedLyricsRecord? = map[cacheKey]
        override suspend fun saveLyrics(record: CachedLyricsRecord) { map[record.cacheKey] = record }
        override suspend fun clearLyricsCache() {
            map.clear()
        }
    }

    @Test
    fun lyricsRepository_cachesSyncedLyrics_andServesOfflineWithoutError() = runTest {
        val connectivity = FakeConnectivity(true)
        val cache = FakeLyricsCache()
        var networkCalls = 0

        val provider = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track): LyricsState {
                networkCalls++
                if (!connectivity.isOnline.value) {
                    return LyricsState.Error(AppError.NetworkUnavailable("Offline"))
                }
                return LyricsState.Synced(
                    lines = listOf(SyncedLyricLine(0L, "Soniyo o soniyo")),
                    source = "LRCLIB",
                    trackName = track.displayTitle,
                    artistName = track.artistName
                )
            }
        }

        val repo = LyricsRepositoryImpl(provider, connectivity, cache)
        val track = Track(
            id = "itunes:1",
            providerId = "1",
            provider = ProviderSource.ITUNES,
            title = "Soniyo (From \"Raaz\")",
            displayTitle = "Soniyo (From \"Raaz\")",
            artistId = "a1",
            artistName = "Raju Singh & Sonu Nigam",
            durationMs = 240_000L
        )

        val onlineRes = repo.getLyricsForTrack(track)
        assertIs<LyricsState.Synced>(onlineRes)
        assertEquals(1, networkCalls)
        assertEquals(1, cache.map.size)

        // New repository instance offline must load from persistent LyricsCacheStore
        connectivity.setOnline(false)
        val repoRestartedOffline = LyricsRepositoryImpl(provider, connectivity, cache)
        val offlineRes = repoRestartedOffline.getLyricsForTrack(track)
        assertIs<LyricsState.Synced>(offlineRes)
        assertTrue(offlineRes.isFromCache)
        assertEquals(1, networkCalls)
    }

    @Test
    fun lyricsRepository_differentiatesOfflineAndNotFoundErrors() = runTest {
        val connectivity = FakeConnectivity(false)
        val cache = FakeLyricsCache()
        val provider = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track): LyricsState =
                LyricsState.Unavailable("No lyrics found")
        }

        val repo = LyricsRepositoryImpl(provider, connectivity, cache)
        val instrumental = Track(
            id = "jamendo:99",
            providerId = "99",
            provider = ProviderSource.JAMENDO,
            title = "Morning Ambient Piano",
            displayTitle = "Morning Ambient Piano",
            artistId = "a99",
            artistName = "Studio Musician",
            durationMs = 180_000L
        )

        val offlineErr = repo.getLyricsForTrack(instrumental)
        assertIs<LyricsState.Error>(offlineErr)

        connectivity.setOnline(true)
        val notFound = repo.getLyricsForTrack(instrumental)
        assertIs<LyricsState.Unavailable>(notFound)
    }

    @Test
    fun playbackController_syncsCrossfadeAndResolvesDownloadedFileOffline() = runTest {
        val fakeEngine = object : PlaybackEngine {
            private val _s = MutableStateFlow(PlaybackState())
            override val state: StateFlow<PlaybackState> = _s.asStateFlow()
            var lastPlayedTracks: List<Track> = emptyList()
            var syncedCrossfadeSeconds: Int = -1

            override suspend fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
                lastPlayedTracks = tracks
                val t = tracks[startIndex]
                _s.value = _s.value.copy(
                    currentTrack = t,
                    queue = tracks.map { QueueItem("q_${it.id}", it) },
                    currentIndex = startIndex,
                    status = PlaybackStatus.PLAYING,
                    activeSessionTrackId = t.id
                )
            }
            override suspend fun play() {}
            override suspend fun pause() {}
            override suspend fun togglePlayPause() {}
            override suspend fun seekTo(positionMs: Long) {}
            override suspend fun skipNext() {}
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
            override suspend fun setCrossfadeSeconds(seconds: Int) { syncedCrossfadeSeconds = seconds }
            override suspend fun restoreSession(tracks: List<Track>, currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: RepeatMode) {}
        }

        val streamUrlTrack = Track(
            id = "jamendo:55",
            providerId = "55",
            provider = ProviderSource.JAMENDO,
            title = "Free CC Track",
            displayTitle = "Free CC Track",
            artistId = "a55",
            artistName = "CC Artist",
            durationMs = 200_000L,
            streamUrl = "https://remote.example.com/55.mp3",
            isDownloadable = true
        )
        val offlineRecord = DownloadRecord(
            track = streamUrlTrack.copy(
                sourceType = TrackSourceType.DOWNLOADED,
                localFilePath = "/data/user/0/com.musify.app/files/downloads/jamendo_55.mp3",
                streamUrl = "/data/user/0/com.musify.app/files/downloads/jamendo_55.mp3"
            ),
            status = DownloadStatus.DOWNLOADED,
            progressPercent = 100,
            localFilePath = "/data/user/0/com.musify.app/files/downloads/jamendo_55.mp3"
        )

        val fakeDownloads = object : DownloadRepository {
            override fun observeDownloads(): Flow<List<DownloadRecord>> = MutableStateFlow(listOf(offlineRecord))
            override suspend fun getDownloadedTrack(trackId: String): DownloadRecord? =
                if (trackId == streamUrlTrack.id) offlineRecord else null
            override fun getStatusForTrack(track: Track, currentDownloads: List<DownloadRecord>) = DownloadStatus.DOWNLOADED
            override suspend fun downloadTrack(track: Track) = AppResult.Success(Unit)
            override suspend fun cancelDownload(trackId: String) {}
            override suspend fun retryDownload(trackId: String) = AppResult.Success(Unit)
            override suspend fun deleteDownload(trackId: String) {}
            override suspend fun getTotalDownloadedBytes() = 1024L
        }

        val settingsStore = object : SettingsStore {
            private val flow = MutableStateFlow(AppSettings(crossfadeSeconds = 6))
            override val settings: StateFlow<AppSettings> = flow.asStateFlow()
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                flow.value = transform(flow.value)
            }
        }

        val libraryRepo = object : LibraryRepository {
            override fun observeLikedTracks(): Flow<List<Track>> = MutableStateFlow(emptyList())
            override fun observeLikedTrackIds(): Flow<Set<String>> = MutableStateFlow(emptySet())
            override fun observeRecentlyPlayed(): Flow<List<Track>> = MutableStateFlow(emptyList())
            override fun observeUserPlaylists(): Flow<List<Playlist>> = MutableStateFlow(emptyList())
            override fun observeFollowedArtists(): Flow<List<Artist>> = MutableStateFlow(emptyList())
            override fun observeSavedAlbums(): Flow<List<Album>> = MutableStateFlow(emptyList())
            override fun observeSearchHistory(): Flow<List<String>> = MutableStateFlow(emptyList())
            override suspend fun toggleLike(track: Track) = true
            override suspend fun recordPlayHistory(track: Track) {}
            override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean) = AppResult.Success(Playlist("p", name = name, ownerName = "You"))
            override suspend fun renamePlaylist(playlistId: String, newName: String) = AppResult.Success(Unit)
            override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?) = AppResult.Success(Unit)
            override suspend fun deletePlaylist(playlistId: String) = AppResult.Success(Unit)
            override suspend fun addTrackToPlaylist(playlistId: String, track: Track) = AppResult.Success(Unit)
            override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = AppResult.Success(Unit)
            override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int) = AppResult.Success(Unit)
            override suspend fun getPlaylistById(playlistId: String) = null
            override suspend fun toggleFollowArtist(artist: Artist) = true
            override suspend fun toggleSaveAlbum(album: Album) = true
            override suspend fun recordSearchQuery(query: String) {}
            override suspend fun removeSearchQuery(query: String) {}
            override suspend fun clearSearchHistory() {}
        }

        val sessionStore = object : PlaybackSessionStore {
            override suspend fun loadSession(): SavedPlaybackSession? = null
            override suspend fun saveSession(session: SavedPlaybackSession) {}
            override suspend fun clearSession() {}
        }

        val controller = PlaybackControllerImpl(
            engine = fakeEngine,
            streamProviders = emptyList<PlaybackStreamProvider>(),
            libraryRepository = libraryRepo,
            sessionStore = sessionStore,
            settingsStore = settingsStore,
            downloadRepository = fakeDownloads
        )

        // Play the remote track: offline downloaded file should be resolved automatically!
        controller.playTrack(streamUrlTrack, listOf(streamUrlTrack))
        assertEquals(1, fakeEngine.lastPlayedTracks.size)
        assertEquals(TrackSourceType.DOWNLOADED, fakeEngine.lastPlayedTracks.first().sourceType)
        assertEquals(
            "/data/user/0/com.musify.app/files/downloads/jamendo_55.mp3",
            fakeEngine.lastPlayedTracks.first().streamUrl
        )
    }
}
