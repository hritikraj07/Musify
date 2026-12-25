package com.musify.data.remote.freetouse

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
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class FreeToUseEnvelope<T>(
    val ok: Boolean = false,
    val data: T? = null
)

@Serializable
data class FreeToUseTrackDto(
    val id: String = "",
    val title: String = "",
    val duration: Double = 0.0,
    @SerialName("release_date") val releaseDate: String? = null,
    val plays: Long = 0L,
    val likes: Long = 0L,
    val genre: String? = null,
    val lyrics: String? = null,
    @SerialName("is_premium") val isPremium: Boolean = false,
    @SerialName("record_label") val recordLabel: String? = null,
    val artists: List<JsonArray> = emptyList(),
    val categories: List<JsonArray> = emptyList(),
    val tags: List<JsonElement> = emptyList(),
    val thumbnails: FreeToUseThumbnailsDto? = null,
    val files: FreeToUseFilesDto? = null
)

@Serializable
data class FreeToUseThumbnailsDto(
    val sm: String? = null,
    val md: String? = null,
    val lg: String? = null,
    val xl: String? = null
)

@Serializable
data class FreeToUseFilesDto(
    val mp3: String? = null
)

/**
 * Official keyless Free To Use public API (`https://api.freetouse.com/v3`).
 * Provides 1,687+ royalty-free, full-length MP3 tracks by real independent artists with
 * WebP cover artwork, real play/like counts, related tracks, and direct download permission.
 */
class FreeToUseMusicProvider(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://api.freetouse.com/v3"
) : SearchProvider, MetadataProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.FREETOUSE

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        source = ProviderSource.FREETOUSE,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = true,
        supportsAlbumSearch = false,
        supportsPlaylistSearch = false,
        supportsPopularCharts = true,
        supportsNewReleases = true,
        supportsRelatedTracks = true,
        supportsFullStreaming = true,
        notes = "Keyless royalty-free full-length MP3 catalog with WebP artwork."
    )

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> = safeCall {
        val cleanQuery = if (query.isBlank() && category != SearchCategory.ALL) category.label else query.trim()
        val response = httpClient.get("$baseUrl/music/tracks/search") {
            parameter("query", cleanQuery)
            parameter("limit", limit.coerceIn(1, 50))
            parameter("offset", offset.coerceAtLeast(0))
            parameter("order", "plays")
            parameter("sort", "desc")
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val env = MusifyJson.decodeFromString<FreeToUseEnvelope<List<FreeToUseTrackDto>>>(response.bodyAsText())
        env.data.orEmpty()
            .filter { !it.isPremium && it.id.isNotBlank() && !it.files?.mp3.isNullOrBlank() }
            .map { it.toDomain() }
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> = safeCall {
        val res = searchTracks(query, SearchCategory.ALL, 0, limit * 2).getOrNull().orEmpty()
        res.distinctBy { it.artistId.ifBlank { it.artistName.lowercase() } }
            .take(limit)
            .map { t ->
                Artist(
                    id = "ftu_artist:${t.artistId.ifBlank { t.artistName.lowercase() }}",
                    providerId = t.artistId,
                    provider = ProviderSource.FREETOUSE,
                    name = t.artistName,
                    artwork = t.artwork
                )
            }
    }

    override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> =
        AppResult.Success(emptyList())

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchSuggestions(query: String): AppResult<List<String>> =
        when (val res = searchTracks(query, SearchCategory.ALL, 0, 5)) {
            is AppResult.Success -> AppResult.Success(res.data.map { it.displayTitle }.distinct())
            is AppResult.Error -> res
        }

    override suspend fun fetchPopularTracks(genre: String?, limit: Int): AppResult<List<Track>> = safeCall {
        val path = if (!genre.isNullOrBlank()) "$baseUrl/music/tracks/search" else "$baseUrl/music/tracks/all"
        val response = httpClient.get(path) {
            if (!genre.isNullOrBlank()) parameter("query", genre)
            parameter("limit", limit.coerceIn(1, 50))
            parameter("order", "plays")
            parameter("sort", "desc")
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val env = MusifyJson.decodeFromString<FreeToUseEnvelope<List<FreeToUseTrackDto>>>(response.bodyAsText())
        env.data.orEmpty()
            .filter { !it.isPremium && it.id.isNotBlank() && !it.files?.mp3.isNullOrBlank() }
            .map { it.toDomain() }
    }

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> = safeCall {
        val response = httpClient.get("$baseUrl/music/tracks/all") {
            parameter("limit", limit.coerceIn(1, 50))
            parameter("order", "release_date")
            parameter("sort", "desc")
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val env = MusifyJson.decodeFromString<FreeToUseEnvelope<List<FreeToUseTrackDto>>>(response.bodyAsText())
        env.data.orEmpty()
            .filter { !it.isPremium && it.id.isNotBlank() && !it.files?.mp3.isNullOrBlank() }
            .map { it.toDomain() }
    }

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> = safeCall {
        val response = httpClient.get("$baseUrl/music/tracks/$providerId")
        val env = MusifyJson.decodeFromString<FreeToUseEnvelope<FreeToUseTrackDto>>(response.bodyAsText())
        env.data?.takeIf { !it.isPremium && !it.files?.mp3.isNullOrBlank() }?.toDomain()
            ?: throw NoSuchElementException("FreeToUse track $providerId not found")
    }

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> = safeCall {
        val response = httpClient.get("$baseUrl/music/artists/$artistProviderId/tracks") {
            parameter("limit", limit.coerceIn(1, 50))
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val env = MusifyJson.decodeFromString<FreeToUseEnvelope<List<FreeToUseTrackDto>>>(response.bodyAsText())
        env.data.orEmpty()
            .filter { !it.isPremium && !it.files?.mp3.isNullOrBlank() }
            .map { it.toDomain() }
    }

    override suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist> =
        AppResult.Error(AppError.NotFound("FreeToUse playlists are not exposed via this API."))

    override suspend fun fetchRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> {
        if (track.provider != ProviderSource.FREETOUSE) return AppResult.Success(emptyList())
        return safeCall {
            val response = httpClient.get("$baseUrl/music/tracks/${track.providerId}/related") {
                parameter("limit", limit.coerceIn(1, 30))
            }
            if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
            val env = MusifyJson.decodeFromString<FreeToUseEnvelope<List<FreeToUseTrackDto>>>(response.bodyAsText())
            env.data.orEmpty()
                .filter { !it.isPremium && !it.files?.mp3.isNullOrBlank() && it.id != track.providerId }
                .map { it.toDomain() }
        }
    }

    override suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String> {
        val url = track.streamUrl?.takeIf { it.isNotBlank() }
            ?: return AppResult.Error(AppError.StreamUnavailable("Missing FreeToUse MP3 stream URL."))
        return AppResult.Success(url)
    }

    private fun FreeToUseTrackDto.toDomain(): Track {
        val primaryArtistObj = artists.firstOrNull()?.getOrNull(1)?.let { runCatching { it.jsonObject }.getOrNull() }
        val artistId = primaryArtistObj.stringField("id").orEmpty()
        val artistName = artists.mapNotNull { arr ->
            arr.getOrNull(1)?.let { runCatching { it.jsonObject.stringField("name") }.getOrNull() }
        }.filter { it.isNotBlank() }.joinToString(", ").ifBlank { "Independent Artist" }

        val categoryNames = categories.mapNotNull { arr ->
            arr.getOrNull(1)?.let { runCatching { it.jsonObject.stringField("name") }.getOrNull() }
        }.filter { it.isNotBlank() }

        val tagNames = tags.mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull?.takeIf { it.isNotBlank() }
                is JsonArray -> el.getOrNull(1)?.let { second ->
                    runCatching { second.jsonPrimitive.contentOrNull ?: second.jsonObject.stringField("name") }.getOrNull()
                }?.takeIf { it.isNotBlank() }
                is JsonObject -> el.stringField("name")?.takeIf { it.isNotBlank() }
            }
        }

        val parsed = parseTrackTitle(title)
        val durMs = (duration * 1000.0).toLong().coerceAtLeast(0L)
        return Track(
            id = "ftu:$id",
            providerId = id,
            provider = ProviderSource.FREETOUSE,
            title = title.trim(),
            displayTitle = parsed.cleanDisplayTitle.ifBlank { title.trim() },
            versionTag = parsed.versionTag,
            artistId = artistId,
            artistName = artistName,
            durationMs = durMs,
            fullDurationMs = durMs.takeIf { it > 0L },
            artwork = ArtworkUrls(
                small = thumbnails?.sm,
                medium = thumbnails?.md ?: thumbnails?.lg,
                large = thumbnails?.xl ?: thumbnails?.lg ?: thumbnails?.md
            ),
            streamUrl = files?.mp3,
            genre = genre?.takeIf { it.isNotBlank() },
            mood = categoryNames.firstOrNull(),
            releaseDate = releaseDate,
            tags = (tagNames + categoryNames).distinct(),
            playCount = plays.takeIf { it > 0L },
            favoriteCount = likes.takeIf { it > 0L },
            isStreamable = !files?.mp3.isNullOrBlank(),
            isDownloadable = true,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            quality = AudioQualityInfo(
                codec = "MP3",
                bitrateKbps = null,
                isVerified = true,
                label = "Full Track · MP3"
            ),
            licenseUrl = "https://freetouse.com/license"
        )
    }

    private fun JsonObject?.stringField(name: String): String? =
        this?.get(name)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }

    private suspend inline fun <T> safeCall(crossinline block: suspend () -> T): AppResult<T> = try {
        AppResult.Success(block())
    } catch (e: Throwable) {
        AppResult.Error(classifyNetworkError("FreeToUse", e))
    }
}
