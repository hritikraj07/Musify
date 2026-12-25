package com.musify.data.remote.custom

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityInfo
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable

@Serializable
data class CustomCatalogSearchResponseDto(
    val results: List<CustomCatalogTrackDto> = emptyList(),
    val items: List<CustomCatalogTrackDto> = emptyList(),
    val data: List<CustomCatalogTrackDto> = emptyList()
)

@Serializable
data class CustomCatalogTrackDto(
    val id: String = "",
    val title: String = "",
    val name: String = "",
    val artist: String = "",
    val album: String? = null,
    val durationMs: Long? = null,
    val durationSec: Long? = null,
    val artworkUrl: String? = null,
    val streamUrl: String = "",
    val codec: String? = null,
    val bitrateKbps: Int? = null,
    val language: String? = null
)

/**
 * Clean, opt-in adapter for a user-owned or licensed audio streaming backend configured via
 * `AUDIO_API_BASE_URL` in `local.properties`. Disabled gracefully when blank.
 *
 * Expected search contract: `GET {baseUrl}/search?q={query}` returning `{ "results": [ ... ] }`
 * (also tolerates `items` or `data` array keys) with direct `https://` audio `streamUrl`s.
 */
class AuthorizedCustomCatalogProvider(
    private val httpClient: HttpClient,
    private val baseUrlProvider: () -> String
) : SearchProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.CUSTOM_CATALOG

    private fun normalizedBaseUrl(): String? =
        baseUrlProvider().trim().trimEnd('/').takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        }

    fun isConfigured(): Boolean = normalizedBaseUrl() != null

    override fun capabilities(): ProviderCapabilities {
        val configured = isConfigured()
        return ProviderCapabilities(
            source = ProviderSource.CUSTOM_CATALOG,
            isConfigured = configured,
            supportsTrackSearch = configured,
            supportsArtistSearch = false,
            supportsAlbumSearch = false,
            supportsPlaylistSearch = false,
            supportsPopularCharts = false,
            supportsNewReleases = false,
            supportsRelatedTracks = false,
            supportsFullStreaming = configured,
            notes = if (configured) {
                "Configured authorized custom audio backend active."
            } else {
                "Set AUDIO_API_BASE_URL in local.properties to connect an authorized custom streaming backend."
            }
        )
    }

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> {
        val base = normalizedBaseUrl() ?: return AppResult.Success(emptyList())
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return AppResult.Success(emptyList())

        return try {
            val response = httpClient.get("$base/search") {
                parameter("q", trimmed)
                parameter("limit", limit.coerceIn(1, 30))
                parameter("offset", offset.coerceAtLeast(0))
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(
                    AppError.ProviderUnavailable("Streaming", "Custom catalog returned HTTP ${response.status.value}.")
                )
            }
            val dto = MusifyJson.decodeFromString<CustomCatalogSearchResponseDto>(response.bodyAsText())
            val rawItems = dto.results.ifEmpty { dto.items }.ifEmpty { dto.data }
            val tracks = rawItems.mapNotNull { it.toDomainTrack() }
            AppResult.Success(tracks)
        } catch (t: Throwable) {
            MusifyLogger.w("AuthorizedCustomCatalog", "Search failed: ${t.message}")
            AppResult.Error(classifyNetworkError("Streaming", t))
        }
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> =
        AppResult.Success(emptyList())

    override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> =
        AppResult.Success(emptyList())

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchSuggestions(query: String): AppResult<List<String>> =
        AppResult.Success(emptyList())

    override suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String> {
        val direct = track.streamUrl?.trim()
        if (!direct.isNullOrBlank() &&
            (direct.startsWith("https://", ignoreCase = true) || direct.startsWith("http://", ignoreCase = true))
        ) {
            return AppResult.Success(direct)
        }
        val query = "${track.displayTitle} ${track.artistName}".trim()
        val search = searchTracks(query, limit = 5)
        val matched = (search as? AppResult.Success)?.data
            ?.firstOrNull { !it.streamUrl.isNullOrBlank() }
            ?.streamUrl
            ?: return AppResult.Error(AppError.StreamUnavailable("No direct audio stream found for this track."))
        return AppResult.Success(matched)
    }

    private fun CustomCatalogTrackDto.toDomainTrack(): Track? {
        val directUrl = streamUrl.trim()
        if (!(directUrl.startsWith("https://", ignoreCase = true) || directUrl.startsWith("http://", ignoreCase = true))) {
            return null
        }
        val rawTitle = title.ifBlank { name }.trim().ifBlank { return null }
        val trackId = id.trim().ifBlank { "${rawTitle}_${artist}".lowercase().replace(Regex("[^a-z0-9]+"), "_") }
        val parsed = parseTrackTitle(rawTitle)
        val durMs = durationMs ?: ((durationSec ?: 0L) * 1000L)
        val qualityLabel = when {
            bitrateKbps != null && !codec.isNullOrBlank() -> "Full Track · ${codec.uppercase()} ${bitrateKbps}kbps"
            bitrateKbps != null -> "Full Track · ${bitrateKbps}kbps"
            else -> "Full Track · Streaming"
        }
        return Track(
            id = "custom:$trackId",
            providerId = trackId,
            provider = ProviderSource.CUSTOM_CATALOG,
            title = rawTitle,
            displayTitle = parsed.cleanDisplayTitle.ifBlank { rawTitle },
            versionTag = parsed.versionTag,
            artistId = "custom_artist:${artist.lowercase().replace(Regex("[^a-z0-9]+"), "_")}",
            artistName = artist.trim().ifBlank { "Unknown Artist" },
            albumName = album?.trim()?.takeIf { it.isNotEmpty() },
            durationMs = durMs,
            fullDurationMs = durMs.takeIf { it > 0L },
            artwork = ArtworkUrls(small = artworkUrl, medium = artworkUrl, large = artworkUrl),
            streamUrl = directUrl,
            isStreamable = true,
            isDownloadable = true,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            quality = AudioQualityInfo(
                codec = codec ?: "Audio",
                bitrateKbps = bitrateKbps,
                isVerified = true,
                label = qualityLabel
            ),
            language = language
        )
    }
}
