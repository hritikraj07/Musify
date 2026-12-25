package com.musify.data.remote.jamendo

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.parseTrackTitle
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
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class JamendoResponse<T>(
    val headers: JamendoHeaders = JamendoHeaders(),
    val results: List<T> = emptyList()
)

@Serializable
data class JamendoHeaders(
    val status: String = "",
    val code: Int = 0,
    @SerialName("error_message") val errorMessage: String = ""
)

@Serializable
data class JamendoTrackDto(
    val id: String = "",
    val name: String = "",
    val duration: Int = 0,
    @SerialName("artist_id") val artistId: String = "",
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("album_id") val albumId: String? = null,
    @SerialName("album_name") val albumName: String? = null,
    @SerialName("album_image") val albumImage: String? = null,
    val image: String? = null,
    val audio: String? = null,
    @SerialName("audiodownload_allowed") val audioDownloadAllowed: Boolean = false,
    @SerialName("releasedate") val releaseDate: String? = null,
    @SerialName("license_ccurl") val licenseUrl: String? = null
)

@Serializable
data class JamendoArtistDto(
    val id: String = "",
    val name: String = "",
    val image: String? = null
)

@Serializable
data class JamendoAlbumDto(
    val id: String = "",
    val name: String = "",
    @SerialName("artist_id") val artistId: String = "",
    @SerialName("artist_name") val artistName: String = "",
    val image: String? = null,
    @SerialName("releasedate") val releaseDate: String? = null
)

@Serializable
data class JamendoPlaylistDto(
    val id: String = "",
    val name: String = "",
    @SerialName("user_name") val userName: String? = null
)

/**
 * Optional Jamendo v3.0 Creative Commons provider.
 * Requires a developer client_id configured via local.properties (JAMENDO_CLIENT_ID)
 * or entered in Settings -> Provider Credentials. Never hardcoded.
 */
class JamendoMusicProvider(
    private val httpClient: HttpClient,
    private val clientIdProvider: () -> String,
    private val baseUrl: String = "https://api.jamendo.com/v3.0"
) : SearchProvider, MetadataProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.JAMENDO

    private fun activeClientId(): String? = clientIdProvider().trim().takeIf { it.isNotEmpty() }

    override fun capabilities(): ProviderCapabilities {
        val configured = activeClientId() != null
        return ProviderCapabilities(
            source = ProviderSource.JAMENDO,
            isConfigured = configured,
            supportsTrackSearch = true,
            supportsArtistSearch = true,
            supportsAlbumSearch = true,
            supportsPlaylistSearch = true,
            supportsPopularCharts = true,
            supportsNewReleases = true,
            supportsRelatedTracks = false,
            supportsFullStreaming = true,
            notes = if (configured) {
                "Jamendo API v3.0 active (Creative Commons streaming)."
            } else {
                "Optional: configure JAMENDO_CLIENT_ID in local.properties or Settings to enable Jamendo."
            }
        )
    }

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("search", query)
            if (category != SearchCategory.ALL) {
                parameter("fuzzytags", category.label.lowercase())
            }
            parameter("offset", offset)
            parameter("limit", limit)
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        response.results.map { it.toDomain(cid) }
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> = withClientId { cid ->
        val response: JamendoResponse<JamendoArtistDto> = httpClient.get("$baseUrl/artists/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("namesearch", query)
            parameter("limit", limit)
        }.body()
        response.results.map {
            Artist(
                id = "jamendo_artist:${it.id}",
                providerId = it.id,
                provider = ProviderSource.JAMENDO,
                name = it.name,
                artwork = ArtworkUrls(small = it.image, medium = it.image, large = it.image)
            )
        }
    }

    override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> = withClientId { cid ->
        val response: JamendoResponse<JamendoAlbumDto> = httpClient.get("$baseUrl/albums/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("namesearch", query)
            parameter("limit", limit)
        }.body()
        response.results.map {
            Album(
                id = "jamendo_album:${it.id}",
                providerId = it.id,
                provider = ProviderSource.JAMENDO,
                title = it.name,
                artistId = it.artistId,
                artistName = it.artistName,
                artwork = ArtworkUrls(small = it.image, medium = it.image, large = it.image),
                releaseDate = it.releaseDate
            )
        }
    }

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> = withClientId { cid ->
        val response: JamendoResponse<JamendoPlaylistDto> = httpClient.get("$baseUrl/playlists/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("namesearch", query)
            parameter("limit", limit)
        }.body()
        response.results.map {
            Playlist(
                id = "jamendo_pl:${it.id}",
                providerId = it.id,
                provider = ProviderSource.JAMENDO,
                name = it.name,
                ownerName = it.userName ?: "Curator",
                isUserCreated = false
            )
        }
    }

    override suspend fun fetchSuggestions(query: String): AppResult<List<String>> =
        when (val res = searchTracks(query, SearchCategory.ALL, 0, 5)) {
            is AppResult.Success -> AppResult.Success(res.data.map { it.displayTitle }.distinct())
            is AppResult.Error -> res
        }

    override suspend fun fetchPopularTracks(genre: String?, limit: Int): AppResult<List<Track>> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("order", "popularity_week")
            if (!genre.isNullOrBlank()) {
                parameter("fuzzytags", genre.lowercase())
            }
            parameter("limit", limit)
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        response.results.map { it.toDomain(cid) }
    }

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("order", "releasedate_desc")
            parameter("limit", limit)
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        response.results.map { it.toDomain(cid) }
    }

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("id", providerId)
            parameter("include", "licenses")
        }.body()
        response.results.firstOrNull()?.toDomain(cid)
            ?: throw NoSuchElementException("Jamendo track $providerId not found")
    }

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("artist_id", artistProviderId)
            parameter("limit", limit)
            parameter("include", "licenses")
        }.body()
        response.results.map { it.toDomain(cid) }
    }

    override suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist> =
        AppResult.Error(AppError.NotFound("Playlist details lookup requires track sub-query on Jamendo."))

    override suspend fun fetchRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String> {
        val cid = activeClientId()
            ?: return AppResult.Error(AppError.Unauthorized("Jamendo client_id is not configured."))
        val format = when (qualityPreference) {
            AudioQualityPreference.STANDARD -> "mp31"
            AudioQualityPreference.HIGH_WHEN_AVAILABLE -> "mp32"
        }
        return AppResult.Success("$baseUrl/tracks/file?client_id=$cid&id=${track.providerId}&action=stream&audioformat=$format")
    }

    private fun JamendoTrackDto.toDomain(cid: String): Track {
        val parsed = parseTrackTitle(name)
        val art = image ?: albumImage
        return Track(
            id = "jamendo:$id",
            providerId = id,
            provider = ProviderSource.JAMENDO,
            title = name.trim(),
            displayTitle = parsed.cleanDisplayTitle,
            versionTag = parsed.versionTag,
            artistId = artistId,
            artistName = artistName.ifBlank { "Independent Artist" },
            albumId = albumId?.let { "jamendo_album:$it" },
            albumName = albumName,
            durationMs = duration.toLong() * 1000L,
            artwork = ArtworkUrls(small = art, medium = art, large = art),
            streamUrl = audio ?: "$baseUrl/tracks/file?client_id=$cid&id=$id&action=stream&audioformat=mp32",
            releaseDate = releaseDate,
            isStreamable = true,
            isDownloadable = audioDownloadAllowed,
            quality = AudioQualityInfo(
                codec = "MP3 VBR",
                bitrateKbps = null,
                isVerified = true,
                label = "MP3 VBR"
            ),
            licenseUrl = licenseUrl
        )
    }

    private suspend inline fun <T> withClientId(block: (String) -> T): AppResult<T> {
        val cid = activeClientId()
            ?: return AppResult.Error(AppError.Unauthorized("Jamendo client_id is not configured."))
        return try {
            AppResult.Success(block(cid))
        } catch (e: Throwable) {
            AppResult.Error(classifyNetworkError("Jamendo", e))
        }
    }
}
