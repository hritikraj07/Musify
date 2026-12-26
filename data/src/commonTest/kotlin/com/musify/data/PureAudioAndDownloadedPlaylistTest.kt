package com.musify.data

import com.musify.core.result.AppResult
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.custom.AuthorizedCustomCatalogProvider
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.DOWNLOADED_PLAYLIST_DESCRIPTION
import com.musify.domain.model.DOWNLOADED_PLAYLIST_ID
import com.musify.domain.model.DOWNLOADED_PLAYLIST_TITLE
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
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
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PureAudioAndDownloadedPlaylistTest {

    @Test
    fun authorizedCustomCatalog_staysDisabledWhenBlankAndMapsDirectHttpsStreamsWhenConfigured() = runTest {
        val disabled = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(MockEngine { error("Should not hit network") }),
            baseUrlProvider = { "   " }
        )
        assertFalse(disabled.isConfigured())
        assertTrue(assertIs<AppResult.Success<List<Track>>>(disabled.searchTracks("Soniyo")).data.isEmpty())

        val mockEngine = MockEngine { req ->
            assertEquals("/search", req.url.encodedPath)
            assertEquals("Soniyo", req.url.parameters["q"])
            respond(
                content = """
                {
                  "results": [
                    {
                      "id": "track_1",
                      "title": "Soniyo",
                      "artist": "Sonu Nigam",
                      "album": "Raaz",
                      "durationSec": 328,
                      "artworkUrl": "https://cdn.example.com/art/soniyo.jpg",
                      "streamUrl": "https://cdn.example.com/audio/soniyo.m4a",
                      "codec": "AAC",
                      "bitrateKbps": 320,
                      "language": "Hindi"
                    }
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
        val active = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(mockEngine),
            baseUrlProvider = { "https://music.mylicensedbackend.example" }
        )
        assertTrue(active.isConfigured())
        val res = assertIs<AppResult.Success<List<Track>>>(active.searchTracks("Soniyo"))
        val t = res.data.single()
        assertEquals("https://cdn.example.com/audio/soniyo.m4a", t.streamUrl)
        assertEquals(328_000L, t.durationMs)
        // Missing isDownloadable strictly defaults to false until explicitly permitted by backend.
        assertFalse(t.isDownloadable)
        assertFalse(t.isPreviewOnly)
        assertEquals(TrackSourceType.STREAMING, t.sourceType)
    }

    @Test
    fun resolver_upgradesYouTubeEmbedTrackToDirectDownloadableFullTrackAudio() = runTest {
        val fullTrackCandidate = Track(
            id = "audius:999",
            providerId = "999",
            provider = ProviderSource.AUDIUS,
            title = "Midnight Waves",
            displayTitle = "Midnight Waves",
            artistId = "a1",
            artistName = "Arijit Demo",
            durationMs = 210_000L,
            fullDurationMs = 210_000L,
            streamUrl = "https://stream.audius.example/tracks/999.mp3",
            isStreamable = true,
            isDownloadable = true,
            isPreviewOnly = false
        )
        val fakeFullProvider = object : SearchProvider {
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
                notes = "fake test provider"
            )
            override suspend fun searchTracks(query: String, category: SearchCategory, offset: Int, limit: Int) =
                AppResult.Success(listOf(fullTrackCandidate))
            override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<Artist>())
            override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<Album>())
            override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<Playlist>())
            override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
        }

        val ytMetaTrack = Track(
            id = "ytm:abc123",
            providerId = "abc123",
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = "Midnight Waves",
            displayTitle = "Midnight Waves",
            artistId = "yt_a",
            artistName = "Arijit Demo",
            durationMs = 210_000L,
            fullDurationMs = 210_000L,
            streamUrl = null,
            isStreamable = false,
            isDownloadable = false,
            isPreviewOnly = false
        )
        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = listOf(fakeFullProvider)
        )
        val resolved = resolver.resolveForPlayback(ytMetaTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, resolved.availability)
        assertEquals("https://stream.audius.example/tracks/999.mp3", resolved.playbackUrl)
        assertFalse(resolved.playbackUrl.orEmpty().startsWith("yt://embed/"))
        assertTrue(resolved.resolvedTrack.isDownloadable)
    }

    @Test
    fun downloadedPlaylist_prependsNewestWithoutDuplicatesAndRemovesOnDelete() = runTest {
        val repo = InMemoryDownloadedPlaylistLibraryRepo()
        val trackA = Track(
            id = "t1", providerId = "1", provider = ProviderSource.JAMENDO,
            title = "Song A", displayTitle = "Song A", artistId = "a1", artistName = "Artist A",
            durationMs = 180_000L, localFilePath = "/storage/a.mp3", streamUrl = "file:///storage/a.mp3",
            sourceType = TrackSourceType.DOWNLOADED, isDownloadable = true
        )
        val trackB = trackA.copy(
            id = "t2", providerId = "2", title = "Song B", displayTitle = "Song B",
            localFilePath = "/storage/b.mp3", streamUrl = "file:///storage/b.mp3"
        )

        repo.prependTrackToDownloadedPlaylist(trackA)
        repo.prependTrackToDownloadedPlaylist(trackB)
        // Re-downloading Song A moves it back to index 0 without creating a duplicate
        repo.prependTrackToDownloadedPlaylist(trackA)

        val pl = repo.getPlaylistById(DOWNLOADED_PLAYLIST_ID)!!
        assertEquals(DOWNLOADED_PLAYLIST_TITLE, pl.name)
        assertEquals(DOWNLOADED_PLAYLIST_DESCRIPTION, pl.description)
        assertEquals(listOf("t1", "t2"), pl.tracks.map { it.id })
        assertTrue(pl.tracks.all { it.streamUrl?.startsWith("file://") == true })

        repo.removeTrackFromDownloadedPlaylist("t1")
        assertEquals(listOf("t2"), repo.getPlaylistById(DOWNLOADED_PLAYLIST_ID)!!.tracks.map { it.id })
    }

    @Test
    fun resolver_neverEmitsYouTubeEmbedUrlsAndFallsBackToDirectAudioOnly() = runTest {
        val soniyoYtEmbed = Track(
            id = "yt:Xz0fMH6ClKY",
            providerId = "Xz0fMH6ClKY",
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = "Soniyo",
            displayTitle = "Soniyo",
            artistId = "yt_raju",
            artistName = "Raju Singh",
            durationMs = 328_000L,
            fullDurationMs = 328_000L,
            streamUrl = "yt://embed/Xz0fMH6ClKY",
            externalStoreUrl = "https://www.youtube.com/watch?v=Xz0fMH6ClKY",
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = false
        )
        val soniyoYtmMetadataOnly = Track(
            id = "ytm:Ddm7VUgw5Vw",
            providerId = "Ddm7VUgw5Vw",
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = "Soniyo",
            displayTitle = "Soniyo",
            artistId = "ytm_raju",
            artistName = "Raju Singh",
            albumName = "Raaz - The Mystery Continues",
            durationMs = 328_000L,
            fullDurationMs = 328_000L,
            streamUrl = null,
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = false
        )
        val soniyoItunes30s = Track(
            id = "itunes:12345",
            providerId = "12345",
            provider = ProviderSource.ITUNES,
            title = "Soniyo",
            displayTitle = "Soniyo",
            artistId = "it_raju",
            artistName = "Raju Singh",
            albumName = "Raaz - The Mystery Continues",
            durationMs = 30_000L,
            fullDurationMs = 328_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/AudioPreview221/soniyo.m4a",
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = true
        )

        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = emptyList(),
            youtubeEmbedResolver = { _ -> soniyoYtEmbed }
        )

        // yt://embed/ is NEVER returned to ExoPlayer
        val fromEmbed = resolver.resolveForPlayback(soniyoYtEmbed, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertFalse(fromEmbed.playbackUrl.orEmpty().startsWith("yt://embed/"))

        val fromMeta = resolver.resolveForPlayback(soniyoYtmMetadataOnly, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertFalse(fromMeta.playbackUrl.orEmpty().startsWith("yt://embed/"))

        // 30s iTunes preview stays direct https:// audio instead of yt://embed/
        val fromPreview = resolver.resolveForPlayback(soniyoItunes30s, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertFalse(fromPreview.playbackUrl.orEmpty().startsWith("yt://embed/"))
        assertTrue(fromPreview.playbackUrl.orEmpty().startsWith("https://"))
    }

    private class InMemoryDownloadedPlaylistLibraryRepo : LibraryRepository {
        private val items = MutableStateFlow<List<Track>>(emptyList())

        override fun observeLikedTracks(): Flow<List<Track>> = emptyFlow()
        override fun observeLikedTrackIds(): Flow<Set<String>> = emptyFlow()
        override fun observeRecentlyPlayed(): Flow<List<Track>> = emptyFlow()
        override fun observeUserPlaylists(): Flow<List<Playlist>> = emptyFlow()
        override fun observeFollowedArtists(): Flow<List<Artist>> = emptyFlow()
        override fun observeSavedAlbums(): Flow<List<Album>> = emptyFlow()
        override fun observeSearchHistory(): Flow<List<String>> = emptyFlow()
        override suspend fun toggleLike(track: Track): Boolean = false
        override suspend fun recordPlayHistory(track: Track) {}
        override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean) =
            AppResult.Success(Playlist(id = "p", name = name, ownerName = "You"))
        override suspend fun renamePlaylist(playlistId: String, newName: String) = AppResult.Success(Unit)
        override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?) = AppResult.Success(Unit)
        override suspend fun deletePlaylist(playlistId: String) = AppResult.Success(Unit)
        override suspend fun addTrackToPlaylist(playlistId: String, track: Track) = AppResult.Success(Unit)
        override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = AppResult.Success(Unit)
        override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int) = AppResult.Success(Unit)
        override suspend fun prependTrackToDownloadedPlaylist(track: Track) {
            val offlineUri = track.localFilePath?.let { if (it.startsWith("file://")) it else "file://$it" } ?: track.streamUrl
            val offline = track.copy(sourceType = TrackSourceType.DOWNLOADED, streamUrl = offlineUri)
            items.value = listOf(offline) + items.value.filterNot { it.id == track.id }
        }
        override suspend fun removeTrackFromDownloadedPlaylist(trackId: String) {
            items.value = items.value.filterNot { it.id == trackId }
        }
        override suspend fun getPlaylistById(playlistId: String): Playlist? =
            if (playlistId == DOWNLOADED_PLAYLIST_ID) {
                Playlist(
                    id = DOWNLOADED_PLAYLIST_ID,
                    name = DOWNLOADED_PLAYLIST_TITLE,
                    description = DOWNLOADED_PLAYLIST_DESCRIPTION,
                    ownerName = "Offline",
                    tracks = items.value,
                    trackCount = items.value.size
                )
            } else null
        override suspend fun toggleFollowArtist(artist: Artist): Boolean = false
        override suspend fun toggleSaveAlbum(album: Album): Boolean = false
        override suspend fun recordSearchQuery(query: String) {}
        override suspend fun removeSearchQuery(query: String) {}
        override suspend fun clearSearchHistory() {}
    }
}
