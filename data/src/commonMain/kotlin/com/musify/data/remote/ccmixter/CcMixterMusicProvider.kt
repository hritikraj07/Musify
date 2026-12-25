package com.musify.data.remote.ccmixter

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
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

@Serializable
data class CcMixterUploadDto(
    @SerialName("upload_id") val uploadId: Long = 0L,
    @SerialName("upload_name") val uploadName: String = "",
    @SerialName("file_page_url") val filePageUrl: String? = null,
    @SerialName("user_name") val userName: String = "",
    val files: List<CcMixterFileDto> = emptyList()
)

@Serializable
data class CcMixterFileDto(
    @SerialName("file_name") val fileName: String = "",
    @SerialName("download_url") val downloadUrl: String? = null,
    @SerialName("file_format_info") val formatInfo: CcMixterFormatInfoDto? = null
)

@Serializable
data class CcMixterFormatInfoDto(
    val ps: String? = null,
    val br: String? = null,
    @SerialName("default-ext") val defaultExt: String? = null,
    @SerialName("mime_type") val mimeType: String? = null
)

/**
 * Keyless Creative Commons full-length music provider via ccMixter (`ccmixter.org/api/query`).
 * Returns direct MP3 download/stream URLs (`dataview=links_dl`), exact playback length, and page link.
 */
class CcMixterMusicProvider(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://ccmixter.org/api/query"
) : SearchProvider, MetadataProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.CCMIXTER

    override fun capabilities(): ProviderCapabilities = ProviderCapabilities(
        source = ProviderSource.CCMIXTER,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = false,
        supportsAlbumSearch = false,
        supportsPlaylistSearch = false,
        supportsPopularCharts = false,
        supportsNewReleases = true,
        supportsRelatedTracks = false,
        supportsFullStreaming = true,
        notes = "Keyless Creative Commons full-length music & remixes."
    )

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> = safeCall {
        val raw = query.trim().ifBlank { if (category != SearchCategory.ALL) category.label else "instrumental" }
        val response = httpClient.get(baseUrl) {
            parameter("searchp", raw)
            parameter("limit", limit.coerceIn(1, 25))
            parameter("offset", offset.coerceAtLeast(0))
            parameter("format", "json")
            parameter("dataview", "links_dl")
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val body = response.bodyAsText().trim()
        if (!body.startsWith("[")) return@safeCall emptyList()
        val items = MusifyJson.decodeFromString<List<CcMixterUploadDto>>(body)
        items.mapNotNull { it.toDomain() }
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
        searchTracks(genre.orEmpty().ifBlank { "ambient" }, SearchCategory.ALL, 0, limit)

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> = safeCall {
        val response = httpClient.get(baseUrl) {
            parameter("sort", "date")
            parameter("ord", "desc")
            parameter("limit", limit.coerceIn(1, 20))
            parameter("format", "json")
            parameter("dataview", "links_dl")
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val body = response.bodyAsText().trim()
        if (!body.startsWith("[")) return@safeCall emptyList()
        val items = MusifyJson.decodeFromString<List<CcMixterUploadDto>>(body)
        items.mapNotNull { it.toDomain() }
    }

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> =
        AppResult.Success(emptyList())

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> =
        AppResult.Error(AppError.NotFound("Direct ccMixter ID lookup not implemented."))

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> =
        searchTracks(artistProviderId, SearchCategory.ALL, 0, limit)

    override suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist> =
        AppResult.Error(AppError.NotFound("ccMixter playlists unavailable."))

    override suspend fun fetchRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> =
        AppResult.Success(emptyList())

    override suspend fun resolveStreamUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String> {
        val url = track.streamUrl?.takeIf { it.isNotBlank() }
            ?: return AppResult.Error(AppError.StreamUnavailable("Missing ccMixter MP3 URL."))
        return AppResult.Success(url)
    }

    private fun CcMixterUploadDto.toDomain(): Track? {
        if (uploadId <= 0L || uploadName.isBlank()) return null
        val mp3 = files.firstOrNull { f ->
            val u = f.downloadUrl.orEmpty()
            u.isNotBlank() && (
                f.formatInfo?.defaultExt.equals("mp3", ignoreCase = true) ||
                    u.endsWith(".mp3", ignoreCase = true) ||
                    f.formatInfo?.mimeType?.contains("mpeg", ignoreCase = true) == true
                )
        } ?: return null
        val streamUrl = mp3.downloadUrl?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        val durMs = parseDurationMs(mp3.formatInfo?.ps)
        if (durMs in 1L..20_000L) return null
        val parsed = parseTrackTitle(uploadName)
        return Track(
            id = "ccmixter:$uploadId",
            providerId = uploadId.toString(),
            provider = ProviderSource.CCMIXTER,
            title = uploadName.trim(),
            displayTitle = parsed.cleanDisplayTitle.ifBlank { uploadName.trim() },
            versionTag = parsed.versionTag,
            artistId = "ccmixter_art:${userName.lowercase()}",
            artistName = userName.ifBlank { "ccMixter Artist" },
            durationMs = durMs,
            fullDurationMs = durMs.takeIf { it > 0L },
            streamUrl = streamUrl,
            isStreamable = true,
            isDownloadable = true,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            externalStoreUrl = filePageUrl,
            licenseUrl = "https://creativecommons.org/licenses/",
            quality = AudioQualityInfo(
                codec = "MP3",
                bitrateKbps = null,
                isVerified = true,
                label = "Full Track · CC MP3"
            )
        )
    }

    private fun parseDurationMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val parts = raw.trim().split(":")
        return when (parts.size) {
            2 -> {
                val m = parts[0].toLongOrNull() ?: return 0L
                val s = parts[1].toLongOrNull() ?: return 0L
                (m * 60L + s) * 1000L
            }
            3 -> {
                val h = parts[0].toLongOrNull() ?: return 0L
                val m = parts[1].toLongOrNull() ?: return 0L
                val s = parts[2].toLongOrNull() ?: return 0L
                (h * 3600L + m * 60L + s) * 1000L
            }
            else -> 0L
        }
    }

    private suspend inline fun <T> safeCall(crossinline block: suspend () -> T): AppResult<T> = try {
        AppResult.Success(block())
    } catch (e: Throwable) {
        AppResult.Error(classifyNetworkError("ccMixter", e))
    }
}
