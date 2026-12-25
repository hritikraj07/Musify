package com.musify.data.remote.discogs

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.data.remote.metabrainz.MusicBrainzMetadataProvider
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.provider.EnrichedTrackMetadata
import com.musify.domain.provider.MusicMetadataEnricher
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class DiscogsSearchResponse(
    val results: List<DiscogsResultDto> = emptyList()
)

@Serializable
data class DiscogsResultDto(
    val id: Long = 0L,
    val title: String = "",
    val year: String? = null,
    val genre: List<String> = emptyList(),
    val style: List<String> = emptyList(),
    val thumb: String? = null,
    @SerialName("cover_image") val coverImage: String? = null
)

/**
 * Optional token-gated Discogs metadata & artwork enricher (`api.discogs.com`).
 * Gracefully disabled when `DISCOGS_TOKEN` is absent in `local.properties` / Settings.
 * Respects `X-Discogs-Ratelimit-Remaining` (60 req/min authenticated).
 */
class DiscogsMetadataProvider(
    private val httpClient: HttpClient,
    private val tokenProvider: () -> String,
    private val baseUrl: String = "https://api.discogs.com",
    private val userAgent: String = MusicBrainzMetadataProvider.DEFAULT_USER_AGENT
) : MusicMetadataEnricher {

    override val source: ProviderSource = ProviderSource.DISCOGS

    private fun activeToken(): String? = tokenProvider().trim().takeIf { it.isNotEmpty() }

    override fun isConfigured(): Boolean = activeToken() != null

    override suspend fun enrichTrack(track: Track): AppResult<EnrichedTrackMetadata> {
        val token = activeToken()
            ?: return AppResult.Error(AppError.Unauthorized("Optional: configure DISCOGS_TOKEN to enable Discogs metadata."))
        val stripped = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val cleanTitle = parseTrackTitle(stripped).cleanDisplayTitle.ifBlank { track.displayTitle }
        val primaryArtist = SearchNormalizer.extractArtistCandidates(track.artistName).firstOrNull().orEmpty()
        val query = "$primaryArtist $cleanTitle".trim()
        if (query.isBlank()) return AppResult.Error(AppError.NotFound("Missing query metadata."))

        return try {
            val response = httpClient.get("$baseUrl/database/search") {
                header(HttpHeaders.UserAgent, userAgent)
                header(HttpHeaders.Authorization, "Discogs token=$token")
                parameter("q", query)
                parameter("type", "release")
                parameter("per_page", 5)
            }
            val remaining = response.headers["X-Discogs-Ratelimit-Remaining"]?.toIntOrNull()
            if (remaining != null && remaining <= 2) {
                MusifyLogger.w("Discogs", "Approaching Discogs rate limit (remaining=$remaining)")
            }
            if (response.status == HttpStatusCode.TooManyRequests) {
                return AppResult.Error(AppError.RateLimited("Discogs"))
            }
            if (response.status == HttpStatusCode.Unauthorized || response.status == HttpStatusCode.Forbidden) {
                return AppResult.Error(AppError.Unauthorized("Discogs token rejected."))
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(AppError.ProviderUnavailable("Discogs", "HTTP ${response.status.value}"))
            }
            val dto = MusifyJson.decodeFromString<DiscogsSearchResponse>(response.bodyAsText())
            val best = dto.results.firstOrNull { it.id > 0L && it.title.isNotBlank() }
                ?: return AppResult.Error(AppError.NotFound("No Discogs release match."))
            val art = if (!best.coverImage.isNullOrBlank() || !best.thumb.isNullOrBlank()) {
                ArtworkUrls(
                    small = best.thumb,
                    medium = best.coverImage ?: best.thumb,
                    large = best.coverImage ?: best.thumb
                )
            } else {
                null
            }
            AppResult.Success(
                EnrichedTrackMetadata(
                    source = ProviderSource.DISCOGS,
                    releaseId = best.id.toString(),
                    albumName = best.title.substringAfter(" - ", best.title).trim().takeIf { it.isNotBlank() },
                    releaseDate = best.year,
                    artwork = art,
                    genres = (best.genre + best.style).distinct().take(5)
                )
            )
        } catch (e: Throwable) {
            AppResult.Error(classifyNetworkError("Discogs", e))
        }
    }
}
