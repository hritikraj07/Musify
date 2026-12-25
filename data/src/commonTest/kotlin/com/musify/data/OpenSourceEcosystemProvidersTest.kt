package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.remote.audius.AudiusMusicProvider
import com.musify.data.remote.ccmixter.CcMixterMusicProvider
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.discogs.DiscogsMetadataProvider
import com.musify.data.remote.freetouse.FreeToUseMusicProvider
import com.musify.data.remote.jamendo.JamendoMusicProvider
import com.musify.data.remote.metabrainz.ListenBrainzDiscoveryProvider
import com.musify.data.remote.metabrainz.MusicBrainzMetadataProvider
import com.musify.data.remote.radiobrowser.RadioBrowserProvider
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OpenSourceEcosystemProvidersTest {

    private fun jsonHeaders() = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun freeToUse_parsesNestedArtistsSkipsPremiumAndReturnsFullTrack() = runTest {
        val engine = MockEngine {
            respond(
                content = """
                {
                  "ok": true,
                  "data": [
                    {
                      "id": "ftu-1",
                      "title": "Future Dynamics",
                      "duration": 99.13,
                      "release_date": "2026-12-19T00:00:00.000Z",
                      "plays": 334,
                      "likes": 12,
                      "genre": "Electronic",
                      "is_premium": false,
                      "artists": [[0, {"id": "a1", "name": "Aylex"}]],
                      "categories": [[0, {"id": "c1", "name": "Energetic"}]],
                      "tags": [[1, "piano"], "chill"],
                      "thumbnails": {"sm": "https://eu.data.freetouse.com/sm.webp", "lg": "https://eu.data.freetouse.com/lg.webp"},
                      "files": {"mp3": "https://eu.data.freetouse.com/file.mp3"}
                    },
                    {
                      "id": "ftu-paid",
                      "title": "Premium Only",
                      "duration": 120.0,
                      "is_premium": true,
                      "files": {"mp3": "https://eu.data.freetouse.com/paid.mp3"}
                    }
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val provider = FreeToUseMusicProvider(createMusifyHttpClient(engine))
        val res = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("future"))
        assertEquals(1, res.data.size)
        val t = res.data.first()
        assertEquals(ProviderSource.FREETOUSE, t.provider)
        assertEquals("Aylex", t.artistName)
        assertEquals("Energetic", t.mood)
        assertEquals(99_130L, t.durationMs)
        assertFalse(t.isPreviewOnly)
        assertTrue(t.isDownloadable)
        assertTrue(t.tags.containsAll(listOf("piano", "chill", "Energetic")))
        assertEquals("https://eu.data.freetouse.com/file.mp3", t.streamUrl)
    }

    @Test
    fun ccMixter_parsesCreativeCommonsFullMp3AndSkipsTinySamples() = runTest {
        val engine = MockEngine {
            respond(
                content = """
                [
                  {
                    "upload_id": 71611,
                    "upload_name": "Warm December Breeze",
                    "file_page_url": "https://ccmixter.org/files/speck/71611",
                    "user_name": "speck",
                    "files": [{
                      "file_name": "speck_-_Warm_December_Breeze.mp3",
                      "download_url": "https://ccmixter.org/content/speck/speck_-_Warm_December_Breeze.mp3",
                      "file_format_info": {"default-ext": "mp3", "mime_type": "audio/mpeg", "ps": "3:51"}
                    }]
                  },
                  {
                    "upload_id": 999,
                    "upload_name": "Tiny SFX",
                    "user_name": "sfx",
                    "files": [{
                      "file_name": "tiny.mp3",
                      "download_url": "https://ccmixter.org/content/sfx/tiny.mp3",
                      "file_format_info": {"default-ext": "mp3", "ps": "0:05"}
                    }]
                  }
                ]
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val provider = CcMixterMusicProvider(createMusifyHttpClient(engine))
        val res = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("breeze"))
        assertEquals(1, res.data.size)
        assertEquals(231_000L, res.data.first().durationMs)
        assertTrue(res.data.first().isDownloadable)
        assertFalse(res.data.first().isPreviewOnly)
    }

    @Test
    fun musicBrainzAndCoverArtArchive_extractIsrcArtworkAndRespectRateLimit() = runTest {
        var sawUserAgent = false
        var returnRateLimit = false
        val engine = MockEngine { req ->
            if (req.headers[HttpHeaders.UserAgent]?.contains("MusifyAndroid") == true) {
                sawUserAgent = true
            }
            when {
                returnRateLimit -> respond("Busy", HttpStatusCode.ServiceUnavailable)
                req.url.host.contains("musicbrainz.org") -> respond(
                    content = """
                    {
                      "count": 1,
                      "recordings": [{
                        "id": "0e65238d-5d2f-403a-bf9f-91446363328b",
                        "score": 100,
                        "title": "Soniyo",
                        "length": 328000,
                        "isrcs": ["INS170816456"],
                        "artist-credit": [{"name": "Sonu Nigam", "artist": {"id": "a1", "name": "Sonu Nigam", "aliases": [{"name": "Sonoo Nigam"}]}}],
                        "releases": [{"id": "114c7ffa-2477-4869-8ee7-3831010ba89c", "title": "Raaz 2", "date": "2009"}]
                      }]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders()
                )
                else -> respond(
                    content = """
                    {
                      "images": [{
                        "front": true,
                        "approved": true,
                        "image": "http://coverartarchive.org/release/r1/front.jpg",
                        "thumbnails": {
                          "250": "http://coverartarchive.org/release/r1/250.jpg",
                          "500": "http://coverartarchive.org/release/r1/500.jpg",
                          "1200": "http://coverartarchive.org/release/r1/1200.jpg"
                        }
                      }]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders()
                )
            }
        }
        val mb = MusicBrainzMetadataProvider(createMusifyHttpClient(engine))
        val track = Track(
            id = "itunes:soniyo",
            providerId = "soniyo",
            provider = ProviderSource.ITUNES,
            title = "Soniyo",
            displayTitle = "Soniyo",
            artistId = "s1",
            artistName = "Sonu Nigam",
            durationMs = 30_000L,
            fullDurationMs = 328_000L,
            isPreviewOnly = true
        )
        val enriched = assertIs<AppResult.Success<*>>(mb.enrichTrack(track))
        val meta = mb.enrichTrack(track).getOrNull()!!
        assertTrue(sawUserAgent)
        assertEquals("INS170816456", meta.isrc)
        assertEquals(328_000L, meta.durationMs)
        assertEquals("https://coverartarchive.org/release/r1/1200.jpg", meta.artwork?.large)
        assertEquals(enriched.data, meta) // second call hit cache

        // Rate limit handling on uncached query
        returnRateLimit = true
        val limited = mb.enrichTrack(track.copy(title = "Other Track"))
        assertIs<AppError.RateLimited>((limited as AppResult.Error).error)
    }

    @Test
    fun listenBrainz_parsesFreshReleasesTopRecordingsAndSimilarArtists() = runTest {
        val engine = MockEngine { req ->
            when {
                req.url.encodedPath.contains("fresh-releases") -> respond(
                    content = """
                    {"payload":{"releases":[{
                      "artist_credit_name":"Indie Band",
                      "artist_mbids":["m1"],
                      "caa_release_mbid":"caa-1",
                      "listen_count":42,
                      "release_date":"2026-12-20",
                      "release_mbid":"rel-1",
                      "release_name":"Midnight Echo",
                      "release_tags":["indie"]
                    }]}}
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders()
                )
                req.url.encodedPath.contains("similar-artists") -> respond(
                    content = """[{"artist_mbid":"sim-1","score":95}]""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders()
                )
                else -> respond(
                    content = """[{"recording_mbid":"rec-1","recording_name":"Song A","artist_name":"Indie Band","length":210000,"total_listen_count":500}]""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders()
                )
            }
        }
        val lb = ListenBrainzDiscoveryProvider(createMusifyHttpClient(engine))
        val fresh = lb.fetchFreshReleases().getOrNull().orEmpty()
        assertEquals(1, fresh.size)
        assertEquals("https://coverartarchive.org/release/caa-1/front-500", fresh.first().artwork.medium)
        assertEquals(listOf("sim-1"), lb.fetchSimilarArtistMbids("m1").getOrNull())
        assertEquals("rec-1", lb.fetchTopRecordingsForArtist("m1").getOrNull()?.first()?.providerId)
    }

    @Test
    fun discogs_disablesGracefullyWithoutTokenAndHandlesInvalidToken() = runTest {
        val engine = MockEngine {
            respond("Unauthorized", HttpStatusCode.Unauthorized)
        }
        val unconfigured = DiscogsMetadataProvider(createMusifyHttpClient(engine), tokenProvider = { "" })
        assertFalse(unconfigured.isConfigured())

        val badCreds = DiscogsMetadataProvider(createMusifyHttpClient(engine), tokenProvider = { "bad_tok" })
        assertTrue(badCreds.isConfigured())
        val track = Track("t1", "t1", ProviderSource.AUDIUS, "Song", "Song", null, "a1", "Artist", durationMs = 180_000L)
        val err = assertIs<AppResult.Error>(badCreds.enrichTrack(track))
        assertIs<AppError.Unauthorized>(err.error)
    }

    @Test
    fun radioBrowser_returnsHttpsLiveStreamsAsNonDownloadableAndSkipsHttpOnly() = runTest {
        val engine = MockEngine {
            respond(
                content = """
                [
                  {
                    "stationuuid": "st-1",
                    "name": "Bollywood Classics Radio",
                    "url_resolved": "https://stream.example/bollywood",
                    "favicon": "https://img.example/icon.png",
                    "tags": "hindi,bollywood",
                    "country": "India",
                    "countrycode": "IN",
                    "language": "hindi",
                    "codec": "MP3",
                    "bitrate": 128,
                    "votes": 22
                  },
                  {
                    "stationuuid": "st-http",
                    "name": "Insecure Station",
                    "url_resolved": "http://insecure.example/stream"
                  }
                ]
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val radio = RadioBrowserProvider(createMusifyHttpClient(engine))
        val stations = radio.fetchPopularStations("IN", "hindi").getOrNull().orEmpty()
        assertEquals(1, stations.size)
        val s = stations.first()
        assertEquals(ProviderSource.RADIO_BROWSER, s.provider)
        assertFalse(s.isDownloadable)
        assertEquals(0L, s.durationMs)
        assertEquals("Live radio", s.attributionNote)
    }

    @Test
    fun sourceResolver_usesMetadataEnricherIsrcToUpgradePreview() = runTest {
        val engine = MockEngine {
            respond(
                content = """{"count":1,"recordings":[{"id":"mb1","score":100,"title":"Track X","length":210000,"isrcs":["INZZZ2600001"],"releases":[{"id":"r1","title":"Album X"}]}]}""",
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val enricher = MusicBrainzMetadataProvider(createMusifyHttpClient(engine))
        val preview = Track(
            id = "itunes:x",
            providerId = "x",
            provider = ProviderSource.ITUNES,
            title = "Track X",
            displayTitle = "Track X",
            artistId = "a1",
            artistName = "Artist X",
            durationMs = 30_000L,
            fullDurationMs = 210_000L,
            streamUrl = "https://audio-ssl.itunes.apple.com/AudioPreview/x.m4a",
            isPreviewOnly = true
        )
        val fullWithIsrc = Track(
            id = "ftu:x_full",
            providerId = "x_full",
            provider = ProviderSource.FREETOUSE,
            title = "Track X",
            displayTitle = "Track X",
            artistId = "a1",
            artistName = "Artist X",
            durationMs = 210_000L,
            isrc = "INZZZ2600001",
            streamUrl = "https://eu.data.freetouse.com/x.mp3",
            isDownloadable = true
        )
        val searchProvider = object : SearchProvider {
            override val source = ProviderSource.FREETOUSE
            override fun capabilities() = ProviderCapabilities(
                source = ProviderSource.FREETOUSE, isConfigured = true, supportsTrackSearch = true,
                supportsArtistSearch = false, supportsAlbumSearch = false, supportsPlaylistSearch = false,
                supportsPopularCharts = false, supportsNewReleases = false, supportsRelatedTracks = false,
                supportsFullStreaming = true, notes = ""
            )
            override suspend fun searchTracks(query: String, category: SearchCategory, offset: Int, limit: Int) =
                AppResult.Success(listOf(fullWithIsrc))
            override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<com.musify.domain.model.Artist>())
            override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<com.musify.domain.model.Album>())
            override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<com.musify.domain.model.Playlist>())
            override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
        }
        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = listOf(searchProvider),
            metadataEnrichers = listOf(enricher)
        )
        val resolved = resolver.resolveForPlayback(preview, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, resolved.availability)
        assertEquals("INZZZ2600001", resolved.resolvedTrack.isrc)
        assertEquals("ftu:x_full", resolved.matchedRecordingId)
    }

    @Test
    fun jamendo_respectsAudioDownloadAllowedFlagAndRequestsLicensesInclude() = runTest {
        val engine = MockEngine { req ->
            assertEquals("licenses", req.url.parameters["include"])
            respond(
                content = """
                {
                  "headers": {"status": "success", "code": 0, "error_message": ""},
                  "results": [
                    {
                      "id": "j1",
                      "name": "Download Permitted",
                      "duration": 180,
                      "artist_id": "a1",
                      "artist_name": "Artist A",
                      "audio": "https://cdn.jamendo.example/1.mp3",
                      "audiodownload_allowed": true
                    },
                    {
                      "id": "j2",
                      "name": "Stream Only",
                      "duration": 200,
                      "artist_id": "a2",
                      "artist_name": "Artist B",
                      "audio": "https://cdn.jamendo.example/2.mp3",
                      "audiodownload_allowed": false
                    }
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val provider = JamendoMusicProvider(
            httpClient = createMusifyHttpClient(engine),
            clientIdProvider = { "test-client-id" }
        )
        val tracks = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("lofi")).data
        assertEquals(2, tracks.size)
        assertTrue(tracks[0].isDownloadable)
        assertFalse(tracks[1].isDownloadable)
    }

    @Test
    fun audius_respectsIsDownloadableAndIsDownloadGatedFlags() = runTest {
        val engine = MockEngine {
            respond(
                content = """
                {
                  "data": [
                    {
                      "id": "ok_dl",
                      "title": "Free Download Track",
                      "duration": 150,
                      "is_streamable": true,
                      "is_stream_gated": false,
                      "is_downloadable": true,
                      "is_download_gated": false,
                      "user": {"id": "u1", "name": "Creator One"}
                    },
                    {
                      "id": "no_dl",
                      "title": "Stream Only Track",
                      "duration": 190,
                      "is_streamable": true,
                      "is_stream_gated": false,
                      "is_downloadable": false,
                      "is_download_gated": false,
                      "user": {"id": "u2", "name": "Creator Two"}
                    },
                    {
                      "id": "gated_dl",
                      "title": "Gated Download Track",
                      "duration": 168,
                      "is_streamable": true,
                      "is_stream_gated": false,
                      "is_downloadable": true,
                      "is_download_gated": true,
                      "user": {"id": "u3", "name": "Creator Three"}
                    }
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val provider = AudiusMusicProvider(createMusifyHttpClient(engine))
        val tracks = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("lofi")).data
        assertEquals(3, tracks.size)
        assertTrue(tracks[0].isDownloadable)
        assertFalse(tracks[1].isDownloadable)
        assertFalse(tracks[2].isDownloadable)
    }

    @Test
    fun resolver_preservesIsDownloadableFalseForFullLengthStreamOnlyTrack() = runTest {
        val streamOnly = Track(
            id = "audius:no_dl",
            providerId = "no_dl",
            provider = ProviderSource.AUDIUS,
            title = "Lofi",
            displayTitle = "Lofi",
            artistId = "u2",
            artistName = "Alary creates",
            durationMs = 190_000L,
            fullDurationMs = 190_000L,
            streamUrl = "https://api.audius.co/v1/tracks/no_dl/stream?app_name=MUSIFY",
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = false
        )
        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = emptyList()
        )
        val resolved = resolver.resolveForPlayback(streamOnly, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, resolved.availability)
        assertFalse(resolved.resolvedTrack.isDownloadable)
    }
}
