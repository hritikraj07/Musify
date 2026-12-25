package com.musify.data.remote.ytmusic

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
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * YouTube Music InnerTube (`WEB_REMIX`, `gl=IN`, `hl=en`) metadata, search,
 * related-tracks (`RDAMVM` radio), and official India chart discovery provider.
 *
 * Adapted architecturally from Echo Music's defensive multi-path renderer extraction:
 * - Strictly metadata & discovery (`supportsFullStream = false`).
 * - Never decrypts signature ciphers, bypasses DRM, or accesses restricted audio streams.
 * - Playback resolution happens exclusively in `AudioSourceResolverImpl` across authorized sources.
 */
class YouTubeMusicCatalogProvider(
    private val httpClient: HttpClient,
    private val region: String = "IN",
    private val language: String = "en"
) : SearchProvider, MetadataProvider {

    override val source: ProviderSource = ProviderSource.YOUTUBE_MUSIC

    private var cachedChartBrowseIds: Map<String, String> = emptyMap()
    private var cachedChartsAtMs: Long = 0L

    override fun capabilities() = ProviderCapabilities(
        source = ProviderSource.YOUTUBE_MUSIC,
        isConfigured = true,
        supportsTrackSearch = true,
        supportsArtistSearch = true,
        supportsAlbumSearch = true,
        supportsPlaylistSearch = true,
        supportsPopularCharts = true,
        supportsNewReleases = true,
        supportsRelatedTracks = true,
        supportsFullStreaming = false,
        notes = "Indian & global catalog metadata, official India charts, and related songs (audio resolved via authorized sources)"
    )

    override suspend fun searchTracks(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int
    ): AppResult<List<Track>> {
        val effectiveQuery = buildQueryForCategory(query, category)
        if (effectiveQuery.isBlank()) return AppResult.Success(emptyList())

        val body = buildJsonObject {
            put("context", buildContext())
            put("query", effectiveQuery)
            put("params", SEARCH_SONGS_PARAMS)
        }
        return postInnerTube("search", body) { root ->
            val shelves = findShelves(root)
            val parsed = shelves.flatMap { shelf ->
                shelf.arrayOrNull("contents").orEmpty()
                    .mapNotNull { it.objOrNull()?.objOrNull("musicResponsiveListItemRenderer") }
                    .mapNotNull { renderer -> parseTrackItem(renderer, fallbackLanguage = category.toLanguageOrNull()) }
            }
            parsed.distinctBy { it.providerId }.drop(offset).take(limit)
        }
    }

    override suspend fun searchArtists(query: String, limit: Int): AppResult<List<Artist>> {
        if (query.isBlank()) return AppResult.Success(emptyList())
        val body = buildJsonObject {
            put("context", buildContext())
            put("query", query.trim())
            put("params", SEARCH_ARTISTS_PARAMS)
        }
        return postInnerTube("search", body) { root ->
            findShelves(root).flatMap { shelf ->
                shelf.arrayOrNull("contents").orEmpty()
                    .mapNotNull { it.objOrNull()?.objOrNull("musicResponsiveListItemRenderer") }
                    .mapNotNull { parseArtistItem(it) }
            }.distinctBy { it.providerId }.take(limit)
        }
    }

    override suspend fun searchAlbums(query: String, limit: Int): AppResult<List<Album>> {
        if (query.isBlank()) return AppResult.Success(emptyList())
        val body = buildJsonObject {
            put("context", buildContext())
            put("query", query.trim())
            put("params", SEARCH_ALBUMS_PARAMS)
        }
        return postInnerTube("search", body) { root ->
            findShelves(root).flatMap { shelf ->
                shelf.arrayOrNull("contents").orEmpty()
                    .mapNotNull { it.objOrNull()?.objOrNull("musicResponsiveListItemRenderer") }
                    .mapNotNull { parseAlbumItem(it) }
            }.distinctBy { it.providerId }.take(limit)
        }
    }

    override suspend fun searchPlaylists(query: String, limit: Int): AppResult<List<Playlist>> {
        if (query.isBlank()) return AppResult.Success(emptyList())
        val body = buildJsonObject {
            put("context", buildContext())
            put("query", query.trim())
            put("params", SEARCH_PLAYLISTS_PARAMS)
        }
        return postInnerTube("search", body) { root ->
            findShelves(root).flatMap { shelf ->
                shelf.arrayOrNull("contents").orEmpty()
                    .mapNotNull { it.objOrNull()?.objOrNull("musicResponsiveListItemRenderer") }
                    .mapNotNull { parsePlaylistListItem(it) }
            }.distinctBy { it.providerId }.take(limit)
        }
    }

    override suspend fun fetchSuggestions(query: String): AppResult<List<String>> {
        val trimmed = query.trim()
        if (trimmed.length < 2) return AppResult.Success(emptyList())
        val body = buildJsonObject {
            put("context", buildContext())
            put("input", trimmed)
        }
        return postInnerTube("music/get_search_suggestions", body) { root ->
            root.arrayOrNull("contents").orEmpty()
                .flatMap { section ->
                    section.objOrNull()
                        ?.objOrNull("searchSuggestionsSectionRenderer")
                        ?.arrayOrNull("contents")
                        .orEmpty()
                }
                .mapNotNull { item ->
                    item.objOrNull()
                        ?.objOrNull("searchSuggestionRenderer")
                        ?.objOrNull("suggestion")
                        ?.joinedRuns()
                        ?.takeIf { it.isNotBlank() }
                }
                .distinct()
                .take(6)
        }
    }

    /**
     * Dynamically discovers official India language chart playlists from `FEmusic_charts`
     * (zero hardcoded playlist IDs) and returns ranked songs preserving exact chart position.
     */
    suspend fun fetchRankedIndiaLanguageChart(
        languageName: String = "Hindi",
        limit: Int = 40
    ): AppResult<ChartSnapshot> {
        val chartsMap = ensureIndiaChartBrowseIds()
        if (chartsMap.isEmpty()) {
            return AppResult.Error(AppError.ProviderUnavailable("Music charts", "India chart index unavailable."))
        }
        val key = languageName.lowercase()
        val browseId = chartsMap.entries.firstOrNull { it.key.contains(key) }?.value
            ?: return AppResult.Error(AppError.NotFound("No $languageName chart returned for region $region."))

        val playlistRes = fetchPlaylistDetailsInternal(browseId, forcedLanguage = languageName, isRankedChart = true)
        return when (playlistRes) {
            is AppResult.Success -> AppResult.Success(
                ChartSnapshot(
                    chartKey = "ytm_chart_${key}_${region.lowercase()}",
                    title = "Trending $languageName Songs",
                    sourceLabel = "YouTube Music Charts · $region",
                    isOfficialRanked = true,
                    tracks = playlistRes.data.tracks.take(limit),
                    fetchedAtMs = currentTimeMillis()
                )
            )
            is AppResult.Error -> playlistRes
        }
    }

    override suspend fun fetchPopularTracks(genre: String?, limit: Int): AppResult<List<Track>> {
        val targetLang = genre?.takeIf { it.isNotBlank() } ?: "Hindi"
        return when (val chart = fetchRankedIndiaLanguageChart(targetLang, limit)) {
            is AppResult.Success -> AppResult.Success(chart.data.tracks)
            is AppResult.Error -> searchTracks("$targetLang hits", SearchCategory.ALL, offset = 0, limit = limit)
        }
    }

    override suspend fun fetchNewReleases(limit: Int): AppResult<List<Track>> {
        return searchTracks("latest hindi new songs", SearchCategory.HINDI, offset = 0, limit = limit)
    }

    override suspend fun fetchTrendingPlaylists(limit: Int): AppResult<List<Playlist>> {
        val body = buildJsonObject {
            put("context", buildContext())
            put("browseId", "FEmusic_charts")
            put("formData", buildJsonObject {
                put("selectedValues", buildJsonArray { add(JsonPrimitive(region)) })
            })
        }
        return postInnerTube("browse", body) { root ->
            val sections = browseSections(root)
            val playlists = mutableListOf<Playlist>()
            for (sec in sections) {
                val carousel = sec.objOrNull("musicCarouselShelfRenderer") ?: continue
                for (item in carousel.arrayOrNull("contents").orEmpty()) {
                    val twoRow = item.objOrNull()?.objOrNull("musicTwoRowItemRenderer") ?: continue
                    val browseId = twoRow.objOrNull("navigationEndpoint")
                        ?.objOrNull("browseEndpoint")
                        ?.stringOrNull("browseId")
                        ?: continue
                    if (!browseId.startsWith("VL") && !browseId.startsWith("PL")) continue
                    val title = twoRow.objOrNull("title")?.joinedRuns().orEmpty()
                    if (title.isBlank()) continue
                    val subtitle = twoRow.objOrNull("subtitle")?.joinedRuns().orEmpty()
                    val art = extractBestArtwork(twoRow.objOrNull("thumbnailRenderer")?.objOrNull("musicThumbnailRenderer"))
                    playlists += Playlist(
                        id = "ytm:$browseId",
                        providerId = browseId,
                        provider = ProviderSource.YOUTUBE_MUSIC,
                        name = title,
                        description = subtitle.ifBlank { "Chart playlist" },
                        ownerName = "Charts",
                        artwork = art,
                        trackCount = 0
                    )
                }
            }
            playlists.distinctBy { it.providerId }.take(limit)
        }
    }

    override suspend fun fetchTrackById(providerId: String): AppResult<Track> {
        return when (val res = searchTracks(providerId, SearchCategory.ALL, 0, 5)) {
            is AppResult.Success -> {
                val hit = res.data.firstOrNull { it.providerId == providerId }
                if (hit != null) AppResult.Success(hit)
                else AppResult.Error(AppError.NotFound("Track metadata not found."))
            }
            is AppResult.Error -> res
        }
    }

    override suspend fun fetchArtistTracks(artistProviderId: String, limit: Int): AppResult<List<Track>> {
        val body = buildJsonObject {
            put("context", buildContext())
            put("browseId", artistProviderId)
        }
        return postInnerTube("browse", body) { root ->
            val sections = browseSections(root)
            val tracks = mutableListOf<Track>()
            for (sec in sections) {
                val shelf = sec.objOrNull("musicShelfRenderer") ?: continue
                for (item in shelf.arrayOrNull("contents").orEmpty()) {
                    val renderer = item.objOrNull()?.objOrNull("musicResponsiveListItemRenderer") ?: continue
                    parseTrackItem(renderer)?.let { tracks.add(it) }
                }
            }
            tracks.distinctBy { it.providerId }.take(limit)
        }
    }

    override suspend fun fetchPlaylistDetails(playlistProviderId: String): AppResult<Playlist> {
        val normalizedId = if (playlistProviderId.startsWith("VL") || playlistProviderId.startsWith("MPRE")) {
            playlistProviderId
        } else {
            "VL$playlistProviderId"
        }
        return fetchPlaylistDetailsInternal(normalizedId, forcedLanguage = null, isRankedChart = false)
    }

    /**
     * Fetches genuinely related songs from YouTube Music's `next` endpoint (`RDAMVM<videoId>` radio).
     */
    override suspend fun fetchRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> {
        val seedVideoId = if (track.provider == ProviderSource.YOUTUBE_MUSIC) {
            track.providerId
        } else {
            // Find matching videoId first via search metadata
            val lookup = searchTracks("${track.displayTitle} ${track.artistName}", SearchCategory.ALL, 0, 3)
            (lookup as? AppResult.Success)?.data?.firstOrNull()?.providerId
        } ?: return AppResult.Success(emptyList())

        val body = buildJsonObject {
            put("context", buildContext())
            put("videoId", seedVideoId)
            put("playlistId", "RDAMVM$seedVideoId")
            put("isAudioOnly", true)
        }
        return postInnerTube("next", body) { root ->
            val tabs = root.objOrNull("contents")
                ?.objOrNull("singleColumnMusicWatchNextResultsRenderer")
                ?.objOrNull("tabbedRenderer")
                ?.objOrNull("watchNextTabbedResultsRenderer")
                ?.arrayOrNull("tabs")
                .orEmpty()
            val queueContents = tabs.firstOrNull()
                ?.objOrNull()
                ?.objOrNull("tabRenderer")
                ?.objOrNull("content")
                ?.objOrNull("musicQueueRenderer")
                ?.objOrNull("content")
                ?.objOrNull("playlistPanelRenderer")
                ?.arrayOrNull("contents")
                .orEmpty()

            queueContents.mapNotNull { entry ->
                val panel = entry.objOrNull()?.objOrNull("playlistPanelVideoRenderer") ?: return@mapNotNull null
                val videoId = panel.stringOrNull("videoId") ?: return@mapNotNull null
                if (videoId == seedVideoId) return@mapNotNull null
                parseRadioPanelTrack(panel, videoId)
            }.distinctBy { it.providerId }.take(limit)
        }
    }

    private suspend fun ensureIndiaChartBrowseIds(): Map<String, String> {
        val now = currentTimeMillis()
        if (cachedChartBrowseIds.isNotEmpty() && now - cachedChartsAtMs < CHART_INDEX_TTL_MS) {
            return cachedChartBrowseIds
        }
        val body = buildJsonObject {
            put("context", buildContext())
            put("browseId", "FEmusic_charts")
            put("formData", buildJsonObject {
                put("selectedValues", buildJsonArray { add(JsonPrimitive(region)) })
            })
        }
        val res = postInnerTube("browse", body) { root ->
            val map = LinkedHashMap<String, String>()
            for (sec in browseSections(root)) {
                val carousel = sec.objOrNull("musicCarouselShelfRenderer") ?: continue
                for (item in carousel.arrayOrNull("contents").orEmpty()) {
                    val twoRow = item.objOrNull()?.objOrNull("musicTwoRowItemRenderer") ?: continue
                    val title = twoRow.objOrNull("title")?.joinedRuns().orEmpty().lowercase()
                    val browseId = twoRow.objOrNull("navigationEndpoint")
                        ?.objOrNull("browseEndpoint")
                        ?.stringOrNull("browseId")
                        ?: continue
                    if (title.isNotBlank() && (browseId.startsWith("VL") || browseId.startsWith("PL"))) {
                        map[title] = browseId
                    }
                }
            }
            map
        }
        return if (res is AppResult.Success && res.data.isNotEmpty()) {
            cachedChartBrowseIds = res.data
            cachedChartsAtMs = now
            res.data
        } else {
            cachedChartBrowseIds
        }
    }

    private suspend fun fetchPlaylistDetailsInternal(
        browseId: String,
        forcedLanguage: String?,
        isRankedChart: Boolean
    ): AppResult<Playlist> {
        val body = buildJsonObject {
            put("context", buildContext())
            put("browseId", browseId)
        }
        return postInnerTube("browse", body) { root ->
            val secondaryContents = root.objOrNull("contents")
                ?.objOrNull("twoColumnBrowseResultsRenderer")
                ?.objOrNull("secondaryContents")
                ?.objOrNull("sectionListRenderer")
                ?.arrayOrNull("contents")
                .orEmpty()
            val singleContents = root.objOrNull("contents")
                ?.objOrNull("singleColumnBrowseResultsRenderer")
                ?.arrayOrNull("tabs")
                ?.firstOrNull()?.objOrNull()
                ?.objOrNull("tabRenderer")
                ?.objOrNull("content")
                ?.objOrNull("sectionListRenderer")
                ?.arrayOrNull("contents")
                .orEmpty()

            val sections = secondaryContents.ifEmpty { singleContents }
            val shelfItems = sections.flatMap { sec ->
                val obj = sec.objOrNull() ?: return@flatMap emptyList<JsonElement>()
                obj.objOrNull("musicPlaylistShelfRenderer")?.arrayOrNull("contents")
                    ?: obj.objOrNull("musicShelfRenderer")?.arrayOrNull("contents")
                    ?: emptyList()
            }

            val tracks = shelfItems.mapIndexedNotNull { idx, elem ->
                val renderer = elem.objOrNull()?.objOrNull("musicResponsiveListItemRenderer") ?: return@mapIndexedNotNull null
                parseTrackItem(
                    renderer = renderer,
                    fallbackLanguage = forcedLanguage,
                    explicitChartRank = if (isRankedChart) idx + 1 else null
                )
            }

            val headerTitle = root.objOrNull("header")
                ?.objOrNull("musicDetailHeaderRenderer")
                ?.objOrNull("title")
                ?.joinedRuns()
                ?: root.objOrNull("contents")
                    ?.objOrNull("twoColumnBrowseResultsRenderer")
                    ?.arrayOrNull("tabs")
                    ?.firstOrNull()?.objOrNull()
                    ?.objOrNull("tabRenderer")
                    ?.objOrNull("content")
                    ?.objOrNull("sectionListRenderer")
                    ?.arrayOrNull("contents")
                    ?.firstOrNull()?.objOrNull()
                    ?.objOrNull("musicResponsiveHeaderRenderer")
                    ?.objOrNull("title")
                    ?.joinedRuns()
                ?: if (forcedLanguage != null) "Top Weekly $forcedLanguage" else "Playlist"

            Playlist(
                id = "ytm:$browseId",
                providerId = browseId,
                provider = ProviderSource.YOUTUBE_MUSIC,
                name = headerTitle,
                ownerName = if (isRankedChart) "Charts" else "Music Catalog",
                artwork = tracks.firstOrNull()?.artwork ?: ArtworkUrls(),
                trackCount = tracks.size,
                tracks = tracks
            )
        }
    }

    private fun parseTrackItem(
        renderer: JsonObject,
        fallbackLanguage: String? = null,
        explicitChartRank: Int? = null
    ): Track? {
        val videoId = renderer.objOrNull("playlistItemData")?.stringOrNull("videoId")
            ?: renderer.objOrNull("overlay")
                ?.objOrNull("musicItemThumbnailOverlayRenderer")
                ?.objOrNull("content")
                ?.objOrNull("musicPlayButtonRenderer")
                ?.objOrNull("playNavigationEndpoint")
                ?.objOrNull("watchEndpoint")
                ?.stringOrNull("videoId")
            ?: renderer.objOrNull("navigationEndpoint")
                ?.objOrNull("watchEndpoint")
                ?.stringOrNull("videoId")
            ?: return null

        val columns = renderer.arrayOrNull("flexColumns").orEmpty()
        val title = columns.getOrNull(0)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.joinedRuns()
            ?.trim()
            ?: return null
        if (title.isBlank()) return null

        val metaRuns = columns.getOrNull(1)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.arrayOrNull("runs")
            .orEmpty()
        val metaText = metaRuns.joinToString("") { it.objOrNull()?.stringOrNull("text").orEmpty() }
        val segments = metaText.split("•", "\u0007", " \u2022 ")
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("Song", ignoreCase = true) && !it.equals("Video", ignoreCase = true) }

        val durationSegment = segments.lastOrNull { DURATION_REGEX.matches(it) }
        val durationMs = durationSegment?.let { parseDurationMs(it) } ?: 0L
        val nonDurSegments = if (durationSegment != null) segments.dropLast(1) else segments

        val artistName = nonDurSegments.firstOrNull()
            ?: metaRuns.firstOrNull()?.objOrNull()?.stringOrNull("text")
            ?: "Unknown Artist"
        val albumName = nonDurSegments.getOrNull(1)
            ?.takeUnless { it.contains("views", ignoreCase = true) || it.contains("plays", ignoreCase = true) }

        val artistId = metaRuns.firstOrNull { elem ->
            elem.objOrNull()?.objOrNull("navigationEndpoint")?.objOrNull("browseEndpoint") != null
        }?.objOrNull()?.objOrNull("navigationEndpoint")?.objOrNull("browseEndpoint")?.stringOrNull("browseId")
            ?: artistName.lowercase().replace(Regex("[^a-z0-9]"), "_")

        val parsedTitle = parseTrackTitle(title)
        val artwork = extractBestArtwork(renderer.objOrNull("thumbnail")?.objOrNull("musicThumbnailRenderer"))
        val detectedLang = LanguageClassifier.classify(
            title = title,
            artistName = artistName,
            albumName = albumName,
            explicitLanguage = fallbackLanguage
        )

        return Track(
            id = "ytm:$videoId",
            providerId = videoId,
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = title,
            displayTitle = parsedTitle.cleanDisplayTitle.ifBlank { title },
            versionTag = parsedTitle.versionTag,
            artistId = "ytm_art:$artistId",
            artistName = artistName,
            albumName = albumName,
            durationMs = durationMs,
            fullDurationMs = durationMs.takeIf { it > 0L },
            artwork = artwork,
            streamUrl = null, // Metadata-only; resolved via AudioSourceResolverImpl across authorized sources
            isStreamable = true,
            isDownloadable = false,
            isPreviewOnly = false,
            sourceType = TrackSourceType.STREAMING,
            externalStoreUrl = "https://music.youtube.com/watch?v=$videoId",
            chartRank = explicitChartRank,
            language = detectedLang
        )
    }

    private fun parseRadioPanelTrack(panel: JsonObject, videoId: String): Track? {
        val title = panel.objOrNull("title")?.joinedRuns()?.trim() ?: return null
        if (title.isBlank()) return null
        val byline = panel.objOrNull("shortBylineText")?.joinedRuns()?.trim().orEmpty()
        val parts = byline.split("•", "\u0007").map { it.trim() }.filter { it.isNotBlank() }
        val artistName = parts.firstOrNull() ?: "Unknown Artist"
        val albumName = parts.getOrNull(1)?.takeUnless { it.toIntOrNull() != null }
        val durStr = panel.objOrNull("lengthText")?.joinedRuns()?.trim()
        val durMs = durStr?.let { parseDurationMs(it) } ?: 0L
        val art = extractBestArtworkFromList(panel.objOrNull("thumbnail")?.arrayOrNull("thumbnails").orEmpty())
        val parsedTitle = parseTrackTitle(title)
        val lang = LanguageClassifier.classify(title, artistName, albumName)

        return Track(
            id = "ytm:$videoId",
            providerId = videoId,
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = title,
            displayTitle = parsedTitle.cleanDisplayTitle.ifBlank { title },
            versionTag = parsedTitle.versionTag,
            artistId = "ytm_art:${artistName.lowercase().replace(Regex("[^a-z0-9]"), "_")}",
            artistName = artistName,
            albumName = albumName,
            durationMs = durMs,
            fullDurationMs = durMs.takeIf { it > 0L },
            artwork = art,
            streamUrl = null,
            isStreamable = true,
            isDownloadable = false,
            externalStoreUrl = "https://music.youtube.com/watch?v=$videoId",
            language = lang
        )
    }

    private fun parseArtistItem(renderer: JsonObject): Artist? {
        val browseId = renderer.objOrNull("navigationEndpoint")
            ?.objOrNull("browseEndpoint")
            ?.stringOrNull("browseId")
            ?: return null
        val columns = renderer.arrayOrNull("flexColumns").orEmpty()
        val name = columns.getOrNull(0)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.joinedRuns()
            ?.trim()
            ?: return null
        val art = extractBestArtwork(renderer.objOrNull("thumbnail")?.objOrNull("musicThumbnailRenderer"))
        return Artist(
            id = "ytm_art:$browseId",
            providerId = browseId,
            provider = ProviderSource.YOUTUBE_MUSIC,
            name = name,
            artwork = art
        )
    }

    private fun parseAlbumItem(renderer: JsonObject): Album? {
        val browseId = renderer.objOrNull("navigationEndpoint")
            ?.objOrNull("browseEndpoint")
            ?.stringOrNull("browseId")
            ?: return null
        val columns = renderer.arrayOrNull("flexColumns").orEmpty()
        val title = columns.getOrNull(0)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.joinedRuns()
            ?.trim()
            ?: return null
        val meta = columns.getOrNull(1)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.joinedRuns()
            .orEmpty()
        val parts = meta.split("•", "\u0007").map { it.trim() }.filter { it.isNotBlank() }
        val artist = parts.getOrNull(1) ?: parts.firstOrNull() ?: "Various Artists"
        val year = parts.lastOrNull { it.matches(Regex("\\d{4}")) }
        val art = extractBestArtwork(renderer.objOrNull("thumbnail")?.objOrNull("musicThumbnailRenderer"))
        return Album(
            id = "ytm_alb:$browseId",
            providerId = browseId,
            provider = ProviderSource.YOUTUBE_MUSIC,
            title = title,
            artistId = "ytm_art:${artist.lowercase().replace(Regex("[^a-z0-9]"), "_")}",
            artistName = artist,
            artwork = art,
            releaseDate = year
        )
    }

    private fun parsePlaylistListItem(renderer: JsonObject): Playlist? {
        val browseId = renderer.objOrNull("navigationEndpoint")
            ?.objOrNull("browseEndpoint")
            ?.stringOrNull("browseId")
            ?: return null
        val columns = renderer.arrayOrNull("flexColumns").orEmpty()
        val title = columns.getOrNull(0)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.joinedRuns()
            ?.trim()
            ?: return null
        val meta = columns.getOrNull(1)?.objOrNull()
            ?.objOrNull("musicResponsiveListItemFlexColumnRenderer")
            ?.objOrNull("text")
            ?.joinedRuns()
            .orEmpty()
        val owner = meta.split("•", "\u0007").map { it.trim() }.firstOrNull() ?: "Playlist"
        val art = extractBestArtwork(renderer.objOrNull("thumbnail")?.objOrNull("musicThumbnailRenderer"))
        return Playlist(
            id = "ytm:$browseId",
            providerId = browseId,
            provider = ProviderSource.YOUTUBE_MUSIC,
            name = title,
            ownerName = owner,
            artwork = art
        )
    }

    private suspend fun <T> postInnerTube(
        endpoint: String,
        body: JsonObject,
        parser: (JsonObject) -> T
    ): AppResult<T> {
        return try {
            val response = httpClient.post("$BASE_URL/$endpoint?prettyPrint=false") {
                contentType(ContentType.Application.Json)
                header("Origin", "https://music.youtube.com")
                header("Referer", "https://music.youtube.com/")
                setBody(body.toString())
            }
            if (response.status != HttpStatusCode.OK) {
                return AppResult.Error(
                    AppError.ProviderUnavailable("Music catalog", "HTTP ${response.status.value}")
                )
            }
            val text = response.bodyAsText()
            val root = MusifyJson.parseToJsonElement(text).jsonObject
            AppResult.Success(parser(root))
        } catch (e: Throwable) {
            MusifyLogger.w("MusifyYTMusic", "InnerTube $endpoint failed: ${e.message}")
            AppResult.Error(classifyNetworkError("Music catalog", e))
        }
    }

    private fun buildContext(): JsonObject = buildJsonObject {
        put("client", buildJsonObject {
            put("clientName", "WEB_REMIX")
            put("clientVersion", CLIENT_VERSION)
            put("hl", language)
            put("gl", region)
        })
    }

    private fun findShelves(root: JsonObject): List<JsonObject> {
        val sections = root.objOrNull("contents")
            ?.objOrNull("tabbedSearchResultsRenderer")
            ?.arrayOrNull("tabs")
            ?.firstOrNull()?.objOrNull()
            ?.objOrNull("tabRenderer")
            ?.objOrNull("content")
            ?.objOrNull("sectionListRenderer")
            ?.arrayOrNull("contents")
            .orEmpty()
        return sections.mapNotNull { it.objOrNull()?.objOrNull("musicShelfRenderer") }
    }

    private fun browseSections(root: JsonObject): List<JsonObject> {
        return root.objOrNull("contents")
            ?.objOrNull("singleColumnBrowseResultsRenderer")
            ?.arrayOrNull("tabs")
            ?.firstOrNull()?.objOrNull()
            ?.objOrNull("tabRenderer")
            ?.objOrNull("content")
            ?.objOrNull("sectionListRenderer")
            ?.arrayOrNull("contents")
            .orEmpty()
            .mapNotNull { it.objOrNull() }
    }

    private fun extractBestArtwork(thumbRenderer: JsonObject?): ArtworkUrls {
        val thumbs = thumbRenderer?.objOrNull("thumbnail")?.arrayOrNull("thumbnails").orEmpty()
        return extractBestArtworkFromList(thumbs)
    }

    private fun extractBestArtworkFromList(thumbs: List<JsonElement>): ArtworkUrls {
        val url = thumbs.lastOrNull()?.objOrNull()?.stringOrNull("url") ?: return ArtworkUrls()
        val highRes = if (url.contains("googleusercontent.com") && url.contains("=w")) {
            url.substringBefore("=w") + "=w544-h544-l90-rj"
        } else {
            url
        }
        val thumb = if (url.contains("googleusercontent.com") && url.contains("=w")) {
            url.substringBefore("=w") + "=w180-h180-l90-rj"
        } else {
            url
        }
        return ArtworkUrls(small = thumb, medium = thumb, large = highRes)
    }

    private fun buildQueryForCategory(query: String, category: SearchCategory): String {
        val trimmed = query.trim()
        return when {
            trimmed.isNotEmpty() -> trimmed
            category != SearchCategory.ALL -> "${category.label} songs"
            else -> ""
        }
    }

    private fun SearchCategory.toLanguageOrNull(): String? = when (this) {
        SearchCategory.HINDI -> "Hindi"
        SearchCategory.PUNJABI -> "Punjabi"
        SearchCategory.TAMIL -> "Tamil"
        SearchCategory.TELUGU -> "Telugu"
        else -> null
    }

    private fun parseDurationMs(raw: String): Long {
        val parts = raw.trim().split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60L + parts[1]) * 1000L
            3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
            else -> 0L
        }
    }

    private fun JsonObject.objOrNull(key: String): JsonObject? =
        (this[key] as? JsonObject)

    private fun JsonObject.arrayOrNull(key: String): JsonArray? =
        (this[key] as? JsonArray)

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonElement.objOrNull(): JsonObject? = this as? JsonObject

    private fun JsonObject.joinedRuns(): String =
        arrayOrNull("runs")?.joinToString("") { it.objOrNull()?.stringOrNull("text").orEmpty() }.orEmpty()

    private companion object {
        const val BASE_URL = "https://music.youtube.com/youtubei/v1"
        const val CLIENT_VERSION = "1.20250101.01.00"
        const val SEARCH_SONGS_PARAMS = "EgWKAQIIAWoMEAMQBBAJEAoQBRAV"
        const val SEARCH_ARTISTS_PARAMS = "EgWKAQIgAWoMEAMQBBAJEAoQBRAV"
        const val SEARCH_ALBUMS_PARAMS = "EgWKAQIYAWoMEAMQBBAJEAoQBRAV"
        const val SEARCH_PLAYLISTS_PARAMS = "EgeKAQQoAEABagwQAxAEEAkQChAFEBU%3D"
        const val CHART_INDEX_TTL_MS = 6 * 60 * 60 * 1000L
        val DURATION_REGEX = Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")
    }
}
