package com.musify.data.remote.youtube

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
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.model.YOUTUBE_EMBED_SCHEME
import com.musify.domain.model.YouTubeTrendingHomeFeed
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

@Serializable
data class YouTubeSearchResponseDto(
    val items: List<YouTubeSearchItemDto> = emptyList(),
    val error: YouTubeApiErrorEnvelopeDto? = null
)

@Serializable
data class YouTubeSearchItemDto(
    val id: YouTubeVideoIdDto? = null,
    val snippet: YouTubeSnippetDto? = null
)

@Serializable
data class YouTubeVideoIdDto(
    val videoId: String? = null
)

@Serializable
data class YouTubeVideosResponseDto(
    val items: List<YouTubeVideoItemDto> = emptyList(),
    val error: YouTubeApiErrorEnvelopeDto? = null
)

@Serializable
data class YouTubeVideoItemDto(
    val id: String? = null,
    val snippet: YouTubeSnippetDto? = null,
    val contentDetails: YouTubeContentDetailsDto? = null,
    val statistics: YouTubeStatisticsDto? = null
)

@Serializable
data class YouTubeContentDetailsDto(
    val duration: String? = null
)

@Serializable
data class YouTubeStatisticsDto(
    val viewCount: String? = null,
    val likeCount: String? = null
)

@Serializable
data class YouTubeSnippetDto(
    val title: String? = null,
    val channelTitle: String? = null,
    val publishedAt: String? = null,
    val thumbnails: YouTubeThumbnailsDto? = null
)

@Serializable
data class YouTubeThumbnailsDto(
    val default: YouTubeThumbnailDto? = null,
    val medium: YouTubeThumbnailDto? = null,
    val high: YouTubeThumbnailDto? = null,
    val maxres: YouTubeThumbnailDto? = null
)

@Serializable
data class YouTubeThumbnailDto(
    val url: String? = null
)

@Serializable
data class YouTubeApiErrorEnvelopeDto(
    val code: Int = 0,
    val message: String? = null,
    val errors: List<YouTubeApiErrorReasonDto> = emptyList()
)

@Serializable
data class YouTubeApiErrorReasonDto(
    val reason: String? = null,
    val message: String? = null
)

/**
 * Official YouTube Data API v3 provider:
 * - `search.list` (`type=video`, `videoCategoryId=10`, `videoEmbeddable=true`, `regionCode=IN`)
 * - `videos.list` (`chart=mostPopular`, `regionCode=IN`, `videoCategoryId=10`, `maxResults=25` — 1 quota unit)
 * - 3 curated individual-song category rows with non-song filtering and 30-minute in-memory TTL cache.
 */
class YouTubeDataApiSearchProvider(
    private val httpClient: HttpClient,
    private val apiKeyProvider: () -> String,
    private val baseUrl: String = "https://www.googleapis.com/youtube/v3",
    private val regionCode: String = "IN",
    private val clockMs: () -> Long = { currentTimeMillis() }
) : SearchProvider, PlaybackStreamProvider {

    override val source: ProviderSource = ProviderSource.YOUTUBE_MUSIC

    @Volatile
    private var cachedHomeFeed: YouTubeTrendingHomeFeed? = null

    private fun activeApiKey(): String? =
        apiKeyProvider().trim().takeIf {
            it.isNotEmpty() && !it.equals(PLACEHOLDER_KEY, ignoreCase = true)
        }

    fun isConfigured(): Boolean = activeApiKey() != null

    override fun capabilities(): ProviderCapabilities {
        val configured = activeApiKey() != null
        return ProviderCapabilities(
            source = ProviderSource.YOUTUBE_MUSIC,
            isConfigured = configured,
            supportsTrackSearch = true,
            supportsArtistSearch = false,
            supportsAlbumSearch = false,
            supportsPlaylistSearch = false,
            supportsPopularCharts = configured,
            supportsNewReleases = configured,
            supportsRelatedTracks = false,
            supportsFullStreaming = false,
            notes = if (configured) {
                "YouTube Data API v3 metadata & trending charts (audio resolved via authorized Media3 streams)."
            } else {
                "Set YOUTUBE_API_KEY in local.properties to enable trending India metadata rows."
            }
        )
    }

    /**
     * Fetches Trending India Top 25 (`videos.list`, 1 quota unit) + 3 curated individual-song
     * rows (`search.list`, strictly `type=video`). Cached in memory for 30 minutes.
     */
    suspend fun loadTrendingHomeFeed(forceRefresh: Boolean = false): AppResult<YouTubeTrendingHomeFeed> {
        val key = activeApiKey()
            ?: return AppResult.Error(
                AppError.Unauthorized("Add your YOUTUBE_API_KEY in local.properties to load trending Indian songs.")
            )
        val cached = cachedHomeFeed
        val now = clockMs()
        if (!forceRefresh && cached != null && !cached.isEmpty && (now - cached.fetchedAtMs) < HOME_CACHE_TTL_MS) {
            return AppResult.Success(cached)
        }

        return coroutineScope {
            val top25Def = async { fetchTrendingIndiaTop25(key) }
            val bollywoodDef = async { fetchCategorySongs(key, QUERY_BOLLYWOOD_2026, maxResults = 15, languageHint = "Hindi") }
            val punjabiDef = async { fetchCategorySongs(key, QUERY_PUNJABI_2026, maxResults = 15, languageHint = "Punjabi") }
            val romanticDef = async { fetchCategorySongs(key, QUERY_ROMANTIC_HINDI, maxResults = 15, languageHint = "Hindi") }

            val top25Res = top25Def.await()
            val bollywoodRes = bollywoodDef.await()
            val punjabiRes = punjabiDef.await()
            val romanticRes = romanticDef.await()

            val feed = YouTubeTrendingHomeFeed(
                trendingIndiaTop25 = (top25Res as? AppResult.Success)?.data.orEmpty(),
                bollywoodNewReleases = (bollywoodRes as? AppResult.Success)?.data.orEmpty(),
                trendingPunjabiHits = (punjabiRes as? AppResult.Success)?.data.orEmpty(),
                romanticHindiHits = (romanticRes as? AppResult.Success)?.data.orEmpty(),
                fetchedAtMs = now
            )

            if (feed.isEmpty) {
                val firstError = listOf(top25Res, bollywoodRes, punjabiRes, romanticRes)
                    .filterIsInstance<AppResult.Error>()
                    .firstOrNull()
                    ?.error
                    ?: AppError.ProviderUnavailable("YouTube", "No trending songs returned right now.")
                AppResult.Error(firstError)
            } else {
                cachedHomeFeed = feed
                AppResult.Success(feed)
            }
        }
    }

    private suspend fun fetchTrendingIndiaTop25(key: String): AppResult<List<Track>> = try {
        val response = httpClient.get("$baseUrl/videos") {
            parameter("part", "snippet,contentDetails,statistics")
            parameter("chart", "mostPopular")
            parameter("regionCode", regionCode)
            parameter("videoCategoryId", "10")
            parameter("maxResults", 25)
            parameter("key", key)
        }
        val bodyText = response.bodyAsText()
        when (response.status) {
            HttpStatusCode.OK -> {
                val dto = MusifyJson.decodeFromString<YouTubeVideosResponseDto>(bodyText)
                val tracks = dto.items
                    .mapIndexedNotNull { idx, item -> item.toFilteredTrack(rank = idx + 1) }
                AppResult.Success(tracks)
            }
            else -> mapErrorStatus(response.status, bodyText)
        }
    } catch (e: Throwable) {
        MusifyLogger.w("YouTubeDataApi", "Trending videos.list failed: ${e.message}")
        AppResult.Error(classifyNetworkError("YouTube", e))
    }

    private suspend fun fetchCategorySongs(
        key: String,
        query: String,
        maxResults: Int,
        languageHint: String?
    ): AppResult<List<Track>> = try {
        val response = httpClient.get("$baseUrl/search") {
            parameter("part", "snippet")
            parameter("type", "video") // Strictly video, NEVER playlist
            parameter("videoCategoryId", "10")
            parameter("videoEmbeddable", "true")
            parameter("regionCode", regionCode)
            parameter("order", "viewCount")
            parameter("maxResults", maxResults.coerceIn(1, 25))
            parameter("q", query)
            parameter("key", key)
        }
        val bodyText = response.bodyAsText()
        when (response.status) {
            HttpStatusCode.OK -> {
                val dto = MusifyJson.decodeFromString<YouTubeSearchResponseDto>(bodyText)
                val tracks = rankEmbeddableFirst(dto.items)
                    .mapNotNull { it.toTrack(languageHint = languageHint) }
                    .filterNot { isExcludedNonSongTitle(it.title) }
                AppResult.Success(tracks)
            }
            else -> mapErrorStatus(response.status, bodyText)
        }
    } catch (e: Throwable) {
        MusifyLogger.w("YouTubeDataApi", "Category search failed: ${e.message}")
        AppResult.Error(classifyNetworkError("YouTube", e))
    }

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> {
        val key = activeApiKey()
            ?: return AppResult.Error(
                AppError.Unauthorized("Add your YOUTUBE_API_KEY in local.properties to search full-length songs.")
            )
        val raw = query.trim().ifBlank {
            if (category != SearchCategory.ALL) "${category.label} Hindi" else "trending Hindi songs"
        }
        val searchQuery = "$raw Topic audio"
        val maxResults = limit.coerceIn(1, 15)

        return try {
            val response = httpClient.get("$baseUrl/search") {
                parameter("part", "snippet")
                parameter("type", "video")
                parameter("videoCategoryId", "10")
                parameter("videoEmbeddable", "true")
                parameter("regionCode", regionCode)
                parameter("maxResults", maxResults)
                parameter("q", searchQuery)
                parameter("key", key)
            }
            val bodyText = response.bodyAsText()
            when (response.status) {
                HttpStatusCode.OK -> {
                    val dto = MusifyJson.decodeFromString<YouTubeSearchResponseDto>(bodyText)
                    val tracks = rankEmbeddableFirst(dto.items)
                        .mapNotNull { it.toTrack() }
                        .filterNot { isExcludedNonSongTitle(it.title) }
                    AppResult.Success(tracks)
                }
                else -> mapErrorStatus(response.status, bodyText)
            }
        } catch (e: Throwable) {
            MusifyLogger.w("YouTubeDataApi", "Search failed: ${e.message}")
            AppResult.Error(classifyNetworkError("YouTube", e))
        }
    }

    /**
     * One-time fallback lookup when a label blocks embedded playback (Error 101/150).
     * Searches for an embed-friendly `" - Topic"` or audio upload matching the track,
     * excluding [excludeVideoId].
     */
    suspend fun findEmbeddableFallback(track: Track, excludeVideoId: String): Track? {
        val key = activeApiKey() ?: return null
        val queryParts = buildString {
            append(track.displayTitle.ifBlank { track.title })
            val artist = track.artistName.takeIf {
                it.isNotBlank() && !it.equals("YouTube Music", ignoreCase = true)
            }
            if (artist != null) {
                append(' ')
                append(artist)
            }
            append(" Topic audio")
        }.trim()
        return try {
            val response = httpClient.get("$baseUrl/search") {
                parameter("part", "snippet")
                parameter("type", "video")
                parameter("videoCategoryId", "10")
                parameter("videoEmbeddable", "true")
                parameter("regionCode", regionCode)
                parameter("maxResults", 10)
                parameter("q", queryParts)
                parameter("key", key)
            }
            if (response.status != HttpStatusCode.OK) return null
            val dto = MusifyJson.decodeFromString<YouTubeSearchResponseDto>(response.bodyAsText())
            val candidates = dto.items.filter { item ->
                val vid = item.id?.videoId?.trim()
                !vid.isNullOrEmpty() && vid != excludeVideoId
            }
            rankEmbeddableFirst(candidates)
                .mapNotNull { it.toTrack(languageHint = track.language) }
                .firstOrNull { !isExcludedNonSongTitle(it.title) }
        } catch (e: Throwable) {
            MusifyLogger.w("YouTubeDataApi", "Fallback lookup failed: ${e.message}")
            null
        }
    }

    private fun rankEmbeddableFirst(items: List<YouTubeSearchItemDto>): List<YouTubeSearchItemDto> =
        items.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<YouTubeSearchItemDto>> { ( _, item ) ->
                    embeddablePriorityScore(
                        channelTitle = item.snippet?.channelTitle.orEmpty(),
                        rawTitle = item.snippet?.title.orEmpty()
                    )
                }.thenBy { it.index }
            )
            .map { it.value }

    private fun mapErrorStatus(status: HttpStatusCode, bodyText: String): AppResult.Error {
        return when (status) {
            HttpStatusCode.Forbidden -> {
                val reason = runCatching {
                    MusifyJson.decodeFromString<YouTubeSearchResponseDto>(bodyText)
                        .error?.errors?.firstOrNull()?.reason
                }.getOrNull().orEmpty()
                val msg = when {
                    reason.contains("quota", ignoreCase = true) ->
                        "YouTube API daily quota exceeded. Try again later or check your Google Cloud quota."
                    reason.contains("key", ignoreCase = true) || reason.contains("accessNotConfigured", ignoreCase = true) ->
                        "YouTube API key is invalid or YouTube Data API v3 is not enabled for this key."
                    else ->
                        "YouTube request was rejected (HTTP 403). Check YOUTUBE_API_KEY and quota."
                }
                MusifyLogger.w("YouTubeDataApi", "HTTP 403 reason=$reason")
                AppResult.Error(
                    if (reason.contains("quota", ignoreCase = true)) AppError.RateLimited("YouTube")
                    else AppError.Unauthorized(msg)
                )
            }
            HttpStatusCode.BadRequest -> {
                MusifyLogger.w("YouTubeDataApi", "HTTP 400 on YouTube API")
                AppResult.Error(AppError.Unauthorized("Invalid YOUTUBE_API_KEY. Verify it in local.properties."))
            }
            HttpStatusCode.TooManyRequests -> AppResult.Error(AppError.RateLimited("YouTube"))
            else -> AppResult.Error(AppError.ProviderUnavailable("YouTube", "YouTube request failed (HTTP ${status.value})."))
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
    ): AppResult<String> = AppResult.Error(
        AppError.StreamUnavailable("YouTube video embeds are disabled; resolving direct audio stream.")
    )

    private fun YouTubeVideoItemDto.toFilteredTrack(rank: Int): Track? {
        val videoId = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val sn = snippet ?: return null
        val rawTitle = decodeHtmlEntities(sn.title.orEmpty()).trim().ifBlank { return null }
        if (isExcludedNonSongTitle(rawTitle)) return null

        val durMs = parseIso8601DurationMs(contentDetails?.duration)
        if (durMs > 0L && (durMs < MIN_SONG_DURATION_MS || durMs > MAX_SONG_DURATION_MS)) {
            return null
        }

        val channel = cleanChannelArtist(sn.channelTitle)
        val parsed = parseTrackTitle(rawTitle)
        val thumbs = sn.thumbnails
        val bestLarge = thumbs?.maxres?.url ?: thumbs?.high?.url ?: thumbs?.medium?.url ?: thumbs?.default?.url
        val bestMed = thumbs?.high?.url ?: thumbs?.medium?.url ?: bestLarge
        val bestSmall = thumbs?.medium?.url ?: thumbs?.default?.url ?: bestMed
        val lang = LanguageClassifier.classify(title = rawTitle, artistName = channel)

        return Track(
            id = "yt:$videoId",
            providerId = videoId,
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = rawTitle,
            displayTitle = parsed.cleanDisplayTitle.ifBlank { rawTitle },
            versionTag = parsed.versionTag,
            artistId = "yt_ch:${channel.lowercase().replace(Regex("[^a-z0-9]"), "_")}",
            artistName = channel,
            durationMs = durMs,
            fullDurationMs = durMs.takeIf { it > 0L },
            artwork = ArtworkUrls(small = bestSmall, medium = bestMed, large = bestLarge),
            streamUrl = null,
            releaseDate = sn.publishedAt,
            playCount = statistics?.viewCount?.toLongOrNull(),
            favoriteCount = statistics?.likeCount?.toLongOrNull(),
            chartRank = rank,
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            externalStoreUrl = "https://www.youtube.com/watch?v=$videoId",
            quality = null,
            language = lang
        )
    }

    private fun YouTubeSearchItemDto.toTrack(languageHint: String? = null): Track? {
        val videoId = id?.videoId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val sn = snippet ?: return null
        val rawTitle = decodeHtmlEntities(sn.title.orEmpty()).trim().ifBlank { return null }
        val channel = cleanChannelArtist(sn.channelTitle)
        val parsed = parseTrackTitle(rawTitle)
        val thumbs = sn.thumbnails
        val bestLarge = thumbs?.maxres?.url ?: thumbs?.high?.url ?: thumbs?.medium?.url ?: thumbs?.default?.url
        val bestMed = thumbs?.medium?.url ?: bestLarge
        val bestSmall = thumbs?.default?.url ?: bestMed
        val lang = LanguageClassifier.classify(title = rawTitle, artistName = channel, explicitLanguage = languageHint)

        return Track(
            id = "yt:$videoId",
            providerId = videoId,
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = rawTitle,
            displayTitle = parsed.cleanDisplayTitle.ifBlank { rawTitle },
            versionTag = parsed.versionTag,
            artistId = "yt_ch:${channel.lowercase().replace(Regex("[^a-z0-9]"), "_")}",
            artistName = channel,
            durationMs = 0L,
            fullDurationMs = null,
            artwork = ArtworkUrls(small = bestSmall, medium = bestMed, large = bestLarge),
            streamUrl = null,
            releaseDate = sn.publishedAt,
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            externalStoreUrl = "https://www.youtube.com/watch?v=$videoId",
            quality = null,
            language = lang
        )
    }

    private fun cleanChannelArtist(raw: String?): String =
        decodeHtmlEntities(raw.orEmpty())
            .trim()
            .replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "")
            .ifBlank { "YouTube Music" }

    private fun decodeHtmlEntities(input: String): String =
        input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    companion object {
        const val PLACEHOLDER_KEY = "YOUR_API_KEY_HERE"
        const val HOME_CACHE_TTL_MS = 30L * 60L * 1000L
        const val MIN_SONG_DURATION_MS = 60_000L
        const val MAX_SONG_DURATION_MS = 12L * 60L * 1000L

        const val QUERY_BOLLYWOOD_2026 = "Latest Bollywood Songs 2026 official audio"
        const val QUERY_PUNJABI_2026 = "Trending Punjabi Hits 2026 official song"
        const val QUERY_ROMANTIC_HINDI = "Arijit Singh Shreya Ghoshal romantic Hindi songs"

        private val EXCLUDED_TITLE_PATTERN = Regex(
            "(full\\s+album|jukebox|mashup\\s+1\\s*hour|1\\s*hour\\s+mashup|#?shorts\\b|non\\s*stop\\s+playlist)",
            RegexOption.IGNORE_CASE
        )
        private val ISO_DURATION_PATTERN = Regex("^PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?$", RegexOption.IGNORE_CASE)

        fun isExcludedNonSongTitle(title: String): Boolean =
            EXCLUDED_TITLE_PATTERN.containsMatchIn(title)

        /**
         * Prioritizes auto-generated `" - Topic"` art-track uploads and audio/lyrical uploads,
         * which Indian labels far more commonly permit for third-party embedded playback.
         */
        fun embeddablePriorityScore(channelTitle: String, rawTitle: String): Int {
            var score = 0
            val ch = channelTitle.trim()
            val t = rawTitle.lowercase()
            if (ch.endsWith("- Topic", ignoreCase = true)) score += 100
            if (t.contains("official audio") || t.contains("full audio")) score += 45
            else if (t.contains("audio")) score += 30
            if (t.contains("lyrical") || t.contains("lyrics")) score += 20
            if (t.contains("official music video") || t.contains("official video")) score -= 20
            return score
        }

        fun parseIso8601DurationMs(iso: String?): Long {
            if (iso.isNullOrBlank()) return 0L
            val match = ISO_DURATION_PATTERN.matchEntire(iso.trim()) ?: return 0L
            val h = match.groupValues[1].toLongOrNull() ?: 0L
            val m = match.groupValues[2].toLongOrNull() ?: 0L
            val s = match.groupValues[3].toLongOrNull() ?: 0L
            return ((h * 3600L) + (m * 60L) + s) * 1000L
        }
    }
}
