package com.musify.data.remote.archive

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
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

@Serializable
data class ArchiveSearchResponse(
    val response: ArchiveSearchDocs = ArchiveSearchDocs()
)

@Serializable
data class ArchiveSearchDocs(
    val docs: List<ArchiveDocDto> = emptyList()
)

@Serializable
data class ArchiveDocDto(
    val identifier: String = "",
    val title: String? = null,
    val creator: JsonElement? = null
)

@Serializable
data class ArchiveMetadataResponse(
    val files: List<ArchiveFileDto> = emptyList(),
    val metadata: ArchiveMetadataInfo? = null
)

@Serializable
data class ArchiveMetadataInfo(
    val identifier: String? = null,
    val title: String? = null,
    val creator: JsonElement? = null,
    val date: String? = null
)

@Serializable
data class ArchiveFileDto(
    val name: String = "",
    val format: String? = null,
    val title: String? = null,
    val length: String? = null,
    val size: String? = null
)

/**
 * Keyless open-audio integration backed by Internet Archive music/concert collections
 * (`netlabels` / `etree` / `audio_music`), delivering legitimate full-length MP3/VBR streams.
 */
class InternetArchiveMusicProvider(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://archive.org"
) : SearchProvider, MetadataProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.ARCHIVE

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        source = ProviderSource.ARCHIVE,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = false,
        supportsAlbumSearch = false,
        supportsPlaylistSearch = false,
        supportsPopularCharts = false,
        supportsNewReleases = false,
        supportsRelatedTracks = false,
        supportsFullStreaming = true,
        notes = "Open music collections with full-length public domain and open-taping streams."
    )

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> = safeCall {
        val cleanQuery = query.trim().ifEmpty { category.label }
        val escaped = cleanQuery.replace("\"", "").replace("(", "").replace(")", "")
        val lucene = "mediatype:audio AND collection:(netlabels OR etree OR opensource_audio OR audio_music) AND format:\"VBR MP3\" AND ($escaped)"
        val rows = limit.coerceIn(1, 8)
        val searchRes: ArchiveSearchResponse = httpClient.get("$baseUrl/advancedsearch.php") {
            parameter("q", lucene)
            parameter("fl[]", "identifier")
            parameter("fl[]", "title")
            parameter("fl[]", "creator")
            parameter("rows", rows)
            parameter("page", (offset / rows) + 1)
            parameter("output", "json")
        }.body()

        val metadataResults = coroutineScope {
            searchRes.response.docs.take(5).map { doc ->
                async {
                    if (doc.identifier.isBlank()) null
                    else runCatching {
                        doc to httpClient.get("$baseUrl/metadata/${doc.identifier}").body<ArchiveMetadataResponse>()
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
        }

        val tracks = mutableListOf<Track>()
        for ((doc, meta) in metadataResults) {
            val mp3Files = meta.files.filter {
                it.name.endsWith(".mp3", ignoreCase = true) && !it.name.contains("_64kb", ignoreCase = true)
            }
            val artist = meta.metadata?.creator.extractText()
                ?: doc.creator.extractText()
                ?: "Open Archive Artist"
            val albumTitle = meta.metadata?.title ?: doc.title ?: doc.identifier
            val coverUrl = "$baseUrl/services/img/${doc.identifier}"

            for (file in mp3Files.take(3)) {
                val durSeconds = parseLengthSeconds(file.length)
                if (durSeconds in 1L..20L) continue
                val rawTitle = file.title?.takeIf { it.isNotBlank() }
                    ?: file.name.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ').trim()
                val parsed = parseTrackTitle(rawTitle)
                val encodedPath = file.name.split('/').joinToString("/") { part -> part.encodeURLPathPart() }
                tracks += Track(
                    id = "archive:${doc.identifier}::${file.name}",
                    providerId = "${doc.identifier}::${file.name}",
                    provider = ProviderSource.ARCHIVE,
                    title = rawTitle,
                    displayTitle = parsed.cleanDisplayTitle,
                    versionTag = parsed.versionTag,
                    artistId = artist.lowercase(),
                    artistName = artist,
                    albumId = doc.identifier,
                    albumName = albumTitle,
                    durationMs = durSeconds * 1000L,
                    artwork = ArtworkUrls(small = coverUrl, medium = coverUrl, large = coverUrl),
                    streamUrl = "$baseUrl/download/${doc.identifier}/$encodedPath",
                    releaseDate = meta.metadata?.date,
                    isStreamable = true,
                    isDownloadable = true,
                    isPreviewOnly = false,
                    quality = AudioQualityInfo(
                        codec = "MP3",
                        bitrateKbps = 192,
                        isVerified = false,
                        label = "Full Track · MP3"
                    )
                )
            }
        }
        tracks.take(limit)
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> =
        AppResult.Success(emptyList())

    override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> =
        AppResult.Success(emptyList())

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchSuggestions(query: String): AppResult<List<String>> =
        AppResult.Success(emptyList())

    override suspend fun fetchPopularTracks(genre: String?, limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> =
        AppResult.Error(AppError.NotFound("Direct archive item lookup not supported."))

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist> =
        AppResult.Error(AppError.NotFound("Archive playlist details unavailable."))

    override suspend fun fetchRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String> {
        val url = track.streamUrl?.takeIf { it.isNotBlank() }
            ?: return AppResult.Error(AppError.StreamUnavailable("Missing stream URL."))
        return AppResult.Success(url)
    }

    private fun parseLengthSeconds(raw: String?): Long {
        if (raw.isNullOrBlank()) return 180L
        if (raw.contains(":")) {
            val parts = raw.split(":")
            val min = parts.getOrNull(0)?.toLongOrNull() ?: 0L
            val sec = parts.getOrNull(1)?.toDoubleOrNull()?.toLong() ?: 0L
            return (min * 60L + sec).coerceAtLeast(30L)
        }
        return raw.toDoubleOrNull()?.toLong()?.coerceAtLeast(30L) ?: 180L
    }

    private fun JsonElement?.extractText(): String? {
        if (this == null) return null
        return when {
            this is JsonPrimitive -> content.takeIf { it.isNotBlank() }
            else -> runCatching { jsonArray.firstOrNull()?.toString()?.trim('"') }.getOrNull()
        }
    }

    private suspend inline fun <T> safeCall(crossinline block: suspend () -> T): AppResult<T> = try {
        AppResult.Success(block())
    } catch (e: Throwable) {
        AppResult.Error(classifyNetworkError("Archive", e))
    }
}
