package com.musify.data.remote.jamendo

import com.musify.core.logging.MusifyLogger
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
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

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
 * Jamendo API v3.0 Creative Commons provider.
 *
 * - Requires a registered developer `client_id` configured via `JAMENDO_CLIENT_ID` in `local.properties`
 *   (or Settings -> Provider Credentials). Never hardcoded or logged.
 * - Checks Jamendo's JSON `headers.status` / `headers.code` envelope (Jamendo returns HTTP 200 even on
 *   API errors such as invalid `client_id` code 5 or rate limits code 11/12).
 * - Prefers direct CDN MP3 `audio` URLs returned by `/tracks/` (avoiding exposing `client_id` in
 *   playback URLs) and enforces per-track `audiodownload_allowed`.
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
                "Configure JAMENDO_CLIENT_ID in local.properties or Settings to enable Jamendo."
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
            parameter("search", query.trim())
            if (category != SearchCategory.ALL) {
                parameter("fuzzytags", category.label.lowercase())
            }
            parameter("offset", offset.coerceAtLeast(0))
            parameter("limit", limit.coerceIn(1, 50))
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        val tracks = response.results.mapNotNull { it.toDomain() }
        MusifyLogger.i("JamendoProvider", "searchTracks returned ${tracks.size} playable tracks (raw=${response.results.size})")
        tracks
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> = withClientId { cid ->
        val response: JamendoResponse<JamendoArtistDto> = httpClient.get("$baseUrl/artists/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("namesearch", query.trim())
            parameter("limit", limit.coerceIn(1, 30))
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        response.results
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .map {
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
            parameter("namesearch", query.trim())
            parameter("limit", limit.coerceIn(1, 30))
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        response.results
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .map {
                Album(
                    id = "jamendo_album:${it.id}",
                    providerId = it.id,
                    provider = ProviderSource.JAMENDO,
                    title = it.name,
                    artistId = if (it.artistId.isNotBlank()) "jamendo_artist:${it.artistId}" else "jamendo_artist:unknown",
                    artistName = it.artistName.ifBlank { "Independent Artist" },
                    artwork = ArtworkUrls(small = it.image, medium = it.image, large = it.image),
                    releaseDate = it.releaseDate
                )
            }
    }

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> = withClientId { cid ->
        val response: JamendoResponse<JamendoPlaylistDto> = httpClient.get("$baseUrl/playlists/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("namesearch", query.trim())
            parameter("limit", limit.coerceIn(1, 30))
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        response.results
            .filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .map {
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
            parameter("limit", limit.coerceIn(1, 50))
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        response.results.mapNotNull { it.toDomain() }
    }

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("order", "releasedate_desc")
            parameter("limit", limit.coerceIn(1, 50))
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        response.results.mapNotNull { it.toDomain() }
    }

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("id", providerId)
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        response.results.firstOrNull()?.toDomain()
            ?: return AppResult.Error(AppError.NotFound("Jamendo track $providerId is unavailable."))
    }

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> = withClientId { cid ->
        val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
            parameter("client_id", cid)
            parameter("format", "json")
            parameter("artist_id", artistProviderId)
            parameter("limit", limit.coerceIn(1, 50))
            parameter("audioformat", "mp32")
            parameter("include", "licenses")
        }.body()
        checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
        response.results.mapNotNull { it.toDomain() }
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
            ?: return AppResult.Error(
                AppError.Unauthorized("Jamendo Client ID is missing. Add JAMENDO_CLIENT_ID in local.properties or Settings.")
            )
        // Prefer the direct CDN audio URL already returned by /tracks/ (avoids leaking client_id & extra redirects).
        val existing = track.streamUrl?.trim()
        if (isValidHttpAudioUrl(existing) && !existing!!.contains("/tracks/file", ignoreCase = true)) {
            return AppResult.Success(existing)
        }
        val format = when (qualityPreference) {
            AudioQualityPreference.STANDARD -> "mp31"
            AudioQualityPreference.HIGH_WHEN_AVAILABLE -> "mp32"
        }
        return try {
            val response: JamendoResponse<JamendoTrackDto> = httpClient.get("$baseUrl/tracks/") {
                parameter("client_id", cid)
                parameter("format", "json")
                parameter("id", track.providerId)
                parameter("audioformat", format)
                parameter("include", "licenses")
            }.body()
            checkHeadersOrThrow(response.headers)?.let { return AppResult.Error(it) }
            val dto = response.results.firstOrNull()
                ?: return AppResult.Error(AppError.NotFound("Jamendo track is no longer available."))
            val directAudio = dto.audio?.trim()
            if (isValidHttpAudioUrl(directAudio)) {
                AppResult.Success(directAudio!!)
            } else {
                AppResult.Error(AppError.StreamUnavailable("This Jamendo track does not expose a playable audio stream."))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SerializationException) {
            MusifyLogger.w("JamendoProvider", "Stream resolve returned invalid JSON: ${sanitizeMessage(se.message)}")
            AppResult.Error(AppError.ProviderUnavailable("Jamendo", "Invalid stream response from Jamendo."))
        } catch (re: ResponseException) {
            AppResult.Error(mapResponseError(re))
        } catch (e: Throwable) {
            MusifyLogger.w("JamendoProvider", "Stream resolve failed for track=${track.providerId}: ${sanitizeMessage(e.message)}")
            AppResult.Error(classifyNetworkError("Jamendo", e))
        }
    }

    private fun checkHeadersOrThrow(headers: JamendoHeaders): AppError? {
        if (!headers.status.equals("failed", ignoreCase = true) && headers.code == 0) {
            return null
        }
        val safeDetail = sanitizeMessage(headers.errorMessage)
        val err = when (headers.code) {
            5, 6, 7 -> AppError.Unauthorized(
                "Jamendo Client ID is invalid or inactive (code ${headers.code}). Check JAMENDO_CLIENT_ID."
            )
            11, 12 -> AppError.RateLimited("Jamendo")
            else -> AppError.ProviderUnavailable(
                "Jamendo",
                safeDetail.ifBlank { "Jamendo API returned error code ${headers.code}." }
            )
        }
        MusifyLogger.w("JamendoProvider", "API error status=${headers.status} code=${headers.code} msg=${safeDetail.ifBlank { "-" }}")
        return err
    }

    private fun mapResponseError(e: ResponseException): AppError = when (e.response.status) {
        HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden ->
            AppError.Unauthorized("Jamendo rejected the request (HTTP ${e.response.status.value}). Check JAMENDO_CLIENT_ID.")
        HttpStatusCode.TooManyRequests ->
            AppError.RateLimited("Jamendo")
        HttpStatusCode.NotFound ->
            AppError.NotFound("Jamendo content not found.")
        else ->
            AppError.ProviderUnavailable("Jamendo", "Jamendo returned HTTP ${e.response.status.value}.")
    }

    private fun JamendoTrackDto.toDomain(): Track? {
        if (id.isBlank() || name.isBlank()) return null
        val directAudio = audio?.trim()
        if (!isValidHttpAudioUrl(directAudio)) return null
        val parsed = parseTrackTitle(name)
        val art = (image?.takeIf { it.isNotBlank() } ?: albumImage?.takeIf { it.isNotBlank() })
        val durMs = duration.toLong().coerceAtLeast(0L) * 1000L
        return Track(
            id = "jamendo:$id",
            providerId = id,
            provider = ProviderSource.JAMENDO,
            title = name.trim(),
            displayTitle = parsed.cleanDisplayTitle.ifBlank { name.trim() },
            versionTag = parsed.versionTag,
            artistId = if (artistId.isNotBlank()) "jamendo_artist:$artistId" else "jamendo_artist:unknown",
            artistName = artistName.ifBlank { "Independent Artist" },
            albumId = albumId?.takeIf { it.isNotBlank() }?.let { "jamendo_album:$it" },
            albumName = albumName?.takeIf { it.isNotBlank() },
            durationMs = durMs,
            fullDurationMs = durMs.takeIf { it > 0L },
            artwork = ArtworkUrls(small = art, medium = art, large = art),
            streamUrl = directAudio,
            releaseDate = releaseDate?.takeIf { it.isNotBlank() },
            isStreamable = true,
            isDownloadable = audioDownloadAllowed,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            quality = AudioQualityInfo(
                codec = "MP3 VBR",
                bitrateKbps = null,
                isVerified = true,
                label = "Full Track · MP3"
            ),
            attributionNote = "Creative Commons · Jamendo",
            licenseUrl = licenseUrl?.takeIf { it.isNotBlank() }
        )
    }

    private fun isValidHttpAudioUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
    }

    private fun sanitizeMessage(raw: String?): String =
        raw.orEmpty()
            .replace(Regex("client_id=[^&\\s]+", RegexOption.IGNORE_CASE), "client_id=<redacted>")
            .take(180)

    private suspend inline fun <T> withClientId(block: (String) -> T): AppResult<T> {
        val cid = activeClientId()
            ?: return AppResult.Error(
                AppError.Unauthorized("Jamendo Client ID is missing. Add JAMENDO_CLIENT_ID in local.properties or Settings.")
            )
        return try {
            AppResult.Success(block(cid))
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SerializationException) {
            MusifyLogger.w("JamendoProvider", "Malformed JSON response: ${sanitizeMessage(se.message)}")
            AppResult.Error(AppError.ProviderUnavailable("Jamendo", "Invalid API response received from Jamendo."))
        } catch (re: ResponseException) {
            val mapped = mapResponseError(re)
            MusifyLogger.w("JamendoProvider", "HTTP failure: ${mapped.message}")
            AppResult.Error(mapped)
        } catch (e: Throwable) {
            val safe = sanitizeMessage(e.message)
            MusifyLogger.w("JamendoProvider", "Request failed: $safe")
            AppResult.Error(classifyNetworkError("Jamendo", Exception(safe)))
        }
    }
}
