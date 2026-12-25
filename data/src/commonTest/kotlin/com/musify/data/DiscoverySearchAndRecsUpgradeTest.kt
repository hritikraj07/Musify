package com.musify.data

import com.musify.core.result.AppResult
import com.musify.core.text.TrackVersionTag
import com.musify.data.remote.charts.IndiaChartsProvider
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.ytmusic.YouTubeMusicCatalogProvider
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.ListeningEventType
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.recommendation.RecommendationEngine
import com.musify.domain.search.SearchRanker
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DiscoverySearchAndRecsUpgradeTest {

    @Test
    fun youTubeMusicProvider_parsesSearchChartsAndRelatedTracksDefensively() = runTest {
        val mockEngine = MockEngine { req ->
            val url = req.url.toString()
            val bodyStr = when (val body = req.body) {
                is TextContent -> body.text
                is OutgoingContent.ByteArrayContent -> body.bytes().decodeToString()
                else -> body.toString()
            }
            when {
                url.contains("/youtubei/v1/search") -> respond(
                    content = """
                        {
                          "contents": {
                            "tabbedSearchResultsRenderer": {
                              "tabs": [{
                                "tabRenderer": {
                                  "content": {
                                    "sectionListRenderer": {
                                      "contents": [{
                                        "musicShelfRenderer": {
                                          "contents": [{
                                            "musicResponsiveListItemRenderer": {
                                              "playlistItemData": {"videoId": "Xz0fMH6ClKY"},
                                              "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://yt3.googleusercontent.com/abc=w120-h120-l90-rj"}]}}},
                                              "flexColumns": [
                                                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Soniyo"}]}}},
                                                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Raju Singh, Sonu Nigam \u0007 RAAZ \u0007 5:29"}]}}}
                                              ]
                                            }
                                          }]
                                        }
                                      }]
                                    }
                                  }
                                }
                              }]
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                url.contains("/youtubei/v1/browse") && bodyStr.contains("FEmusic_charts") -> respond(
                    content = """
                        {
                          "contents": {
                            "singleColumnBrowseResultsRenderer": {
                              "tabs": [{
                                "tabRenderer": {
                                  "content": {
                                    "sectionListRenderer": {
                                      "contents": [{
                                        "musicCarouselShelfRenderer": {
                                          "contents": [{
                                            "musicTwoRowItemRenderer": {
                                              "title": {"runs": [{"text": "Top Weekly Videos Hindi"}]},
                                              "navigationEndpoint": {"browseEndpoint": {"browseId": "VLPL_HINDI_TEST"}}
                                            }
                                          }]
                                        }
                                      }]
                                    }
                                  }
                                }
                              }]
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                url.contains("/youtubei/v1/browse") -> respond(
                    content = """
                        {
                          "contents": {
                            "twoColumnBrowseResultsRenderer": {
                              "secondaryContents": {
                                "sectionListRenderer": {
                                  "contents": [{
                                    "musicPlaylistShelfRenderer": {
                                      "contents": [
                                        {
                                          "musicResponsiveListItemRenderer": {
                                            "playlistItemData": {"videoId": "vid_1"},
                                            "flexColumns": [
                                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Dilruba Dilnasheen"}]}}},
                                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Rito Riba"}]}}}
                                            ]
                                          }
                                        },
                                        {
                                          "musicResponsiveListItemRenderer": {
                                            "playlistItemData": {"videoId": "vid_2"},
                                            "flexColumns": [
                                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Tu Mil Jaaye"}]}}},
                                              {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Arijit Singh"}]}}}
                                            ]
                                          }
                                        }
                                      ]
                                    }
                                  }]
                                }
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                url.contains("/youtubei/v1/next") -> respond(
                    content = """
                        {
                          "contents": {
                            "singleColumnMusicWatchNextResultsRenderer": {
                              "tabbedRenderer": {
                                "watchNextTabbedResultsRenderer": {
                                  "tabs": [{
                                    "tabRenderer": {
                                      "content": {
                                        "musicQueueRenderer": {
                                          "content": {
                                            "playlistPanelRenderer": {
                                              "contents": [
                                                {"playlistPanelVideoRenderer": {"videoId": "Xz0fMH6ClKY", "title": {"runs": [{"text": "Soniyo"}]}, "shortBylineText": {"runs": [{"text": "Sonu Nigam"}]}}},
                                                {"playlistPanelVideoRenderer": {"videoId": "3chj4ooasmE", "title": {"runs": [{"text": "Mere Bina"}]}, "shortBylineText": {"runs": [{"text": "Pritam & Nikhil D'Souza"}]}, "lengthText": {"runs": [{"text": "4:50"}]}}}
                                              ]
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }]
                                }
                              }
                            }
                          }
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                else -> respond("{}", HttpStatusCode.NotFound)
            }
        }
        val http = createMusifyHttpClient(mockEngine)
        val provider = YouTubeMusicCatalogProvider(http)

        assertFalse(provider.capabilities().supportsFullStreaming)

        val searchRes = assertIs<AppResult.Success<List<Track>>>(provider.searchTracks("Soniyo", SearchCategory.HINDI))
        assertEquals(1, searchRes.data.size)
        val soniyo = searchRes.data.first()
        assertEquals("ytm:Xz0fMH6ClKY", soniyo.id)
        assertEquals(329_000L, soniyo.durationMs)
        assertEquals("Hindi", soniyo.language)
        assertTrue(soniyo.artwork.large.orEmpty().contains("=w544-h544-l90-rj"))

        val chartRes = assertIs<AppResult.Success<com.musify.domain.model.ChartSnapshot>>(
            provider.fetchRankedIndiaLanguageChart("Hindi", limit = 10)
        )
        assertTrue(chartRes.data.isOfficialRanked)
        assertEquals(1, chartRes.data.tracks[0].chartRank)
        assertEquals("Dilruba Dilnasheen", chartRes.data.tracks[0].title)
        assertEquals(2, chartRes.data.tracks[1].chartRank)

        val relatedRes = assertIs<AppResult.Success<List<Track>>>(provider.fetchRelatedTracks(soniyo))
        assertEquals(1, relatedRes.data.size)
        assertEquals("Mere Bina", relatedRes.data.first().title)
    }

    @Test
    fun indiaChartsAndLanguageClassifier_distinguishHindiFromRegionalLanguages() = runTest {
        val rssJson = """
            {
              "feed": {
                "title": "Top Songs India",
                "results": [
                  {"id":"1","name":"Tu Mil Jaaye","artistName":"Sachin-Jigar","genres":[{"name":"Bollywood"},{"name":"Music"}]},
                  {"id":"2","name":"Aeroplane","artistName":"Paal Dabba","genres":[{"name":"Tamil"},{"name":"Regional Indian"}]},
                  {"id":"3","name":"Antidote","artistName":"Karan Aujla","genres":[{"name":"Pop"}]}
                ]
              }
            }
        """.trimIndent()
        val mockEngine = MockEngine {
            respond(rssJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val provider = IndiaChartsProvider(createMusifyHttpClient(mockEngine))
        val res = assertIs<AppResult.Success<com.musify.domain.model.ChartSnapshot>>(provider.fetchIndiaMostPlayed(10))
        assertEquals("Hindi", res.data.tracks[0].language)
        assertEquals("Tamil", res.data.tracks[1].language)
        assertEquals("Punjabi", res.data.tracks[2].language)
        assertEquals("Bhojpuri", LanguageClassifier.classify("Lollipop Lagelu", "Pawan Singh"))
        assertEquals("Telugu", LanguageClassifier.classify("Naatu Naatu", "MM Keeravani"))
        assertEquals("English", LanguageClassifier.classify("Blinding Lights", "The Weeknd", genre = "Pop"))
    }

    @Test
    fun searchRanker_separatesTopMatchesFromRelatedWithoutDuplicates() {
        val ranker = SearchRanker()
        val dedup = TrackDeduplicator()

        val soniyoExact = Track("ytm:1", "1", ProviderSource.YOUTUBE_MUSIC, "Soniyo", "Soniyo", null, "a1", "Raju Singh & Sonu Nigam", "RAAZ - The Mystery Continues (Original Motion Picture Soundtrack)", durationMs = 329_000L)
        val soniyoSinglePreview = Track("itunes:s", "s", ProviderSource.ITUNES, "Soniyo", "Soniyo", null, "m1", "Indie Singer", "Soniyo - Single", durationMs = 30_000L, fullDurationMs = 180_000L, isPreviewOnly = true)
        val soniyoItunesDup = Track("itunes:1", "1", ProviderSource.ITUNES, "Soniyo (From The Heart)", "Soniyo (From The Heart)", null, "a1", "Raju Singh & Sonu Nigam", "RAAZ - The Mystery Continues (Original Motion Picture Soundtrack)", durationMs = 30_000L, fullDurationMs = 329_000L, isPreviewOnly = true)
        val soniyoRemix = Track("aud:r", "r", ProviderSource.AUDIUS, "Soniyo (Remix)", "Soniyo (Remix)", TrackVersionTag.REMIX, "dj", "DJ X", durationMs = 240_000L)
        val mereBina = Track("ytm:mb", "mb", ProviderSource.YOUTUBE_MUSIC, "Mere Bina", "Mere Bina", null, "p1", "Pritam & Nikhil D'Souza", "Crook", durationMs = 290_000L)
        val unrelated = Track("aud:en", "en", ProviderSource.AUDIUS, "Sunset Breeze", "Sunset Breeze", null, "u1", "LoFi Kid", durationMs = 180_000L)

        val cleaned = dedup.deduplicate(listOf(soniyoSinglePreview, soniyoExact, soniyoItunesDup, soniyoRemix, unrelated))
        val partitioned = ranker.partitionTopMatchesAndRelated(
            query = "Soniyo",
            tracks = cleaned,
            providerRelatedCandidates = listOf(soniyoExact, mereBina),
            maxTopMatches = 5
        )

        assertEquals("ytm:1", partitioned.topMatches.first().id)
        assertTrue(partitioned.topMatches.size in 1..3)
        assertFalse(partitioned.relatedSongs.any { it.id == "ytm:1" })
        assertTrue(partitioned.relatedSongs.any { it.title == "Mere Bina" })
    }

    @Test
    fun recommendationEngine_personalizesByLanguageArtistAndPenalizesSkips() {
        val engine = RecommendationEngine()
        val dedup = TrackDeduplicator()
        val now = 1_700_000_000_000L

        val romanticHindiA = Track("h1", "h1", ProviderSource.AUDIUS, "Tum Hi Ho", "Tum Hi Ho", null, "ar", "Arijit Singh", durationMs = 260_000L, language = "Hindi", genre = "Bollywood")
        val romanticHindiB = Track("h2", "h2", ProviderSource.AUDIUS, "Channa Mereya", "Channa Mereya", null, "ar", "Arijit Singh", durationMs = 289_000L, language = "Hindi", genre = "Bollywood")
        val punjabiHit = Track("p1", "p1", ProviderSource.AUDIUS, "Excuses", "Excuses", null, "ap", "AP Dhillon", durationMs = 176_000L, language = "Punjabi", genre = "Punjabi")
        val skippedEnglish = Track("e1", "e1", ProviderSource.AUDIUS, "Skip Track", "Skip Track", null, "en", "Pop Artist", durationMs = 200_000L, language = "English", genre = "Pop")

        val coldProfile = engine.buildTasteProfile(emptyList(), emptySet(), now)
        assertFalse(coldProfile.isPersonalizedReady)

        val events = listOf(
            ListeningEvent("1", "h1", dedup.canonicalKey(romanticHindiA), "Tum Hi Ho", "Arijit Singh", language = "Hindi", genre = "Bollywood", durationMs = 260_000L, listenDurationMs = 250_000L, completionFraction = 0.96f, eventType = ListeningEventType.COMPLETED, timestampMs = now - 3_600_000L),
            ListeningEvent("2", "h1", dedup.canonicalKey(romanticHindiA), "Tum Hi Ho", "Arijit Singh", language = "Hindi", genre = "Bollywood", eventType = ListeningEventType.LIKED, timestampMs = now - 3_000_000L),
            ListeningEvent("3", "h1", dedup.canonicalKey(romanticHindiA), "Tum Hi Ho", "Arijit Singh", language = "Hindi", genre = "Bollywood", eventType = ListeningEventType.REPLAYED, timestampMs = now - 1_000_000L),
            ListeningEvent("4", "e1", dedup.canonicalKey(skippedEnglish), "Skip Track", "Pop Artist", language = "English", genre = "Pop", durationMs = 200_000L, listenDurationMs = 4_000L, completionFraction = 0.02f, eventType = ListeningEventType.SKIPPED, timestampMs = now - 500_000L),
            ListeningEvent("5", "e1", dedup.canonicalKey(skippedEnglish), "Skip Track", "Pop Artist", language = "English", genre = "Pop", durationMs = 200_000L, listenDurationMs = 3_000L, completionFraction = 0.015f, eventType = ListeningEventType.SKIPPED, timestampMs = now - 400_000L)
        )

        val warmProfile = engine.buildTasteProfile(events, setOf("h1"), now)
        assertTrue(warmProfile.isPersonalizedReady)
        val ranked = engine.rankPersonalizedRecommendations(
            profile = warmProfile,
            candidates = listOf(skippedEnglish, punjabiHit, romanticHindiB, romanticHindiA),
            events = events,
            likedKeys = setOf(dedup.canonicalKey(romanticHindiA)),
            maxItems = 4
        )
        assertEquals("Hindi", ranked.first().language)
        assertEquals("e1", ranked.last().id)
    }

    @Test
    fun trackDeduplicator_mergesMatchingIsrcAndPreservesDistinctVersions() {
        val dedup = TrackDeduplicator()
        val a = Track("ytm:1", "1", ProviderSource.YOUTUBE_MUSIC, "Kesariya", "Kesariya", null, "ar", "Arijit Singh", durationMs = 268_000L, isrc = "INS182201234")
        val b = Track("aud:2", "2", ProviderSource.AUDIUS, "Kesariya (Film Mix)", "Kesariya (Film Mix)", null, "ar", "Arijit Singh", durationMs = 268_000L, streamUrl = "https://cdn/k.mp3", isrc = "ins182201234")
        val live = Track("aud:3", "3", ProviderSource.AUDIUS, "Kesariya (Live)", "Kesariya (Live)", TrackVersionTag.LIVE, "ar", "Arijit Singh", durationMs = 280_000L, streamUrl = "https://cdn/k_live.mp3")

        val merged = dedup.deduplicate(listOf(a, b, live))
        assertEquals(2, merged.size)
        // Full-stream Audius record wins over metadata-only YouTube Music record on matching ISRC
        assertTrue(merged.any { it.id == "aud:2" })
        assertTrue(merged.any { it.id == "aud:3" })
    }
}
