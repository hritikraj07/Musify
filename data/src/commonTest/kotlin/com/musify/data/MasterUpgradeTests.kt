package com.musify.data

import com.musify.core.result.AppResult
import com.musify.core.time.localDateKey
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.repository.LyricsRepositoryImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.LyricsState
import com.musify.domain.model.LyricsSyncType
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.QueueItem
import com.musify.domain.model.QueueItemOrigin
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.ResolvedAudioSource
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SyncedLyricLine
import com.musify.domain.model.Track
import com.musify.domain.provider.AudioSourceResolver
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LyricsProvider
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.repository.LibraryRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MasterUpgradeTests {

    @Test
    fun localDateKey_returnsIsoDayAndDistinguishesDays() {
        val day1 = localDateKey(1_735_000_000_000L)
        val day2 = localDateKey(1_735_000_000_000L + 36 * 60 * 60 * 1000L)
        assertTrue(Regex("\\d{4}-\\d{2}-\\d{2}").matches(day1))
        assertTrue(day1 != day2)
    }

    @Test
    fun lyricsRepository_negativeCachesUnavailableAndPrefersDevanagariForHindi() = runTest {
        var calls = 0
        val unavailableProvider = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track): LyricsState {
                calls++
                return LyricsState.Unavailable("Not found")
            }
        }
        val online = object : ConnectivityStatusProvider {
            override val isOnline: StateFlow<Boolean> = MutableStateFlow(true)
        }
        val repo = LyricsRepositoryImpl(unavailableProvider, online)
        val t = Track("t:1", "1", ProviderSource.AUDIUS, "Unknown Track", "Unknown Track", null, "a1", "Artist", durationMs = 180_000L, language = "Hindi")

        assertIs<LyricsState.Unavailable>(repo.getLyricsForTrack(t))
        assertIs<LyricsState.Unavailable>(repo.getLyricsForTrack(t))
        assertEquals(1, calls, "Repeated lookup should hit negative cache")

        assertIs<LyricsState.Unavailable>(repo.getLyricsForTrack(t, forceRefresh = true))
        assertEquals(2, calls, "forceRefresh must bypass negative cache")

        val romanProvider = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track): LyricsState = LyricsState.Synced(
                lines = listOf(SyncedLyricLine(0L, "Dilruba dilnasheen"), SyncedLyricLine(2000L, "Tu hai meri")),
                source = "Synced lyrics",
                trackName = track.title,
                artistName = track.artistName,
                syncType = LyricsSyncType.LINE_SYNC
            )
        }
        val devanagariProvider = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track): LyricsState = LyricsState.Synced(
                lines = listOf(SyncedLyricLine(0L, "दिलरुबा दिलनशीन"), SyncedLyricLine(2000L, "तू है मेरी")),
                source = "Synced lyrics",
                trackName = track.title,
                artistName = track.artistName,
                syncType = LyricsSyncType.LINE_SYNC
            )
        }
        val hindiRepo = LyricsRepositoryImpl(romanProvider, online, secondaryProviders = listOf(devanagariProvider))
        val hindiRes = hindiRepo.getLyricsForTrack(
            Track("t:h", "h", ProviderSource.YOUTUBE_MUSIC, "Dilruba Dilnasheen", "Dilruba Dilnasheen", null, "a2", "Rito Riba", durationMs = 174_000L, language = "Hindi")
        )
        val synced = assertIs<LyricsState.Synced>(hindiRes)
        assertTrue(synced.lines.first().text.any { it in '\u0900'..'\u097F' })
    }

    @Test
    fun playlistRadio_drawsStrictlyFromSelectedPlaylistAndManualQueueTakesPriority() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = TestMasterEngine()
        val settings = FakeSettingsStore(AppSettings(autoplayRadioEnabled = false, skipSilenceEnabled = true))
        val t1 = Track("aud:1", "1", ProviderSource.AUDIUS, "One", "One", null, "a1", "Artist 1", durationMs = 180_000L, streamUrl = "https://cdn/1.mp3")
        val t2 = Track("aud:2", "2", ProviderSource.AUDIUS, "Two", "Two", null, "a2", "Artist 2", durationMs = 180_000L, streamUrl = "https://cdn/2.mp3")
        val t3 = Track("aud:3", "3", ProviderSource.AUDIUS, "Three", "Three", null, "a3", "Artist 3", durationMs = 180_000L, streamUrl = "https://cdn/3.mp3")
        val unavail = Track("ytm:bad", "bad", ProviderSource.YOUTUBE_MUSIC, "No Stream", "No Stream", null, "a4", "Artist 4", durationMs = 180_000L, streamUrl = null, isStreamable = false)
        val manual = Track("aud:m", "m", ProviderSource.AUDIUS, "Manual Pick", "Manual Pick", null, "a5", "Artist 5", durationMs = 180_000L, streamUrl = "https://cdn/m.mp3")

        val resolver = object : AudioSourceResolver {
            override suspend fun resolveForPlayback(track: Track, qualityPreference: com.musify.domain.model.AudioQualityPreference): ResolvedAudioSource {
                if (track.id == "ytm:bad") {
                    return ResolvedAudioSource(
                        trackId = track.id,
                        matchedRecordingId = track.id,
                        title = track.title,
                        artistName = track.artistName,
                        albumName = null,
                        expectedDurationMs = track.durationMs,
                        actualPlayableDurationMs = 0L,
                        sourceType = com.musify.domain.model.TrackSourceType.STREAMING,
                        providerSource = ProviderSource.YOUTUBE_MUSIC,
                        playbackUrl = null,
                        isPreview = false,
                        availability = PlaybackAvailability.UNAVAILABLE,
                        resolvedTrack = track
                    )
                }
                return ResolvedAudioSource(
                    trackId = track.id,
                    matchedRecordingId = track.id,
                    title = track.title,
                    artistName = track.artistName,
                    albumName = null,
                    expectedDurationMs = track.durationMs,
                    actualPlayableDurationMs = track.durationMs,
                    sourceType = track.sourceType,
                    providerSource = track.provider,
                    playbackUrl = track.streamUrl,
                    isPreview = false,
                    availability = PlaybackAvailability.FULL_TRACK,
                    resolvedTrack = track
                )
            }
            override suspend fun preResolveQueueTrack(track: Track): Track = track
            override suspend fun refreshExpiredSource(track: Track, qualityPreference: com.musify.domain.model.AudioQualityPreference) = resolveForPlayback(track, qualityPreference)
            override fun detectPreviewMismatch(track: Track, streamUrl: String?, measuredDurationMs: Long?) = false
        }

        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = NoOpLibraryRepo(),
            sessionStore = NoOpSessionStore(),
            settingsStore = settings,
            sourceResolver = resolver,
            backgroundDispatcher = dispatcher
        )

        controller.startPlaylistRadio("pl_1", "Late Night Mix", listOf(t1, t2, t3, unavail))
        advanceUntilIdle()

        val state = engine.state.value
        assertTrue(state.playlistRadioEnabled)
        assertEquals("pl_1", state.sourcePlaylistId)
        assertEquals("Late Night Mix", state.sourcePlaylistName)
        assertTrue(state.queue.none { it.track.id == "ytm:bad" })
        assertTrue(state.queue.all { it.track.id in setOf("aud:1", "aud:2", "aud:3") })

        val added = controller.addPlaylistToQueue(listOf(manual, manual))
        advanceUntilIdle()
        assertEquals(1, added, "Duplicate track in batch should be deduplicated")
        val firstUpcoming = engine.state.value.upcomingItems.first()
        assertEquals("aud:m", firstUpcoming.track.id)
        assertEquals(QueueItemOrigin.MANUAL, firstUpcoming.origin)

        controller.disablePlaylistRadio()
        advanceUntilIdle()
        assertFalse(engine.state.value.playlistRadioEnabled)
        assertTrue(engine.state.value.radioUpcomingItems.isEmpty())
        assertTrue(engine.state.value.manualUpcomingItems.any { it.track.id == "aud:m" })
    }

    @Test
    fun connectivityReconnect_retriesErroredTrackInPlacePreservingQueueOrigin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = TestMasterEngine()
        val settings = FakeSettingsStore(AppSettings(autoplayRadioEnabled = false, skipSilenceEnabled = false))
        val onlineFlow = MutableStateFlow(false)
        val connectivity = object : ConnectivityStatusProvider {
            override val isOnline: StateFlow<Boolean> = onlineFlow
        }
        var resolveAttempts = 0
        val track = Track("aud:r", "r", ProviderSource.AUDIUS, "Recover Me", "Recover Me", null, "a1", "Artist", durationMs = 200_000L, streamUrl = "https://cdn/old.mp3")
        val resolver = object : AudioSourceResolver {
            override suspend fun resolveForPlayback(track: Track, qualityPreference: com.musify.domain.model.AudioQualityPreference): ResolvedAudioSource {
                resolveAttempts++
                return ResolvedAudioSource(
                    trackId = track.id,
                    matchedRecordingId = track.id,
                    title = track.title,
                    artistName = track.artistName,
                    albumName = null,
                    expectedDurationMs = track.durationMs,
                    actualPlayableDurationMs = track.durationMs,
                    sourceType = track.sourceType,
                    providerSource = track.provider,
                    playbackUrl = "https://cdn/old.mp3",
                    isPreview = false,
                    availability = PlaybackAvailability.FULL_TRACK,
                    resolvedTrack = track
                )
            }
            override suspend fun preResolveQueueTrack(track: Track): Track = track
            override suspend fun refreshExpiredSource(track: Track, qualityPreference: com.musify.domain.model.AudioQualityPreference): ResolvedAudioSource {
                resolveAttempts++
                return if (!onlineFlow.value) {
                    ResolvedAudioSource(
                        trackId = track.id,
                        matchedRecordingId = track.id,
                        title = track.title,
                        artistName = track.artistName,
                        albumName = null,
                        expectedDurationMs = track.durationMs,
                        actualPlayableDurationMs = 0L,
                        sourceType = track.sourceType,
                        providerSource = track.provider,
                        playbackUrl = null,
                        isPreview = false,
                        availability = PlaybackAvailability.UNAVAILABLE,
                        resolvedTrack = track
                    )
                } else {
                    val fresh = track.copy(streamUrl = "https://cdn/fresh.mp3")
                    ResolvedAudioSource(
                        trackId = track.id,
                        matchedRecordingId = track.id,
                        title = track.title,
                        artistName = track.artistName,
                        albumName = null,
                        expectedDurationMs = track.durationMs,
                        actualPlayableDurationMs = track.durationMs,
                        sourceType = track.sourceType,
                        providerSource = track.provider,
                        playbackUrl = fresh.streamUrl,
                        isPreview = false,
                        availability = PlaybackAvailability.FULL_TRACK,
                        resolvedTrack = fresh
                    )
                }
            }
            override fun detectPreviewMismatch(track: Track, streamUrl: String?, measuredDurationMs: Long?) = false
        }

        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = NoOpLibraryRepo(),
            sessionStore = NoOpSessionStore(),
            settingsStore = settings,
            sourceResolver = resolver,
            backgroundDispatcher = dispatcher,
            connectivityStatusProvider = connectivity
        )
        controller.playTrack(track, listOf(track))
        advanceUntilIdle()
        assertFalse(engine.lastSkipSilence ?: true)

        engine.emitError(positionMs = 42_000L)
        advanceUntilIdle()
        assertEquals(0, engine.inPlaceRecoveries)

        // Hotspot reconnects
        onlineFlow.value = true
        advanceUntilIdle()
        assertEquals(1, engine.inPlaceRecoveries)
        assertEquals("https://cdn/fresh.mp3", engine.state.value.currentTrack?.streamUrl)
        assertEquals(42_000L, engine.state.value.positionMs)
        assertTrue(resolveAttempts >= 2)
    }

    private class FakeSettingsStore(initial: AppSettings) : SettingsStore {
        private val flow = MutableStateFlow(initial)
        override val settings: StateFlow<AppSettings> = flow
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            flow.value = transform(flow.value)
        }
    }

    private class NoOpSessionStore : PlaybackSessionStore {
        override suspend fun loadSession(): SavedPlaybackSession? = null
        override suspend fun saveSession(session: SavedPlaybackSession) {}
        override suspend fun clearSession() {}
    }

    private class NoOpLibraryRepo : LibraryRepository {
        override fun observeLikedTracks(): Flow<List<Track>> = flowOf(emptyList())
        override fun observeLikedTrackIds(): Flow<Set<String>> = flowOf(emptySet())
        override fun observeRecentlyPlayed(): Flow<List<Track>> = flowOf(emptyList())
        override fun observeUserPlaylists(): Flow<List<Playlist>> = flowOf(emptyList())
        override fun observeFollowedArtists(): Flow<List<Artist>> = flowOf(emptyList())
        override fun observeSavedAlbums(): Flow<List<Album>> = flowOf(emptyList())
        override fun observeSearchHistory(): Flow<List<String>> = flowOf(emptyList())
        override suspend fun toggleLike(track: Track) = true
        override suspend fun recordPlayHistory(track: Track) {}
        override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean) = AppResult.Success(Playlist("p", name = name, ownerName = "You"))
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

    private class TestMasterEngine : PlaybackEngine {
        private val _state = MutableStateFlow(PlaybackState())
        override val state: StateFlow<PlaybackState> = _state
        var lastSkipSilence: Boolean? = null
        var inPlaceRecoveries: Int = 0

        fun emitError(positionMs: Long) {
            _state.value = _state.value.copy(status = PlaybackStatus.ERROR, positionMs = positionMs, errorMessage = "IO_ERROR")
        }

        override suspend fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
            val items = tracks.mapIndexed { i, t -> QueueItem("q$i", t, QueueItemOrigin.MANUAL) }
            _state.value = _state.value.copy(
                queue = items,
                currentIndex = startIndex,
                currentTrack = tracks.getOrNull(startIndex),
                activeSessionTrackId = items.getOrNull(startIndex)?.queueItemId,
                positionMs = startPositionMs,
                status = if (autoPlay) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED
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
        override suspend fun addTracksToManualQueue(tracks: List<Track>): Int {
            val cur = _state.value
            val existingUpcomingIds = cur.upcomingItems.filter { it.origin == QueueItemOrigin.MANUAL }.map { it.track.id }.toMutableSet()
            val added = mutableListOf<QueueItem>()
            for (t in tracks) {
                if (existingUpcomingIds.add(t.id)) {
                    added.add(QueueItem("m${cur.queue.size + added.size}", t, QueueItemOrigin.MANUAL))
                }
            }
            val firstRadio = cur.queue.withIndex().firstOrNull { (i, q) -> i > cur.currentIndex && q.origin == QueueItemOrigin.RADIO_AUTOPLAY }?.index ?: cur.queue.size
            val nextQ = cur.queue.toMutableList().apply { addAll(firstRadio, added) }
            _state.value = cur.copy(queue = nextQ)
            return added.size
        }
        override suspend fun removeFromQueue(queueItemId: String) {}
        override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {}
        override suspend fun clearUpcoming() {}
        override suspend fun toggleShuffle() {}
        override suspend fun setRepeatMode(mode: RepeatMode) {}
        override suspend fun setVolume(volume: Float) {}
        override suspend fun setSkipSilenceEnabled(enabled: Boolean) { lastSkipSilence = enabled }
        override suspend fun replaceCurrentTrackAndResume(queueItemId: String, updatedTrack: Track, positionMs: Long) {
            inPlaceRecoveries++
            val cur = _state.value
            val nextQ = cur.queue.map { if (it.queueItemId == queueItemId) it.copy(track = updatedTrack) else it }
            _state.value = cur.copy(queue = nextQ, currentTrack = updatedTrack, positionMs = positionMs, status = PlaybackStatus.PLAYING, errorMessage = null)
        }
        override suspend fun appendRadioTracks(tracks: List<Track>) {
            val cur = _state.value
            val added = tracks.mapIndexed { i, t -> QueueItem("r${cur.queue.size + i}", t, QueueItemOrigin.RADIO_AUTOPLAY) }
            _state.value = cur.copy(queue = cur.queue + added)
        }
        override suspend fun clearRadioUpcoming() {
            val cur = _state.value
            val kept = cur.queue.filterIndexed { i, item -> i <= cur.currentIndex || item.origin != QueueItemOrigin.RADIO_AUTOPLAY }
            _state.value = cur.copy(queue = kept)
        }
        override suspend fun setAutoplayRadioState(enabled: Boolean, fetching: Boolean) {
            _state.value = _state.value.copy(autoplayRadioEnabled = enabled, isRadioFetching = fetching)
        }
        override suspend fun setPlaylistContext(playlistId: String?, playlistName: String?, playlistRadioEnabled: Boolean) {
            _state.value = _state.value.copy(sourcePlaylistId = playlistId, sourcePlaylistName = playlistName, playlistRadioEnabled = playlistRadioEnabled)
        }
        override suspend fun restoreSession(tracks: List<Track>, currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: RepeatMode) {}
    }
}
