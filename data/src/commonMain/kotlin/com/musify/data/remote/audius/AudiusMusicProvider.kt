package com.musify.data.remote.audius

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.parseTrackTitle
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityInfo
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.provider.ArtworkProvider
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode

class AudiusMusicProvider(
    private val httpClient: HttpClient,
    private val apiKeyProvider: () -> String = { "" },
    private val baseUrl: String = "https://api.audius.co/v1"
) : SearchProvider, MetadataProvider, PlaybackStreamProvider, ArtworkProvider {

    override val source: ProviderSource = ProviderSource.AUDIUS

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        source = ProviderSource.AUDIUS,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = true,
        supportsAlbumSearch = true,
        supportsPlaylistSearch = true,
        supportsPopularCharts = true,
        supportsNewReleases = true,
        supportsRelatedTracks = true,
        supportsFullStreaming = true,
        notes = "Public Audius Discovery API (app_name=MUSIFY). Optional API key increases rate limits."
    )

    private fun buildStreamUrl(trackId: String): String {
        val key = apiKeyProvider().trim()
        return if (key.isNotEmpty()) {
            "$baseUrl/tracks/$trackId/stream?app_name=MUSIFY&api_key=$key"
        } else {
            "$baseUrl/tracks/$trackId/stream?app_name=MUSIFY"
        }
    }

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> = safeCall {
        val effectiveQuery = if (category == SearchCategory.ALL) query else "$query ${category.label}".trim()
        val response: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/tracks/search") {
            parameter("query", effectiveQuery)
            parameter("offset", offset)
            parameter("limit", limit)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data.filter { it.isStreamable && !it.isStreamGated }.map { it.toDomain() }
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> = safeCall {
        val response: AudiusListResponse<AudiusUserDto> = httpClient.get("$baseUrl/users/search") {
            parameter("query", query)
            parameter("limit", limit)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data.map { it.toDomain() }
    }

    override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> = safeCall {
        val response: AudiusListResponse<AudiusPlaylistDto> = httpClient.get("$baseUrl/playlists/search") {
            parameter("query", query)
            parameter("type", "album")
            parameter("limit", limit)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data.filter { it.isAlbum && !it.isPrivate && !it.isStreamGated }.map { it.toAlbum() }
    }

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> = safeCall {
        val response: AudiusListResponse<AudiusPlaylistDto> = httpClient.get("$baseUrl/playlists/search") {
            parameter("query", query)
            parameter("limit", limit)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data.filter { !it.isPrivate && !it.isStreamGated }.map { it.toPlaylist() }
    }

    override suspend fun fetchSuggestions(query: String): AppResult<List<String>> = safeCall {
        val response: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/tracks/search") {
            parameter("query", query)
            parameter("limit", 6)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data
            .flatMap { listOfNotNull(it.title.trim().takeIf(String::isNotBlank), it.user?.name?.trim()?.takeIf(String::isNotBlank)) }
            .distinctBy { it.lowercase() }
            .take(6)
    }

    override suspend fun fetchPopularTracks(genre: String?, limit: Int): AppResult<List<Track>> = safeCall {
        val response: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/tracks/trending") {
            parameter("time", "week")
            parameter("limit", limit)
            if (!genre.isNullOrBlank()) {
                parameter("genre", genre)
            }
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data.filter { it.isStreamable && !it.isStreamGated }.map { it.toDomain() }
    }

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> = safeCall {
        val response: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/tracks/trending/underground") {
            parameter("limit", limit)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data
            .filter { it.isStreamable && !it.isStreamGated }
            .sortedByDescending { it.releaseDate ?: it.createdAt ?: "" }
            .map { it.toDomain() }
    }

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> = safeCall {
        val response: AudiusListResponse<AudiusPlaylistDto> = httpClient.get("$baseUrl/playlists/trending") {
            parameter("time", "week")
            parameter("limit", limit)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data.filter { !it.isPrivate && !it.isStreamGated }.map { it.toPlaylist() }
    }

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> = safeCall {
        val response: AudiusSingleResponse<AudiusTrackDto> = httpClient.get("$baseUrl/tracks/$providerId") {
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        val dto = response.data ?: throw NoSuchElementException("Track $providerId not found")
        dto.toDomain()
    }

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> = safeCall {
        val response: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/users/$artistProviderId/tracks") {
            parameter("limit", limit)
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        response.data.filter { it.isStreamable && !it.isStreamGated }.map { it.toDomain() }
    }

    override suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist> = safeCall {
        val response: AudiusListResponse<AudiusPlaylistDto> = httpClient.get("$baseUrl/playlists/$playlistProviderId") {
            parameter("app_name", "MUSIFY")
            applyOptionalKey()
        }.body()
        val dto = response.data.firstOrNull()
            ?: throw NoSuchElementException("Playlist $playlistProviderId not found")
        dto.toPlaylist()
    }

    override suspend fun fetchRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> = safeCall {
        val primary = runCatching {
            val response: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/tracks/${track.providerId}/related") {
                parameter("limit", limit)
                parameter("app_name", "MUSIFY")
                applyOptionalKey()
            }.body()
            response.data
        }.getOrElse { emptyList() }

        val mapped = primary
            .filter { it.isStreamable && !it.isStreamGated && it.id != track.providerId }
            .map { it.toDomain() }
        if (mapped.size >= 4) {
            return@safeCall mapped
        }

        // Supplement with same artist or genre tracks if related endpoint returned few entries
        val artistExtra = if (track.artistId.isNotBlank()) {
            runCatching {
                val res: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/users/${track.artistId}/tracks") {
                    parameter("limit", 8)
                    parameter("app_name", "MUSIFY")
                    applyOptionalKey()
                }.body()
                res.data.filter { it.isStreamable && !it.isStreamGated && it.id != track.providerId }.map { it.toDomain() }
            }.getOrElse { emptyList() }
        } else {
            emptyList()
        }

        val genreExtra = if (!track.genre.isNullOrBlank()) {
            runCatching {
                val res: AudiusListResponse<AudiusTrackDto> = httpClient.get("$baseUrl/tracks/trending") {
                    parameter("genre", track.genre)
                    parameter("limit", 10)
                    parameter("app_name", "MUSIFY")
                    applyOptionalKey()
                }.body()
                res.data.filter { it.isStreamable && !it.isStreamGated && it.id != track.providerId }.map { it.toDomain() }
            }.getOrElse { emptyList() }
        } else {
            emptyList()
        }

        (mapped + artistExtra + genreExtra)
            .distinctBy { it.id }
            .take(limit)
    }

    override suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String> {
        if (!track.isStreamable) {
            return AppResult.Error(AppError.StreamUnavailable("This stream is currently unavailable."))
        }
        // Return the canonical API /stream endpoint (or fresh URL) so ExoPlayer's
        // HttpDataSource follows redirects directly with GET + byte-range headers
        // instead of burning a single-session signed node URL via Ktor HEAD.
        val canonicalEndpoint = buildStreamUrl(track.providerId)
        val url = track.streamUrl
            ?.takeIf { it.isNotBlank() && !it.contains("cidstream", ignoreCase = true) }
            ?: canonicalEndpoint
        return AppResult.Success(url)
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyOptionalKey() {
        val key = apiKeyProvider().trim()
        if (key.isNotEmpty()) {
            header("x-api-key", key)
        }
    }

    private fun AudiusTrackDto.toDomain(): Track {
        val isRemix = remixOf?.tracks?.isNotEmpty() == true
        val parsed = parseTrackTitle(title, explicitRemixFlag = isRemix)
        val parsedTags = tags
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()
        return Track(
            id = "audius:$id",
            providerId = id,
            provider = ProviderSource.AUDIUS,
            title = title.trim(),
            displayTitle = parsed.cleanDisplayTitle,
            versionTag = parsed.versionTag,
            artistId = user?.id.orEmpty(),
            artistName = user?.name?.trim()?.ifBlank { "Unknown Artist" } ?: "Unknown Artist",
            albumId = null,
            albumName = null,
            durationMs = duration.toLong() * 1000L,
            artwork = artwork.toArtworkUrls(),
            streamUrl = buildStreamUrl(id),
            genre = genre?.takeIf { it.isNotBlank() },
            mood = mood?.takeIf { it.isNotBlank() },
            releaseDate = releaseDate ?: createdAt,
            tags = parsedTags,
            playCount = playCount,
            favoriteCount = favoriteCount,
            isStreamable = isStreamable && !isStreamGated,
            isDownloadable = isStreamable && !isStreamGated && isDownloadable && !isDownloadGated,
            quality = AudioQualityInfo(
                codec = "HTTP Audio Stream",
                bitrateKbps = null,
                isVerified = false,
                label = "Audio Stream"
            )
        )
    }

    private fun AudiusUserDto.toDomain(): Artist = Artist(
        id = "audius_artist:$id",
        providerId = id,
        provider = ProviderSource.AUDIUS,
        name = name.trim().ifBlank { handle ?: "Unknown Artist" },
        handle = handle,
        artwork = profilePicture.toArtworkUrls(),
        isVerified = isVerified,
        followerCount = followerCount,
        trackCount = trackCount,
        bio = bio
    )

    private fun AudiusPlaylistDto.toAlbum(): Album {
        val mappedTracks = tracks.filter { it.isStreamable && !it.isStreamGated }.map {
            it.toDomain().copy(albumId = "audius_album:$id", albumName = playlistName)
        }
        return Album(
            id = "audius_album:$id",
            providerId = id,
            provider = ProviderSource.AUDIUS,
            title = playlistName.trim().ifBlank { "Untitled Album" },
            artistId = user?.id.orEmpty(),
            artistName = user?.name?.trim()?.ifBlank { "Unknown Artist" } ?: "Unknown Artist",
            artwork = artwork.toArtworkUrls(),
            releaseDate = releaseDate,
            trackCount = if (mappedTracks.isNotEmpty()) mappedTracks.size else trackCount,
            tracks = mappedTracks
        )
    }

    private fun AudiusPlaylistDto.toPlaylist(): Playlist {
        val mappedTracks = tracks.filter { it.isStreamable && !it.isStreamGated }.map { it.toDomain() }
        val trackArts = mappedTracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)
        return Playlist(
            id = "audius_pl:$id",
            providerId = id,
            provider = ProviderSource.AUDIUS,
            name = playlistName.trim().ifBlank { "Untitled Playlist" },
            description = description,
            ownerName = user?.name?.trim()?.ifBlank { "Creator" } ?: "Creator",
            isUserCreated = false,
            isAlbum = isAlbum,
            artwork = artwork.toArtworkUrls(),
            trackArtworkUrls = trackArts,
            trackCount = if (mappedTracks.isNotEmpty()) mappedTracks.size else trackCount,
            tracks = mappedTracks
        )
    }

    private fun AudiusArtworkDto?.toArtworkUrls(): ArtworkUrls = ArtworkUrls(
        small = this?.x150,
        medium = this?.x480,
        large = this?.x1000 ?: this?.x480 ?: this?.x150
    )

    private suspend inline fun <T> safeCall(block: () -> T): AppResult<T> {
        return try {
            AppResult.Success(block())
        } catch (e: ResponseException) {
            when (e.response.status) {
                HttpStatusCode.TooManyRequests -> AppResult.Error(AppError.RateLimited("Audius"))
                HttpStatusCode.NotFound -> AppResult.Error(AppError.NotFound("Audius item not found."))
                HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden ->
                    AppResult.Error(AppError.Unauthorized("Audius request was rejected."))
                else -> AppResult.Error(
                    AppError.ProviderUnavailable("Audius", "Audius returned HTTP ${e.response.status.value}")
                )
            }
        } catch (e: Throwable) {
            AppResult.Error(classifyNetworkError("Audius", e))
        }
    }
}

@kotlinx.serialization.Serializable
data class AudiusSingleResponse<T>(
    val data: T? = null
)

internal fun classifyNetworkError(providerName: String, error: Throwable): AppError {
    val msg = error.message.orEmpty()
    return if (
        msg.contains("Unable to resolve host", ignoreCase = true) ||
        msg.contains("UnknownHostException", ignoreCase = true) ||
        msg.contains("No address associated", ignoreCase = true) ||
        msg.contains("Failed to connect", ignoreCase = true) ||
        msg.contains("Network is unreachable", ignoreCase = true) ||
        msg.contains("SocketTimeout", ignoreCase = true) ||
        msg.contains("ConnectTimeout", ignoreCase = true)
    ) {
        AppError.NetworkUnavailable()
    } else {
        AppError.ProviderUnavailable(providerName, msg.ifBlank { "$providerName request failed." })
    }
}
