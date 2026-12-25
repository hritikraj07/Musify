package com.musify.domain.model

/**
 * Verified availability classification for a track's resolved playback source.
 * Prevents promotional 30-second previews or broken streams from being presented
 * as full-length tracks.
 */
enum class PlaybackAvailability {
    FULL_TRACK,
    PREVIEW_ONLY,
    EXPIRED_OR_INVALID,
    UNAVAILABLE
}

/**
 * Structured output of [com.musify.domain.provider.AudioSourceResolver] capturing the
 * full audit trail from track metadata through matching, stream resolution, and validation.
 *
 * Internal fields such as [providerSource] and [validationNote] are strictly for
 * resolution logic and development diagnostics; never surface them to ordinary users.
 */
data class ResolvedAudioSource(
    val trackId: String,
    val matchedRecordingId: String,
    val title: String,
    val artistName: String,
    val albumName: String?,
    val expectedDurationMs: Long,
    val actualPlayableDurationMs: Long,
    val sourceType: TrackSourceType,
    val providerSource: ProviderSource,
    val playbackUrl: String?,
    val isPreview: Boolean,
    val availability: PlaybackAvailability,
    val contentType: String? = null,
    val expiresAtMs: Long? = null,
    val fallbackAttempted: Boolean = false,
    val validationNote: String? = null,
    val errorDetail: String? = null,
    val resolvedTrack: Track
)
