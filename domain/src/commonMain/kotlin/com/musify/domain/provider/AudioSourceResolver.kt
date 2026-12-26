package com.musify.domain.provider

import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.ResolvedAudioSource
import com.musify.domain.model.Track

/**
 * Authoritative multi-source playback resolution pipeline:
 * Track Metadata -> Track Matching -> Source Resolution -> Source Validation -> Playback Engine.
 */
interface AudioSourceResolver {

    /**
     * Resolves the best legitimate playable source for [track].
     * - Detects preview-only URLs or short sample durations accurately.
     * - Attempts strict cross-provider & local-library full-track matching when [track]
     *   is preview-only or missing a verified full stream.
     * - Never fabricates a full track from a preview URL or bypasses provider controls.
     */
    suspend fun resolveForPlayback(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): ResolvedAudioSource

    /**
     * Quick offline/canonical pre-resolution for background queue tracks so queue mutations
     * never stall startup while still resolving local files, offline downloads, and canonical endpoints.
     */
    suspend fun preResolveQueueTrack(track: Track): Track

    /**
     * Re-resolves a fresh playable URL when an active stream fails due to expiration or HTTP redirect error.
     */
    suspend fun refreshExpiredSource(
        track: Track,
        qualityPreference: AudioQualityPreference
    ): ResolvedAudioSource

    /**
     * Checks whether an audio URL or runtime-measured ExoPlayer/AVFoundation duration indicates a
     * promotional preview clip rather than the full recording expected by [track].
     */
    fun detectPreviewMismatch(
        track: Track,
        streamUrl: String?,
        measuredDurationMs: Long?
    ): Boolean

    /**
     * Records a refused/expired stream URL (e.g. HTTP 403/404 or truncated payload) so subsequent
     * retries resolve a fresh authorized source instead of repeating the broken URL.
     */
    fun markUrlRefused(trackId: String, streamUrl: String?) {}

    /**
     * Records a transient rate-limit response (HTTP 429/503) for [providerSource] so it cools off
     * without consuming the track's failure budget or evicting valid cached audio.
     */
    fun markProviderRateLimited(providerSource: com.musify.domain.model.ProviderSource) {}
}
