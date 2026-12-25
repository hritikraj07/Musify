package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.data.local.CachedHomeData
import com.musify.data.local.CatalogCacheStore
import com.musify.data.local.LocalAccountStore
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.local.StoredAccountRecord
import com.musify.data.remote.audius.AudiusMusicProvider
import com.musify.data.remote.auth.EmailOtpAuthClient
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.lyrics.LrclibProvider
import com.musify.data.repository.AccountAndEntitlementRepositoryImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.data.repository.SettingsRepositoryImpl
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.CacheStats
import com.musify.domain.model.LyricsState
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.QueueItem
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.SearchResults
import com.musify.domain.model.Track
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import com.musify.domain.repository.LibraryRepository
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountAndProviderTests {

    private class FakeLocalAccountStore : LocalAccountStore {
        private val accounts = mutableMapOf<String, StoredAccountRecord>()
        private var activeEmail: String? = null

        override suspend fun findAccountByEmail(email: String) = accounts[email.trim().lowercase()]
        override suspend fun saveAccount(record: StoredAccountRecord) {
            accounts[record.email.trim().lowercase()] = record
        }
        override suspend fun deleteAccount(accountId: String) {
            accounts.remove(accountId.trim().lowercase())
        }
        override suspend fun getActiveAccountId(): String? = activeEmail
        override suspend fun setActiveAccountId(accountId: String?) { activeEmail = accountId }
    }

    private class FakePlaybackEngine : PlaybackEngine {
        private val _state = MutableStateFlow(PlaybackState())
        override val state: StateFlow<PlaybackState> = _state.asStateFlow()

        override suspend fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
            val items = tracks.mapIndexed { idx, t -> QueueItem("q_$idx", t) }
            val current = items.getOrNull(startIndex)?.track
            _state.value = PlaybackState(
                currentTrack = current,
                queue = items,
                currentIndex = startIndex,
                status = if (autoPlay) PlaybackStatus.PLAYING else PlaybackStatus.PAUSED,
                positionMs = startPositionMs,
                durationMs = current?.durationMs ?: 0L,
                activeSessionTrackId = current?.id
            )
        }
        override suspend fun play() { _state.value = _state.value.copy(status = PlaybackStatus.PLAYING) }
        override suspend fun pause() { _state.value = _state.value.copy(status = PlaybackStatus.PAUSED) }
        override suspend fun togglePlayPause() {
            if (_state.value.isPlaying) pause() else play()
        }
        override suspend fun seekTo(positionMs: Long) { _state.value = _state.value.copy(positionMs = positionMs) }
        override suspend fun skipNext() {
            val next = _state.value.currentIndex + 1
            if (next in _state.value.queue.indices) skipToQueueIndex(next)
        }
        override suspend fun skipPrevious() {
            val prev = (_state.value.currentIndex - 1).coerceAtLeast(0)
            if (prev in _state.value.queue.indices) skipToQueueIndex(prev)
        }
        override suspend fun skipToQueueIndex(index: Int) {
            val t = _state.value.queue.getOrNull(index)?.track ?: return
            _state.value = _state.value.copy(currentIndex = index, currentTrack = t, status = PlaybackStatus.PLAYING, activeSessionTrackId = t.id)
        }
        override suspend fun playNext(track: Track) {
            val q = _state.value.queue.toMutableList()
            val idx = (_state.value.currentIndex + 1).coerceIn(0, q.size)
            q.add(idx, QueueItem("qn_${track.id}", track))
            _state.value = _state.value.copy(queue = q)
        }
        override suspend fun addToQueue(track: Track) {
            _state.value = _state.value.copy(queue = _state.value.queue + QueueItem("qa_${track.id}", track))
        }
        override suspend fun removeFromQueue(queueItemId: String) {
            _state.value = _state.value.copy(queue = _state.value.queue.filterNot { it.queueItemId == queueItemId })
        }
        override suspend fun reorderQueue(fromUpcomingIndex: Int, toUpcomingIndex: Int) {
            val base = (_state.value.currentIndex + 1).coerceAtLeast(0)
            val q = _state.value.queue.toMutableList()
            val f = base + fromUpcomingIndex
            val t = base + toUpcomingIndex
            if (f in q.indices && t in q.indices) {
                val m = q.removeAt(f)
                q.add(t, m)
                _state.value = _state.value.copy(queue = q)
            }
        }
        override suspend fun clearUpcoming() {
            val keep = (_state.value.currentIndex + 1).coerceAtLeast(0)
            _state.value = _state.value.copy(queue = _state.value.queue.take(keep))
        }
        override suspend fun toggleShuffle() {
            _state.value = _state.value.copy(shuffleEnabled = !_state.value.shuffleEnabled)
        }
        override suspend fun setRepeatMode(mode: RepeatMode) {
            _state.value = _state.value.copy(repeatMode = mode)
        }
        override suspend fun setVolume(volume: Float) {
            _state.value = _state.value.copy(volume = volume)
        }
        var lastCrossfadeSeconds: Int = 0
        override suspend fun setCrossfadeSeconds(seconds: Int) {
            lastCrossfadeSeconds = seconds
        }
        override suspend fun restoreSession(tracks: List<Track>, currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: RepeatMode) {
            setQueueAndPlay(tracks, currentIndex, positionMs, autoPlay = false)
            _state.value = _state.value.copy(shuffleEnabled = shuffleEnabled, repeatMode = repeatMode)
        }
    }

    private class FakeLibraryRepository : LibraryRepository {
        val played = mutableListOf<Track>()
        override fun observeLikedTracks(): Flow<List<Track>> = MutableStateFlow(emptyList())
        override fun observeLikedTrackIds(): Flow<Set<String>> = MutableStateFlow(emptySet())
        override fun observeRecentlyPlayed(): Flow<List<Track>> = MutableStateFlow(played)
        override fun observeUserPlaylists(): Flow<List<Playlist>> = MutableStateFlow(emptyList())
        override fun observeFollowedArtists(): Flow<List<Artist>> = MutableStateFlow(emptyList())
        override fun observeSavedAlbums(): Flow<List<Album>> = MutableStateFlow(emptyList())
        override fun observeSearchHistory(): Flow<List<String>> = MutableStateFlow(emptyList())
        override suspend fun toggleLike(track: Track) = true
        override suspend fun recordPlayHistory(track: Track) { played.add(track) }
        override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean) =
            AppResult.Success(Playlist("p1", name = name, ownerName = "You", isLocalOnly = isLocalOnly))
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

    private class FakeSessionStore : PlaybackSessionStore {
        var saved: SavedPlaybackSession? = null
        override suspend fun loadSession(): SavedPlaybackSession? = saved
        override suspend fun saveSession(session: SavedPlaybackSession) { saved = session }
        override suspend fun clearSession() { saved = null }
    }

    private class FakeSettingsStore : SettingsStore {
        private val _settings = MutableStateFlow(AppSettings())
        override val settings: StateFlow<AppSettings> = _settings.asStateFlow()
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) { _settings.value = transform(_settings.value) }
    }

    @Test
    fun registrationOtpFlow_validatesInputsVerifiesOtpAndSignsIn() = runTest {
        val store = FakeLocalAccountStore()
        val mockEngine = MockEngine { req ->
            val path = req.url.encodedPath
            when (path) {
                "/auth/register/request-otp" -> respond(
                    content = """{"challengeId":"chg_1","maskedEmail":"li***r@musify.app","expiresInSeconds":300,"resendCooldownSeconds":60}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/auth/register/verify-otp" -> respond(
                    content = """{"id":"usr_1","email":"listener@musify.app","displayName":"Alex","createdAtMs":1000,"isSignedIn":true,"isEmailVerified":true}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/auth/signin" -> respond(
                    content = """{"id":"usr_1","email":"listener@musify.app","displayName":"Alex","createdAtMs":1000,"isSignedIn":true,"isEmailVerified":true}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/auth/account" -> respond("", HttpStatusCode.NoContent)
                else -> respond("""{"errorCode":"NOT_FOUND","message":"Missing"}""", HttpStatusCode.NotFound)
            }
        }
        val authClient = EmailOtpAuthClient(createMusifyHttpClient(mockEngine)) { "https://auth.musify.test" }
        val repo = AccountAndEntitlementRepositoryImpl(store, authClient)

        // Confirm password mismatch must fail before hitting network
        val mismatch = repo.requestRegistrationOtp("listener@musify.app", "strongpass123", "otherpass123", "Alex")
        assertIs<AppResult.Error>(mismatch)
        assertIs<AppError.ValidationError>(mismatch.error)

        // Request OTP
        val challenge = assertIs<AppResult.Success<*>>(
            repo.requestRegistrationOtp("listener@musify.app", "strongpass123", "strongpass123", "Alex")
        )
        assertNotNull(challenge.data)

        // Verify OTP creates signed-in verified account
        val verified = assertIs<AppResult.Success<com.musify.domain.model.UserAccount>>(
            repo.verifyRegistrationOtp("chg_1", "482910")
        )
        assertTrue(verified.data.isEmailVerified)
        assertNotNull(repo.currentUser.value)

        // Sign out and sign back in
        repo.signOut()
        assertNull(repo.currentUser.value)
        assertIs<AppResult.Success<*>>(repo.signIn("listener@musify.app", "strongpass123"))
        assertNotNull(repo.currentUser.value)

        // Delete account
        assertIs<AppResult.Success<*>>(repo.deleteAccount())
        assertNull(repo.currentUser.value)
    }

    @Test
    fun playbackController_playsUnlimitedPromotesPreviewToFullTrackAndReordersQueue() = runTest {
        val previewTrack = Track(
            id = "itunes:1",
            providerId = "1",
            provider = ProviderSource.ITUNES,
            title = "Midnight City",
            displayTitle = "Midnight City",
            artistId = "art_1",
            artistName = "Synth Collective",
            durationMs = 30_000L,
            fullDurationMs = 240_000L,
            streamUrl = "https://preview.example/30s.m4a",
            isPreviewOnly = true
        )
        val fullMatch = Track(
            id = "audius:900",
            providerId = "900",
            provider = ProviderSource.AUDIUS,
            title = "Midnight City",
            displayTitle = "Midnight City",
            artistId = "art_1",
            artistName = "Synth Collective",
            durationMs = 240_000L,
            fullDurationMs = 240_000L,
            streamUrl = "https://cdn.example/full_240s.mp3",
            isPreviewOnly = false
        )

        val fullSearchProvider = object : SearchProvider {
            override val source: ProviderSource = ProviderSource.AUDIUS
            override fun capabilities() = ProviderCapabilities(
                source = ProviderSource.AUDIUS,
                isConfigured = true,
                supportsTrackSearch = true,
                supportsArtistSearch = false,
                supportsAlbumSearch = false,
                supportsPlaylistSearch = false,
                supportsPopularCharts = false,
                supportsNewReleases = false,
                supportsRelatedTracks = false,
                supportsFullStreaming = true,
                notes = ""
            )
            override suspend fun searchTracks(query: String, category: SearchCategory, offset: Int, limit: Int) =
                AppResult.Success(listOf(fullMatch))
            override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<Artist>())
            override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<Album>())
            override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<Playlist>())
            override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
        }

        val engine = FakePlaybackEngine()
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList<PlaybackStreamProvider>(),
            libraryRepository = FakeLibraryRepository(),
            sessionStore = FakeSessionStore(),
            settingsStore = FakeSettingsStore(),
            fullTrackSearchProviders = listOf(fullSearchProvider)
        )

        val t2 = Track("audius:2", "2", ProviderSource.AUDIUS, "Two", "Two", null, "a1", "Artist", durationMs = 180_000L, streamUrl = "https://ex/2.mp3")
        val t3 = Track("audius:3", "3", ProviderSource.AUDIUS, "Three", "Three", null, "a1", "Artist", durationMs = 180_000L, streamUrl = "https://ex/3.mp3")

        // Preview track is promoted seamlessly to full-length match when available
        controller.playTrack(previewTrack, listOf(previewTrack))
        assertEquals("audius:900", controller.playbackState.value.currentTrack?.id)
        assertEquals(240_000L, controller.playbackState.value.durationMs)
        assertFalse(controller.playbackState.value.currentTrack?.isPreviewOnly ?: true)

        controller.addToQueue(t2)
        controller.playNext(t3)
        assertEquals(listOf("Midnight City", "Three", "Two"), controller.playbackState.value.queue.map { it.track.displayTitle })
        controller.reorderQueue(0, 1)
        assertEquals(listOf("Midnight City", "Two", "Three"), controller.playbackState.value.queue.map { it.track.displayTitle })
    }

    @Test
    fun audiusAndLrclibProviders_parseRealJsonPayloadsWithWordTimings() = runTest {
        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.contains("api.audius.co/v1/tracks/trending") -> respond(
                    content = """
                        {"data":[{"id":"tr1","title":"Night Drive (Remix)","duration":215,"genre":"Electronic","is_streamable":true,"is_stream_gated":false,"artwork":{"150x150":"https://img/150.jpg","1000x1000":"https://img/1000.jpg"},"user":{"id":"u1","name":"Synth Creator"}}]}
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                url.contains("lrclib.net/api/get") -> respond(
                    content = """
                        {"id":10,"trackName":"Night Drive","artistName":"Synth Creator","duration":215.0,"instrumental":false,"syncedLyrics":"[00:05.00]<00:05.00>Driving <00:06.00>through\n[00:10.00]Lights pass by"}
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        val client = createMusifyHttpClient(mockEngine)
        val audius = AudiusMusicProvider(client)
        val popular = audius.fetchPopularTracks()
        assertIs<AppResult.Success<List<Track>>>(popular)
        assertEquals(1, popular.data.size)
        assertEquals("Night Drive (Remix)", popular.data.first().displayTitle)
        assertEquals(com.musify.core.text.TrackVersionTag.REMIX, popular.data.first().versionTag)

        val lrclib = LrclibProvider(client)
        val lyrics = lrclib.fetchLyrics(popular.data.first())
        assertIs<LyricsState.Synced>(lyrics)
        assertEquals(2, lyrics.lines.size)
        assertTrue(lyrics.hasWordTimings)
        assertEquals(2, lyrics.lines[0].words.size)
        assertEquals("Driving through", lyrics.lines.first().text)
    }

    @Test
    fun lrclibProvider_prefersHasWordSyncLyricsFileAndMatchesFullDurationOnPreviewTracks() = runTest {
        val seenDurationParams = mutableListOf<String?>()
        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.contains("lrclib.net/api/get") -> {
                    seenDurationParams.add(request.url.parameters["duration"])
                    respond("""{"message":"Not Found"}""", HttpStatusCode.NotFound)
                }
                url.contains("lrclib.net/api/search") -> respond(
                    content = """
                        [
                          {
                            "id": 100,
                            "trackName": "I Wanna Be Yours",
                            "artistName": "Arctic Monkeys",
                            "albumName": "AM",
                            "duration": 184.0,
                            "instrumental": false,
                            "hasWordSync": false,
                            "syncedLyrics": "[00:10.00] I wanna be your vacuum cleaner"
                          },
                          {
                            "id": 101,
                            "trackName": "I Wanna Be Yours",
                            "artistName": "Arctic Monkeys",
                            "albumName": "AM",
                            "duration": 184.0,
                            "instrumental": false,
                            "hasWordSync": true,
                            "lyricsfile": "lines:\n  - text: \"I wanna be your vacuum cleaner\"\n    start_ms: 10000\n    end_ms: 14000\n    words:\n      - text: \"I\"\n        start_ms: 10000\n      - text: \"wanna\"\n        start_ms: 10400\n      - text: \"be\"\n        start_ms: 11000"
                          }
                        ]
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        val lrclib = LrclibProvider(createMusifyHttpClient(mockEngine))
        val previewTrack = Track(
            id = "itunes:99",
            providerId = "99",
            provider = ProviderSource.ITUNES,
            title = "I Wanna Be Yours",
            displayTitle = "I Wanna Be Yours",
            artistId = "am",
            artistName = "Arctic Monkeys",
            albumName = "AM",
            durationMs = 30_000L,
            fullDurationMs = 184_000L,
            isPreviewOnly = true
        )

        val result = lrclib.fetchLyrics(previewTrack)
        assertTrue("184" in seenDurationParams)
        assertIs<LyricsState.Synced>(result)
        assertTrue(result.hasWordTimings)
        assertEquals(listOf("I", "wanna", "be"), result.lines.first().words.map { it.text })
        assertEquals(10_400L, result.lines.first().words[1].startMs)
    }

    @Test
    fun settingsRepository_persistsContinuousCrossfadeFromZeroToTwelveSeconds() = runTest {
        val store = FakeSettingsStore()
        val cacheStore = object : CatalogCacheStore {
            override suspend fun getHomeCache(): CachedHomeData? = null
            override suspend fun saveHomeCache(data: CachedHomeData) {}
            override suspend fun getSearchCache(cacheKey: String): SearchResults? = null
            override suspend fun saveSearchCache(cacheKey: String, results: SearchResults) {}
            override suspend fun clearCatalogAndArtworkCache(): Long = 0L
            override suspend fun getCacheStats(): CacheStats = CacheStats()
        }
        val repo = SettingsRepositoryImpl(store, cacheStore)

        repo.setCrossfadeSeconds(5)
        assertEquals(5, repo.settings.value.crossfadeSeconds)

        repo.setCrossfadeSeconds(12)
        assertEquals(12, repo.settings.value.crossfadeSeconds)

        repo.setCrossfadeSeconds(99)
        assertEquals(12, repo.settings.value.crossfadeSeconds)

        repo.setCrossfadeSeconds(-3)
        assertEquals(0, repo.settings.value.crossfadeSeconds)
    }
}
