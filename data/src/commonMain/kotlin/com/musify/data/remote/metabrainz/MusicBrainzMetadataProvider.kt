package com.musify.data.remote.metabrainz

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.parseTrackTitle
import com.musify.core.time.currentTimeMillis
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.provider.ArtworkProvider
import com.musify.domain.provider.EnrichedTrackMetadata
import com.musify.domain.provider.MusicMetadataEnricher
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

@Serializable
data class MbRecordingSearchResponse(
    val count: Int = 0,
    val recordings: List<MbRecordingDto> = emptyList()
)

@Serializable
data class MbRecordingDto(
    val id: String = "",
    val score: Int = 0,
    val title: String = "",
    val length: Long? = null,
    val isrcs: List<String> = emptyList(),
    @SerialName("artist-credit") val artistCredit: List<MbArtistCreditDto> = emptyList(),
    val releases: List<MbReleaseDto> = emptyList()
)

@Serializable
data class MbArtistCreditDto(
    val name: String = "",
    val artist: MbArtistDto? = null
)

@Serializable
data class MbArtistDto(
    val id: String = "",
    val name: String = "",
    val aliases: List<MbAliasDto> = emptyList()
)

@Serializable
data class MbAliasDto(
    val name: String = ""
)

@Serializable
data class MbReleaseDto(
    val id: String = "",
    val title: String = "",
    val date: String? = null
)

@Serializable
data class CaaResponseDto(
    val images: List<CaaImageDto> = emptyList()
)

@Serializable
data class CaaImageDto(
    val front: Boolean = false,
    val approved: Boolean = false,
    val image: String? = null,
    val thumbnails: CaaThumbnailsDto? = null
)

@Serializable
data class CaaThumbnailsDto(
    @SerialName("250") val x250: String? = null,
    @SerialName("500") val x500: String? = null,
    @SerialName("1200") val x1200: String? = null,
    val small: String? = null,
    val large: String? = null
)

/**
 * Open-source MusicBrainz (`ws/2`) + Cover Art Archive client providing CC0 core metadata:
 * recording MBID, canonical ISRC, exact recording length, release info, artist aliases,
 * and approved front cover artwork (`250`/`500`/`1200`).
 *
 * Strictly enforces MusicBrainz's 1 req/sec rate limit and mandatory meaningful `User-Agent`.
 */
class MusicBrainzMetadataProvider(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://musicbrainz.org/ws/2",
    private val caaBaseUrl: String = "https://coverartarchive.org",
    private val userAgent: String = DEFAULT_USER_AGENT
) : MusicMetadataEnricher, ArtworkProvider {

    override val source: ProviderSource = ProviderSource.MUSICBRAINZ

    private val rateLimitMutex = Mutex()
    private var lastMbRequestAtMs: Long = 0L

    @Volatile
    private var metadataCache: Map<String, EnrichedTrackMetadata> = emptyMap()

    @Volatile
    private var artworkCache: Map<String, ArtworkUrls> = emptyMap()

    override suspend fun enrichTrack(track: Track): AppResult<EnrichedTrackMetadata> {
        val stripped = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val cleanTitle = parseTrackTitle(stripped).cleanDisplayTitle.ifBlank { track.displayTitle }
        val primaryArtist = SearchNormalizer.extractArtistCandidates(track.artistName).firstOrNull().orEmpty()
        val cacheKey = "${SearchNormalizer.normalizeForSearch(cleanTitle)}|${SearchNormalizer.normalizeForSearch(primaryArtist)}"
        metadataCache[cacheKey]?.let { return AppResult.Success(it) }

        val luceneQuery = buildString {
            append("recording:\"")
            append(cleanTitle.replace("\"", ""))
            append("\"")
            if (primaryArtist.isNotBlank()) {
                append(" AND artist:\"")
                append(primaryArtist.replace("\"", ""))
                append("\"")
            }
        }

        return try {
            awaitRateLimitSlot()
            val response = httpClient.get("$baseUrl/recording") {
                header(HttpHeaders.UserAgent, userAgent)
                parameter("query", luceneQuery)
                parameter("fmt", "json")
                parameter("limit", 5)
            }
            if (response.status == HttpStatusCode.ServiceUnavailable || response.status == HttpStatusCode.TooManyRequests) {
                return AppResult.Error(AppError.RateLimited("MusicBrainz"))
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(AppError.ProviderUnavailable("MusicBrainz", "HTTP ${response.status.value}"))
            }
            val dto = MusifyJson.decodeFromString<MbRecordingSearchResponse>(response.bodyAsText())
            val best = dto.recordings
                .filter { it.score >= 70 && it.id.isNotBlank() }
                .maxByOrNull { rec ->
                    var s = rec.score
                    if (rec.isrcs.isNotEmpty()) s += 15
                    val expectedDur = track.fullDurationMs ?: track.durationMs
                    if (expectedDur >= 60_000L && rec.length != null && kotlin.math.abs(rec.length - expectedDur) <= 5_000L) {
                        s += 15
                    }
                    s
                } ?: return AppResult.Error(AppError.NotFound("No high-confidence MusicBrainz recording match."))

            val release = best.releases.firstOrNull()
            val aliases = best.artistCredit
                .flatMap { it.artist?.aliases.orEmpty() }
                .map { it.name.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(8)
            val art = if (release != null && release.id.isNotBlank() && track.artwork.bestForFullScreen() == null) {
                fetchArtworkForRelease(release.id).getOrNull()
            } else {
                null
            }

            val enriched = EnrichedTrackMetadata(
                source = ProviderSource.MUSICBRAINZ,
                recordingId = best.id,
                releaseId = release?.id,
                isrc = best.isrcs.firstOrNull()?.trim()?.uppercase(),
                albumName = release?.title?.takeIf { it.isNotBlank() },
                releaseDate = release?.date?.takeIf { it.isNotBlank() },
                durationMs = best.length?.takeIf { it > 0L },
                artwork = art,
                artistAliases = aliases
            )
            cacheMetadata(cacheKey, enriched)
            AppResult.Success(enriched)
        } catch (e: Throwable) {
            MusifyLogger.w("MusicBrainz", "Enrichment failed: ${e.message}")
            AppResult.Error(classifyNetworkError("MusicBrainz", e))
        }
    }

    override suspend fun fetchArtworkForRelease(releaseMbid: String): AppResult<ArtworkUrls> {
        val cleanId = releaseMbid.trim()
        if (cleanId.isEmpty()) return AppResult.Error(AppError.NotFound("Empty release MBID."))
        artworkCache[cleanId]?.let { return AppResult.Success(it) }

        return try {
            val response = httpClient.get("$caaBaseUrl/release/$cleanId") {
                header(HttpHeaders.UserAgent, userAgent)
            }
            if (response.status == HttpStatusCode.NotFound) {
                return AppResult.Error(AppError.NotFound("No cover art on Cover Art Archive."))
            }
            if (response.status == HttpStatusCode.ServiceUnavailable || response.status == HttpStatusCode.TooManyRequests) {
                return AppResult.Error(AppError.RateLimited("Cover Art Archive"))
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(AppError.ProviderUnavailable("Cover Art Archive", "HTTP ${response.status.value}"))
            }
            val dto = MusifyJson.decodeFromString<CaaResponseDto>(response.bodyAsText())
            val front = dto.images.firstOrNull { it.front && it.approved }
                ?: dto.images.firstOrNull { it.front }
                ?: dto.images.firstOrNull()
                ?: return AppResult.Error(AppError.NotFound("No images returned by Cover Art Archive."))

            val thumbs = front.thumbnails
            val urls = ArtworkUrls(
                small = (thumbs?.x250 ?: thumbs?.small ?: front.image)?.toHttps(),
                medium = (thumbs?.x500 ?: thumbs?.large ?: front.image)?.toHttps(),
                large = (thumbs?.x1200 ?: front.image ?: thumbs?.x500)?.toHttps()
            )
            cacheArtwork(cleanId, urls)
            AppResult.Success(urls)
        } catch (e: Throwable) {
            AppResult.Error(classifyNetworkError("Cover Art Archive", e))
        }
    }

    private suspend fun awaitRateLimitSlot() {
        rateLimitMutex.withLock {
            val now = currentTimeMillis()
            val elapsed = now - lastMbRequestAtMs
            if (elapsed < MIN_REQUEST_INTERVAL_MS) {
                delay(MIN_REQUEST_INTERVAL_MS - elapsed)
            }
            lastMbRequestAtMs = currentTimeMillis()
        }
    }

    private fun cacheMetadata(key: String, value: EnrichedTrackMetadata) {
        val next = metadataCache.toMutableMap()
        if (next.size >= MAX_CACHE_SIZE) next.keys.firstOrNull()?.let { next.remove(it) }
        next[key] = value
        metadataCache = next
    }

    private fun cacheArtwork(key: String, value: ArtworkUrls) {
        val next = artworkCache.toMutableMap()
        if (next.size >= MAX_CACHE_SIZE) next.keys.firstOrNull()?.let { next.remove(it) }
        next[key] = value
        artworkCache = next
    }

    private fun String.toHttps(): String =
        if (startsWith("http://coverartarchive.org", ignoreCase = true)) {
            replaceFirst("http://", "https://", ignoreCase = true)
        } else {
            this
        }

    companion object {
        const val DEFAULT_USER_AGENT = "MusifyAndroid/1.0.0 ( https://github.com/musify-app/musify )"
        private const val MIN_REQUEST_INTERVAL_MS = 1_100L
        private const val MAX_CACHE_SIZE = 128
    }
}
