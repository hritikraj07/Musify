package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.youtube.YouTubeDataApiSearchProvider
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.model.isYouTubeEmbedTrack
import com.musify.domain.model.youtubeVideoIdOrNull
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

class YouTubeDataApiSearchProviderTest {

    private fun jsonHeaders() = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun search_sendsRequiredParametersAndMapsOfficialEmbeddableHindiSong() = runTest {
        var capturedParams = ""
        val engine = MockEngine { req ->
            capturedParams = req.url.encodedQuery
            respond(
                content = """
                {
                  "items": [
                    {
                      "id": {"videoId": "abc123XYZ"},
                      "snippet": {
                        "title": "Soniyo (Full Song) | Raaz &amp; Emraan Hashmi",
                        "channelTitle": "SonyMusicIndiaVEVO",
                        "publishedAt": "2014-05-01T00:00:00Z",
                        "thumbnails": {
                          "high": {"url": "https://i.ytimg.com/vi/abc123XYZ/hqdefault.jpg"}
                        }
                      }
                    }
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val provider = YouTubeDataApiSearchProvider(
            httpClient = createMusifyHttpClient(engine),
            apiKeyProvider = { "AIzaTestKey123" }
        )
        assertTrue(provider.capabilities().isConfigured)
        val res = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("Soniyo"))
        assertTrue(capturedParams.contains("part=snippet"))
        assertTrue(capturedParams.contains("type=video"))
        assertTrue(capturedParams.contains("videoCategoryId=10"))
        assertTrue(capturedParams.contains("videoEmbeddable=true"))
        assertTrue(capturedParams.contains("regionCode=IN"))
        assertTrue(capturedParams.contains("maxResults=15"))
        assertTrue(capturedParams.contains("key=AIzaTestKey123"))

        val track = res.data.first()
        assertEquals("abc123XYZ", track.providerId)
        assertEquals(null, track.streamUrl)
        assertFalse(track.isYouTubeEmbedTrack())
        assertFalse(track.isPreviewOnly)
        assertFalse(track.isDownloadable)
        assertEquals("SonyMusicIndiaVEVO", track.artistName)
        assertEquals("https://i.ytimg.com/vi/abc123XYZ/hqdefault.jpg", track.artwork.large)
        assertTrue(track.displayTitle.contains("&"))

        // YouTube embeds are disabled; resolver does not emit yt://embed/ URLs
        val resolver = AudioSourceResolverImpl(emptyList(), emptyList())
        val resolved = resolver.resolveForPlayback(track, AudioQualityPreference.HIGH_WHEN_AVAILABLE)
        assertFalse(resolved.playbackUrl.orEmpty().startsWith("yt://embed/"))
        assertFalse(resolved.resolvedTrack.isDownloadable)
    }

    @Test
    fun search_disablesGracefullyOnPlaceholderKeyAndHandlesHttp403QuotaAndInvalidKey() = runTest {
        val placeholderProvider = YouTubeDataApiSearchProvider(
            httpClient = createMusifyHttpClient(MockEngine { error("Should not hit network") }),
            apiKeyProvider = { YouTubeDataApiSearchProvider.PLACEHOLDER_KEY }
        )
        assertFalse(placeholderProvider.capabilities().isConfigured)

        val quotaEngine = MockEngine {
            respond(
                content = """{"error":{"code":403,"message":"Quota exceeded","errors":[{"reason":"quotaExceeded"}]}}""",
                status = HttpStatusCode.Forbidden,
                headers = jsonHeaders()
            )
        }
        val quotaRes = YouTubeDataApiSearchProvider(createMusifyHttpClient(quotaEngine), { "k" }).searchTracks("Kesariya")
        assertIs<AppError.RateLimited>((quotaRes as AppResult.Error).error)

        val invalidEngine = MockEngine {
            respond(
                content = """{"error":{"code":403,"message":"Invalid key","errors":[{"reason":"keyInvalid"}]}}""",
                status = HttpStatusCode.Forbidden,
                headers = jsonHeaders()
            )
        }
        val invalidRes = YouTubeDataApiSearchProvider(createMusifyHttpClient(invalidEngine), { "k" }).searchTracks("Kesariya")
        assertIs<AppError.Unauthorized>((invalidRes as AppResult.Error).error)
        assertEquals(ProviderSource.YOUTUBE_MUSIC, placeholderProvider.source)
    }

    @Test
    fun trendingHomeFeed_parsesIsoDurationFiltersNonSongsAndCachesFor30Minutes() = runTest {
        assertEquals(255_000L, YouTubeDataApiSearchProvider.parseIso8601DurationMs("PT4M15S"))
        assertEquals(45_000L, YouTubeDataApiSearchProvider.parseIso8601DurationMs("PT45S"))
        assertEquals(3_720_000L, YouTubeDataApiSearchProvider.parseIso8601DurationMs("PT1H02M00S"))
        assertTrue(YouTubeDataApiSearchProvider.isExcludedNonSongTitle("Top Hits Jukebox 2026"))
        assertTrue(YouTubeDataApiSearchProvider.isExcludedNonSongTitle("Bollywood Full Album"))
        assertTrue(YouTubeDataApiSearchProvider.isExcludedNonSongTitle("Party Mashup 1 Hour"))
        assertTrue(YouTubeDataApiSearchProvider.isExcludedNonSongTitle("Viral Dance #Shorts"))

        var now = 1_000L
        var networkCalls = 0
        val engine = MockEngine { req ->
            networkCalls++
            val path = req.url.encodedPath
            if (path.endsWith("/videos")) {
                respond(
                    content = """
                    {
                      "items": [
                        {
                          "id": "valid1",
                          "snippet": {
                            "title": "Kesariya",
                            "channelTitle": "Arijit Singh - Topic",
                            "thumbnails": {
                              "high": {"url": "https://i.ytimg.com/vi/valid1/hq.jpg"},
                              "maxres": {"url": "https://i.ytimg.com/vi/valid1/maxres.jpg"}
                            }
                          },
                          "contentDetails": {"duration": "PT4M28S"},
                          "statistics": {"viewCount": "500000", "likeCount": "25000"}
                        },
                        {
                          "id": "too_short",
                          "snippet": {"title": "Teaser", "channelTitle": "T-Series"},
                          "contentDetails": {"duration": "PT35S"}
                        },
                        {
                          "id": "too_long",
                          "snippet": {"title": "Hour Mix", "channelTitle": "DJ"},
                          "contentDetails": {"duration": "PT15M00S"}
                        },
                        {
                          "id": "jukebox",
                          "snippet": {"title": "Romantic Jukebox", "channelTitle": "Label"},
                          "contentDetails": {"duration": "PT5M00S"}
                        }
                      ]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders()
                )
            } else {
                respond(
                    content = """
                    {
                      "items": [
                        {
                          "id": {"videoId": "cat1"},
                          "snippet": {
                            "title": "Apna Bana Le",
                            "channelTitle": "Zee Music Company",
                            "thumbnails": {"high": {"url": "https://i.ytimg.com/vi/cat1/hq.jpg"}}
                          }
                        },
                        {
                          "id": {"videoId": "cat_bad"},
                          "snippet": {
                            "title": "Non Stop Full Album",
                            "channelTitle": "Label"
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders()
                )
            }
        }
        val provider = YouTubeDataApiSearchProvider(
            httpClient = createMusifyHttpClient(engine),
            apiKeyProvider = { "AIzaTestKey123" },
            clockMs = { now }
        )

        val first = assertIs<AppResult.Success<*>>(provider.loadTrendingHomeFeed(false))
        val feed = provider.loadTrendingHomeFeed(false).getOrNull()!!
        assertEquals(4, networkCalls) // Second call within 30m TTL must hit cache
        assertEquals(1, feed.trendingIndiaTop25.size)
        assertEquals("Arijit Singh", feed.trendingIndiaTop25.first().artistName)
        assertEquals("https://i.ytimg.com/vi/valid1/maxres.jpg", feed.trendingIndiaTop25.first().artwork.large)
        assertEquals(268_000L, feed.trendingIndiaTop25.first().durationMs)
        assertEquals(1, feed.bollywoodNewReleases.size)
        assertEquals(first.data, feed)

        // After 31 minutes, cache expires and re-fetches
        now += 31L * 60L * 1000L
        provider.loadTrendingHomeFeed(false)
        assertEquals(8, networkCalls)
    }

    @Test
    fun searchAndFallback_prioritizeTopicAndAudioUploadsOverMusicVideos() = runTest {
        var capturedQuery = ""
        val engine = MockEngine { req ->
            capturedQuery = req.url.parameters["q"].orEmpty()
            respond(
                content = """
                {
                  "items": [
                    {
                      "id": {"videoId": "mv_blocked"},
                      "snippet": {
                        "title": "Kesariya Official Music Video",
                        "channelTitle": "Sony Music India",
                        "thumbnails": {"high": {"url": "https://i.ytimg.com/vi/mv_blocked/hq.jpg"}}
                      }
                    },
                    {
                      "id": {"videoId": "audio_upload"},
                      "snippet": {
                        "title": "Kesariya (Official Audio)",
                        "channelTitle": "SonyMusicIndiaVEVO",
                        "thumbnails": {"high": {"url": "https://i.ytimg.com/vi/audio_upload/hq.jpg"}}
                      }
                    },
                    {
                      "id": {"videoId": "topic_art"},
                      "snippet": {
                        "title": "Kesariya",
                        "channelTitle": "Arijit Singh - Topic",
                        "thumbnails": {"high": {"url": "https://i.ytimg.com/vi/topic_art/hq.jpg"}}
                      }
                    }
                  ]
                }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = jsonHeaders()
            )
        }
        val provider = YouTubeDataApiSearchProvider(
            httpClient = createMusifyHttpClient(engine),
            apiKeyProvider = { "AIzaTestKey123" }
        )

        val searchRes = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("Kesariya"))
        assertEquals("Kesariya Topic audio", capturedQuery)
        assertEquals(listOf("topic_art", "audio_upload", "mv_blocked"), searchRes.data.map { it.providerId })

        val fallback = provider.findEmbeddableFallback(
            track = searchRes.data.last(),
            excludeVideoId = "topic_art"
        )
        assertEquals("audio_upload", fallback?.providerId)
    }
}
