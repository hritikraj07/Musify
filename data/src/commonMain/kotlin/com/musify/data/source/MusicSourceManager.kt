package com.musify.data.source

import com.musify.core.logging.MusifyLogger
import com.musify.core.time.currentTimeMillis
import com.musify.domain.model.ProviderSource
import com.musify.domain.provider.ArtworkProvider
import com.musify.domain.provider.LyricsProvider
import com.musify.domain.provider.MusicMetadataEnricher
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.ProviderCapabilities
import com.musify.domain.provider.RadioStationProvider
import com.musify.domain.provider.RecommendationProvider
import com.musify.domain.provider.SearchProvider
import com.musify.domain.provider.TrendingProvider
import kotlin.concurrent.Volatile

/**
 * Thread-safe, lock-free circuit breaker tracking rolling runtime health for each music source.
 * Uses immutable copy-on-write state snapshots so concurrent IO coroutines never encounter
 * HashMap races or retry storms, with automatic half-open probe recovery after [cooldownMs].
 */
class SourceHealthMonitor(
    private val failureThreshold: Int = 3,
    private val cooldownMs: Long = 45_000L
) {
    private data class HealthRecord(
        val consecutiveFailures: Int = 0,
        val openUntilMs: Long = 0L,
        val lastSuccessMs: Long = 0L,
        val halfOpenProbeActive: Boolean = false
    )

    @Volatile
    private var records: Map<ProviderSource, HealthRecord> = emptyMap()

    fun isAvailable(source: ProviderSource, nowMs: Long = currentTimeMillis()): Boolean {
        val rec = records[source] ?: return true
        return rec.openUntilMs <= nowMs
    }

    fun recordSuccess(source: ProviderSource, nowMs: Long = currentTimeMillis()) {
        val prev = records[source]
        val updated = records.toMutableMap()
        updated[source] = HealthRecord(
            consecutiveFailures = 0,
            openUntilMs = 0L,
            lastSuccessMs = nowMs,
            halfOpenProbeActive = false
        )
        records = updated
        if (prev != null && prev.consecutiveFailures >= failureThreshold) {
            MusifyLogger.event(
                component = "CircuitBreaker",
                operation = source.name,
                outcome = "closed_recovered"
            )
        }
    }

    fun recordFailure(source: ProviderSource, nowMs: Long = currentTimeMillis()) {
        val current = records
        val prev = current[source] ?: HealthRecord()
        val fails = prev.consecutiveFailures + 1
        val opened = fails >= failureThreshold
        val openUntil = if (opened) nowMs + cooldownMs else 0L
        val updated = current.toMutableMap()
        updated[source] = prev.copy(
            consecutiveFailures = fails,
            openUntilMs = openUntil,
            halfOpenProbeActive = opened && prev.openUntilMs > 0L
        )
        records = updated
        if (opened && prev.openUntilMs <= nowMs) {
            MusifyLogger.event(
                component = "CircuitBreaker",
                operation = source.name,
                outcome = "opened",
                fields = mapOf("failures" to fails, "cooldownMs" to cooldownMs),
                isWarning = true
            )
        }
    }
}

/**
 * Centralized modular provider registry explicitly separating:
 * - Catalogue / metadata discovery sources (e.g., YouTube Music InnerTube, iTunes)
 * - Authorized full-length audio stream sources (e.g., Audius, Free To Use, ccMixter, Jamendo, Internet Archive, Local)
 * - Encyclopedic metadata & artwork enrichers (MusicBrainz + Cover Art Archive, optional Discogs)
 * - Recommendation & discovery sources (ListenBrainz)
 * - Live internet radio directory (Radio Browser)
 * - Lyrics providers (YouLyPlus, optional Musixmatch, LRCLIB, lyrics.ovh)
 */
class MusicSourceManager(
    val catalogSearchProviders: List<SearchProvider>,
    val healthMonitor: SourceHealthMonitor = SourceHealthMonitor(),
    val audioStreamProviders: List<PlaybackStreamProvider> = emptyList(),
    val metadataEnrichers: List<MusicMetadataEnricher> = emptyList(),
    val artworkProviders: List<ArtworkProvider> = emptyList(),
    val lyricsProviders: List<LyricsProvider> = emptyList(),
    val recommendationProviders: List<RecommendationProvider> = emptyList(),
    val trendingProviders: List<TrendingProvider> = emptyList(),
    val radioStationProviders: List<RadioStationProvider> = emptyList()
) {
    fun activeCatalogProviders(): List<SearchProvider> =
        catalogSearchProviders.filter { it.capabilities().isConfigured && healthMonitor.isAvailable(it.source) }

    fun activeFullStreamProviders(): List<SearchProvider> =
        catalogSearchProviders.filter {
            val caps = it.capabilities()
            caps.isConfigured && caps.supportsFullStreaming && healthMonitor.isAvailable(it.source)
        }

    fun activeMetadataEnrichers(): List<MusicMetadataEnricher> =
        metadataEnrichers.filter { it.isConfigured() && healthMonitor.isAvailable(it.source) }

    fun activeArtworkProviders(): List<ArtworkProvider> =
        artworkProviders.filter { healthMonitor.isAvailable(it.source) }

    fun activeRecommendationProviders(): List<RecommendationProvider> =
        recommendationProviders.filter { it.isConfigured() && healthMonitor.isAvailable(it.source) }

    fun activeRadioProviders(): List<RadioStationProvider> =
        radioStationProviders.filter { healthMonitor.isAvailable(it.source) }

    fun allCapabilities(): List<ProviderCapabilities> =
        catalogSearchProviders.map { it.capabilities() }
}
