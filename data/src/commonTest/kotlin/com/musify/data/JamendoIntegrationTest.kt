package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.jamendo.JamendoMusicProvider
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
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

class JamendoIntegrationTest {

    private fun jsonHeaders() = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun missingClientId_returnsUnauthorizedWithoutHittingNetwork() = runTest {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond("{}", HttpStatusCode.OK, jsonHeaders())
        }
        val provider = JamendoMusicProvider(
            httpClient = createMusifyHttpClient(engine),
            clientIdProvider = { "   " }
        )
        assertFalse(provider.capabilities().isConfigured)
        val res = assertIs<AppResult.Error>(provider.searchTracks("love"))
        assertIs<AppError.Unauthorized>(res.error)
        assertEquals(0, calls)
    }

    @Test
    fun jamendoEnvelopeErrors_onHttp200_areNotSwallowedAsEmptySuccess() = runTest {
        var body = """{"headers":{"status":"failed","code":5,"error_message":"Your client_id is invalid"},"results":[]}"""
        val engine = MockEngine {
            respond(body, HttpStatusCode.OK, jsonHeaders())
        }
        val provider = JamendoMusicProvider(
            httpClient = createMusifyHttpClient(engine),
            clientIdProvider = { "badkey00" }
        )

        val invalidKey = assertIs<AppResult.Error>(provider.searchTracks("love"))
        assertIs<AppError.Unauthorized>(invalidKey.error)

        body = """{"headers":{"status":"failed","code":11,"error_message":"Rate limit exceeded"},"results":[]}"""
        val rateLimited = assertIs<AppResult.Error>(provider.searchTracks("love"))
        assertIs<AppError.RateLimited>(rateLimited.error)

        body = """{not-valid-json"""
        val malformed = assertIs<AppResult.Error>(provider.searchTracks("love"))
        assertIs<AppError.ProviderUnavailable>(malformed.error)
    }

    @Test
    fun searchAndResolve_mapsFullTrackFieldsDropsEmptyAudioAndPrefersDirectCdnUrl() = runTest {
        var apiCalls = 0
        val engine = MockEngine { req ->
            apiCalls++
            assertEquals("/v3.0/tracks/", req.url.encodedPath)
            respond(
                content = """
                {
                  "headers": {"status": "success", "code": 0, "error_message": ""},
                  "results": [
                    {
                      "id": "1504575",
                      "name": "Tu amor me hace grande",
                      "duration": 230,
                      "artist_id": "99",
                      "artist_name": "Javier de Lucas",
                      "album_id": "44",
                      "album_name": "Singles",
                      "image": "https://usercontent.jamendo.com/cover.jpg",
                      "audio": "https://prod-1.storage.jamendo.com/?trackid=1504575&format=mp32",
                      "audiodownload_allowed": true,
                      "license_ccurl": "https://creativecommons.org/licenses/by-nc-sa/4.0/"
                    },
                    {
                      "id": "no-audio",
                      "name": "Unplayable Metadata Only",
                      "duration": 180,
                      "artist_name": "Someone",
                      "image": "https://usercontent.jamendo.com/only-art.jpg",
                      "audio": ""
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
            clientIdProvider = { "testcid1" }
        )
        assertTrue(provider.capabilities().isConfigured)

        val tracks = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("love")).data
        assertEquals(1, tracks.size)
        val t = tracks.single()
        assertEquals("jamendo:1504575", t.id)
        assertEquals("1504575", t.providerId)
        assertEquals(ProviderSource.JAMENDO, t.provider)
        assertEquals("jamendo_artist:99", t.artistId)
        assertEquals(230_000L, t.durationMs)
        assertEquals(230_000L, t.fullDurationMs)
        assertFalse(t.isPreviewOnly)
        assertTrue(t.isStreamable)
        assertTrue(t.isDownloadable)
        assertEquals(TrackSourceType.STREAMING, t.sourceType)
        assertEquals("https://prod-1.storage.jamendo.com/?trackid=1504575&format=mp32", t.streamUrl)

        // Direct CDN streamUrl is returned WITHOUT exposing client_id or making an extra API call.
        val callsBeforeResolve = apiCalls
        val direct = assertIs<AppResult.Success<String>>(
            provider.resolveStreamUrl(t, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        )
        assertEquals(t.streamUrl, direct.data)
        assertEquals(callsBeforeResolve, apiCalls)
        assertFalse(direct.data.contains("client_id="))

        // Missing streamUrl triggers fresh /tracks/?id=... lookup cleanly.
        val missingUrl = t.copy(streamUrl = null)
        val refreshed = assertIs<AppResult.Success<String>>(
            provider.resolveStreamUrl(missingUrl, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        )
        assertEquals("https://prod-1.storage.jamendo.com/?trackid=1504575&format=mp32", refreshed.data)
        assertEquals(callsBeforeResolve + 1, apiCalls)
    }
}
