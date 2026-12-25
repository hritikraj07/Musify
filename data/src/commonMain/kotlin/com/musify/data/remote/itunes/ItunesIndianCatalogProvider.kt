package com.musify.data.remote.itunes

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.SearchNormalizer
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
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.Serializable

@Serializable
data class ItunesSearchResponse(
    val resultCount: Int = 0,
    val results: List<ItunesItemDto> = emptyList()
)

@Serializable
data class ItunesItemDto(
    val wrapperType: String? = null,
    val kind: String? = null,
    val artistId: Long? = null,
    val collectionId: Long? = null,
    val trackId: Long? = null,
    val artistName: String? = null,
    val collectionName: String? = null,
    val trackName: String? = null,
    val trackViewUrl: String? = null,
    val collectionViewUrl: String? = null,
    val previewUrl: String? = null,
    val artworkUrl60: String? = null,
    val artworkUrl100: String? = null,
    val releaseDate: String? = null,
    val trackTimeMillis: Long? = null,
    val primaryGenreName: String? = null,
    val trackCount: Int? = null,
    val isStreamable: Boolean? = null
)

/**
 * Official Apple iTunes Search API (country=IN) providing broad Indian (Hindi, Punjabi,
 * Tamil, Telugu, Malayalam, Kannada, Bengali, Marathi, Gujarati, Bhojpuri, Haryanvi, Urdu)
 * and international music metadata with legitimate 30-second promotional previews.
 *
 * Terms compliance:
 * - Streaming only (`isDownloadable = false`); never cached or downloaded offline.
 * - Attributed as "30s preview courtesy of iTunes" with direct store link (`trackViewUrl`).
 */
class ItunesIndianCatalogProvider(
    private val httpClient: HttpClient,
    private val countryCode: String = "IN",
    private val baseUrl: String = "https://itunes.apple.com"
) : SearchProvider, MetadataProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.ITUNES

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        source = ProviderSource.ITUNES,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = true,
        supportsAlbumSearch = true,
        supportsPlaylistSearch = false,
        supportsPopularCharts = false,
        supportsNewReleases = false,
        supportsRelatedTracks = true,
        supportsFullStreaming = false,
        notes = "Catalog metadata & 30-second promotional audio previews."
    )

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> = safeCall {
        val term = buildSearchTerm(query, category)
        val bodyText = httpClient.get("$baseUrl/search") {
            parameter("term", term)
            parameter("country", countryCode)
            parameter("media", "music")
            parameter("entity", "song")
            parameter("limit", limit)
            if (offset > 0) parameter("offset", offset)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        parsed.results
            .filter { it.trackId != null && !it.trackName.isNullOrBlank() && !it.previewUrl.isNullOrBlank() }
            .map { it.toTrack() }
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> = safeCall {
        val bodyText = httpClient.get("$baseUrl/search") {
            parameter("term", query)
            parameter("country", countryCode)
            parameter("media", "music")
            parameter("entity", "musicArtist")
            parameter("limit", limit)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        parsed.results
            .filter { it.artistId != null && !it.artistName.isNullOrBlank() }
            .map { dto ->
                Artist(
                    id = "itunes_artist:${dto.artistId}",
                    providerId = dto.artistId.toString(),
                    provider = ProviderSource.ITUNES,
                    name = dto.artistName.orEmpty(),
                    artwork = ArtworkUrls()
                )
            }
    }

    override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> = safeCall {
        val bodyText = httpClient.get("$baseUrl/search") {
            parameter("term", query)
            parameter("country", countryCode)
            parameter("media", "music")
            parameter("entity", "album")
            parameter("limit", limit)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        parsed.results
            .filter { it.collectionId != null && !it.collectionName.isNullOrBlank() }
            .map { dto ->
                Album(
                    id = "itunes_album:${dto.collectionId}",
                    providerId = dto.collectionId.toString(),
                    provider = ProviderSource.ITUNES,
                    title = dto.collectionName.orEmpty(),
                    artistId = dto.artistId?.toString().orEmpty(),
                    artistName = dto.artistName ?: "Various Artists",
                    artwork = dto.artworkUrl100.toItunesArtwork(),
                    releaseDate = dto.releaseDate,
                    trackCount = dto.trackCount ?: 0
                )
            }
    }

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchSuggestions(query: String): AppResult<List<String>> = safeCall {
        val bodyText = httpClient.get("$baseUrl/search") {
            parameter("term", query)
            parameter("country", countryCode)
            parameter("media", "music")
            parameter("entity", "song")
            parameter("limit", 5)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        parsed.results.mapNotNull { it.trackName?.trim() }.distinct().take(5)
    }

    override suspend fun fetchPopularTracks(genre: String?, limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> = safeCall {
        val bodyText = httpClient.get("$baseUrl/lookup") {
            parameter("id", providerId)
            parameter("country", countryCode)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        parsed.results.firstOrNull { it.trackId != null }?.toTrack()
            ?: throw NoSuchElementException("iTunes track $providerId not found")
    }

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> = safeCall {
        val bodyText = httpClient.get("$baseUrl/lookup") {
            parameter("id", artistProviderId)
            parameter("entity", "song")
            parameter("country", countryCode)
            parameter("limit", limit)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        parsed.results
            .filter { it.wrapperType == "track" && !it.previewUrl.isNullOrBlank() }
            .map { it.toTrack() }
    }

    override suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist> = safeCall {
        val bodyText = httpClient.get("$baseUrl/lookup") {
            parameter("id", playlistProviderId)
            parameter("entity", "song")
            parameter("country", countryCode)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        val collection = parsed.results.firstOrNull { it.wrapperType == "collection" }
        val tracks = parsed.results
            .filter { it.wrapperType == "track" && !it.previewUrl.isNullOrBlank() }
            .map { it.toTrack() }
        Playlist(
            id = "itunes_album:$playlistProviderId",
            providerId = playlistProviderId,
            provider = ProviderSource.ITUNES,
            name = collection?.collectionName ?: tracks.firstOrNull()?.albumName ?: "Album",
            ownerName = collection?.artistName ?: tracks.firstOrNull()?.artistName ?: "Artist",
            isAlbum = true,
            artwork = (collection?.artworkUrl100 ?: tracks.firstOrNull()?.artwork?.medium).toItunesArtwork(),
            trackArtworkUrls = tracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4),
            trackCount = tracks.size,
            tracks = tracks
        )
    }

    override suspend fun fetchRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> = safeCall {
        val primaryArtist = SearchNormalizer.extractArtistCandidates(track.artistName).firstOrNull()
            ?: track.artistName
        val term = "$primaryArtist ${track.genre.orEmpty()}".trim()
        val bodyText = httpClient.get("$baseUrl/search") {
            parameter("term", term)
            parameter("country", countryCode)
            parameter("media", "music")
            parameter("entity", "song")
            parameter("limit", limit + 4)
        }.bodyAsText()
        val parsed = MusifyJson.decodeFromString<ItunesSearchResponse>(bodyText)
        parsed.results
            .filter {
                it.trackId != null &&
                    it.trackId.toString() != track.providerId &&
                    !it.previewUrl.isNullOrBlank() &&
                    !it.trackName.equals(track.title, ignoreCase = true)
            }
            .map { it.toTrack() }
            .take(limit)
    }

    override suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String> {
        val url = track.streamUrl?.takeIf { it.isNotBlank() }
            ?: return AppResult.Error(AppError.StreamUnavailable("No preview URL available."))
        return AppResult.Success(url)
    }

    private fun buildSearchTerm(query: String, category: SearchCategory): String {
        val trimmed = query.trim()
        return when {
            trimmed.isEmpty() && category != SearchCategory.ALL -> "${category.label} hits"
            category == SearchCategory.ALL -> trimmed
            else -> "$trimmed ${category.label}".trim()
        }
    }

    private fun ItunesItemDto.toTrack(): Track {
        val rawTitle = trackName.orEmpty().trim()
        val parsed = parseTrackTitle(rawTitle)
        return Track(
            id = "itunes:${trackId}",
            providerId = trackId.toString(),
            provider = ProviderSource.ITUNES,
            title = rawTitle,
            displayTitle = parsed.cleanDisplayTitle,
            versionTag = parsed.versionTag,
            artistId = artistId?.toString().orEmpty(),
            artistName = artistName?.trim()?.ifBlank { "Unknown Artist" } ?: "Unknown Artist",
            albumId = collectionId?.let { "itunes_album:$it" },
            albumName = collectionName?.trim(),
            durationMs = 30_000L, // Actual length of preview stream (never misrepresent 30s as full 5:00 audio)
            fullDurationMs = (trackTimeMillis ?: 30_000L).coerceAtLeast(30_000L),
            artwork = artworkUrl100.toItunesArtwork(),
            streamUrl = previewUrl,
            genre = primaryGenreName,
            releaseDate = releaseDate,
            isStreamable = !previewUrl.isNullOrBlank(),
            isDownloadable = false, // Promotional previews are streaming-only per source terms
            isPreviewOnly = true,
            quality = AudioQualityInfo(
                codec = "AAC",
                bitrateKbps = 256,
                isVerified = false,
                label = "30-second preview"
            ),
            externalStoreUrl = trackViewUrl,
            attributionNote = "30-second preview"
        )
    }

    private fun String?.toItunesArtwork(): ArtworkUrls {
        val base = this?.takeIf { it.isNotBlank() } ?: return ArtworkUrls()
        val medium = base.replace("100x100bb", "300x300bb")
        val large = base.replace("100x100bb", "600x600bb")
        return ArtworkUrls(small = base, medium = medium, large = large)
    }

    private suspend inline fun <T> safeCall(block: () -> T): AppResult<T> = try {
        AppResult.Success(block())
    } catch (e: Throwable) {
        AppResult.Error(classifyNetworkError("iTunes", e))
    }
}
