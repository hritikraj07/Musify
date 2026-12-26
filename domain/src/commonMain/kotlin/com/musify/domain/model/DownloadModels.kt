package com.musify.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class DownloadStatus {
    NOT_DOWNLOADED,
    RESOLVING,
    WAITING,
    DOWNLOADING,
    PAUSED,
    DOWNLOADED,
    FAILED,
    CANCELLED,
    UNAVAILABLE
}

@Serializable
data class DownloadRecord(
    val track: Track,
    val status: DownloadStatus,
    val progressPercent: Int = 0,
    val localFilePath: String? = null,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val mimeType: String? = null,
    val errorMessage: String? = null,
    val updatedAtMs: Long = 0L
) {
    val isIndeterminate: Boolean
        get() = status == DownloadStatus.DOWNLOADING && totalBytes <= 0L
}

@Serializable
data class DownloadIntegrityReport(
    val checkedCount: Int = 0,
    val healthyCount: Int = 0,
    val repairedOrFlaggedCount: Int = 0,
    val orphanTempFilesRemoved: Int = 0
)

/**
 * Pure licensing and stream-freshness check shared by download UI, repository gating,
 * and unit tests so preview clips or non-downloadable tracks are never saved offline.
 */
object DownloadEligibility {
    const val STREAM_EXPIRY_LEEWAY_MS = 30_000L

    sealed interface Decision {
        data object Eligible : Decision
        data object NeedsRefresh : Decision
        data object AlreadyLocal : Decision
        data class Blocked(val reason: String) : Decision
    }

    fun evaluate(track: Track, nowMs: Long): Decision {
        if (track.sourceType == TrackSourceType.LOCAL) return Decision.AlreadyLocal
        if (track.isPreviewOnly || !track.provider.supportsFullStream) {
            return Decision.Blocked("Preview only — promotional clips cannot be downloaded offline.")
        }
        if (!track.isDownloadable) {
            return Decision.Blocked("This provider does not permit downloading this track.")
        }
        val url = track.streamUrl?.trim().orEmpty()
        if (url.isEmpty()) return Decision.NeedsRefresh
        val expiresAt = track.streamExpiresAtMs
        if (expiresAt != null && expiresAt <= nowMs + STREAM_EXPIRY_LEEWAY_MS) {
            return Decision.NeedsRefresh
        }
        return Decision.Eligible
    }
}
