package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.TrackVersionTag
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.custom.AuthorizedCustomCatalogProvider
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.DownloadEligibility
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.PlaybackDurationPolicy
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthorizedCustomCatalogAndMatchingTest {

    private fun jsonHeaders() = headersOf(HttpHeaders.ContentType, "application/json")

    private class FakeSearchProvider(
        override val source: ProviderSource,
        private val results: List<Track>,
        private val supportsFull: Boolean = true,
        var callCount: Int = 0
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
            supportsFullStreaming = supportsFull,
            notes = "test fake"
        )

        override suspend fun searchTracks(
            query: String,
            category: SearchCategory,
            offset: Int,
            limit: Int
        ): AppResult<List<Track>> {
            callCount++
            return AppResult.Success(results)
        }

        override suspend fun searchArtists(query: String, limit: Int) = AppResult.Success(emptyList<com.musify.domain.model.Artist>())
        override suspend fun searchAlbums(query: String, limit: Int) = AppResult.Success(emptyList<com.musify.domain.model.Album>())
        override suspend fun searchPlaylists(query: String, limit: Int) = AppResult.Success(emptyList<com.musify.domain.model.Playlist>())
        override suspend fun fetchSuggestions(query: String) = AppResult.Success(emptyList<String>())
    }

    private fun makePreviewTrack(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        fullDurationMs: Long = 240_000L,
        isrc: String? = null,
        language: String? = "Hindi",
        versionTag: TrackVersionTag? = null
    ) = Track(
        id = id,
        providerId = id.substringAfter(":"),
        provider = ProviderSource.ITUNES,
        title = title,
        displayTitle = title,
        versionTag = versionTag,
        artistId = "itunes_artist:1",
        artistName = artist,
        albumName = album,
        durationMs = 30_000L,
        fullDurationMs = fullDurationMs,
        artwork = ArtworkUrls(large = "https://art.example/cover-original.jpg"),
        streamUrl = "https://audio-ssl.itunes.apple.com/itunes-assets/AudioPreview123/v4/sample.m4a",
        isStreamable = true,
        isDownloadable = false,
        isPreviewOnly = true,
        language = language,
        isrc = isrc
    )

    @Test
    fun customProvider_unconfiguredReturnsEmptyGracefully() = runTest {
        var requests = 0
        val engine = MockEngine {
            requests++
            respond("{}", HttpStatusCode.OK, jsonHeaders())
        }
        val provider = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(engine),
            baseUrlProvider = { "   " }
        )
        assertFalse(provider.isConfigured())
        assertFalse(provider.capabilities().isConfigured)
        val res = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("Soniyo"))
        assertTrue(res.data.isEmpty())
        assertEquals(0, requests)
    }

    @Test
    fun customProvider_sendsBearerAuthOnlyWhenConfiguredAndDefaultsDownloadableFalse() = runTest {
        val seenAuthHeaders = mutableListOf<String?>()
        val engine = MockEngine { request ->
            seenAuthHeaders.add(request.headers[HttpHeaders.Authorization])
            respond(
                content = """
                {
                  "total": 4,
                  "hasMore": false,
                  "results": [
                    {
                      "id": "trk-omitted",
                      "title": "Soniyo",
                      "artist": "Sonu Nigam",
                      "durationMs": 333187,
                      "streamUrl": "https://cdn.example/soniyo.m4a",
                      "codec": "AAC",
                      "bitrateKbps": 256,
                      "language": "Hindi",
                      "expiresAtMs": 2000000
                    },
                    {
                      "id": "trk-dl-true",
                      "title": "Owned Demo",
                      "artist": "Studio Artist",
                      "durationSec": 210,
                      "streamUrl": "https://cdn.example/owned.mp3",
                      "isDownloadable": true,
                      "isrc": "INABC2600001"
                    },
                    {
                      "id": "trk-dl-false",
                      "title": "Stream Only",
                      "artist": "Label Artist",
                      "durationSec": 200,
                      "streamUrl": "https://cdn.example/stream-only.mp3",
                      "isDownloadable": false
                    },
                    {
                      "id": "trk-preview-spoof",
                      "title": "Fake Full",
                      "artist": "Someone",
                      "durationMs": 200000,
                      "streamUrl": "https://audio-ssl.itunes.apple.com/AudioPreview/clip.m4a",
                      "isDownloadable": true,
                      "isPreviewOnly": false
                    },
                    {
                      "id": "trk-bad-scheme",
                      "title": "Bad Scheme",
                      "artist": "Someone",
                      "streamUrl": "yt://embed/abc123"
                    }
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }

        val withKey = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(engine),
            baseUrlProvider = { "https://audio.example.com/" },
            apiKeyProvider = { "test-bearer-token" },
            clockMs = { 1_000_000L }
        )
        val res = assertIs<AppResult.Success<List<Track>>>(withKey.searchTracks("Soniyo"))
        assertEquals(1, seenAuthHeaders.size)
        assertEquals("Bearer test-bearer-token", seenAuthHeaders.first())
        assertEquals(4, res.data.size)

        val omitted = res.data[0]
        assertFalse(omitted.isDownloadable, "Missing isDownloadable MUST default to false")
        assertFalse(omitted.isPreviewOnly)
        assertEquals(2_000_000L, omitted.streamExpiresAtMs)
        assertEquals("Hindi", omitted.language)
        assertEquals("Full Track · AAC 256kbps", omitted.quality?.label)

        val dlTrue = res.data[1]
        assertTrue(dlTrue.isDownloadable)
        assertEquals(210_000L, dlTrue.durationMs)
        assertEquals("INABC2600001", dlTrue.isrc)

        val dlFalse = res.data[2]
        assertFalse(dlFalse.isDownloadable)

        val previewSpoof = res.data[3]
        assertTrue(previewSpoof.isPreviewOnly, "Known preview host MUST be forced to preview-only")
        assertFalse(previewSpoof.isDownloadable, "Preview track MUST never be downloadable")
        assertNull(previewSpoof.fullDurationMs)

        val withoutKey = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(engine),
            baseUrlProvider = { "https://audio.example.com" },
            apiKeyProvider = { "  " }
        )
        withoutKey.searchTracks("Soniyo")
        assertNull(seenAuthHeaders.last())
    }

    @Test
    fun customProvider_handlesEmptyMalformedAndHttpErrorStatuses() = runTest {
        var mode = "empty"
        val engine = MockEngine {
            when (mode) {
                "empty" -> respond("""{"results":[]}""", HttpStatusCode.OK, jsonHeaders())
                "malformed" -> respond("""{not valid json""", HttpStatusCode.OK, jsonHeaders())
                "401" -> respond("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized, jsonHeaders())
                "403" -> respond("""{"error":"forbidden"}""", HttpStatusCode.Forbidden, jsonHeaders())
                "404" -> respond("""{"error":"not found"}""", HttpStatusCode.NotFound, jsonHeaders())
                "429" -> respond(
                    """{"error":"rate limited"}""",
                    HttpStatusCode.TooManyRequests,
                    headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf("12"))
                )
                else -> respond("""{"error":"server"}""", HttpStatusCode.InternalServerError, jsonHeaders())
            }
        }
        val provider = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(engine),
            baseUrlProvider = { "https://audio.example.com" }
        )

        assertTrue(assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("x")).data.isEmpty())

        mode = "malformed"
        assertIs<AppError.ProviderUnavailable>(assertIs<AppResult.Error>(provider.searchTracks("x")).error)

        mode = "401"
        assertIs<AppError.Unauthorized>(assertIs<AppResult.Error>(provider.searchTracks("x")).error)

        mode = "403"
        assertIs<AppError.Unauthorized>(assertIs<AppResult.Error>(provider.searchTracks("x")).error)

        mode = "404"
        assertIs<AppError.NotFound>(assertIs<AppResult.Error>(provider.searchTracks("x")).error)

        mode = "429"
        val rl = assertIs<AppError.RateLimited>(assertIs<AppResult.Error>(provider.searchTracks("x")).error)
        assertEquals(12, rl.retryAfterSeconds)

        mode = "500"
        assertIs<AppError.ProviderUnavailable>(assertIs<AppResult.Error>(provider.searchTracks("x")).error)
    }

    @Test
    fun customProvider_resolveRefreshesExpiredUrlsAndEnforcesCooldownOnInvalidPayloads() = runTest {
        var nowMs = 1_000_000L
        var resolveCalls = 0
        var lastPath = ""
        var responseMode = "ok"

        val engine = MockEngine { req ->
            lastPath = req.url.encodedPath + "?" + req.url.encodedQuery
            resolveCalls++
            when (responseMode) {
                "ok" -> respond(
                    """{"id":"trk-1","streamUrl":"https://cdn.example/fresh.m4a","expiresAtMs":${nowMs + 300_000L},"isDownloadable":false}""",
                    HttpStatusCode.OK,
                    jsonHeaders()
                )
                "mismatch" -> respond(
                    """{"id":"trk-OTHER","streamUrl":"https://cdn.example/wrong.m4a"}""",
                    HttpStatusCode.OK,
                    jsonHeaders()
                )
                "bad-url" -> respond(
                    """{"id":"trk-bad","streamUrl":"javascript:alert(1)"}""",
                    HttpStatusCode.OK,
                    jsonHeaders()
                )
                else -> respond(
                    """{"id":"trk-exp","streamUrl":"https://cdn.example/old.m4a","expiresAtMs":${nowMs - 5_000L}}""",
                    HttpStatusCode.OK,
                    jsonHeaders()
                )
            }
        }
        val provider = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(engine),
            baseUrlProvider = { "https://audio.example.com" },
            apiKeyProvider = { "tok" },
            clockMs = { nowMs }
        )

        val expiredTrack = Track(
            id = "custom:trk-1",
            providerId = "trk-1",
            provider = ProviderSource.CUSTOM_CATALOG,
            title = "Test Song",
            displayTitle = "Test Song",
            artistId = "a1",
            artistName = "Artist",
            durationMs = 200_000L,
            streamUrl = "https://cdn.example/stale.m4a",
            streamExpiresAtMs = nowMs + 5_000L
        )
        val refreshed = assertIs<AppResult.Success<String>>(
            provider.resolveStreamUrl(expiredTrack, AudioQualityPreference.STANDARD)
        )
        assertEquals("https://cdn.example/fresh.m4a", refreshed.data)
        assertTrue(lastPath.startsWith("/resolve?id=trk-1"))
        assertEquals(1, resolveCalls)

        responseMode = "mismatch"
        assertIs<AppResult.Error>(provider.resolveAuthorizedStream("trk-mis"))
        val callsAfterFirstFail = resolveCalls
        assertIs<AppResult.Error>(provider.resolveAuthorizedStream("trk-mis"))
        assertEquals(callsAfterFirstFail, resolveCalls, "Cooldown must stop immediate retry loops")

        nowMs += 31_000L
        responseMode = "bad-url"
        assertIs<AppResult.Error>(provider.resolveAuthorizedStream("trk-bad"))

        responseMode = "expired"
        assertIs<AppResult.Error>(provider.resolveAuthorizedStream("trk-exp"))
    }

    @Test
    fun resolver_upgradesCommercialTracksViaAuthorizedCustomCatalogAheadOfOpenCatalogs() = runTest {
        val nowMs = 5_000_000L
        val engine = MockEngine { req ->
            val q = req.url.parameters["q"].orEmpty().lowercase()
            val body = when {
                q.contains("soniyo") -> """
                {"results":[{"id":"c-soniyo","title":"Soniyo","artist":"Raju Singh, Sonu Nigam, Shreya Ghoshal","album":"Raaz - The Mystery Continues","durationMs":333187,"streamUrl":"https://cdn.example/soniyo-full.m4a","isDownloadable":false,"expiresAtMs":${nowMs + 600_000L}}]}
                """.trimIndent()
                q.contains("sohnea") -> """
                {"results":[{"id":"c-sohnea","title":"Sohnea","artist":"Miss Pooja, Millind Gaba","durationMs":269643,"streamUrl":"https://cdn.example/sohnea-full.m4a","isDownloadable":true,"expiresAtMs":${nowMs + 600_000L}}]}
                """.trimIndent()
                q.contains("wanna be yours") -> """
                {"results":[{"id":"c-iwby","title":"I Wanna Be Yours","artist":"Arctic Monkeys","album":"AM","durationMs":184019,"streamUrl":"https://cdn.example/iwby-full.m4a","isDownloadable":false,"isrc":"GBCEL1300373","expiresAtMs":${nowMs + 600_000L}}]}
                """.trimIndent()
                else -> """{"results":[]}"""
            }
            respond(body, HttpStatusCode.OK, jsonHeaders())
        }
        val custom = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(engine),
            baseUrlProvider = { "https://audio.example.com" },
            clockMs = { nowMs }
        )
        val openFake = FakeSearchProvider(ProviderSource.AUDIUS, emptyList())
        val resolver = AudioSourceResolverImpl(
            streamProviders = listOf(custom),
            fullTrackSearchProviders = listOf(openFake, custom),
            clockMs = { nowMs }
        )

        val soniyo = makePreviewTrack("itunes:1", "Soniyo", "Sonu Nigam", "Raaz - The Mystery Continues", 333_187L)
        val rSoniyo = withContext(Dispatchers.Default) {
            resolver.resolveForPlayback(soniyo, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        }
        assertEquals(PlaybackAvailability.FULL_TRACK, rSoniyo.availability)
        assertFalse(rSoniyo.isPreview)
        assertEquals("https://cdn.example/soniyo-full.m4a", rSoniyo.playbackUrl)
        assertFalse(rSoniyo.resolvedTrack.isDownloadable)
        assertEquals("https://art.example/cover-original.jpg", rSoniyo.resolvedTrack.artwork.bestForFullScreen())
        assertEquals(nowMs + 600_000L, rSoniyo.expiresAtMs)
        assertEquals(0, openFake.callCount, "Authorized custom catalog should resolve before querying open catalogs")

        val sohnea = makePreviewTrack("itunes:2", "Sohnea", "Miss Pooja", fullDurationMs = 269_643L, language = "Punjabi")
        val rSohnea = withContext(Dispatchers.Default) {
            resolver.resolveForPlayback(sohnea, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        }
        assertEquals(PlaybackAvailability.FULL_TRACK, rSohnea.availability)
        assertTrue(rSohnea.resolvedTrack.isDownloadable)

        val iwby = makePreviewTrack("itunes:3", "I Wanna Be Yours", "Arctic Monkeys", "AM", 184_019L, isrc = "GBCEL1300373", language = "English")
        val rIwby = withContext(Dispatchers.Default) {
            resolver.resolveForPlayback(iwby, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        }
        assertEquals(PlaybackAvailability.FULL_TRACK, rIwby.availability)
        assertEquals("https://cdn.example/iwby-full.m4a", rIwby.playbackUrl)
    }

    @Test
    fun resolver_rejectsCoversRemixesLiveWrongArtistWrongLanguageAndMisspelledCollisions() = runTest {
        val target = makePreviewTrack("itunes:10", "Soniyo", "Sonu Nigam", "Raaz - The Mystery Continues", 333_187L, language = "Hindi")
        val candidates = listOf(
            Track(id = "c:cover", providerId = "cover", provider = ProviderSource.CUSTOM_CATALOG, title = "Soniyo (Cover)", displayTitle = "Soniyo (Cover)", artistId = "a", artistName = "Sonu Nigam", durationMs = 333_000L, streamUrl = "https://cdn.example/1.m4a"),
            Track(id = "c:remix", providerId = "remix", provider = ProviderSource.CUSTOM_CATALOG, title = "Soniyo (DJ Remix)", displayTitle = "Soniyo (DJ Remix)", versionTag = TrackVersionTag.REMIX, artistId = "a", artistName = "Sonu Nigam", durationMs = 333_000L, streamUrl = "https://cdn.example/2.m4a"),
            Track(id = "c:live", providerId = "live", provider = ProviderSource.CUSTOM_CATALOG, title = "Soniyo (Live)", displayTitle = "Soniyo (Live)", versionTag = TrackVersionTag.LIVE, artistId = "a", artistName = "Sonu Nigam", durationMs = 333_000L, streamUrl = "https://cdn.example/3.m4a"),
            Track(id = "c:artist", providerId = "artist", provider = ProviderSource.CUSTOM_CATALOG, title = "Soniyo", displayTitle = "Soniyo", artistId = "b", artistName = "Completely Different Singer", durationMs = 333_000L, streamUrl = "https://cdn.example/4.m4a"),
            Track(id = "c:lang", providerId = "lang", provider = ProviderSource.CUSTOM_CATALOG, title = "Soniyo", displayTitle = "Soniyo", artistId = "a", artistName = "Sonu Nigam", durationMs = 333_000L, language = "Tamil", streamUrl = "https://cdn.example/5.m4a"),
            Track(id = "c:kannada", providerId = "kannada", provider = ProviderSource.CUSTOM_CATALOG, title = "Gynananna Dhasohiye", displayTitle = "Gynananna Dhasohiye", artistId = "k", artistName = "Kannada Artist", durationMs = 240_000L, language = "Kannada", streamUrl = "https://cdn.example/6.m4a")
        )
        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = listOf(FakeSearchProvider(ProviderSource.CUSTOM_CATALOG, candidates))
        )
        assertNull(resolver.selectBestMatchingCandidate(target, candidates))

        val sohiyo = makePreviewTrack("itunes:11", "Sohiyo", "Unknown", fullDurationMs = 240_000L, language = null)
        assertNull(resolver.selectBestMatchingCandidate(sohiyo, candidates))

        val devanagari = makePreviewTrack("itunes:12", "सोनियो", "Sonu Nigam", "Raaz - The Mystery Continues", 333_187L, isrc = "INS180800123")
        val isrcMatch = Track(
            id = "c:isrc", providerId = "isrc", provider = ProviderSource.CUSTOM_CATALOG,
            title = "Soniyo", displayTitle = "Soniyo", artistId = "a", artistName = "Sonu Nigam",
            albumName = "Raaz - The Mystery Continues", durationMs = 333_187L, isrc = "INS180800123",
            streamUrl = "https://cdn.example/isrc.m4a", language = "Hindi"
        )
        assertEquals("c:isrc", resolver.selectBestMatchingCandidate(devanagari, listOf(isrcMatch))?.id)
    }

    @Test
    fun resolver_fourSongRegressionWithoutLicensedBackendStaysHonestPreviewOnly() = runTest {
        val resolver = AudioSourceResolverImpl(
            streamProviders = emptyList(),
            fullTrackSearchProviders = emptyList()
        )
        val tracks = listOf(
            makePreviewTrack("itunes:s1", "Sohnea", "Miss Pooja", fullDurationMs = 269_643L, language = "Punjabi"),
            makePreviewTrack("itunes:s2", "Soniyo", "Sonu Nigam", fullDurationMs = 333_187L, language = "Hindi"),
            makePreviewTrack("itunes:s3", "Sohiyo", "Unknown", fullDurationMs = 210_000L, language = null),
            makePreviewTrack("itunes:s4", "I Wanna Be Yours", "Arctic Monkeys", fullDurationMs = 184_019L, language = "English")
        )
        tracks.forEach { track ->
            val res = resolver.resolveForPlayback(track, AudioQualityPreference.STANDARD)
            assertEquals(PlaybackAvailability.PREVIEW_ONLY, res.availability)
            assertTrue(res.isPreview)
            assertFalse(res.resolvedTrack.isDownloadable)
        }
    }

    @Test
    fun resolver_expiredCustomTrackRefreshesAndNeverDowngradesToPreviewOnAuthFailure() = runTest {
        var nowMs = 2_000_000L
        var authOk = true
        val engine = MockEngine {
            if (authOk) {
                respond(
                    """{"id":"exp-1","streamUrl":"https://cdn.example/refreshed.m4a","expiresAtMs":${nowMs + 120_000L},"isDownloadable":false}""",
                    HttpStatusCode.OK,
                    jsonHeaders()
                )
            } else {
                respond("""{"error":"forbidden"}""", HttpStatusCode.Forbidden, jsonHeaders())
            }
        }
        val custom = AuthorizedCustomCatalogProvider(
            httpClient = createMusifyHttpClient(engine),
            baseUrlProvider = { "https://audio.example.com" },
            clockMs = { nowMs }
        )
        val previewFallback = FakeSearchProvider(
            ProviderSource.ITUNES,
            listOf(makePreviewTrack("itunes:fb", "Track A", "Artist A")),
            supportsFull = false
        )
        val resolver = AudioSourceResolverImpl(
            streamProviders = listOf(custom),
            fullTrackSearchProviders = listOf(custom),
            previewFallbackSearchProvider = previewFallback,
            clockMs = { nowMs }
        )
        val expiringTrack = Track(
            id = "custom:exp-1",
            providerId = "exp-1",
            provider = ProviderSource.CUSTOM_CATALOG,
            title = "Track A",
            displayTitle = "Track A",
            artistId = "a1",
            artistName = "Artist A",
            durationMs = 220_000L,
            fullDurationMs = 220_000L,
            streamUrl = "https://cdn.example/old.m4a",
            isDownloadable = true,
            streamExpiresAtMs = nowMs + 10_000L
        )
        val refreshed = resolver.resolveForPlayback(expiringTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertEquals(PlaybackAvailability.FULL_TRACK, refreshed.availability)
        assertEquals("https://cdn.example/refreshed.m4a", refreshed.playbackUrl)
        assertFalse(refreshed.resolvedTrack.isDownloadable, "Refreshed license flag false must override stale true")
        assertEquals(nowMs + 120_000L, refreshed.expiresAtMs)

        // Advance past expiry and fail refresh with 403 -> must report EXPIRED_OR_INVALID, NOT preview!
        nowMs += 130_000L
        authOk = false
        val failed = withContext(Dispatchers.Default) {
            resolver.refreshExpiredSource(refreshed.resolvedTrack, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        }
        assertEquals(PlaybackAvailability.EXPIRED_OR_INVALID, failed.availability)
        assertFalse(failed.isPreview)
        assertTrue(failed.errorDetail.orEmpty().contains("403"), "Expected HTTP 403 error preserved, got: ${failed.errorDetail}")
    }

    @Test
    fun playbackDurationPolicyAndDownloadEligibility_enforceHonestCutoffsAndLicensing() {
        val fullTrack = Track(
            id = "custom:ok",
            providerId = "ok",
            provider = ProviderSource.CUSTOM_CATALOG,
            title = "Full Song",
            displayTitle = "Full Song",
            artistId = "a",
            artistName = "Artist",
            durationMs = 240_000L,
            fullDurationMs = 240_000L,
            streamUrl = "https://cdn.example/full.m4a",
            isDownloadable = true,
            isPreviewOnly = false,
            streamExpiresAtMs = 500_000L
        )
        assertIs<DownloadEligibility.Decision.Eligible>(DownloadEligibility.evaluate(fullTrack, 100_000L))
        assertIs<DownloadEligibility.Decision.NeedsRefresh>(DownloadEligibility.evaluate(fullTrack, 480_000L))
        assertIs<DownloadEligibility.Decision.Blocked>(DownloadEligibility.evaluate(fullTrack.copy(isDownloadable = false), 100_000L))
        assertIs<DownloadEligibility.Decision.Blocked>(DownloadEligibility.evaluate(fullTrack.copy(isPreviewOnly = true), 100_000L))
        assertIs<DownloadEligibility.Decision.AlreadyLocal>(DownloadEligibility.evaluate(fullTrack.copy(sourceType = TrackSourceType.LOCAL), 100_000L))

        assertIs<PlaybackDurationPolicy.CompletionDecision.AllowEnd>(
            PlaybackDurationPolicy.evaluateCompletion(29_900L, 240_000L, 30_000L, isPreviewOnly = true, retriesUsed = 0)
        )
        assertIs<PlaybackDurationPolicy.CompletionDecision.RecoverPrematureCutoff>(
            PlaybackDurationPolicy.evaluateCompletion(30_000L, 240_000L, 0L, isPreviewOnly = false, retriesUsed = 0)
        )
        assertIs<PlaybackDurationPolicy.CompletionDecision.AllowEnd>(
            PlaybackDurationPolicy.evaluateCompletion(239_000L, 240_000L, 240_000L, isPreviewOnly = false, retriesUsed = 0)
        )

        val resolver = AudioSourceResolverImpl(emptyList(), emptyList())
        assertTrue(resolver.detectPreviewMismatch(fullTrack, "https://cdn.example/full.m4a", 30_000L))
        assertFalse(resolver.detectPreviewMismatch(fullTrack, "https://cdn.example/full.m4a", 240_000L))
    }

    @Test
    fun customProvider_resolvesRelativeStreamAndArtworkUrlsAgainstBaseUrl() {
        assertEquals(
            "https://audio.example.com/media/track.m4a",
            AuthorizedCustomCatalogProvider.resolveUrlAgainstBase(
                "/media/track.m4a",
                "https://audio.example.com/api/v1"
            )
        )
        assertEquals(
            "https://audio.example.com/api/v1/art/cover.jpg",
            AuthorizedCustomCatalogProvider.resolveUrlAgainstBase(
                "art/cover.jpg",
                "https://audio.example.com/api/v1/"
            )
        )
        assertEquals(
            "https://cdn.other.example/file.mp3",
            AuthorizedCustomCatalogProvider.resolveUrlAgainstBase(
                "//cdn.other.example/file.mp3",
                "https://audio.example.com"
            )
        )
        assertNull(
            AuthorizedCustomCatalogProvider.resolveUrlAgainstBase(
                "yt://embed/abc123",
                "https://audio.example.com"
            )
        )
    }
}
