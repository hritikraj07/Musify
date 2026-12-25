package com.musify.data.remote.radiobrowser

import com.musify.core.result.AppResult
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.data.remote.metabrainz.MusicBrainzMetadataProvider
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.AudioQualityInfo
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.RadioStationProvider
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
data class RadioBrowserStationDto(
    @SerialName("stationuuid") val stationUuid: String = "",
    val name: String = "",
    val url: String? = null,
    @SerialName("url_resolved") val urlResolved: String? = null,
    val favicon: String? = null,
    val tags: String = "",
    val country: String? = null,
    val countrycode: String? = null,
    val language: String? = null,
    val codec: String? = null,
    val bitrate: Int = 0,
    val votes: Long = 0L
)

/**
 * Keyless open-source Radio Browser directory (`de1.api.radio-browser.info/json`).
 * Surfaces live internet radio stations (Hindi, Bollywood, Punjabi, Tamil, Telugu, Bengali, global).
 * Streams are strictly marked as live radio (`isDownloadable = false`, `durationMs = 0L`).
 */
class RadioBrowserProvider(
    private val httpClient: HttpClient,
    private val baseUrl: String = "https://de1.api.radio-browser.info/json",
    private val userAgent: String = MusicBrainzMetadataProvider.DEFAULT_USER_AGENT
) : RadioStationProvider {

    override val source: ProviderSource = ProviderSource.RADIO_BROWSER

    override suspend fun searchStations(
        query: String,
        countryCode: String,
        limit: Int
    ): AppResult<List<Track>> = safeCall {
        val response = httpClient.get("$baseUrl/stations/search") {
            header(HttpHeaders.UserAgent, userAgent)
            parameter("name", query.trim())
            if (countryCode.isNotBlank()) parameter("countrycode", countryCode.uppercase())
            parameter("hidebroken", "true")
            parameter("order", "clickcount")
            parameter("reverse", "true")
            parameter("limit", limit.coerceIn(1, 30))
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val stations = MusifyJson.decodeFromString<List<RadioBrowserStationDto>>(response.bodyAsText())
        stations.mapNotNull { it.toDomain() }
    }

    override suspend fun fetchPopularStations(
        countryCode: String,
        tag: String?,
        limit: Int
    ): AppResult<List<Track>> = safeCall {
        val response = httpClient.get("$baseUrl/stations/search") {
            header(HttpHeaders.UserAgent, userAgent)
            if (countryCode.isNotBlank()) parameter("countrycode", countryCode.uppercase())
            if (!tag.isNullOrBlank()) parameter("tag", tag.trim().lowercase())
            parameter("hidebroken", "true")
            parameter("order", "clickcount")
            parameter("reverse", "true")
            parameter("limit", limit.coerceIn(1, 30))
        }
        if (response.status != HttpStatusCode.OK) return@safeCall emptyList()
        val stations = MusifyJson.decodeFromString<List<RadioBrowserStationDto>>(response.bodyAsText())
        stations.mapNotNull { it.toDomain() }
    }

    private fun RadioBrowserStationDto.toDomain(): Track? {
        val stream = (urlResolved ?: url)?.trim()?.takeIf {
            it.startsWith("https://", ignoreCase = true)
        } ?: return null
        val cleanName = name.trim().ifBlank { return null }
        val tagList = tags.split(",").map { it.trim() }.filter { it.isNotBlank() }.take(6)
        val icon = favicon?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) }
        return Track(
            id = "radio:$stationUuid",
            providerId = stationUuid,
            provider = ProviderSource.RADIO_BROWSER,
            title = cleanName,
            displayTitle = cleanName,
            artistId = "radio_country:${countrycode.orEmpty().lowercase()}",
            artistName = country?.takeIf { it.isNotBlank() } ?: "Live Internet Radio",
            durationMs = 0L,
            artwork = ArtworkUrls(small = icon, medium = icon, large = icon),
            streamUrl = stream,
            genre = tagList.firstOrNull(),
            tags = tagList,
            favoriteCount = votes.takeIf { it > 0L },
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            attributionNote = "Live radio",
            language = language?.takeIf { it.isNotBlank() },
            quality = AudioQualityInfo(
                codec = codec?.takeIf { it.isNotBlank() } ?: "Stream",
                bitrateKbps = bitrate.takeIf { it > 0 },
                isVerified = true,
                label = if (bitrate > 0) "Live Radio · ${bitrate}kbps" else "Live Radio"
            )
        )
    }

    private suspend inline fun <T> safeCall(crossinline block: suspend () -> T): AppResult<T> = try {
        AppResult.Success(block())
    } catch (e: Throwable) {
        AppResult.Error(classifyNetworkError("Radio Browser", e))
    }
}
