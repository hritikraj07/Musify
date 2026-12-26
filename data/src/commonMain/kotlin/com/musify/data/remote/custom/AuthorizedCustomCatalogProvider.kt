package com.musify.data.remote.custom

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.parseTrackTitle
import com.musify.core.time.currentTimeMillis
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.Album
import com.musify.domain.model.Artist
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityInfo
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.DownloadEligibility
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
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.concurrent.Volatile

@Serializable
data class CustomCatalogSearchResponseDto(
    val results: List<CustomCatalogTrackDto> = emptyList(),
    val items: List<CustomCatalogTrackDto> = emptyList(),
    val data: List<CustomCatalogTrackDto> = emptyList(),
    val total: Int? = null,
    val hasMore: Boolean? = null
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
    val language: String? = null,
    val isrc: String? = null,
    val isDownloadable: Boolean? = null,
    val isPreviewOnly: Boolean = false,
    val expiresAtMs: Long? = null
)

@Serializable
data class CustomCatalogResolveResponseDto(
    val id: String? = null,
    val streamUrl: String = "",
    val expiresAtMs: Long? = null,
    val isDownloadable: Boolean? = null,
    val isPreviewOnly: Boolean? = null,
    val durationMs: Long? = null,
    val durationSec: Long? = null,
    val codec: String? = null,
    val bitrateKbps: Int? = null
)

/**
 * Clean, opt-in adapter for a user-owned or licensed audio streaming backend configured via
 * `AUDIO_API_BASE_URL` (and optional `AUDIO_API_KEY` Bearer token) in `local.properties`.
 * Disabled gracefully when blank.
 *
 * Expected contracts:
 * - Search: `GET {baseUrl}/search?q={query}&limit={n}&offset={offset}` returning
 *   `{ "results": [...], "total": n, "hasMore": bool }` (also tolerates `items` or `data`).
 * - Refresh: `GET {baseUrl}/resolve?id={providerTrackId}` returning
 *   `{ "id": "...", "streamUrl": "https://...", "expiresAtMs": 1234567890000 }`.
 *
 * Security & licensing defaults:
 * - Missing `isDownloadable` defaults strictly to `false`.
 * - Preview-only responses or known preview URL hosts are never marked full-track or downloadable.
 * - API keys are never logged or embedded in source code.
 */
class AuthorizedCustomCatalogProvider(
    private val httpClient: HttpClient,
    private val baseUrlProvider: () -> String,
    private val apiKeyProvider: () -> String = { "" },
    private val clockMs: () -> Long = { currentTimeMillis() }
) : SearchProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.CUSTOM_CATALOG

    // Lock-free per-track cooldown to prevent tight /resolve retry loops on 401/403/404/invalid payloads.
    @Volatile
    private var failedRefreshAtMs: Map<String, Long> = emptyMap()

    private fun normalizedBaseUrl(): String? =
        baseUrlProvider().trim().trimEnd('/').takeIf { isHttpUrl(it) }

    private fun normalizedApiKey(): String? =
        apiKeyProvider().trim().takeIf { it.isNotEmpty() }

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
                "Set AUDIO_API_BASE_URL (and optional AUDIO_API_KEY) in local.properties to connect an authorized custom streaming backend."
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
                normalizedApiKey()?.let { token ->
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(mapHttpError(response))
            }
            val dto = MusifyJson.decodeFromString<CustomCatalogSearchResponseDto>(response.bodyAsText())
            val rawItems = dto.results.ifEmpty { dto.items }.ifEmpty { dto.data }
            val tracks = rawItems.mapNotNull { it.toDomainTrack(base) }
            AppResult.Success(tracks)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SerializationException) {
            MusifyLogger.w("AuthorizedCustomCatalog", "Search returned malformed JSON: ${se.message}")
            AppResult.Error(AppError.ProviderUnavailable("Streaming", "Malformed search response from custom catalog."))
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
        val expiresAt = track.streamExpiresAtMs
        val isExpired = expiresAt != null && expiresAt <= clockMs() + DownloadEligibility.STREAM_EXPIRY_LEEWAY_MS
        if (!direct.isNullOrBlank() && isHttpUrl(direct) && !isExpired) {
            return AppResult.Success(direct)
        }
        val providerTrackId = track.providerId.ifBlank { track.id.removePrefix("custom:") }.trim()
        return when (val refreshed = resolveAuthorizedStream(providerTrackId)) {
            is AppResult.Success -> AppResult.Success(refreshed.data.streamUrl)
            is AppResult.Error -> refreshed
        }
    }

    /**
     * Calls `GET {baseUrl}/resolve?id={providerTrackId}` to refresh an expiring or missing stream URL
     * without ever substituting a different track via fuzzy search.
     */
    suspend fun resolveAuthorizedStream(providerTrackId: String): AppResult<CustomCatalogResolveResponseDto> {
        val base = normalizedBaseUrl()
            ?: return AppResult.Error(AppError.StreamUnavailable("Custom catalog backend is not configured."))
        val trackId = providerTrackId.trim()
        if (trackId.isEmpty()) {
            return AppResult.Error(AppError.ValidationError("Missing provider track ID for stream refresh."))
        }
        if (isRefreshCoolingDown(trackId)) {
            return AppResult.Error(AppError.StreamUnavailable("Stream refresh recently failed; waiting before retrying."))
        }

        return try {
            val response = httpClient.get("$base/resolve") {
                parameter("id", trackId)
                normalizedApiKey()?.let { token ->
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
            }
            if (response.status != HttpStatusCode.OK) {
                val mapped = mapHttpError(response)
                if (mapped !is AppError.RateLimited) {
                    recordFailedRefresh(trackId)
                }
                return AppResult.Error(mapped)
            }
            val raw = MusifyJson.decodeFromString<CustomCatalogResolveResponseDto>(response.bodyAsText())
            val returnedId = raw.id?.trim().orEmpty()
            if (returnedId.isNotEmpty() && returnedId != trackId) {
                recordFailedRefresh(trackId)
                MusifyLogger.w(
                    "AuthorizedCustomCatalog",
                    "Rejected mismatched resolve response expectedId=$trackId gotId=$returnedId"
                )
                return AppResult.Error(AppError.StreamUnavailable("Custom catalog returned a mismatched recording."))
            }
            val resolvedUrl = resolveUrlAgainstBase(raw.streamUrl, base)
            if (resolvedUrl == null) {
                recordFailedRefresh(trackId)
                return AppResult.Error(AppError.StreamUnavailable("Custom catalog returned an invalid stream URL."))
            }
            val expiresAt = raw.expiresAtMs?.takeIf { it > 0L }
            if (expiresAt != null && expiresAt <= clockMs()) {
                recordFailedRefresh(trackId)
                return AppResult.Error(AppError.StreamUnavailable("Custom catalog returned an already-expired stream URL."))
            }
            val previewFlag = (raw.isPreviewOnly == true) || isKnownPreviewUrl(resolvedUrl)
            val permittedDownload = !previewFlag && (raw.isDownloadable == true)
            val durMs = raw.durationMs ?: raw.durationSec?.let { it * 1000L }
            clearFailedRefresh(trackId)
            AppResult.Success(
                raw.copy(
                    id = returnedId.ifEmpty { trackId },
                    streamUrl = resolvedUrl,
                    expiresAtMs = expiresAt,
                    isPreviewOnly = previewFlag,
                    isDownloadable = if (raw.isDownloadable == null && !previewFlag) null else permittedDownload,
                    durationMs = durMs
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SerializationException) {
            recordFailedRefresh(trackId)
            MusifyLogger.w("AuthorizedCustomCatalog", "Resolve returned malformed JSON: ${se.message}")
            AppResult.Error(AppError.ProviderUnavailable("Streaming", "Malformed stream resolution response."))
        } catch (t: Throwable) {
            MusifyLogger.w("AuthorizedCustomCatalog", "Resolve failed for id=$trackId: ${t.message}")
            AppResult.Error(classifyNetworkError("Streaming", t))
        }
    }

    private fun mapHttpError(response: HttpResponse): AppError {
        val code = response.status.value
        return when (response.status) {
            HttpStatusCode.Unauthorized ->
                AppError.Unauthorized("Custom catalog authentication failed (HTTP 401). Check AUDIO_API_KEY.")
            HttpStatusCode.Forbidden ->
                AppError.Unauthorized("Custom catalog denied access to this resource (HTTP 403).")
            HttpStatusCode.NotFound ->
                AppError.NotFound("Track not found in custom catalog (HTTP 404).")
            HttpStatusCode.TooManyRequests -> {
                val retryAfter = response.headers[HttpHeaders.RetryAfter]?.trim()?.toIntOrNull()?.takeIf { it > 0 }
                AppError.RateLimited("Streaming", retryAfterSeconds = retryAfter)
            }
            else -> AppError.ProviderUnavailable("Streaming", "Custom catalog returned HTTP $code.")
        }
    }

    private fun isRefreshCoolingDown(trackId: String): Boolean {
        val at = failedRefreshAtMs[trackId] ?: return false
        return clockMs() - at < FAILED_REFRESH_COOLDOWN_MS
    }

    private fun recordFailedRefresh(trackId: String) {
        val now = clockMs()
        val pruned = failedRefreshAtMs.filterValues { now - it < FAILED_REFRESH_COOLDOWN_MS }.toMutableMap()
        pruned[trackId] = now
        failedRefreshAtMs = pruned
    }

    private fun clearFailedRefresh(trackId: String) {
        if (trackId in failedRefreshAtMs) {
            failedRefreshAtMs = failedRefreshAtMs - trackId
        }
    }

    private fun CustomCatalogTrackDto.toDomainTrack(baseUrl: String): Track? {
        val directUrl = resolveUrlAgainstBase(streamUrl, baseUrl) ?: return null
        val resolvedArt = resolveUrlAgainstBase(artworkUrl, baseUrl)
        val rawTitle = title.ifBlank { name }.trim().ifBlank { return null }
        val trackId = id.trim().ifBlank { "${rawTitle}_${artist}".lowercase().replace(Regex("[^a-z0-9]+"), "_") }
        val parsed = parseTrackTitle(rawTitle)
        val durMs = (durationMs ?: ((durationSec ?: 0L) * 1000L)).coerceAtLeast(0L)
        val previewFlag = isPreviewOnly || isKnownPreviewUrl(directUrl)
        // Missing isDownloadable strictly defaults to false; previews are never downloadable.
        val permittedDownload = !previewFlag && (isDownloadable == true)
        val qualityLabel = when {
            previewFlag && durMs in 1_000L..59_000L ->
                if (durMs in 28_000L..32_000L) "30-second preview" else "${durMs / 1000L}-second preview"
            previewFlag -> "Preview Only"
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
            fullDurationMs = if (previewFlag) null else durMs.takeIf { it > 0L },
            artwork = ArtworkUrls(small = resolvedArt, medium = resolvedArt, large = resolvedArt),
            streamUrl = directUrl,
            isStreamable = true,
            isDownloadable = permittedDownload,
            isPreviewOnly = previewFlag,
            sourceType = TrackSourceType.STREAMING,
            quality = AudioQualityInfo(
                codec = codec ?: if (previewFlag) "Preview" else "Audio",
                bitrateKbps = bitrateKbps,
                isVerified = !previewFlag,
                label = qualityLabel
            ),
            attributionNote = if (previewFlag) {
                if (durMs in 28_000L..32_000L || durMs == 0L) "30-second preview" else "${durMs / 1000L}-second preview"
            } else {
                null
            },
            language = language?.trim()?.takeIf { it.isNotEmpty() },
            isrc = isrc?.trim()?.takeIf { it.isNotEmpty() },
            streamExpiresAtMs = expiresAtMs?.takeIf { it > 0L }
        )
    }

    companion object {
        private const val FAILED_REFRESH_COOLDOWN_MS = 30_000L
        private val PREVIEW_URL_PATTERN = Regex("\\b(preview|30s|clip|sample)\\b", RegexOption.IGNORE_CASE)

        internal fun isHttpUrl(url: String): Boolean {
            val trimmed = url.trim()
            return trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
        }

        /**
         * Resolves relative `streamUrl` / `artworkUrl` paths against [baseUrl] so Media3 ExoPlayer
         * and Coil always receive valid absolute `http(s)://` URLs. Rejects unsafe schemes (`yt://`,
         * `javascript:`, `file://`, `data:`).
         */
        internal fun resolveUrlAgainstBase(rawUrl: String?, baseUrl: String): String? {
            val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (isHttpUrl(trimmed)) return trimmed
            if (trimmed.contains("://") ||
                trimmed.startsWith("javascript:", ignoreCase = true) ||
                trimmed.startsWith("data:", ignoreCase = true) ||
                trimmed.startsWith("file:", ignoreCase = true) ||
                trimmed.startsWith("content:", ignoreCase = true) ||
                trimmed.startsWith("yt:", ignoreCase = true)
            ) {
                return null
            }
            val cleanBase = baseUrl.trim().trimEnd('/')
            if (!isHttpUrl(cleanBase)) return null
            val schemeEnd = cleanBase.indexOf("://")
            val scheme = cleanBase.substring(0, schemeEnd)
            val afterScheme = cleanBase.substring(schemeEnd + 3)
            val origin = "$scheme://${afterScheme.substringBefore('/')}"
            return when {
                trimmed.startsWith("//") -> "$scheme:$trimmed"
                trimmed.startsWith("/") -> "$origin$trimmed"
                else -> "$cleanBase/$trimmed"
            }
        }

        internal fun isKnownPreviewUrl(url: String): Boolean {
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.contains("audio-ssl.itunes.apple.com", ignoreCase = true) ||
                trimmed.contains("/AudioPreview", ignoreCase = true) ||
                trimmed.endsWith(".p.m4a", ignoreCase = true) ||
                PREVIEW_URL_PATTERN.containsMatchIn(trimmed)
        }
    }
}
