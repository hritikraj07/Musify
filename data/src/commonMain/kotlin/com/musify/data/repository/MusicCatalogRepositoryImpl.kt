package com.musify.data.repository

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.SearchNormalizer
import com.musify.core.time.currentTimeMillis
import com.musify.core.time.localDateKey
import com.musify.data.local.CachedHomeData
import com.musify.data.local.CatalogCacheStore
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.remote.charts.IndiaChartsProvider
import com.musify.data.remote.ytmusic.YouTubeMusicCatalogProvider
import com.musify.data.source.MusicSourceManager
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.HomeFeed
import com.musify.domain.model.LanguageClassifier
import com.musify.domain.model.Playlist
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.SearchResults
import com.musify.domain.model.Track
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LocalMusicProvider
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.SearchProvider
import com.musify.domain.recommendation.RecommendationEngine
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.ListeningTelemetryRepository
import com.musify.domain.repository.MusicCatalogRepository
import com.musify.domain.search.SearchRanker
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

class MusicCatalogRepositoryImpl(
    private val searchProviders: List<SearchProvider>,
    private val metadataProviders: List<MetadataProvider>,
    private val localMusicProvider: LocalMusicProvider,
    private val libraryRepository: LibraryRepository,
    private val catalogCacheStore: CatalogCacheStore,
    private val playbackSessionStore: PlaybackSessionStore,
    private val connectivityStatusProvider: ConnectivityStatusProvider,
    private val deduplicator: TrackDeduplicator = TrackDeduplicator(),
    private val ranker: SearchRanker = SearchRanker(),
    private val recommendationEngine: RecommendationEngine = RecommendationEngine(deduplicator),
    private val listeningTelemetry: ListeningTelemetryRepository? = null,
    private val youtubeMusicProvider: YouTubeMusicCatalogProvider? = null,
    private val indiaChartsProvider: IndiaChartsProvider? = null,
    private val sourceManager: MusicSourceManager = MusicSourceManager(searchProviders)
) : MusicCatalogRepository {

    override fun getProviderCapabilities(): List<ProviderCapabilities> =
        searchProviders.map { it.capabilities() }

    override suspend fun loadTrendingHindiChart(forceRefresh: Boolean): AppResult<ChartSnapshot> {
        val now = currentTimeMillis()
        val cachedChart = listeningTelemetry?.getChartSnapshot(HINDI_CHART_KEY)
        val isOnline = connectivityStatusProvider.isOnline.value
        val sameDay = cachedChart != null && localDateKey(cachedChart.fetchedAtMs) == localDateKey(now)
        val fresh = sameDay && cachedChart.tracks.isNotEmpty()

        if (!isOnline || (!forceRefresh && fresh)) {
            if (cachedChart != null && cachedChart.tracks.isNotEmpty()) {
                return AppResult.Success(cachedChart)
            }
            if (!isOnline) {
                return AppResult.Error(AppError.NetworkUnavailable("Offline: trending chart unavailable."))
            }
        }

        // Primary: dynamic YouTube Music India Hindi weekly chart (exact rankings)
        youtubeMusicProvider?.fetchRankedIndiaLanguageChart("Hindi", limit = 40)?.let { res ->
            if (res is AppResult.Success && res.data.tracks.isNotEmpty()) {
                val snapshot = res.data.copy(chartKey = HINDI_CHART_KEY)
                listeningTelemetry?.saveChartSnapshot(snapshot)
                return AppResult.Success(snapshot)
            }
        }

        // Secondary: Official Apple India Most-Played RSS filtered strictly to Hindi/Bollywood
        indiaChartsProvider?.fetchIndiaMostPlayed(limit = 50)?.let { res ->
            if (res is AppResult.Success && res.data.tracks.isNotEmpty()) {
                val hindiOnly = res.data.tracks
                    .filter { t ->
                        val lang = t.language ?: LanguageClassifier.classify(t.title, t.artistName, t.albumName, t.genre, tags = t.tags)
                        lang == "Hindi"
                    }
                    .mapIndexed { idx, t -> t.copy(chartRank = idx + 1, language = "Hindi") }
                if (hindiOnly.isNotEmpty()) {
                    val snapshot = ChartSnapshot(
                        chartKey = HINDI_CHART_KEY,
                        title = "Trending Hindi Songs",
                        sourceLabel = "India Top Songs Chart",
                        isOfficialRanked = true,
                        tracks = hindiOnly,
                        fetchedAtMs = now
                    )
                    listeningTelemetry?.saveChartSnapshot(snapshot)
                    return AppResult.Success(snapshot)
                }
            }
        }

        // Fallback: stale cached chart snapshot if network sources failed temporarily
        if (cachedChart != null && cachedChart.tracks.isNotEmpty()) {
            return AppResult.Success(cachedChart)
        }

        return AppResult.Error(AppError.ProviderUnavailable("Trending Hindi Songs", "Unable to refresh chart right now."))
    }

    override suspend fun loadHomeFeed(forceRefresh: Boolean): AppResult<HomeFeed> = coroutineScope {
        val now = currentTimeMillis()
        val recentlyPlayed = libraryRepository.observeRecentlyPlayed().first()
        val likedTracks = libraryRepository.observeLikedTracks().first()
        val likedIds = likedTracks.map { it.id }.toSet()
        val userPlaylists = libraryRepository.observeUserPlaylists().first()
        val savedSession = playbackSessionStore.loadSession()
        val events = listeningTelemetry?.getRecentEvents(limit = 250).orEmpty()
        val tasteProfile = recommendationEngine.buildTasteProfile(events, likedIds, now)
        listeningTelemetry?.saveTasteProfile(tasteProfile)
        val recentlyRecKeys = listeningTelemetry?.getRecentlyRecommendedKeys(sinceMs = now - REC_COOLDOWN_MS).orEmpty()

        val continueListening = savedSession?.let { sess ->
            sess.queueTracks.getOrNull(sess.currentIndex)
        } ?: recentlyPlayed.firstOrNull()

        val localTracks = if (localMusicProvider.hasPermission()) {
            localMusicProvider.scanLocalTracks().getOrNull().orEmpty()
        } else {
            emptyList()
        }

        val cached = catalogCacheStore.getHomeCache()
        val isOnline = connectivityStatusProvider.isOnline.value
        val cacheFresh = cached != null &&
            cached.cacheVersion >= HOME_CACHE_VERSION &&
            (now - cached.cachedAtMs) < HOME_CACHE_TTL_MS
        val cachedHindi = listeningTelemetry?.getChartSnapshot(HINDI_CHART_KEY)
        val hindiChartFresh = cachedHindi != null &&
            cachedHindi.tracks.isNotEmpty() &&
            localDateKey(cachedHindi.fetchedAtMs) == localDateKey(now)

        if (!isOnline || (!forceRefresh && cacheFresh && hindiChartFresh)) {
            if (cached != null) {
                return@coroutineScope AppResult.Success(
                    assembleCrossDeduplicatedHomeFeed(
                        recentlyPlayed = recentlyPlayed,
                        likedTracks = likedTracks,
                        continueListening = continueListening,
                        trendingHindiSnapshot = cachedHindi,
                        popularIndianPool = cached.popularTracks,
                        newReleasesPool = cached.newReleases,
                        recommendedPool = cached.recommendedTracks,
                        featuredPlaylists = (cached.trendingPlaylists + userPlaylists).distinctBy { it.id },
                        userPlaylists = userPlaylists,
                        tasteProfile = tasteProfile,
                        events = events,
                        recentlyRecKeys = recentlyRecKeys,
                        localTracksCount = localTracks.size
                    )
                )
            }
            if (!isOnline) {
                return@coroutineScope if (recentlyPlayed.isNotEmpty() || localTracks.isNotEmpty() || userPlaylists.isNotEmpty()) {
                    AppResult.Success(
                        HomeFeed(
                            recentlyPlayed = recentlyPlayed,
                            continueListening = continueListening,
                            recentAlbumsAndPlaylists = userPlaylists,
                            localTracksCount = localTracks.size
                        )
                    )
                } else {
                    AppResult.Error(AppError.NetworkUnavailable())
                }
            }
        }

        val activeSources = sourceManager.activeCatalogProviders().map { it.source }.toSet()
        val activeMetadataProviders = metadataProviders.filter { it.source in activeSources }

        val hindiChartDeferred = async { loadTrendingHindiChart(forceRefresh = forceRefresh).getOrNull() }
        val indiaRssDeferred = async { indiaChartsProvider?.fetchIndiaMostPlayed(limit = 40)?.getOrNull()?.tracks.orEmpty() }

        val popularDeferred = async {
            val all = mutableListOf<Track>()
            var lastError: AppError? = null
            for (provider in activeMetadataProviders) {
                when (val res = provider.fetchPopularTracks(limit = 20)) {
                    is AppResult.Success -> {
                        sourceManager.healthMonitor.recordSuccess(provider.source)
                        all += res.data
                    }
                    is AppResult.Error -> {
                        sourceManager.healthMonitor.recordFailure(provider.source)
                        lastError = res.error
                    }
                }
            }
            if (all.isEmpty() && lastError != null) AppResult.Error(lastError) else AppResult.Success(deduplicator.deduplicate(all))
        }

        val newReleasesDeferred = async {
            val all = mutableListOf<Track>()
            for (provider in activeMetadataProviders) {
                val res = provider.fetchNewReleases(limit = 16)
                if (res is AppResult.Success) all += res.data
            }
            deduplicator.deduplicate(all)
        }

        val playlistsDeferred = async {
            val all = mutableListOf<Playlist>()
            // Prioritize India chart playlists ahead of niche provider playlists
            youtubeMusicProvider?.fetchTrendingPlaylists(limit = 10)?.getOrNull()?.let { all += it }
            for (provider in activeMetadataProviders) {
                if (provider.source == ProviderSource.YOUTUBE_MUSIC) continue
                val res = provider.fetchTrendingPlaylists(limit = 10)
                if (res is AppResult.Success) all += res.data
            }
            all.distinctBy { it.id }
        }

        val seedTrack = likedTracks.firstOrNull()
            ?: events.firstOrNull { it.trackSnapshot != null && it.completionFraction >= 0.4f }?.trackSnapshot
            ?: recentlyPlayed.firstOrNull()
        val topArtistSeed = tasteProfile.recentArtists.firstOrNull()
            ?: seedTrack?.artistName?.let { SearchNormalizer.extractArtistCandidates(it).firstOrNull() }

        val relatedDeferred = async {
            val recs = mutableListOf<Track>()
            if (seedTrack != null) {
                // Prefer YouTube Music RDAMVM radio when available for richer Hindi/global similarity
                youtubeMusicProvider?.fetchRelatedTracks(seedTrack, limit = 18)?.getOrNull()?.let { recs += it }
                val matchingProvider = activeMetadataProviders.firstOrNull {
                    it.source == seedTrack.provider && it.source != ProviderSource.YOUTUBE_MUSIC
                }
                if (matchingProvider != null) {
                    matchingProvider.fetchRelatedTracks(seedTrack, limit = 12).getOrNull()?.let { recs += it }
                }
            }
            deduplicator.deduplicate(recs)
        }

        val similarArtistDeferred = async {
            if (topArtistSeed.isNullOrBlank()) return@async emptyList<Track>()
            val results = mutableListOf<Track>()
            youtubeMusicProvider?.searchTracks("$topArtistSeed songs", SearchCategory.ALL, 0, 12)?.getOrNull()?.let {
                results += it
            }
            deduplicator.deduplicate(results)
        }

        val hindiSnapshot = hindiChartDeferred.await()
        val indiaRssTracks = indiaRssDeferred.await()
        val popularRes = popularDeferred.await()
        val newReleases = newReleasesDeferred.await()
        val trendingPlaylists = playlistsDeferred.await()
        val relatedPool = relatedDeferred.await()
        val similarArtistTracks = similarArtistDeferred.await()

        val popularCombined = deduplicator.deduplicate(
            indiaRssTracks + hindiSnapshot?.tracks.orEmpty() + popularRes.getOrNull().orEmpty()
        )
        val combinedRecPool = deduplicator.deduplicate(
            relatedPool + similarArtistTracks + popularCombined + newReleases
        )

        if (popularCombined.isEmpty() && cached == null && popularRes is AppResult.Error) {
            return@coroutineScope AppResult.Error(popularRes.error)
        }

        catalogCacheStore.saveHomeCache(
            CachedHomeData(
                popularTracks = popularCombined,
                newReleases = newReleases,
                trendingPlaylists = trendingPlaylists,
                recommendedTracks = relatedPool,
                cachedAtMs = now,
                cacheVersion = HOME_CACHE_VERSION
            )
        )

        val feed = assembleCrossDeduplicatedHomeFeed(
            recentlyPlayed = recentlyPlayed,
            likedTracks = likedTracks,
            continueListening = continueListening,
            trendingHindiSnapshot = hindiSnapshot ?: cachedHindi,
            popularIndianPool = indiaRssTracks.ifEmpty { popularCombined },
            newReleasesPool = newReleases,
            recommendedPool = combinedRecPool,
            featuredPlaylists = (trendingPlaylists + userPlaylists).distinctBy { it.id },
            userPlaylists = userPlaylists,
            tasteProfile = tasteProfile,
            events = events,
            recentlyRecKeys = recentlyRecKeys,
            localTracksCount = localTracks.size,
            similarArtistName = topArtistSeed,
            similarArtistPool = similarArtistTracks
        )

        // Track shown personalized keys for future freshness cooldowns
        val shownKeys = feed.topSongsForYou.map { deduplicator.canonicalKey(it) }
        if (shownKeys.isNotEmpty()) {
            listeningTelemetry?.markRecommended(shownKeys, now)
        }
        AppResult.Success(feed)
    }

    private fun assembleCrossDeduplicatedHomeFeed(
        recentlyPlayed: List<Track>,
        likedTracks: List<Track>,
        continueListening: Track?,
        trendingHindiSnapshot: ChartSnapshot?,
        popularIndianPool: List<Track>,
        newReleasesPool: List<Track>,
        recommendedPool: List<Track>,
        featuredPlaylists: List<Playlist>,
        userPlaylists: List<Playlist>,
        tasteProfile: com.musify.domain.model.UserTasteProfile,
        events: List<com.musify.domain.model.ListeningEvent>,
        recentlyRecKeys: Set<String>,
        localTracksCount: Int,
        similarArtistName: String? = tasteProfile.recentArtists.firstOrNull(),
        similarArtistPool: List<Track> = emptyList()
    ): HomeFeed {
        val usedKeys = HashSet<String>()
        val likedKeys = likedTracks.map { deduplicator.canonicalKey(it) }.toSet()

        fun claimUnique(items: List<Track>, max: Int): List<Track> {
            val out = mutableListOf<Track>()
            for (t in deduplicator.deduplicate(items)) {
                if (out.size >= max) break
                val k = deduplicator.canonicalKey(t)
                if (usedKeys.add(k)) {
                    out.add(t)
                }
            }
            return out
        }

        // Cold start: keep official Trending Hindi chart #1..#12 intact first so rankings never start at #9.
        // Warm personalized profile: claim Top Songs For You first, then fill Trending Hindi without duplicates.
        val hindiRanked = trendingHindiSnapshot?.tracks.orEmpty()
        val topSongsForYou: List<Track>
        val trendingHindiDisplay: List<Track>
        if (!tasteProfile.isPersonalizedReady && hindiRanked.isNotEmpty()) {
            trendingHindiDisplay = claimUnique(hindiRanked, max = 12)
            val topCandidates = deduplicator.deduplicate(
                popularIndianPool + recommendedPool + hindiRanked.drop(12)
            )
            topSongsForYou = recommendationEngine.rankPersonalizedRecommendations(
                profile = tasteProfile,
                candidates = topCandidates,
                events = events,
                likedKeys = likedKeys,
                recentlyRecommendedKeys = recentlyRecKeys,
                excludedKeys = usedKeys.toSet(),
                maxItems = 8,
                maxPerArtist = 2
            )
            topSongsForYou.forEach { usedKeys.add(deduplicator.canonicalKey(it)) }
        } else {
            val topCandidates = deduplicator.deduplicate(
                recommendedPool + hindiRanked + popularIndianPool
            )
            topSongsForYou = recommendationEngine.rankPersonalizedRecommendations(
                profile = tasteProfile,
                candidates = topCandidates,
                events = events,
                likedKeys = likedKeys,
                recentlyRecommendedKeys = recentlyRecKeys,
                excludedKeys = emptySet(),
                maxItems = 8,
                maxPerArtist = 2
            )
            topSongsForYou.forEach { usedKeys.add(deduplicator.canonicalKey(it)) }
            trendingHindiDisplay = claimUnique(hindiRanked, max = 12)
        }

        // 3. Based on Your Listening (strict language match — never mislabel unrelated tracks)
        val topLangLabel = tasteProfile.topLanguages.entries.firstOrNull()?.key?.replaceFirstChar { it.uppercase() }
        val basedOnSource = if (topLangLabel != null) {
            recommendedPool.filter { t ->
                val lang = t.language ?: LanguageClassifier.classify(t.title, t.artistName, t.albumName, t.genre, tags = t.tags)
                lang.equals(topLangLabel, ignoreCase = true)
            }
        } else {
            recommendedPool
        }
        val basedOnClaimed = if (tasteProfile.isPersonalizedReady) claimUnique(basedOnSource, max = 10) else emptyList()
        val basedOnListening = if (basedOnClaimed.size >= 2) basedOnClaimed else emptyList()
        val basedOnLabel = when {
            topLangLabel != null -> "More $topLangLabel tracks matching your taste"
            else -> "Inspired by songs you played"
        }

        // 4. Similar to <Artist>
        val similarToArtist = if (!similarArtistName.isNullOrBlank()) {
            claimUnique(similarArtistPool, max = 10)
        } else emptyList()

        // 5. Discover New Music
        val discoverNew = claimUnique(newReleasesPool, max = 8)

        // 6. Popular Indian Music (diverse non-duplicate Indian chart/regional hits)
        val popularIndian = claimUnique(popularIndianPool, max = 10)

        return HomeFeed(
            recentlyPlayed = recentlyPlayed,
            continueListening = continueListening,
            topSongsForYou = topSongsForYou,
            isPersonalizedForYou = tasteProfile.isPersonalizedReady,
            trendingHindiTracks = trendingHindiDisplay,
            trendingHindiSourceLabel = trendingHindiSnapshot?.sourceLabel,
            trendingHindiIsOfficialChart = trendingHindiSnapshot?.isOfficialRanked == true,
            trendingHindiUpdatedAtMs = trendingHindiSnapshot?.fetchedAtMs ?: 0L,
            basedOnListeningTracks = basedOnListening,
            basedOnListeningLabel = if (basedOnListening.isNotEmpty()) basedOnLabel else null,
            similarArtistName = if (similarToArtist.isNotEmpty()) similarArtistName else null,
            similarArtistTracks = similarToArtist,
            discoverNewMusic = discoverNew,
            popularIndianMusic = popularIndian,
            recommendedTracks = basedOnListening.ifEmpty { popularIndian },
            popularTracks = trendingHindiDisplay.ifEmpty { popularIndian },
            newReleases = discoverNew,
            madeForYou = topSongsForYou,
            featuredPlaylists = featuredPlaylists,
            recentAlbumsAndPlaylists = (userPlaylists + featuredPlaylists).distinctBy { it.id },
            localTracksCount = localTracksCount
        )
    }

    override suspend fun search(
        query: String,
        category: SearchCategory,
        offset: Int,
        limit: Int,
        seenDedupeKeys: Set<String>
    ): AppResult<SearchResults> = coroutineScope {
        val trimmed = query.trim()
        if (trimmed.isEmpty() && category == SearchCategory.ALL) {
            return@coroutineScope AppResult.Success(SearchResults(query = ""))
        }

        val cacheKey = "${trimmed.lowercase()}|${category.name}|$offset|$limit"
        if (!connectivityStatusProvider.isOnline.value) {
            val cached = catalogCacheStore.getSearchCache(cacheKey)
            return@coroutineScope if (cached != null) {
                AppResult.Success(cached)
            } else {
                AppResult.Error(AppError.NetworkUnavailable("Offline: no cached results for \"$trimmed\"."))
            }
        }

        val activeProviders = sourceManager.activeCatalogProviders()
            .ifEmpty { sourceManager.catalogSearchProviders.filter { it.capabilities().isConfigured } }
        val expandedQueries = if (trimmed.isEmpty()) listOf(category.label) else SearchNormalizer.expandSearchQueries(trimmed)
        val primaryQuery = expandedQueries.first()

        // Query all healthy catalogue + full-stream providers concurrently with per-call timeouts.
        // Record a circuit-breaker failure only if every expanded query for a provider failed.
        val tracksDeferred = async {
            val providerOutcomes = activeProviders.map { provider ->
                async {
                    val perQuery = expandedQueries.map { q ->
                        async {
                            withTimeoutOrNull(SEARCH_PROVIDER_TIMEOUT_MS) {
                                runCatching { provider.searchTracks(q, category, offset, limit) }
                                    .getOrElse { AppResult.Error(AppError.ProviderUnavailable(provider.source.name, it.message ?: "Search failed")) }
                            } ?: AppResult.Error(AppError.ProviderUnavailable(provider.source.name, "Timed out"))
                        }
                    }.awaitAll()
                    val anySuccess = perQuery.any { it is AppResult.Success }
                    if (anySuccess) {
                        sourceManager.healthMonitor.recordSuccess(provider.source)
                    } else {
                        sourceManager.healthMonitor.recordFailure(provider.source)
                    }
                    perQuery
                }
            }.awaitAll().flatten()

            val collected = mutableListOf<Track>()
            var lastError: AppError? = null
            for (res in providerOutcomes) {
                when (res) {
                    is AppResult.Success -> collected += res.data
                    is AppResult.Error -> {
                        com.musify.core.logging.MusifyLogger.w("SearchAggregator", "Provider error during search: ${res.error.message}")
                        lastError = res.error
                    }
                }
            }

            if (offset == 0 && localMusicProvider.hasPermission()) {
                val local = localMusicProvider.scanLocalTracks().getOrNull().orEmpty()
                val normQ = SearchNormalizer.normalizeForSearch(primaryQuery)
                collected += local.filter { t ->
                    SearchNormalizer.normalizeForSearch(t.title).contains(normQ) ||
                        SearchNormalizer.normalizeForSearch(t.artistName).contains(normQ) ||
                        SearchNormalizer.normalizeForSearch(t.albumName.orEmpty()).contains(normQ)
                }
            }
            Pair(collected, lastError)
        }

        val artistsDeferred = async {
            if (offset > 0 || trimmed.isEmpty()) emptyList()
            else activeProviders.map { provider ->
                async {
                    withTimeoutOrNull(SEARCH_PROVIDER_TIMEOUT_MS) {
                        runCatching { provider.searchArtists(primaryQuery, limit = 8).getOrNull() }.getOrNull()
                    }.orEmpty()
                }
            }.awaitAll().flatten().distinctBy { "${it.provider}:${it.providerId}" }
        }

        val albumsDeferred = async {
            if (offset > 0 || trimmed.isEmpty()) emptyList()
            else activeProviders.map { provider ->
                async {
                    withTimeoutOrNull(SEARCH_PROVIDER_TIMEOUT_MS) {
                        runCatching { provider.searchAlbums(primaryQuery, limit = 8).getOrNull() }.getOrNull()
                    }.orEmpty()
                }
            }.awaitAll().flatten().distinctBy { "${it.provider}:${it.providerId}" }
        }

        val playlistsDeferred = async {
            if (offset > 0 || trimmed.isEmpty()) emptyList()
            else activeProviders.map { provider ->
                async {
                    withTimeoutOrNull(SEARCH_PROVIDER_TIMEOUT_MS) {
                        runCatching { provider.searchPlaylists(primaryQuery, limit = 8).getOrNull() }.getOrNull()
                    }.orEmpty()
                }
            }.awaitAll().flatten().distinctBy { "${it.provider}:${it.providerId}" }
        }

        val (rawTracks, trackError) = tracksDeferred.await()
        val artists = artistsDeferred.await()
        val albums = albumsDeferred.await()
        val playlists = playlistsDeferred.await()

        if (rawTracks.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty() && trackError != null) {
            return@coroutineScope AppResult.Error(trackError)
        }

        // Deduplicate cross-provider & across pagination pages
        val dedupedTracks = deduplicator.deduplicate(rawTracks)
            .filter { offset == 0 || deduplicator.canonicalKey(it) !in seenDedupeKeys }

        val partitioned = if (offset == 0 && trimmed.isNotBlank()) {
            val rankedFirst = ranker.rankTracks(trimmed, dedupedTracks)
            val topSeed = rankedFirst.firstOrNull { it.provider == ProviderSource.YOUTUBE_MUSIC } ?: rankedFirst.firstOrNull()
            val providerRelated = if (topSeed != null && youtubeMusicProvider != null) {
                withTimeoutOrNull(RELATED_TIMEOUT_MS) {
                    runCatching { youtubeMusicProvider.fetchRelatedTracks(topSeed, limit = 15).getOrNull() }.getOrNull()
                }.orEmpty()
            } else emptyList()
            val cleanRelated = deduplicator.deduplicate(providerRelated)
                .filter { deduplicator.canonicalKey(it) !in seenDedupeKeys }
            ranker.partitionTopMatchesAndRelated(
                query = trimmed,
                tracks = dedupedTracks,
                providerRelatedCandidates = cleanRelated,
                maxTopMatches = 5
            )
        } else {
            SearchRanker.PartitionedSearchResults(
                topMatches = emptyList(),
                relatedSongs = ranker.rankTracks(trimmed, dedupedTracks)
            )
        }

        val allOrdered = (partitioned.topMatches + partitioned.relatedSongs)
        val updatedSeenKeys = seenDedupeKeys + allOrdered.map { deduplicator.canonicalKey(it) }

        val results = SearchResults(
            query = trimmed,
            tracks = allOrdered,
            topMatches = partitioned.topMatches,
            relatedTracks = partitioned.relatedSongs,
            seenDedupeKeys = updatedSeenKeys,
            artists = artists,
            albums = albums,
            playlists = playlists,
            hasMoreTracks = rawTracks.size >= limit,
            nextOffset = offset + limit
        )
        if (allOrdered.isNotEmpty() || artists.isNotEmpty() || albums.isNotEmpty() || playlists.isNotEmpty()) {
            catalogCacheStore.saveSearchCache(cacheKey, results)
        }
        AppResult.Success(results)
    }

    override suspend fun getSearchSuggestions(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.length < 2 || !connectivityStatusProvider.isOnline.value) return emptyList()
        val expanded = SearchNormalizer.expandSearchQueries(trimmed).firstOrNull() ?: trimmed
        val suggestions = mutableListOf<String>()
        for (provider in sourceManager.activeCatalogProviders()) {
            suggestions += provider.fetchSuggestions(expanded).getOrNull().orEmpty()
        }
        return suggestions.distinctBy { it.lowercase() }.take(6)
    }

    override suspend fun getRelatedTracks(track: Track, limit: Int): AppResult<List<Track>> {
        if (!connectivityStatusProvider.isOnline.value) {
            return AppResult.Error(AppError.NetworkUnavailable())
        }
        // Prefer YouTube Music radio queue when available for richest Indian/global relatedness
        youtubeMusicProvider?.fetchRelatedTracks(track, limit)?.let { ytmRes ->
            if (ytmRes is AppResult.Success && ytmRes.data.isNotEmpty()) {
                val baseKey = deduplicator.canonicalKey(track)
                return AppResult.Success(
                    deduplicator.deduplicate(ytmRes.data)
                        .filterNot { it.id == track.id || deduplicator.canonicalKey(it) == baseKey }
                )
            }
        }
        val provider = metadataProviders.firstOrNull { it.source == track.provider }
            ?: metadataProviders.firstOrNull()
            ?: return AppResult.Success(emptyList())

        return when (val res = provider.fetchRelatedTracks(track, limit)) {
            is AppResult.Success -> {
                val baseKey = deduplicator.canonicalKey(track)
                val filtered = deduplicator.deduplicate(res.data)
                    .filterNot { it.id == track.id || deduplicator.canonicalKey(it) == baseKey }
                AppResult.Success(filtered)
            }
            is AppResult.Error -> res
        }
    }

    override suspend fun getPlaylistOrAlbumDetails(playlistId: String): AppResult<Playlist> {
        val localPlaylist = libraryRepository.getPlaylistById(playlistId)
        if (localPlaylist != null) return AppResult.Success(localPlaylist)

        val providerId = playlistId.substringAfter(":", playlistId)
        val provider = when {
            playlistId.startsWith("ytm", ignoreCase = true) ->
                metadataProviders.firstOrNull { it.source == ProviderSource.YOUTUBE_MUSIC }
            playlistId.startsWith("itunes", ignoreCase = true) ->
                metadataProviders.firstOrNull { it.source == ProviderSource.ITUNES }
            playlistId.startsWith("audius", ignoreCase = true) ->
                metadataProviders.firstOrNull { it.source == ProviderSource.AUDIUS }
            else -> metadataProviders.firstOrNull()
        } ?: return AppResult.Error(AppError.NotFound("No provider found for playlist."))

        return provider.fetchPlaylistDetails(providerId)
    }

    override suspend fun getArtistTracks(artistId: String): AppResult<List<Track>> {
        val providerId = artistId.substringAfter(":", artistId)
        val provider = when {
            artistId.startsWith("ytm", ignoreCase = true) ->
                metadataProviders.firstOrNull { it.source == ProviderSource.YOUTUBE_MUSIC }
            artistId.startsWith("itunes", ignoreCase = true) ->
                metadataProviders.firstOrNull { it.source == ProviderSource.ITUNES }
            artistId.startsWith("jamendo", ignoreCase = true) ->
                metadataProviders.firstOrNull { it.source == ProviderSource.JAMENDO }
            else -> metadataProviders.firstOrNull { it.source == ProviderSource.AUDIUS }
        } ?: return AppResult.Error(AppError.NotFound("No provider available for artist."))
        return provider.fetchArtistTracks(providerId, limit = 25)
    }

    override suspend fun getLocalTracks(): AppResult<List<Track>> = localMusicProvider.scanLocalTracks()

    override suspend fun hasLocalAudioPermission(): Boolean = localMusicProvider.hasPermission()

    private companion object {
        const val HOME_CACHE_VERSION = 2
        const val HOME_CACHE_TTL_MS = 15 * 60 * 1000L
        const val REC_COOLDOWN_MS = 6 * 60 * 60 * 1000L
        const val HINDI_CHART_KEY = "trending_hindi_india"
        const val SEARCH_PROVIDER_TIMEOUT_MS = 4_500L
        const val RELATED_TIMEOUT_MS = 2_000L
    }
}
