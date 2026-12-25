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
