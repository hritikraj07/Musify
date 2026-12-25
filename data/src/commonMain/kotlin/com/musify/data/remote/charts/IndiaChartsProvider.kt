package com.musify.data.remote.charts

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppResult
import com.musify.core.text.parseTrackTitle
import com.musify.core.time.currentTimeMillis
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable

@Serializable
data class AppleRssEnvelopeDto(
    val feed: AppleRssFeedDto? = null
)

@Serializable
data class AppleRssFeedDto(
    val title: String? = null,
    val updated: String? = null,
    val results: List<AppleRssTrackDto> = emptyList()
)

@Serializable
data class AppleRssTrackDto(
    val id: String = "",
    val name: String = "",
    val artistName: String = "",
    val artworkUrl100: String? = null,
    val releaseDate: String? = null,
    val url: String? = null,
    val genres: List<AppleRssGenreDto> = emptyList()
)

@Serializable
data class AppleRssGenreDto(
    val name: String = ""
)

/**
 * Official Apple Marketing Tools India Most-Played RSS chart feed.
 * Provides genuinely ranked Indian Top Songs with genre tags so Hindi/Bollywood tracks
 * are strictly separated from Punjabi, Tamil, Telugu, and English tracks.
 */
class IndiaChartsProvider(
    private val httpClient: HttpClient
) {

    suspend fun fetchIndiaMostPlayed(limit: Int = 50): AppResult<ChartSnapshot> {
        val clampedLimit = limit.coerceIn(10, 100)
        return try {
            val response = httpClient.get(
                "https://rss.marketingtools.apple.com/api/v2/in/music/most-played/$clampedLimit/songs.json"
            )
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(
                    com.musify.core.result.AppError.ProviderUnavailable("India Charts", "HTTP ${response.status.value}")
                )
            }
            val dto = MusifyJson.decodeFromString<AppleRssEnvelopeDto>(response.bodyAsText())
            val items = dto.feed?.results.orEmpty()
            val tracks = items.mapIndexedNotNull { idx, item ->
                if (item.id.isBlank() || item.name.isBlank()) return@mapIndexedNotNull null
                val genreNames = item.genres.map { it.name }.filter { it.isNotBlank() }
                val primaryGenre = genreNames.firstOrNull { !it.equals("Music", ignoreCase = true) }
                    ?: genreNames.firstOrNull()
                val detectedLang = LanguageClassifier.classify(
                    title = item.name,
                    artistName = item.artistName,
                    genre = primaryGenre,
                    tags = genreNames
                )
                val parsed = parseTrackTitle(item.name)
                val smallArt = item.artworkUrl100?.replace("100x100bb", "200x200bb")
                val largeArt = item.artworkUrl100?.replace("100x100bb", "600x600bb")

                Track(
                    id = "itunes:${item.id}",
                    providerId = item.id,
                    provider = ProviderSource.ITUNES,
                    title = item.name,
                    displayTitle = parsed.cleanDisplayTitle.ifBlank { item.name },
                    versionTag = parsed.versionTag,
                    artistId = "itunes_art:${item.artistName.lowercase().replace(Regex("[^a-z0-9]"), "_")}",
                    artistName = item.artistName,
                    durationMs = 30_000L,
                    fullDurationMs = null,
                    artwork = ArtworkUrls(small = smallArt, medium = smallArt, large = largeArt),
                    streamUrl = null, // Preview URL resolved lazily in AudioSourceResolverImpl if no full match exists
                    genre = primaryGenre,
                    releaseDate = item.releaseDate,
                    tags = genreNames,
                    isStreamable = true,
                    isDownloadable = false,
                    isPreviewOnly = true,
                    sourceType = TrackSourceType.STREAMING,
                    externalStoreUrl = item.url,
                    chartRank = idx + 1,
                    language = detectedLang,
                    attributionNote = "30-second preview"
                )
            }
            AppResult.Success(
                ChartSnapshot(
                    chartKey = "apple_india_most_played",
                    title = "Top Songs India",
                    sourceLabel = "India Top Songs Chart",
                    isOfficialRanked = true,
                    tracks = tracks,
                    fetchedAtMs = currentTimeMillis()
                )
            )
        } catch (e: Throwable) {
            MusifyLogger.w("MusifyCharts", "India RSS chart failed: ${e.message}")
            AppResult.Error(classifyNetworkError("India Charts", e))
        }
    }
}
