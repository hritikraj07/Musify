package com.musify.data.remote.metabrainz

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.parseTrackTitle
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.RecommendationProvider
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
data class LbFreshReleasesEnvelope(
    val payload: LbFreshReleasesPayload = LbFreshReleasesPayload()
)

@Serializable
data class LbFreshReleasesPayload(
    val releases: List<LbFreshReleaseDto> = emptyList()
)

@Serializable
data class LbFreshReleaseDto(
    @SerialName("artist_credit_name") val artistCreditName: String = "",
    @SerialName("artist_mbids") val artistMbids: List<String> = emptyList(),
    @SerialName("caa_release_mbid") val caaReleaseMbid: String? = null,
    @SerialName("listen_count") val listenCount: Long = 0L,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("release_mbid") val releaseMbid: String = "",
    @SerialName("release_name") val releaseName: String = "",
    @SerialName("release_tags") val releaseTags: List<String> = emptyList()
)

@Serializable
data class LbTopRecordingDto(
    @SerialName("recording_mbid") val recordingMbid: String = "",
    @SerialName("recording_name") val recordingName: String = "",
    @SerialName("artist_name") val artistName: String = "",
    @SerialName("artist_mbids") val artistMbids: List<String> = emptyList(),
    @SerialName("release_name") val releaseName: String? = null,
    @SerialName("caa_release_mbid") val caaReleaseMbid: String? = null,
    val length: Long? = null,
    @SerialName("total_listen_count") val totalListenCount: Long = 0L
)

@Serializable
data class LbSimilarArtistDto(
    @SerialName("artist_mbid") val artistMbid: String = "",
    val score: Int = 0
)

/**
 * Open-source ListenBrainz public discovery client (no user token required for read endpoints):
 * - Fresh releases (`/1/explore/fresh-releases/`)
 * - Artist top recordings (`/1/popularity/top-recordings-for-artist/{mbid}`)
 * - Similar artists (`labs.api.listenbrainz.org/similar-artists/json`)
 *
 * Metadata-only discovery source (`supportsFullStream = false`); audio playback resolves
 * via authorized local/open/preview sources inside `AudioSourceResolverImpl`.
 */
class ListenBrainzDiscoveryProvider(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://api.listenbrainz.org/1",
    private val labsBaseUrl: String = "https://labs.api.listenbrainz.org",
    private val userAgent: String = MusicBrainzMetadataProvider.DEFAULT_USER_AGENT
) : RecommendationProvider {

    override val source: ProviderSource = ProviderSource.LISTENBRAINZ

    override suspend fun fetchFreshReleases(days: Int, limit: Int): AppResult<List<Track>> = try {
        val response = httpClient.get("$baseUrl/explore/fresh-releases/") {
            header(HttpHeaders.UserAgent, userAgent)
            parameter("days", days.coerceIn(1, 30))
            parameter("sort", "release_date")
            parameter("past", "true")
            parameter("future", "false")
        }
        if (response.status != HttpStatusCode.OK) {
            return AppResult.Error(AppError.ProviderUnavailable("ListenBrainz", "HTTP ${response.status.value}"))
        }
        val envelope = MusifyJson.decodeFromString<LbFreshReleasesEnvelope>(response.bodyAsText())
        val items = envelope.payload.releases
            .filter { it.releaseMbid.isNotBlank() && it.releaseName.isNotBlank() }
            .sortedByDescending { it.listenCount }
            .take(limit)
            .map { dto ->
                val parsed = parseTrackTitle(dto.releaseName)
                val art = dto.caaReleaseMbid?.takeIf { it.isNotBlank() }?.let { caaId ->
                    ArtworkUrls(
                        small = "https://coverartarchive.org/release/$caaId/front-250",
                        medium = "https://coverartarchive.org/release/$caaId/front-500",
                        large = "https://coverartarchive.org/release/$caaId/front-500"
                    )
                } ?: ArtworkUrls()
                Track(
                    id = "lb_rel:${dto.releaseMbid}",
                    providerId = dto.releaseMbid,
                    provider = ProviderSource.LISTENBRAINZ,
                    title = dto.releaseName,
                    displayTitle = parsed.cleanDisplayTitle.ifBlank { dto.releaseName },
                    versionTag = parsed.versionTag,
                    artistId = dto.artistMbids.firstOrNull().orEmpty(),
                    artistName = dto.artistCreditName.ifBlank { "Unknown Artist" },
                    albumName = dto.releaseName,
                    durationMs = 0L,
                    artwork = art,
                    streamUrl = null,
                    releaseDate = dto.releaseDate,
                    tags = dto.releaseTags.take(5),
                    playCount = dto.listenCount.takeIf { it > 0L },
                    isStreamable = true,
                    isDownloadable = false,
                    isPreviewOnly = false,
                    sourceType = TrackSourceType.STREAMING
                )
            }
        AppResult.Success(items)
    } catch (e: Throwable) {
        MusifyLogger.w("ListenBrainz", "Fresh releases failed: ${e.message}")
        AppResult.Error(classifyNetworkError("ListenBrainz", e))
    }

    override suspend fun fetchSimilarArtistMbids(artistMbid: String, limit: Int): AppResult<List<String>> {
        val clean = artistMbid.trim()
        if (clean.isEmpty()) return AppResult.Success(emptyList())
        return try {
            val response = httpClient.get("$labsBaseUrl/similar-artists/json") {
                header(HttpHeaders.UserAgent, userAgent)
                parameter("artist_mbid", clean)
                parameter("algorithm", DEFAULT_SIMILAR_ARTISTS_ALGO)
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(AppError.ProviderUnavailable("ListenBrainz Labs", "HTTP ${response.status.value}"))
            }
            val list = MusifyJson.decodeFromString<List<LbSimilarArtistDto>>(response.bodyAsText())
            AppResult.Success(
                list.sortedByDescending { it.score }
                    .mapNotNull { it.artistMbid.takeIf(String::isNotBlank) }
                    .take(limit)
            )
        } catch (e: Throwable) {
            AppResult.Error(classifyNetworkError("ListenBrainz Labs", e))
        }
    }

    override suspend fun fetchTopRecordingsForArtist(artistMbid: String, limit: Int): AppResult<List<Track>> {
        val clean = artistMbid.trim()
        if (clean.isEmpty()) return AppResult.Success(emptyList())
        return try {
            val response = httpClient.get("$baseUrl/popularity/top-recordings-for-artist/$clean") {
                header(HttpHeaders.UserAgent, userAgent)
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(AppError.ProviderUnavailable("ListenBrainz", "HTTP ${response.status.value}"))
            }
            val items = MusifyJson.decodeFromString<List<LbTopRecordingDto>>(response.bodyAsText())
            AppResult.Success(
                items.filter { it.recordingMbid.isNotBlank() && it.recordingName.isNotBlank() }
                    .take(limit)
                    .map { dto ->
                        val parsed = parseTrackTitle(dto.recordingName)
                        val art = dto.caaReleaseMbid?.takeIf { it.isNotBlank() }?.let { caaId ->
                            ArtworkUrls(
                                small = "https://coverartarchive.org/release/$caaId/front-250",
                                medium = "https://coverartarchive.org/release/$caaId/front-500",
                                large = "https://coverartarchive.org/release/$caaId/front-500"
                            )
                        } ?: ArtworkUrls()
                        Track(
                            id = "lb_rec:${dto.recordingMbid}",
                            providerId = dto.recordingMbid,
                            provider = ProviderSource.LISTENBRAINZ,
                            title = dto.recordingName,
                            displayTitle = parsed.cleanDisplayTitle.ifBlank { dto.recordingName },
                            versionTag = parsed.versionTag,
                            artistId = dto.artistMbids.firstOrNull().orEmpty(),
                            artistName = dto.artistName.ifBlank { "Unknown Artist" },
                            albumName = dto.releaseName,
                            durationMs = dto.length ?: 0L,
                            fullDurationMs = dto.length?.takeIf { it > 0L },
                            artwork = art,
                            streamUrl = null,
                            playCount = dto.totalListenCount.takeIf { it > 0L },
                            isStreamable = true,
                            isDownloadable = false,
                            isPreviewOnly = false,
                            sourceType = TrackSourceType.STREAMING
                        )
                    }
            )
        } catch (e: Throwable) {
            AppResult.Error(classifyNetworkError("ListenBrainz", e))
        }
    }

    private companion object {
        const val DEFAULT_SIMILAR_ARTISTS_ALGO =
            "session_based_days_7500_session_300_contribution_5_threshold_10_limit_100_filter_True_skip_30"
    }
}
