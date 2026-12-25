package com.musify.data

import com.musify.core.result.AppResult
import com.musify.core.text.TrackVersionTag
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.lyrics.MusixmatchProvider
import com.musify.data.remote.lyrics.YouLyPlusProvider
import com.musify.data.repository.LyricsRepositoryImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.data.local.CachedLyricsRecord
import com.musify.data.local.LyricsCacheStore
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.LyricWordTiming
import com.musify.domain.model.LyricsState
import com.musify.domain.model.LyricsSyncType
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.PlaybackState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.QueueItem
import com.musify.domain.model.RepeatMode
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.SyncedLyricLine
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LocalMusicProvider
import com.musify.domain.provider.LyricsProvider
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SourceResolverAndLyricsProvidersTest {

    private val fullCaps = ProviderCapabilities(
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

    @Test
    fun sourceResolver_rejectsRemixSubstitutesAndUpgradesPreviewToStudioOriginal() = runTest {
        val itunesPreview = Track(
            id = "itunes:101",
            providerId = "101",
            provider = ProviderSource.ITUNES,
            title = "Tum Hi Ho",
            displayTitle = "Tum Hi Ho",
            artistId = "a1",
            artistName = "Arijit Singh",
            albumName = "Aashiqui 2",
            durationMs = 30_000L,
            fullDurationMs = 262_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/itunes-assets/AudioPreview/sample.m4a",
            isPreviewOnly = true
        )
        val wrongRemix = Track(
            id = "audius:rmx",
            providerId = "rmx",
            provider = ProviderSource.AUDIUS,
            title = "Tum Hi Ho (Club Remix)",
            displayTitle = "Tum Hi Ho (Club Remix)",
            versionTag = TrackVersionTag.REMIX,
            artistId = "dj",
            artistName = "Arijit Singh",
            durationMs = 260_000L,
            streamUrl = "https://cdn.example/remix.mp3"
        )
        val exactOriginal = Track(
            id = "audius:orig",
            providerId = "orig",
            provider = ProviderSource.AUDIUS,
            title = "Tum Hi Ho",
            displayTitle = "Tum Hi Ho",
            artistId = "ar_1",
            artistName = "Arijit Singh",
            durationMs = 261_000L,
            streamUrl = "https://api.audius.co/v1/tracks/orig/stream?app_name=MUSIFY"
        )

        val searchProvider = object : SearchProvider {
            override val source = ProviderSource.AUDIUS
            override fun capabilities() = fullCaps
            override suspend fun searchTracks(query: String, category: SearchCategory, offset: Int, limit: Int) =
                AppResult.Success(listOf(wrongRemix, exactOriginal))
            override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<Artist>())
            override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<Album>())
            override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<Playlist>())
            override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
        }
        val streamProvider = object : PlaybackStreamProvider {
            override val source = ProviderSource.AUDIUS
            override suspend fun resolveStreamUrl(track: Track, qualityPreference: AudioQualityPreference) =
                AppResult.Success("https://api.audius.co/v1/tracks/${track.providerId}/stream?app_name=MUSIFY")
        }

        val resolver = AudioSourceResolverImpl(
            streamProviders = listOf(streamProvider),
            fullTrackSearchProviders = listOf(searchProvider)
        )

        assertTrue(resolver.detectPreviewMismatch(itunesPreview.copy(isPreviewOnly = false), itunesPreview.streamUrl, 30_000L))
        val resolved = resolver.resolveForPlayback(itunesPreview, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, resolved.availability)
        assertFalse(resolved.isPreview)
        assertEquals("audius:orig", resolved.matchedRecordingId)
        assertEquals(261_000L, resolved.actualPlayableDurationMs)
    }

    @Test
    fun sourceResolver_usesLocalFileUpgradeAndDoesNotFakeFullWhenUnavailable() = runTest {
        val localTrack = Track(
            id = "local:7",
            providerId = "7",
            provider = ProviderSource.LOCAL,
            title = "Kesariya",
            displayTitle = "Kesariya",
            artistId = "ar_k",
            artistName = "Arijit Singh",
            durationMs = 268_000L,
            localFilePath = "/storage/emulated/0/Music/Kesariya.mp3",
            streamUrl = "/storage/emulated/0/Music/Kesariya.mp3",
            sourceType = TrackSourceType.LOCAL
        )
        val localProvider = object : LocalMusicProvider {
            override suspend fun hasPermission() = true
            override suspend fun scanLocalTracks() = AppResult.Success(listOf(localTrack))
        }
        val resolverWithLocal = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = emptyList(),
            localMusicProvider = localProvider
        )
        val previewKesariya = Track(
            id = "itunes:k1",
            providerId = "k1",
            provider = ProviderSource.ITUNES,
            title = "Kesariya",
            displayTitle = "Kesariya",
            artistId = "ar_k",
            artistName = "Arijit Singh",
            durationMs = 30_000L,
            fullDurationMs = 268_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/preview/kesariya.m4a",
            isPreviewOnly = true
        )
        val localUpgraded = resolverWithLocal.resolveForPlayback(previewKesariya, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, localUpgraded.availability)
        assertEquals(TrackSourceType.LOCAL, localUpgraded.sourceType)
        assertEquals("/storage/emulated/0/Music/Kesariya.mp3", localUpgraded.playbackUrl)

        val resolverWithoutLocal = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = emptyList(),
            localMusicProvider = null
        )
        val honestPreview = resolverWithoutLocal.resolveForPlayback(previewKesariya, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.PREVIEW_ONLY, honestPreview.availability)
        assertTrue(honestPreview.isPreview)
        assertEquals(30_000L, honestPreview.actualPlayableDurationMs)
    }

    @Test
    fun youLyPlusAndMusixmatchProviders_parseWordLevelRichSyncAndValidateMatches() = runTest {
        val mockEngine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.contains("/v2/lyrics/get") -> {
                    val requestedArtist = request.url.parameters["artist"].orEmpty()
                    if (requestedArtist.contains("Wrong")) {
                        respond(
                            content = """{"type":"Word","metadata":{"title":"Wrong Song","artist":"Someone Else"},"lyrics":[{"time":1000,"duration":2000,"text":"Wrong","syllabus":[{"time":1000,"duration":1000,"text":"Wrong"}]}]}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    } else {
                        respond(
                            content = """
                                {
                                  "type": "Word",
                                  "metadata": {
                                    "source": "Apple",
                                    "title": "I Wanna Be Yours",
                                    "artist": "Arctic Monkeys",
                                    "album": "AM",
                                    "language": "en-GB",
                                    "totalDuration": "3:04.019"
                                  },
                                  "lyrics": [
                                    {
                                      "time": 18125,
                                      "duration": 2584,
                                      "text": "I wanna be beautiful",
                                      "syllabus": [
                                        {"time": 18125, "duration": 155, "text": "I "},
                                        {"time": 18280, "duration": 390, "text": "wanna "},
                                        {"time": 18670, "duration": 276, "text": "be "},
                                        {"time": 18946, "duration": 300, "text": "beau"},
                                        {"time": 19246, "duration": 200, "text": "ti"},
                                        {"time": 19446, "duration": 400, "text": "ful"}
                                      ]
                                    }
                                  ]
                                }
                            """.trimIndent(),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    }
                }
                url.contains("/track.search") -> respond(
                    content = """
                        {"message":{"header":{"status_code":200},"body":{"track_list":[{"track":{"track_id":999,"track_name":"Tum Hi Ho","artist_name":"Arijit Singh","album_name":"Aashiqui 2","track_length":262,"instrumental":0,"has_richsync":1,"has_subtitles":1,"has_lyrics":1}}]}}}
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                url.contains("/track.richsync.get") -> respond(
                    content = """
                        {"message":{"header":{"status_code":200},"body":{"richsync":{"richsync_language":"hi","lyrics_copyright":"Lyrics powered by Musixmatch","richsync_body":"[{\"ts\":10.0,\"te\":13.5,\"l\":\"Hum tere bin\",\"c\":[{\"c\":\"Hum \",\"o\":0.0},{\"c\":\"tere \",\"o\":1.1},{\"c\":\"bin\",\"o\":2.3}]}]"}}}}
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        val http = createMusifyHttpClient(mockEngine)

        val youLy = YouLyPlusProvider(http, baseUrlProvider = { "https://youly.example" }, fallbackMirrors = emptyList())
        val arcticTrack = Track("1", "1", ProviderSource.AUDIUS, "I Wanna Be Yours", "I Wanna Be Yours", null, "am", "Arctic Monkeys", "AM", durationMs = 184_000L)
        val wordResult = assertIs<LyricsState.Synced>(youLy.fetchLyrics(arcticTrack))
        assertEquals(LyricsSyncType.WORD_SYNC, wordResult.syncType)
        assertTrue(wordResult.hasWordTimings)
        assertEquals(6, wordResult.lines[0].words.size)
        // Intra-word syllables ("beau" + "ti" + "ful") preserve appendSpaceAfter=false
        assertTrue(wordResult.lines[0].words[0].appendSpaceAfter)
        assertFalse(wordResult.lines[0].words[3].appendSpaceAfter)
        assertFalse(wordResult.lines[0].words[4].appendSpaceAfter)

        // Mismatched artist/title from mirror must be rejected cleanly
        val wrongTrack = Track("2", "2", ProviderSource.AUDIUS, "My Track", "My Track", null, "x", "Wrong Artist", durationMs = 200_000L)
        assertIs<LyricsState.Unavailable>(youLy.fetchLyrics(wrongTrack))

        // Musixmatch RichSync parses seconds offsets `ts + o` + preserves copyright attribution
        val mxm = MusixmatchProvider(http, apiKeyProvider = { "test_mxm_key" }, baseUrl = "https://mxm.example/ws/1.1")
        val hindiTrack = Track("3", "3", ProviderSource.ITUNES, "Tum Hi Ho", "Tum Hi Ho", null, "a1", "Arijit Singh", durationMs = 30_000L, fullDurationMs = 262_000L, isPreviewOnly = true)
        val mxmResult = assertIs<LyricsState.Synced>(mxm.fetchLyrics(hindiTrack))
        assertEquals(LyricsSyncType.WORD_SYNC, mxmResult.syncType)
        assertEquals("Hum", mxmResult.lines[0].words[0].text)
        assertEquals(11_100L, mxmResult.lines[0].words[1].startMs)
        assertEquals("Lyrics powered by Musixmatch", mxmResult.copyrightAttribution)
    }

    @Test
    fun lyricsRepository_orchestratesYouLyPlusMusixmatchAndHindiScriptPreference() = runTest {
        val online = MutableStateFlow(true)
        val conn = object : ConnectivityStatusProvider { override val isOnline = online.asStateFlow() }

        val youLyRomanizedLineOnly = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track) = LyricsState.Synced(
                lines = listOf(SyncedLyricLine(5_000L, "Tumhe dekhta hoon")),
                source = "Synced lyrics",
                trackName = track.displayTitle,
                artistName = track.artistName,
                internalProvider = "youlyplus"
            )
        }
        val mxmNativeHindiLine = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track) = LyricsState.Synced(
                lines = listOf(SyncedLyricLine(5_000L, "तुम्हें देखता हूँ")),
                source = "Synced lyrics",
                trackName = track.displayTitle,
                artistName = track.artistName,
                internalProvider = "musixmatch"
            )
        }
        val repo = LyricsRepositoryImpl(
            lyricsProvider = youLyRomanizedLineOnly,
            connectivityStatusProvider = conn,
            secondaryProviders = listOf(mxmNativeHindiLine)
        )

        val nativeTrack = Track("h1", "h1", ProviderSource.AUDIUS, "सोनीयो", "सोनीयो", null, "s1", "सोनू निगम", durationMs = 250_000L)
        val res = assertIs<LyricsState.Synced>(repo.getLyricsForTrack(nativeTrack))
        // Native Devanagari script beats romanized line when sync granularity ties
        assertEquals("तुम्हें देखता हूँ", res.lines.first().text)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun playbackController_upgradesUpcomingQueuedPreviewTracksForSeamlessNext() = runTest {
        val queueState = MutableStateFlow(PlaybackState())
        var replacedIdx = -1
        var replacedTrack: Track? = null
        val engine = object : PlaybackEngine {
            override val state: StateFlow<PlaybackState> = queueState.asStateFlow()
            override suspend fun setQueueAndPlay(tracks: List<Track>, startIndex: Int, startPositionMs: Long, autoPlay: Boolean) {
                queueState.value = PlaybackState(
                    currentTrack = tracks[startIndex],
                    queue = tracks.mapIndexed { i, t -> QueueItem("q_$i", t) },
                    currentIndex = startIndex,
                    status = PlaybackStatus.PLAYING,
                    activeSessionTrackId = tracks[startIndex].id
                )
            }
            override suspend fun replaceQueueItem(index: Int, updatedTrack: Track) {
                replacedIdx = index
                replacedTrack = updatedTrack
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
            override suspend fun restoreSession(tracks: List<Track>, currentIndex: Int, positionMs: Long, shuffleEnabled: Boolean, repeatMode: RepeatMode) {}
        }

        val currentFull = Track("audius:first", "first", ProviderSource.AUDIUS, "First Song", "First Song", null, "a1", "Artist One", durationMs = 200_000L, streamUrl = "https://cdn/1.mp3")
        val nextPreview = Track("itunes:next", "next", ProviderSource.ITUNES, "Apna Bana Le", "Apna Bana Le", null, "ar", "Arijit Singh", durationMs = 30_000L, fullDurationMs = 240_000L, streamUrl = "https://audio-ssl.itunes.apple.com/preview/apna.m4a", isPreviewOnly = true)
        val nextFull = Track("audius:apna", "apna", ProviderSource.AUDIUS, "Apna Bana Le", "Apna Bana Le", null, "ar", "Arijit Singh", durationMs = 240_000L, streamUrl = "https://cdn/apna.mp3", isPreviewOnly = false)

        val searchProvider = object : SearchProvider {
            override val source = ProviderSource.AUDIUS
            override fun capabilities() = fullCaps
            override suspend fun searchTracks(query: String, category: SearchCategory, offset: Int, limit: Int) =
                AppResult.Success(listOf(nextFull))
            override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<Artist>())
            override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<Album>())
            override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<Playlist>())
            override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
        }

        val settingsStore = object : SettingsStore {
            override val settings = MutableStateFlow(AppSettings())
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {}
        }
        val sessionStore = object : PlaybackSessionStore {
            override suspend fun loadSession(): SavedPlaybackSession? = null
            override suspend fun saveSession(session: SavedPlaybackSession) {}
            override suspend fun clearSession() {}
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
            override suspend fun getPlaylistById(playlistId: String): Playlist? = null
            override suspend fun toggleFollowArtist(artist: Artist) = true
            override suspend fun toggleSaveAlbum(album: Album) = true
            override suspend fun recordSearchQuery(query: String) {}
            override suspend fun removeSearchQuery(query: String) {}
            override suspend fun clearSearchHistory() {}
        }

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)
        val controller = PlaybackControllerImpl(
            engine = engine,
            streamProviders = emptyList(),
            libraryRepository = libraryRepo,
            sessionStore = sessionStore,
            settingsStore = settingsStore,
            fullTrackSearchProviders = listOf(searchProvider),
            backgroundDispatcher = testDispatcher
        )
        controller.playTrack(currentFull, listOf(currentFull, nextPreview))
        advanceUntilIdle()
        assertEquals(1, replacedIdx)
        assertEquals("audius:apna", replacedTrack?.id)
        assertFalse(replacedTrack?.isPreviewOnly ?: true)
    }

    @Test
    fun lyricsRepository_restoresWordSyncTypeFromPersistentCache() = runTest {
        val online = MutableStateFlow(false)
        val conn = object : ConnectivityStatusProvider { override val isOnline = online.asStateFlow() }
        val store = object : LyricsCacheStore {
            override suspend fun getLyrics(cacheKey: String) = CachedLyricsRecord(
                cacheKey = cacheKey,
                trackName = "Soniyo",
                artistName = "Raju Singh",
                source = "Word-synced lyrics",
                syncedLines = listOf(
                    SyncedLyricLine(
                        timestampMs = 1000L,
                        text = "Soniyo",
                        words = listOf(LyricWordTiming(1000L, 1800L, "Soniyo")),
                        endTimestampMs = 1800L
                    )
                ),
                internalProvider = "youlyplus",
                cachedAtMs = 100L
            )
            override suspend fun saveLyrics(record: CachedLyricsRecord) {}
            override suspend fun clearLyricsCache() {}
        }
        val unusedProvider = object : LyricsProvider {
            override suspend fun fetchLyrics(track: Track): LyricsState =
                error("Should not hit network when persistent cache matches")
        }
        val repo = LyricsRepositoryImpl(
            lyricsProvider = unusedProvider,
            connectivityStatusProvider = conn,
            lyricsCacheStore = store
        )
        val track = Track("s1", "s1", ProviderSource.ITUNES, "Soniyo", "Soniyo", null, "r1", "Raju Singh", durationMs = 30_000L)
        val cached = assertIs<LyricsState.Synced>(repo.getLyricsForTrack(track))
        assertTrue(cached.isFromCache)
        assertTrue(cached.hasWordTimings)
        assertEquals(LyricsSyncType.WORD_SYNC, cached.syncType)
    }
}
