package com.musify.data.playback

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.text.SearchNormalizer
import com.musify.core.text.TrackVersionTag
import com.musify.core.text.normalizeAlbumName
import com.musify.core.text.parseTrackTitle
import com.musify.core.time.currentTimeMillis
import com.musify.data.remote.custom.AuthorizedCustomCatalogProvider
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.DownloadEligibility
import com.musify.domain.model.PlaybackAvailability
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.ResolvedAudioSource
import com.musify.domain.model.SearchCategory
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.provider.AudioSourceResolver
import com.musify.domain.provider.LocalMusicProvider
import com.musify.domain.provider.MusicMetadataEnricher
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.SearchProvider
import com.musify.domain.repository.DownloadRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.math.abs

/**
 * Centralized multi-source audio resolution pipeline:
 * Track Metadata -> Track Matching -> Source Resolution -> Source Validation.
 *
 * Ensures preview clips (e.g., 30-second promotional URLs) and expired/invalid streams
 * are accurately classified and upgraded to legitimate full-length streams or
 * local/downloaded files whenever available without fabricating full duration or
 * bypassing provider access rules.
 */
class AudioSourceResolverImpl(
    private val streamProviders: List<PlaybackStreamProvider>,
    private val fullTrackSearchProviders: List<SearchProvider>,
    private val downloadRepository: DownloadRepository? = null,
    private val localMusicProvider: LocalMusicProvider? = null,
    private val previewFallbackSearchProvider: SearchProvider? = null,
    private val metadataEnrichers: List<MusicMetadataEnricher> = emptyList(),
    private val clockMs: () -> Long = { currentTimeMillis() },
    private val youtubeEmbedResolver: (suspend (Track) -> Track?)? = null
) : AudioSourceResolver {

    private data class CachedResolution(
        val source: ResolvedAudioSource,
        val cachedAtMs: Long
    )

    // Lock-free copy-on-write bounded cache so concurrent queue prefetches never race
    // and stale/preview entries can never overwrite a valid full-track resolution.
    @Volatile
    private var upgradedTrackCache: Map<String, CachedResolution> = emptyMap()

    @Volatile
    private var refusedUrls: Map<String, Long> = emptyMap()

    @Volatile
    private var rateLimitedProviders: Map<ProviderSource, Long> = emptyMap()

    @Volatile
    private var correlationSeq: Long = 0L

    override fun markUrlRefused(trackId: String, streamUrl: String?) {
        val now = clockMs()
        if (!streamUrl.isNullOrBlank()) {
            val pruned = refusedUrls.filterValues { now - it < REFUSED_URL_TTL_MS }.toMutableMap()
            pruned[streamUrl] = now
            refusedUrls = pruned
        }
        upgradedTrackCache = upgradedTrackCache - trackId
        MusifyLogger.w(
            "AudioSourceResolver",
            "res-refuse track=$trackId url=${streamUrl?.let { MusifyLogger.sanitize(it).take(80) } ?: "-"}"
        )
    }

    override fun markProviderRateLimited(providerSource: ProviderSource) {
        val now = clockMs()
        val pruned = rateLimitedProviders.filterValues { now - it < RATE_LIMIT_COOLDOWN_MS }.toMutableMap()
        pruned[providerSource] = now
        rateLimitedProviders = pruned
        MusifyLogger.w("AudioSourceResolver", "res-ratelimit provider=$providerSource cooldownMs=$RATE_LIMIT_COOLDOWN_MS")
    }

    private fun isUrlRefused(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val at = refusedUrls[url] ?: return false
        return clockMs() - at < REFUSED_URL_TTL_MS
    }

    private fun isProviderCoolingDown(source: ProviderSource): Boolean {
        val at = rateLimitedProviders[source] ?: return false
        return clockMs() - at < RATE_LIMIT_COOLDOWN_MS
    }

    override suspend fun resolveForPlayback(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): ResolvedAudioSource = resolveForPlaybackInternal(
        track = track,
        qualityPreference = qualityPreference,
        allowPreviewFallback = true
    )

    private suspend fun resolveForPlaybackInternal(
        track: Track,
        qualityPreference: AudioQualityPreference,
        allowPreviewFallback: Boolean
    ): ResolvedAudioSource {
        // Return already-verified full track or cached upgrade if still valid and unexpired
        getValidCachedFullTrack(track.id)?.let { cached ->
            logResolution(track.id, cached, cachedHit = true)
            return cached
        }

        // 1. Local file or offline downloaded copy always wins cleanly
        resolveOfflineOrLocalMatch(track)?.let { localOrDownloaded ->
            putCachedFullTrack(track.id, localOrDownloaded)
            logResolution(track.id, localOrDownloaded)
            return localOrDownloaded
        }

        // 2. Determine whether incoming track is metadata-only, preview-only, expired, or full-length.
        // Treat legacy persisted yt://embed/ URIs as metadata-only so they resolve cleanly to ExoPlayer HTTPS audio.
        val nowMs = clockMs()
        val trackStreamExpired = track.streamExpiresAtMs != null &&
            track.streamExpiresAtMs!! <= nowMs + DownloadEligibility.STREAM_EXPIRY_LEEWAY_MS
        val customRefresh = resolveCustomTrackIfNeeded(
            track = track,
            forceRefresh = trackStreamExpired || isUrlRefused(track.streamUrl)
        )
        val effectiveTrack = customRefresh?.updatedTrack ?: track
        val initialStream = when {
            customRefresh != null -> customRefresh.urlResult
            else -> resolveProviderUrl(effectiveTrack, qualityPreference)
        }
        val initialError = (initialStream as? AppResult.Error)?.error
        val providerReportedStreamFailure = initialError is AppError.Unauthorized ||
            initialError is AppError.NotFound ||
            initialError is AppError.StreamUnavailable ||
            initialError is AppError.ProviderUnavailable ||
            initialError is AppError.ValidationError
        val rawCandidateUrl = when {
            initialStream is AppResult.Success -> initialStream.data
            providerReportedStreamFailure -> null
            trackStreamExpired -> null
            else -> effectiveTrack.streamUrl
        }
        val candidateUrl = rawCandidateUrl?.takeUnless { it.startsWith("yt://embed/", ignoreCase = true) }
        val refusedCandidate = isUrlRefused(candidateUrl)
        val validUrl = candidateUrl?.takeIf { isValidStreamUrl(it) && !refusedCandidate }
        val effectiveExpiresAt = effectiveTrack.streamExpiresAtMs
        val urlExpiredAfterResolve = effectiveExpiresAt != null && effectiveExpiresAt <= clockMs()
        val isInitialPreview = detectPreviewMismatch(effectiveTrack, validUrl, effectiveTrack.durationMs)
        val isExpiredOrInvalid = providerReportedStreamFailure ||
            refusedCandidate ||
            urlExpiredAfterResolve ||
            isProviderCoolingDown(effectiveTrack.provider) ||
            (!candidateUrl.isNullOrBlank() && validUrl == null) ||
            (trackStreamExpired && validUrl == null)

        // 3. If metadata-only, preview-only, expired, or missing stream, search authorized full-track sources in parallel
        if (isInitialPreview || validUrl.isNullOrBlank() || isExpiredOrInvalid) {
            val matchedFull = withTimeoutOrNull(FULL_TRACK_RESOLVE_TIMEOUT_MS) {
                findVerifiedFullLengthMatch(effectiveTrack, qualityPreference)
            }
            if (matchedFull != null) {
                putCachedFullTrack(track.id, matchedFull)
                logResolution(track.id, matchedFull)
                return matchedFull
            }
        }

        // 3b. For metadata-only catalog tracks (e.g. YouTube Music / India Charts) with no authorized
        // full-track match, try legitimate 30-second preview lookup honestly rather than silent failure.
        // Never downgrade a previously full-track source to a preview during transient errors/reconnects.
        if (allowPreviewFallback && validUrl.isNullOrBlank() && !isExpiredOrInvalid && previewFallbackSearchProvider != null) {
            val previewMatch = withTimeoutOrNull(PREVIEW_FALLBACK_TIMEOUT_MS) {
                findAuthorizedPreviewFallback(effectiveTrack)
            }
            if (previewMatch != null) {
                logResolution(track.id, previewMatch)
                return previewMatch
            }
        }

        // 4. Validate direct track URL and classify honestly
        val result = when {
            !validUrl.isNullOrBlank() && !isInitialPreview && !isExpiredOrInvalid && effectiveTrack.isStreamable -> {
                val resolvedDur = (effectiveTrack.fullDurationMs ?: effectiveTrack.durationMs).coerceAtLeast(effectiveTrack.durationMs)
                val cleanTrack = effectiveTrack.copy(
                    streamUrl = validUrl,
                    isPreviewOnly = false,
                    isDownloadable = effectiveTrack.isDownloadable,
                    durationMs = resolvedDur,
                    streamExpiresAtMs = effectiveExpiresAt,
                    attributionNote = null
                )
                val fullResult = ResolvedAudioSource(
                    trackId = track.id,
                    matchedRecordingId = effectiveTrack.id,
                    title = effectiveTrack.displayTitle,
                    artistName = effectiveTrack.artistName,
                    albumName = effectiveTrack.albumName,
                    expectedDurationMs = effectiveTrack.fullDurationMs ?: effectiveTrack.durationMs,
                    actualPlayableDurationMs = resolvedDur,
                    sourceType = effectiveTrack.sourceType,
                    providerSource = effectiveTrack.provider,
                    playbackUrl = validUrl,
                    isPreview = false,
                    availability = PlaybackAvailability.FULL_TRACK,
                    expiresAtMs = effectiveExpiresAt,
                    validationNote = "Verified full-length source",
                    resolvedTrack = cleanTrack
                )
                putCachedFullTrack(track.id, fullResult)
                fullResult
            }
            !validUrl.isNullOrBlank() && !isExpiredOrInvalid && effectiveTrack.isStreamable && allowPreviewFallback -> {
                // Legitimate 30s preview clip when no full-track alternative exists
                val previewDur = effectiveTrack.durationMs.coerceAtMost(35_000L).takeIf { it > 0L } ?: 30_000L
                val previewTrack = effectiveTrack.copy(
                    streamUrl = validUrl,
                    isPreviewOnly = true,
                    isDownloadable = false,
                    durationMs = previewDur,
                    streamExpiresAtMs = effectiveExpiresAt,
                    attributionNote = if (previewDur in 28_000L..32_000L) "30-second preview" else "${previewDur / 1000L}-second preview"
                )
                ResolvedAudioSource(
                    trackId = track.id,
                    matchedRecordingId = track.id,
                    title = track.displayTitle,
                    artistName = track.artistName,
                    albumName = track.albumName,
                    expectedDurationMs = track.fullDurationMs ?: track.durationMs,
                    actualPlayableDurationMs = previewDur,
                    sourceType = TrackSourceType.STREAMING,
                    providerSource = track.provider,
                    playbackUrl = validUrl,
                    isPreview = true,
                    availability = PlaybackAvailability.PREVIEW_ONLY,
                    fallbackAttempted = true,
                    validationNote = "Promotional preview only (no matching full-length open stream)",
                    resolvedTrack = previewTrack
                )
            }
            isExpiredOrInvalid -> {
                val errMsg = initialError?.message
                    ?: "Audio stream URL is expired or invalid for \"${track.displayTitle}\"."
                ResolvedAudioSource(
                    trackId = track.id,
                    matchedRecordingId = track.id,
                    title = track.displayTitle,
                    artistName = track.artistName,
                    albumName = track.albumName,
                    expectedDurationMs = track.fullDurationMs ?: track.durationMs,
                    actualPlayableDurationMs = 0L,
                    sourceType = track.sourceType,
                    providerSource = track.provider,
                    playbackUrl = null,
                    isPreview = track.isPreviewOnly,
                    availability = PlaybackAvailability.EXPIRED_OR_INVALID,
                    fallbackAttempted = true,
                    validationNote = "Stream expired or invalid",
                    errorDetail = errMsg,
                    resolvedTrack = track
                )
            }
            else -> {
                val errMsg = initialError?.message
                    ?: "No playable stream URL available for \"${track.displayTitle}\"."
                ResolvedAudioSource(
                    trackId = track.id,
                    matchedRecordingId = track.id,
                    title = track.displayTitle,
                    artistName = track.artistName,
                    albumName = track.albumName,
                    expectedDurationMs = track.fullDurationMs ?: track.durationMs,
                    actualPlayableDurationMs = 0L,
                    sourceType = track.sourceType,
                    providerSource = track.provider,
                    playbackUrl = null,
                    isPreview = track.isPreviewOnly,
                    availability = PlaybackAvailability.UNAVAILABLE,
                    fallbackAttempted = true,
                    validationNote = "Stream unavailable",
                    errorDetail = errMsg,
                    resolvedTrack = track.copy(isStreamable = false)
                )
            }
        }
        logResolution(track.id, result)
        return result
    }

    override suspend fun preResolveQueueTrack(track: Track): Track {
        getValidCachedFullTrack(track.id)?.let { return it.resolvedTrack }
        resolveOfflineOrLocalMatch(track)?.let { return it.resolvedTrack }
        if (track.provider == ProviderSource.AUDIUS &&
            track.streamUrl?.contains("cidstream", ignoreCase = true) == true
        ) {
            val refreshedUrl = (resolveProviderUrl(track, AudioQualityPreference.HIGH_WHEN_AVAILABLE) as? AppResult.Success)?.data
            if (!refreshedUrl.isNullOrBlank()) {
                return track.copy(streamUrl = refreshedUrl)
            }
        }
        if (track.provider == ProviderSource.CUSTOM_CATALOG &&
            track.streamExpiresAtMs != null &&
            track.streamExpiresAtMs!! <= clockMs() + DownloadEligibility.STREAM_EXPIRY_LEEWAY_MS
        ) {
            resolveCustomTrackIfNeeded(track, forceRefresh = true)?.let { return it.updatedTrack }
        }
        return track
    }

    override suspend fun refreshExpiredSource(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): ResolvedAudioSource {
        MusifyLogger.w(
            "MusifySourceResolver",
            "STREAM_EXPIRED reqId=${track.id} src=${track.provider} title=\"${track.displayTitle}\""
        )
        val wasFullTrack = !track.isPreviewOnly && track.provider.supportsFullStream
        evictCachedTrack(track.id)

        // Delegate to the owning provider so any optional API key / fresh endpoint is applied
        val refreshed = when {
            track.provider == ProviderSource.CUSTOM_CATALOG -> {
                // Let resolveForPlaybackInternal execute /resolve once to preserve exact HTTP error details.
                track.copy(streamUrl = null)
            }
            track.provider == ProviderSource.AUDIUS &&
                track.streamUrl?.contains("cidstream", ignoreCase = true) == true -> {
                val url = (resolveProviderUrl(track.copy(streamUrl = null), qualityPreference) as? AppResult.Success)?.data
                if (!url.isNullOrBlank()) track.copy(streamUrl = url) else track
            }
            else -> {
                val url = (resolveProviderUrl(track, qualityPreference) as? AppResult.Success)?.data
                if (!url.isNullOrBlank()) track.copy(streamUrl = url) else track
            }
        }
        // Never silently downgrade a previously verified full-track source into a 30s preview on network/expiry recovery
        return resolveForPlaybackInternal(
            track = refreshed,
            qualityPreference = qualityPreference,
            allowPreviewFallback = !wasFullTrack
        )
    }

    private data class CustomTrackRefreshResult(
        val updatedTrack: Track,
        val urlResult: AppResult<String>
    )

    private suspend fun resolveCustomTrackIfNeeded(
        track: Track,
        forceRefresh: Boolean
    ): CustomTrackRefreshResult? {
        if (track.provider != ProviderSource.CUSTOM_CATALOG) return null
        val customProvider = streamProviders.filterIsInstance<AuthorizedCustomCatalogProvider>().firstOrNull()
            ?: return null
        val existingUrl = track.streamUrl?.trim()
        if (!forceRefresh && !existingUrl.isNullOrBlank() && isValidStreamUrl(existingUrl)) {
            return null
        }
        if (isProviderCoolingDown(ProviderSource.CUSTOM_CATALOG)) {
            return CustomTrackRefreshResult(
                updatedTrack = track.copy(streamUrl = null),
                urlResult = AppResult.Error(AppError.RateLimited(ProviderSource.CUSTOM_CATALOG.displayName))
            )
        }
        val providerId = track.providerId.ifBlank { track.id.removePrefix("custom:") }
        return when (val res = customProvider.resolveAuthorizedStream(providerId)) {
            is AppResult.Success -> {
                val dto = res.data
                if (isUrlRefused(dto.streamUrl)) {
                    CustomTrackRefreshResult(
                        updatedTrack = track.copy(streamUrl = null),
                        urlResult = AppResult.Error(AppError.StreamUnavailable("Previously refused stream URL skipped."))
                    )
                } else {
                    val isPrev = dto.isPreviewOnly == true
                    val isDl = !isPrev && when (dto.isDownloadable) {
                        true -> true
                        false -> false
                        null -> track.isDownloadable && !track.isPreviewOnly
                    }
                    val durMs = dto.durationMs?.takeIf { it > 0L } ?: track.durationMs
                    val updated = track.copy(
                        streamUrl = dto.streamUrl,
                        streamExpiresAtMs = dto.expiresAtMs,
                        isPreviewOnly = isPrev,
                        isDownloadable = isDl,
                        durationMs = durMs,
                        fullDurationMs = if (isPrev) null else durMs.takeIf { it > 0L } ?: track.fullDurationMs,
                        attributionNote = if (isPrev) "30-second preview" else null
                    )
                    CustomTrackRefreshResult(
                        updatedTrack = updated,
                        urlResult = AppResult.Success(dto.streamUrl)
                    )
                }
            }
            is AppResult.Error -> {
                if (res.error is AppError.RateLimited) {
                    markProviderRateLimited(ProviderSource.CUSTOM_CATALOG)
                }
                CustomTrackRefreshResult(
                    updatedTrack = track.copy(streamUrl = null),
                    urlResult = res
                )
            }
        }
    }

    override fun detectPreviewMismatch(
        track: Track,
        streamUrl: String?,
        measuredDurationMs: Long?
    ): Boolean {
        if (track.provider == ProviderSource.LOCAL || track.sourceType == TrackSourceType.LOCAL ||
            track.sourceType == TrackSourceType.DOWNLOADED
        ) {
            return false
        }
        if (track.isPreviewOnly || !track.provider.supportsFullStream) return true
        val url = streamUrl.orEmpty()
        if (url.contains("audio-ssl.itunes.apple.com", ignoreCase = true) ||
            url.contains("/AudioPreview", ignoreCase = true) ||
            url.endsWith(".p.m4a", ignoreCase = true) ||
            PREVIEW_URL_PATTERN.containsMatchIn(url)
        ) {
            return true
        }
        val expectedFull = track.fullDurationMs ?: track.durationMs
        val actual = measuredDurationMs ?: track.durationMs
        if (expectedFull >= 60_000L && actual in 1_000L..38_000L) {
            return true
        }
        if (expectedFull >= 90_000L && actual > 0L && actual <= 45_000L && actual < (expectedFull * 0.45f)) {
            return true
        }
        return false
    }

    private fun getValidCachedFullTrack(trackId: String): ResolvedAudioSource? {
        val entry = upgradedTrackCache[trackId] ?: return null
        val src = entry.source
        val now = clockMs()
        val expiredByTtl = now - entry.cachedAtMs > CACHE_TTL_MS
        val expiresAt = src.expiresAtMs
        val url = src.playbackUrl
        val expiredByHeader = expiresAt != null && expiresAt <= now
        if (expiredByTtl || expiredByHeader ||
            src.availability != PlaybackAvailability.FULL_TRACK ||
            src.isPreview ||
            url.isNullOrBlank() ||
            !isValidStreamUrl(url)
        ) {
            evictCachedTrack(trackId)
            return null
        }
        return src
    }

    private fun putCachedFullTrack(trackId: String, source: ResolvedAudioSource) {
        if (source.availability != PlaybackAvailability.FULL_TRACK || source.isPreview) return
        val url = source.playbackUrl ?: return
        if (!isValidStreamUrl(url)) return
        val now = clockMs()
        val next = upgradedTrackCache.toMutableMap()
        // Never let a weaker entry replace a valid downloaded/local full-track resolution
        val existing = next[trackId]?.source
        if (existing != null &&
            existing.availability == PlaybackAvailability.FULL_TRACK &&
            (existing.sourceType == TrackSourceType.DOWNLOADED || existing.sourceType == TrackSourceType.LOCAL) &&
            source.sourceType == TrackSourceType.STREAMING
        ) {
            return
        }
        next[trackId] = CachedResolution(source = source, cachedAtMs = now)
        if (next.size > MAX_CACHE_ENTRIES) {
            val oldestKeys = next.entries.sortedBy { it.value.cachedAtMs }.take(next.size - MAX_CACHE_ENTRIES).map { it.key }
            oldestKeys.forEach { next.remove(it) }
        }
        upgradedTrackCache = next
    }

    private fun evictCachedTrack(trackId: String) {
        if (trackId !in upgradedTrackCache) return
        val next = upgradedTrackCache.toMutableMap()
        next.remove(trackId)
        upgradedTrackCache = next
    }

    private suspend fun resolveProviderUrl(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): AppResult<String>? {
        if (isProviderCoolingDown(track.provider)) {
            return AppResult.Error(AppError.RateLimited(track.provider.displayName))
        }
        val provider = streamProviders.firstOrNull { it.source == track.provider } ?: return null
        val res = provider.resolveStreamUrl(track, qualityPreference)
        if (res is AppResult.Error && res.error is AppError.RateLimited) {
            markProviderRateLimited(track.provider)
        }
        if (res is AppResult.Success && isUrlRefused(res.data)) {
            return AppResult.Error(AppError.StreamUnavailable("Previously refused stream URL skipped."))
        }
        return res
    }

    private fun isValidStreamUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("file://", ignoreCase = true) ||
            trimmed.startsWith("/")
    }

    private suspend fun resolveOfflineOrLocalMatch(track: Track): ResolvedAudioSource? {
        if (track.provider == ProviderSource.LOCAL || track.sourceType == TrackSourceType.LOCAL) {
            val url = track.localFilePath ?: track.streamUrl
            if (!url.isNullOrBlank()) {
                val clean = track.copy(streamUrl = url, localFilePath = url, isPreviewOnly = false)
                return ResolvedAudioSource(
                    trackId = track.id,
                    matchedRecordingId = track.id,
                    title = clean.displayTitle,
                    artistName = clean.artistName,
                    albumName = clean.albumName,
                    expectedDurationMs = clean.durationMs,
                    actualPlayableDurationMs = clean.durationMs,
                    sourceType = TrackSourceType.LOCAL,
                    providerSource = ProviderSource.LOCAL,
                    playbackUrl = url,
                    isPreview = false,
                    availability = PlaybackAvailability.FULL_TRACK,
                    validationNote = "Local device audio",
                    resolvedTrack = clean
                )
            }
        }

        val downloaded = downloadRepository?.getDownloadedTrack(track.id)
        if (downloaded != null && !downloaded.localFilePath.isNullOrBlank()) {
            val clean = track.copy(
                streamUrl = downloaded.localFilePath,
                localFilePath = downloaded.localFilePath,
                sourceType = TrackSourceType.DOWNLOADED,
                isPreviewOnly = false,
                durationMs = (track.fullDurationMs ?: track.durationMs).coerceAtLeast(track.durationMs)
            )
            return ResolvedAudioSource(
                trackId = track.id,
                matchedRecordingId = track.id,
                title = clean.displayTitle,
                artistName = clean.artistName,
                albumName = clean.albumName,
                expectedDurationMs = clean.durationMs,
                actualPlayableDurationMs = clean.durationMs,
                sourceType = TrackSourceType.DOWNLOADED,
                providerSource = track.provider,
                playbackUrl = downloaded.localFilePath,
                isPreview = false,
                availability = PlaybackAvailability.FULL_TRACK,
                validationNote = "Offline downloaded full track",
                resolvedTrack = clean
            )
        }

        // If track is preview-only, check if matching full track exists locally on device
        if (track.isPreviewOnly && localMusicProvider != null && localMusicProvider.hasPermission()) {
            val localTracks = localMusicProvider.scanLocalTracks().getOrNull().orEmpty()
            val bestLocal = selectBestMatchingCandidate(track, localTracks)
            if (bestLocal != null) {
                val url = bestLocal.localFilePath ?: bestLocal.streamUrl
                if (!url.isNullOrBlank()) {
                    val upgraded = mergePreservingCatalogMetadata(original = track, fullCandidate = bestLocal, resolvedUrl = url)
                    return ResolvedAudioSource(
                        trackId = track.id,
                        matchedRecordingId = bestLocal.id,
                        title = upgraded.displayTitle,
                        artistName = upgraded.artistName,
                        albumName = upgraded.albumName,
                        expectedDurationMs = track.fullDurationMs ?: track.durationMs,
                        actualPlayableDurationMs = bestLocal.durationMs,
                        sourceType = TrackSourceType.LOCAL,
                        providerSource = ProviderSource.LOCAL,
                        playbackUrl = url,
                        isPreview = false,
                        fallbackAttempted = true,
                        availability = PlaybackAvailability.FULL_TRACK,
                        validationNote = "Upgraded preview from matching local device file",
                        resolvedTrack = upgraded
                    )
                }
            }
        }
        return null
    }

    private suspend fun findVerifiedFullLengthMatch(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): ResolvedAudioSource? = coroutineScope {
        val fullProviders = fullTrackSearchProviders.filter {
            val caps = it.capabilities()
            caps.isConfigured && caps.supportsFullStreaming && !isProviderCoolingDown(it.source)
        }
        if (fullProviders.isEmpty()) return@coroutineScope null

        // Fast enrichment with strict timeout so it never stalls playback startup
        val target = withTimeoutOrNull(ENRICH_TIMEOUT_MS) {
            enrichForMatchingIfMissing(track)
        } ?: track

        val stripped = SearchNormalizer.stripSoundtrackSuffixes(target.title)
        val parsedTarget = parseTrackTitle(stripped)
        val primaryArtist = SearchNormalizer.extractArtistCandidates(target.artistName).firstOrNull().orEmpty()
        val romanized = if (SearchNormalizer.containsIndicScript(stripped)) {
            SearchNormalizer.transliterateIndicToLatin(stripped)
        } else {
            ""
        }
        val romanizedArtist = if (SearchNormalizer.containsIndicScript(primaryArtist)) {
            SearchNormalizer.transliterateIndicToLatin(primaryArtist)
        } else {
            primaryArtist
        }
        val queries = linkedSetOf<String>().apply {
            if (stripped.isNotBlank() && primaryArtist.isNotBlank()) add("$stripped $primaryArtist".trim())
            // Prioritize transliterated Indic query right away so it is never dropped by query caps
            if (romanized.isNotBlank() && romanizedArtist.isNotBlank()) add("$romanized $romanizedArtist".trim())
            if (romanized.isNotBlank()) add(romanized)
            if (parsedTarget.cleanDisplayTitle.isNotBlank() && primaryArtist.isNotBlank()) add("${parsedTarget.cleanDisplayTitle} $primaryArtist".trim())
            if (parsedTarget.cleanDisplayTitle.isNotBlank()) add(parsedTarget.cleanDisplayTitle)
        }

        // Prioritize authorized custom catalog ahead of open catalogs when configured.
        val customProviders = fullProviders.filter { it.source == ProviderSource.CUSTOM_CATALOG }
        val openProviders = fullProviders.filterNot { it.source == ProviderSource.CUSTOM_CATALOG }
        val customMatch = if (customProviders.isNotEmpty()) {
            val customCandidates = customProviders.flatMap { provider ->
                queries.take(4).map { q ->
                    async {
                        provider.searchTracks(q, SearchCategory.ALL, offset = 0, limit = 10)
                            .getOrNull()
                            .orEmpty()
                    }
                }
            }.awaitAll().flatten().distinctBy { "${it.provider}:${it.providerId}" }
            selectBestMatchingCandidate(target, customCandidates)
        } else {
            null
        }

        val bestCandidate = customMatch ?: run {
            val openCandidates = openProviders.flatMap { provider ->
                queries.take(4).map { q ->
                    async {
                        provider.searchTracks(q, SearchCategory.ALL, offset = 0, limit = 10)
                            .getOrNull()
                            .orEmpty()
                    }
                }
            }.awaitAll().flatten().distinctBy { "${it.provider}:${it.providerId}" }
            selectBestMatchingCandidate(target, openCandidates)
        } ?: return@coroutineScope null

        val candExpired = bestCandidate.streamExpiresAtMs != null &&
            bestCandidate.streamExpiresAtMs!! <= clockMs() + DownloadEligibility.STREAM_EXPIRY_LEEWAY_MS
        val refreshedCustom = if (bestCandidate.provider == ProviderSource.CUSTOM_CATALOG &&
            (candExpired || isUrlRefused(bestCandidate.streamUrl))
        ) {
            resolveCustomTrackIfNeeded(bestCandidate.copy(streamUrl = null), forceRefresh = true)
        } else {
            null
        }
        val effectiveCandidate = refreshedCustom?.updatedTrack ?: bestCandidate
        val urlRes = refreshedCustom?.urlResult ?: resolveProviderUrl(effectiveCandidate, qualityPreference)
        val resolvedUrl = when (urlRes) {
            is AppResult.Success -> urlRes.data
            is AppResult.Error -> return@coroutineScope null
            null -> effectiveCandidate.streamUrl
        }?.takeIf { isValidStreamUrl(it) && !isUrlRefused(it) }
            ?: return@coroutineScope null
        if (detectPreviewMismatch(effectiveCandidate, resolvedUrl, effectiveCandidate.durationMs)) {
            return@coroutineScope null
        }

        val upgraded = mergePreservingCatalogMetadata(
            original = target,
            fullCandidate = effectiveCandidate,
            resolvedUrl = resolvedUrl
        )
        MusifyLogger.i(
            "MusifySourceResolver",
            "ALTERNATIVE_SOURCE_FOUND reqId=${track.id} matchedId=${effectiveCandidate.id} src=${effectiveCandidate.provider} dur=${effectiveCandidate.durationMs}ms"
        )
        ResolvedAudioSource(
            trackId = track.id,
            matchedRecordingId = effectiveCandidate.id,
            title = upgraded.displayTitle,
            artistName = upgraded.artistName,
            albumName = upgraded.albumName,
            expectedDurationMs = track.fullDurationMs ?: track.durationMs,
            actualPlayableDurationMs = effectiveCandidate.durationMs,
            sourceType = upgraded.sourceType,
            providerSource = effectiveCandidate.provider,
            playbackUrl = resolvedUrl,
            isPreview = false,
            expiresAtMs = effectiveCandidate.streamExpiresAtMs,
            fallbackAttempted = true,
            availability = PlaybackAvailability.FULL_TRACK,
            validationNote = "Upgraded via strict cross-provider match",
            resolvedTrack = upgraded
        )
    }

    internal fun selectBestMatchingCandidate(target: Track, candidates: List<Track>): Track? {
        if (candidates.isEmpty()) return null

        val targetStripped = SearchNormalizer.stripSoundtrackSuffixes(target.title)
        val targetParsed = parseTrackTitle(targetStripped, explicitRemixFlag = target.versionTag == TrackVersionTag.REMIX)
        val targetNormTitle = SearchNormalizer.normalizeForSearch(targetParsed.normalizedBaseTitle)
        val targetPhonetic = SearchNormalizer.phoneticSkeleton(targetParsed.normalizedBaseTitle)
        val targetTags = normalizeSignificantVersionTags(targetParsed.allVersionTags, target.versionTag)
        val targetIsrc = cleanIsrc(target.isrc)
        val targetLang = target.language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: SearchNormalizer.detectScriptLanguageHint(target.title)?.lowercase()
        val targetAlbumNorm = normalizeAlbumName(target.albumName)

        val targetArtists = SearchNormalizer.extractArtistCandidates(target.artistName)
            .map { SearchNormalizer.normalizeForSearch(it) }
            .filter { it.length >= 2 }
        val expectedFullMs = (target.fullDurationMs ?: target.durationMs).coerceAtLeast(target.durationMs)

        if (targetNormTitle.isBlank()) return null

        return candidates.mapNotNull { cand ->
            if (cand.id == target.id) return@mapNotNull null
            if (!cand.isStreamable || cand.streamUrl.isNullOrBlank()) return@mapNotNull null
            if (!isValidStreamUrl(cand.streamUrl.orEmpty())) return@mapNotNull null
            if (cand.isPreviewOnly || !cand.provider.supportsFullStream) return@mapNotNull null
            if (cand.durationMs in 1L..45_000L) return@mapNotNull null
            if (AuthorizedCustomCatalogProvider.isKnownPreviewUrl(cand.streamUrl.orEmpty())) return@mapNotNull null
            if (PREVIEW_URL_PATTERN.containsMatchIn(cand.streamUrl.orEmpty())) return@mapNotNull null

            val score = scoreCandidateMatch(
                target = target,
                targetNormTitle = targetNormTitle,
                targetPhonetic = targetPhonetic,
                targetTags = targetTags,
                targetArtists = targetArtists,
                targetIsrc = targetIsrc,
                targetLang = targetLang,
                targetAlbumNorm = targetAlbumNorm,
                expectedFullMs = expectedFullMs,
                cand = cand,
                enforceFullDuration = true
            ) ?: return@mapNotNull null

            if (score >= 85) cand to score else null
        }.maxByOrNull { it.second }?.first
    }

    private suspend fun findAuthorizedPreviewFallback(track: Track): ResolvedAudioSource? {
        val provider = previewFallbackSearchProvider ?: return null
        val stripped = SearchNormalizer.stripSoundtrackSuffixes(track.title)
        val primaryArtist = SearchNormalizer.extractArtistCandidates(track.artistName).firstOrNull().orEmpty()
        val queries = linkedSetOf<String>().apply {
            val nativeQuery = "$stripped $primaryArtist".trim()
            if (nativeQuery.isNotBlank()) add(nativeQuery)
            if (SearchNormalizer.containsIndicScript(stripped)) {
                val romanTitle = SearchNormalizer.transliterateIndicToLatin(stripped)
                val romanArtist = if (SearchNormalizer.containsIndicScript(primaryArtist)) {
                    SearchNormalizer.transliterateIndicToLatin(primaryArtist)
                } else {
                    primaryArtist
                }
                val romanQuery = "$romanTitle $romanArtist".trim()
                if (romanQuery.isNotBlank()) add(romanQuery)
            }
        }
        if (queries.isEmpty()) return null

        val candidates = mutableListOf<Track>()
        for (q in queries) {
            val res = provider.searchTracks(q, SearchCategory.ALL, offset = 0, limit = 10)
                .getOrNull()
                .orEmpty()
                .filter { !it.streamUrl.isNullOrBlank() && it.isStreamable && isValidStreamUrl(it.streamUrl.orEmpty()) }
            candidates += res
            if (candidates.isNotEmpty()) break
        }
        if (candidates.isEmpty()) return null

        val targetParsed = parseTrackTitle(stripped, explicitRemixFlag = track.versionTag == TrackVersionTag.REMIX)
        val targetNormTitle = SearchNormalizer.normalizeForSearch(targetParsed.normalizedBaseTitle)
        val targetPhonetic = SearchNormalizer.phoneticSkeleton(targetParsed.normalizedBaseTitle)
        val targetTags = normalizeSignificantVersionTags(targetParsed.allVersionTags, track.versionTag)
        val targetArtists = SearchNormalizer.extractArtistCandidates(track.artistName)
            .map { SearchNormalizer.normalizeForSearch(it) }
            .filter { it.length >= 2 }
        val targetIsrc = cleanIsrc(track.isrc)
        val targetLang = track.language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: SearchNormalizer.detectScriptLanguageHint(track.title)?.lowercase()
        val targetAlbumNorm = normalizeAlbumName(track.albumName)
        val expectedFullMs = (track.fullDurationMs ?: track.durationMs).coerceAtLeast(track.durationMs)

        val bestPreview = candidates.mapNotNull { cand ->
            val score = scoreCandidateMatch(
                target = track,
                targetNormTitle = targetNormTitle,
                targetPhonetic = targetPhonetic,
                targetTags = targetTags,
                targetArtists = targetArtists,
                targetIsrc = targetIsrc,
                targetLang = targetLang,
                targetAlbumNorm = targetAlbumNorm,
                expectedFullMs = expectedFullMs,
                cand = cand,
                enforceFullDuration = false
            ) ?: return@mapNotNull null
            if (score >= 85) cand to score else null
        }.maxByOrNull { it.second }?.first ?: return null

        val url = bestPreview.streamUrl ?: return null
        val dur = bestPreview.durationMs.coerceAtMost(35_000L).takeIf { it > 0L } ?: 30_000L
        val previewLabel = if (dur in 28_000L..32_000L) "30-second preview" else "${dur / 1000L}-second preview"
        val mergedTrack = track.copy(
            streamUrl = url,
            isPreviewOnly = true,
            isDownloadable = false,
            durationMs = dur,
            fullDurationMs = track.fullDurationMs ?: bestPreview.fullDurationMs,
            artwork = if (track.artwork.bestForFullScreen() != null) track.artwork else bestPreview.artwork,
            externalStoreUrl = track.externalStoreUrl ?: bestPreview.externalStoreUrl,
            attributionNote = previewLabel
        )
        return ResolvedAudioSource(
            trackId = track.id,
            matchedRecordingId = bestPreview.id,
            title = mergedTrack.displayTitle,
            artistName = mergedTrack.artistName,
            albumName = mergedTrack.albumName,
            expectedDurationMs = mergedTrack.fullDurationMs ?: dur,
            actualPlayableDurationMs = dur,
            sourceType = TrackSourceType.STREAMING,
            providerSource = bestPreview.provider,
            playbackUrl = url,
            isPreview = true,
            fallbackAttempted = true,
            availability = PlaybackAvailability.PREVIEW_ONLY,
            validationNote = "Resolved legitimate 30-second preview (no matching full-length open stream)",
            resolvedTrack = mergedTrack
        )
    }

    private fun scoreCandidateMatch(
        target: Track,
        targetNormTitle: String,
        targetPhonetic: String,
        targetTags: Set<TrackVersionTag>,
        targetArtists: List<String>,
        targetIsrc: String?,
        targetLang: String?,
        targetAlbumNorm: String,
        expectedFullMs: Long,
        cand: Track,
        enforceFullDuration: Boolean
    ): Int? {
        val candStripped = SearchNormalizer.stripSoundtrackSuffixes(cand.title)
        val candParsed = parseTrackTitle(candStripped, explicitRemixFlag = cand.versionTag == TrackVersionTag.REMIX)
        val candNormTitle = SearchNormalizer.normalizeForSearch(candParsed.normalizedBaseTitle)
        val candPhonetic = SearchNormalizer.phoneticSkeleton(candParsed.normalizedBaseTitle)

        // Reject cover / karaoke / ringtone / 8D / slowed+reverb substitutes unless requested on target
        val lowerCandTitle = cand.title.lowercase()
        if (DISALLOWED_SUBSTITUTE_PATTERN.containsMatchIn(lowerCandTitle) &&
            !DISALLOWED_SUBSTITUTE_PATTERN.containsMatchIn(target.title.lowercase())
        ) {
            return null
        }

        // Reject conflicting musical editions (studio vs remix/live/instrumental/acoustic)
        val candTags = normalizeSignificantVersionTags(candParsed.allVersionTags, cand.versionTag)
        if (targetTags != candTags) {
            return null
        }

        // Guard against conflicting explicit languages (e.g. Hindi vs Punjabi / Tamil vs Hindi)
        val candLang = cand.language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: SearchNormalizer.detectScriptLanguageHint(cand.title)?.lowercase()
        if (targetLang != null && candLang != null && targetLang != candLang) {
            return null
        }

        val candIsrc = cleanIsrc(cand.isrc)
        val exactIsrc = targetIsrc != null && candIsrc != null && targetIsrc == candIsrc

        val exactTitle = candNormTitle == targetNormTitle
        val phoneticTitle = targetPhonetic.length >= 4 && candPhonetic == targetPhonetic
        if (!exactIsrc && !exactTitle && !phoneticTitle) {
            return null
        }

        val candNormArtist = SearchNormalizer.normalizeForSearch(cand.artistName)
        val candRawTitleNorm = SearchNormalizer.normalizeForSearch(cand.title)
        val candArtists = SearchNormalizer.extractArtistCandidates(cand.artistName)
            .map { SearchNormalizer.normalizeForSearch(it) }
            .filter { it.length >= 2 }

        // Require reliable artist token matching instead of loose substring collisions
        val artistMatched = if (targetArtists.isEmpty()) {
            false
        } else {
            targetArtists.any { art ->
                candNormArtist == art ||
                    candArtists.any { ca -> ca == art } ||
                    (art.length >= 4 && SearchNormalizer.containsWholeToken(candNormArtist, art)) ||
                    candArtists.any { ca -> ca.length >= 4 && SearchNormalizer.containsWholeToken(art, ca) }
            }
        }
        val artistMentionedInTitle = targetArtists.any { art ->
            art.length >= 4 && SearchNormalizer.containsWholeToken(candRawTitleNorm, art)
        }
        if (!exactIsrc && !artistMatched && !artistMentionedInTitle) {
            return null
        }

        var score = 0
        if (exactIsrc) score += 80
        if (exactTitle) score += 60 else if (phoneticTitle) score += 48
        if (artistMatched) score += 35 else if (artistMentionedInTitle) score += 20

        // Album match bonus & remake guard when titles collide across distinct films/albums
        val candAlbumNorm = normalizeAlbumName(cand.albumName)
        val comparableDurMs = if (enforceFullDuration) cand.durationMs else (cand.fullDurationMs ?: 0L)
        if (targetAlbumNorm.isNotBlank() && candAlbumNorm.isNotBlank()) {
            if (targetAlbumNorm == candAlbumNorm) {
                score += 18
            } else if (!exactIsrc && (expectedFullMs <= 0L || comparableDurMs <= 0L || abs(comparableDurMs - expectedFullMs) > 2_500L)) {
                score -= 22
            }
        }

        // Duration proximity guard (against fullDurationMs for previews, actual durationMs for full tracks)
        if (expectedFullMs >= 60_000L && comparableDurMs > 0L) {
            val diffMs = abs(comparableDurMs - expectedFullMs)
            if (!exactIsrc && diffMs > 40_000L) return null
            score += when {
                diffMs <= 5_000L -> 25
                diffMs <= 15_000L -> 12
                diffMs <= 25_000L -> 0
                else -> -15
            }
        }

        if (cand.provider == ProviderSource.LOCAL) score += 10
        if (cand.provider == ProviderSource.CUSTOM_CATALOG) score += 12
        if (enforceFullDuration && cand.isDownloadable) score += 5
        return score
    }

    private suspend fun enrichForMatchingIfMissing(track: Track): Track {
        if (!track.isrc.isNullOrBlank() && track.artwork.bestForFullScreen() != null) return track
        val enrichers = metadataEnrichers.filter { it.isConfigured() }
        if (enrichers.isEmpty()) return track
        var enriched = track
        for (enricher in enrichers) {
            val res = enricher.enrichTrack(enriched).getOrNull() ?: continue
            enriched = enriched.copy(
                isrc = enriched.isrc ?: res.isrc,
                albumName = enriched.albumName ?: res.albumName,
                releaseDate = enriched.releaseDate ?: res.releaseDate,
                fullDurationMs = enriched.fullDurationMs ?: res.durationMs,
                artwork = if (enriched.artwork.bestForFullScreen() != null) {
                    enriched.artwork
                } else {
                    res.artwork ?: enriched.artwork
                }
            )
            if (!enriched.isrc.isNullOrBlank()) break
        }
        return enriched
    }

    private fun cleanIsrc(raw: String?): String? =
        raw?.trim()?.uppercase()?.replace("-", "")?.takeIf { it.length >= 10 }

    private fun normalizeSignificantVersionTags(
        parsedTags: Set<TrackVersionTag>,
        fallbackTag: TrackVersionTag?
    ): Set<TrackVersionTag> {
        val base = parsedTags.ifEmpty { setOfNotNull(fallbackTag) }
        return base.filterNot { it == TrackVersionTag.REMASTERED }.toSet()
    }

    private fun mergePreservingCatalogMetadata(
        original: Track,
        fullCandidate: Track,
        resolvedUrl: String
    ): Track {
        val bestArtwork = if (original.artwork.bestForFullScreen() != null) original.artwork else fullCandidate.artwork
        return fullCandidate.copy(
            displayTitle = original.displayTitle.ifBlank { fullCandidate.displayTitle },
            albumName = original.albumName ?: fullCandidate.albumName,
            language = original.language ?: fullCandidate.language,
            isrc = original.isrc ?: fullCandidate.isrc,
            externalStoreUrl = original.externalStoreUrl ?: fullCandidate.externalStoreUrl,
            artwork = bestArtwork,
            streamUrl = resolvedUrl,
            streamExpiresAtMs = fullCandidate.streamExpiresAtMs,
            isPreviewOnly = false,
            isDownloadable = fullCandidate.isDownloadable,
            fullDurationMs = fullCandidate.durationMs.takeIf { it > 0L } ?: original.fullDurationMs,
            attributionNote = null
        )
    }

    private fun logResolution(requestedId: String, res: ResolvedAudioSource, cachedHit: Boolean = false) {
        val eventTag = when (res.availability) {
            PlaybackAvailability.FULL_TRACK -> "FULL_TRACK_AVAILABLE"
            PlaybackAvailability.PREVIEW_ONLY -> "PREVIEW_ONLY_SOURCE"
            PlaybackAvailability.EXPIRED_OR_INVALID -> "STREAM_EXPIRED_OR_INVALID"
            PlaybackAvailability.UNAVAILABLE -> "STREAM_FAILED"
        }
        val cacheTag = if (cachedHit) " [cache]" else ""
        val urlSummary = res.playbackUrl?.let { MusifyLogger.sanitize(it).take(110) } ?: "none"
        val corrId = "res-${++correlationSeq}"
        MusifyLogger.i(
            "MusifySourceResolver",
            "$corrId TRACK_SOURCE_RESOLVED event=$eventTag reqId=$requestedId matchedId=${res.matchedRecordingId} " +
                "title=\"${res.title}\" artist=\"${res.artistName}\" album=\"${res.albumName.orEmpty()}\" " +
                "src=${res.providerSource}/${res.sourceType} avail=${res.availability} preview=${res.isPreview} " +
                "expDur=${res.expectedDurationMs}ms actDur=${res.actualPlayableDurationMs}ms fallback=${res.fallbackAttempted}$cacheTag " +
                "note=${res.validationNote.orEmpty()} url=$urlSummary" +
                (res.errorDetail?.let { " err=$it" } ?: "")
        )
    }

    private companion object {
        const val CACHE_TTL_MS = 30L * 60L * 1000L
        const val REFUSED_URL_TTL_MS = 10L * 60L * 1000L
        const val RATE_LIMIT_COOLDOWN_MS = 2L * 60L * 1000L
        const val MAX_CACHE_ENTRIES = 128
        const val FULL_TRACK_RESOLVE_TIMEOUT_MS = 2_500L
        const val PREVIEW_FALLBACK_TIMEOUT_MS = 2_000L
        const val ENRICH_TIMEOUT_MS = 450L
        val PREVIEW_URL_PATTERN = Regex("\\b(preview|30s|clip|sample)\\b", RegexOption.IGNORE_CASE)
        val DISALLOWED_SUBSTITUTE_PATTERN = Regex(
            "\\b(cover|tribute|karaoke|ringtone|8d|sped\\s*up|lofi|slowed\\s*\\+?\\s*reverb|mashup)\\b",
            RegexOption.IGNORE_CASE
        )
    }
}
