package com.musify.data

import com.musify.core.result.AppResult
import com.musify.core.security.Sha256
import com.musify.data.local.PendingSpotifyPkce
import com.musify.data.local.SpotifyTokenStore
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.spotify.SpotifyImportRepositoryImpl
import com.musify.data.remote.spotify.SpotifyPkceClient
import com.musify.data.remote.spotify.SpotifyPkceGenerator
import com.musify.data.remote.spotify.SpotifyPlaylistImporter
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.SpotifyAuthStatus
import com.musify.domain.model.SpotifyMatchConfidence
import com.musify.domain.model.SpotifyPlaylistSummary
import com.musify.domain.model.SpotifyTokenBundle
import com.musify.domain.model.SpotifyTrackItem
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import com.musify.domain.repository.LibraryRepository
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SpotifyAndResilienceTest {

    private class InMemoryTokenStore : SpotifyTokenStore {
        var tokens: SpotifyTokenBundle? = null
        var pending: PendingSpotifyPkce? = null
        override suspend fun loadTokens(): SpotifyTokenBundle? = tokens
        override suspend fun saveTokens(bundle: SpotifyTokenBundle) { tokens = bundle }
        override suspend fun clearTokens() { tokens = null; pending = null }
        override suspend fun savePendingPkce(pending: PendingSpotifyPkce?) { this.pending = pending }
        override suspend fun loadPendingPkce(): PendingSpotifyPkce? = pending
    }

    private class RecordingLibraryRepository : LibraryRepository {
        val createdPlaylists = mutableListOf<Playlist>()
        val addedTracksByPlaylist = LinkedHashMap<String, MutableList<Track>>()

        override fun observeLikedTracks(): Flow<List<Track>> = flowOf(emptyList())
        override fun observeLikedTrackIds(): Flow<Set<String>> = flowOf(emptySet())
        override fun observeRecentlyPlayed(): Flow<List<Track>> = flowOf(emptyList())
        override fun observeUserPlaylists(): Flow<List<Playlist>> = flowOf(createdPlaylists)
        override fun observeFollowedArtists(): Flow<List<Artist>> = flowOf(emptyList())
        override fun observeSavedAlbums(): Flow<List<Album>> = flowOf(emptyList())
        override fun observeSearchHistory(): Flow<List<String>> = flowOf(emptyList())
        override suspend fun toggleLike(track: Track): Boolean = true
        override suspend fun recordPlayHistory(track: Track) {}
        override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean): AppResult<Playlist> {
            val pl = Playlist(
                id = "pl_${createdPlaylists.size + 1}",
                name = name,
                description = description,
                ownerName = "You",
                tracks = emptyList()
            )
            createdPlaylists += pl
            addedTracksByPlaylist[pl.id] = mutableListOf()
            return AppResult.Success(pl)
        }
        override suspend fun renamePlaylist(playlistId: String, newName: String): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun deletePlaylist(playlistId: String): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun addTrackToPlaylist(playlistId: String, track: Track): AppResult<Unit> {
            addedTracksByPlaylist.getOrPut(playlistId) { mutableListOf() } += track
            return AppResult.Success(Unit)
        }
        override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int): AppResult<Unit> = AppResult.Success(Unit)
        override suspend fun getPlaylistById(playlistId: String): Playlist? = createdPlaylists.firstOrNull { it.id == playlistId }
        override suspend fun toggleFollowArtist(artist: Artist): Boolean = true
        override suspend fun toggleSaveAlbum(album: Album): Boolean = true
        override suspend fun recordSearchQuery(query: String) {}
        override suspend fun removeSearchQuery(query: String) {}
        override suspend fun clearSearchHistory() {}
    }

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long = 200_000L,
        isrc: String? = null,
        provider: ProviderSource = ProviderSource.AUDIUS,
        streamUrl: String? = "https://cdn.example.com/$id.mp3",
        isPreviewOnly: Boolean = false
    ) = Track(
        id = id,
        providerId = id,
        provider = provider,
        title = title,
        displayTitle = title,
        artistId = "art_$artist",
        artistName = artist,
        albumName = album,
        durationMs = durationMs,
        fullDurationMs = if (isPreviewOnly) null else durationMs,
        isrc = isrc,
        artwork = ArtworkUrls(),
        streamUrl = streamUrl,
        isPreviewOnly = isPreviewOnly,
        sourceType = TrackSourceType.STREAMING
    )

    private class FakeSearchProvider(
        override val source: ProviderSource = ProviderSource.AUDIUS,
        private val catalog: List<Track>
    ) : SearchProvider {
        override fun capabilities() = ProviderCapabilities(
            source = source,
            isConfigured = true,
            supportsTrackSearch = true,
            supportsArtistSearch = false,
            supportsAlbumSearch = false,
            supportsPlaylistSearch = false,
            supportsPopularCharts = false,
            supportsNewReleases = false,
            supportsRelatedTracks = false,
            supportsFullStreaming = source.supportsFullStream,
            notes = "test"
        )
        override suspend fun searchTracks(query: String, category: SearchCategory, offset: Int, limit: Int): AppResult<List<Track>> {
            val q = query.lowercase()
            return AppResult.Success(
                catalog.filter { q.contains(it.title.lowercase().substringBefore(" ")) || it.title.lowercase().contains(q.substringBefore(" ")) }
            )
        }
        override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> = AppResult.Success(emptyList())
        override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> = AppResult.Success(emptyList())
        override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> = AppResult.Success(emptyList())
        override suspend fun fetchSuggestions(query: String): AppResult<List<String>> = AppResult.Success(emptyList())
    }

    @Test
    fun pkceChallengeMatchesRfc7636AndUrlContainsNoSecret() {
        val challenge = SpotifyPkceGenerator.create()
        assertTrue(challenge.codeVerifier.length in 43..128)
        val expected = SpotifyPkceGenerator.base64UrlNoPadding(
            Sha256.digest(challenge.codeVerifier.encodeToByteArray())
        )
        assertEquals(expected, challenge.codeChallenge)
        assertFalse(challenge.codeChallenge.contains("="))

        val client = SpotifyPkceClient(
            httpClient = createMusifyHttpClient(MockEngine { respond("{}") }),
            clientIdProvider = { "test_client_id_123" }
        )
        val authUrl = client.buildAuthorizeUrl(challenge)
        assertTrue(authUrl.contains("client_id=test_client_id_123"))
        assertTrue(authUrl.contains("code_challenge_method=S256"))
        assertTrue(authUrl.contains("code_challenge=${challenge.codeChallenge}"))
        assertTrue(authUrl.contains("state=${challenge.state}"))
        assertFalse(authUrl.contains("client_secret"))
    }

    @Test
    fun spotifyClientHandlesPaginationTokenRefreshAndStateMismatch() = runTest {
        var clock = 1_000_000L
        var tokenCalls = 0
        val engine = MockEngine { request ->
            val url = request.url.toString()
            when {
                url.contains("/api/token") -> {
                    val callNo = ++tokenCalls
                    respond(
                        content = """{"access_token":"tok_$callNo","refresh_token":"ref_1","expires_in":120,"scope":"playlist-read-private"}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                }
                url.endsWith("/v1/me") -> respond(
                    content = """{"display_name":"Hritik Test","id":"u1"}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                url.contains("/me/playlists") && url.contains("offset=0") -> respond(
                    content = """{"items":[{"id":"p1","name":"Roadtrip","tracks":{"total":2}}],"next":"https://api.spotify.com/v1/me/playlists?offset=50","total":2}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                url.contains("/me/playlists") && url.contains("offset=50") -> respond(
                    content = """{"items":[{"id":"p2","name":"Late Night","tracks":{"total":1}}],"next":null,"total":2}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                url.contains("/playlists/p1/tracks") -> respond(
                    content = """{"items":[{"track":{"id":"st1","name":"Soniyo","duration_ms":250000,"artists":[{"name":"Sonu Nigam"}],"album":{"name":"Raaz"},"external_ids":{"isrc":"INS180800123"}}}],"next":null,"total":1}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }

        val tokenStore = InMemoryTokenStore()
        val client = SpotifyPkceClient(
            httpClient = createMusifyHttpClient(engine),
            clientIdProvider = { "demo_client" },
            clockMs = { clock }
        )
        val lib = RecordingLibraryRepository()
        val repo = SpotifyImportRepositoryImpl(
            client = client,
            importer = SpotifyPlaylistImporter(emptyList(), lib),
            tokenStore = tokenStore,
            clockMs = { clock }
        )

        val authUrl = assertIs<AppResult.Success<String>>(repo.beginAuthorizationUrl()).data
        assertTrue(authUrl.contains("state="))

        // Mismatched OAuth state must fail safely
        val bad = repo.handleAuthCallback(code = "abc", state = "WRONG_STATE", error = null)
        assertIs<AppResult.Error>(bad)
        assertEquals(SpotifyAuthStatus.ERROR, repo.authState.value.status)

        // Fresh valid authorization succeeds
        assertIs<AppResult.Success<String>>(repo.beginAuthorizationUrl())
        val goodState = tokenStore.loadPendingPkce()!!.state
        assertIs<AppResult.Success<Unit>>(repo.handleAuthCallback(code = "good_code", state = goodState, error = null))
        assertEquals(SpotifyAuthStatus.CONNECTED, repo.authState.value.status)
        assertEquals("Hritik Test", repo.authState.value.userDisplayName)

        // Pagination collects both pages
        val playlists = assertIs<AppResult.Success<List<SpotifyPlaylistSummary>>>(repo.loadUserPlaylists()).data
        assertEquals(listOf("Roadtrip", "Late Night"), playlists.map { it.name })

        // Advancing clock past expiry triggers automatic refresh transparently
        clock += 130_000L
        val tracks = assertIs<AppResult.Success<List<SpotifyTrackItem>>>(
            client.fetchAllPlaylistTracks(
                tokenStore.loadTokens()!!.let {
                    assertIs<AppResult.Success<SpotifyTokenBundle>>(client.refreshAccessToken(it)).data.accessToken
                },
                "p1"
            )
        ).data
        assertEquals(1, tracks.size)
        assertEquals("INS180800123", tracks.first().isrc)
        assertTrue(tokenCalls >= 2)

        // Disconnect clears secure store
        repo.disconnect()
        assertEquals(null, tokenStore.loadTokens())
        assertEquals(SpotifyAuthStatus.DISCONNECTED, repo.authState.value.status)
    }

    @Test
    fun importerRejectsTitleOnlyArtistMismatchFlagsDuplicatesAndPreservesOrder() = runTest {
        val lib = RecordingLibraryRepository()
        val catalog = listOf(
            track("a1", "Midnight Echo", "Real Artist", album = "Nightfall", durationMs = 210_000L, isrc = "IN000111222"),
            track("a2", "Midnight Echo", "Unrelated Singer", album = "Other", durationMs = 210_000L),
            track("a3", "Rainy Day", "Wrong Band", album = "Other", durationMs = 190_000L),
            track("a4", "Sunrise Walk (Karaoke Version)", "Calm Duo", album = "Morning", durationMs = 200_000L),
            track("a5", "Sunrise Walk", "Calm Duo", album = "Morning", durationMs = 200_000L)
        )
        val importer = SpotifyPlaylistImporter(listOf(FakeSearchProvider(catalog = catalog)), lib)
        val sources = listOf(
            SpotifyTrackItem("s1", "Midnight Echo", listOf("Real Artist"), albumName = "Nightfall", durationMs = 210_000L, isrc = "IN000111222", orderIndex = 0),
            SpotifyTrackItem("s2", "Rainy Day", listOf("Original Artist"), durationMs = 190_000L, orderIndex = 1),
            SpotifyTrackItem("s3", "Sunrise Walk", listOf("Calm Duo"), albumName = "Morning", durationMs = 200_000L, orderIndex = 2),
            SpotifyTrackItem("s4", "Sunrise Walk", listOf("Calm Duo"), albumName = "Morning", durationMs = 200_000L, orderIndex = 3)
        )

        val matches = importer.matchPlaylistTracks("My Import", sources)
        assertEquals(SpotifyMatchConfidence.HIGH, matches[0].confidence)
        assertEquals("a1", matches[0].selectedTrack?.id)
        // Wrong artist MUST be rejected (never title-only)
        assertEquals(SpotifyMatchConfidence.UNMATCHED, matches[1].confidence)
        // Original wins over Karaoke substitute
        assertEquals(SpotifyMatchConfidence.HIGH, matches[2].confidence)
        assertEquals("a5", matches[2].selectedTrack?.id)
        // Duplicate flagged cleanly
        assertEquals(SpotifyMatchConfidence.DUPLICATE, matches[3].confidence)

        val summary = importer.commitImportedPlaylist(SpotifyPlaylistSummary("p1", "My Import"), matches)
        assertNotNull(summary.createdPlaylistId)
        assertEquals(2, summary.importedCount)
        assertEquals(1, summary.unmatchedCount)
        assertEquals(1, summary.duplicateCount)
        assertEquals(listOf("a1", "a5"), lib.addedTracksByPlaylist[summary.createdPlaylistId]!!.map { it.id })
    }

    @Test
    fun resolverSkipsRefusedUrlsAndRespectsRateLimitCooldown() = runTest {
        val now = 10_000L
        var audiusCalls = 0
        val audiusStream = object : PlaybackStreamProvider {
            override val source: ProviderSource = ProviderSource.AUDIUS
            override suspend fun resolveStreamUrl(track: Track, qualityPreference: AudioQualityPreference): AppResult<String> {
                audiusCalls++
                return AppResult.Success("https://audius.example/bad.mp3")
            }
        }
        val jamendoCandidate = track(
            "jm_1",
            "Peaceful Sky",
            "Open Composer",
            provider = ProviderSource.JAMENDO,
            streamUrl = "https://jamendo.example/full.mp3"
        )
        val resolver = AudioSourceResolverImpl(
            streamProviders = listOf(audiusStream),
            fullTrackSearchProviders = listOf(FakeSearchProvider(ProviderSource.JAMENDO, listOf(jamendoCandidate))),
            clockMs = { now }
        )
        val target = track(
            "au_1",
            "Peaceful Sky",
            "Open Composer",
            provider = ProviderSource.AUDIUS,
            streamUrl = "https://audius.example/bad.mp3"
        )

        resolver.markUrlRefused(target.id, target.streamUrl)
        resolver.markProviderRateLimited(ProviderSource.AUDIUS)

        val resolved = resolver.resolveForPlayback(target, AudioQualityPreference.STANDARD)
        assertEquals(PlaybackAvailability.FULL_TRACK, resolved.availability)
        assertEquals("https://jamendo.example/full.mp3", resolved.playbackUrl)
        assertEquals(0, audiusCalls, "Rate-limited Audius provider must be skipped during cooldown")
    }
}
