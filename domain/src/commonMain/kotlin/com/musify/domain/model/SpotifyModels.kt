package com.musify.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class SpotifyTokenBundle(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAtMs: Long,
    val scope: String = "",
    val userDisplayName: String? = null
) {
    fun isExpired(nowMs: Long, bufferMs: Long = 60_000L): Boolean =
        nowMs + bufferMs >= expiresAtMs
}

@Serializable
enum class SpotifyAuthStatus {
    NOT_CONFIGURED,
    DISCONNECTED,
    AUTHENTICATING,
    CONNECTED,
    ERROR
}

@Serializable
data class SpotifyAuthState(
    val status: SpotifyAuthStatus = SpotifyAuthStatus.DISCONNECTED,
    val userDisplayName: String? = null,
    val errorMessage: String? = null
)

@Serializable
data class SpotifyPlaylistSummary(
    val id: String,
    val name: String,
    val description: String? = null,
    val ownerName: String? = null,
    val imageUrl: String? = null,
    val trackCount: Int = 0
)

@Serializable
data class SpotifyTrackItem(
    val spotifyId: String,
    val title: String,
    val artists: List<String>,
    val albumName: String? = null,
    val durationMs: Long = 0L,
    val isrc: String? = null,
    val artworkUrl: String? = null,
    val orderIndex: Int = 0
) {
    val artistDisplay: String
        get() = artists.joinToString(", ").ifBlank { "Unknown Artist" }
}

@Serializable
enum class SpotifyMatchConfidence {
    HIGH,
    UNCERTAIN,
    UNMATCHED,
    DUPLICATE
}

@Serializable
data class SpotifyTrackMatch(
    val sourceTrack: SpotifyTrackItem,
    val confidence: SpotifyMatchConfidence,
    val selectedTrack: Track? = null,
    val candidates: List<Track> = emptyList(),
    val score: Double = 0.0,
    val errorMessage: String? = null
)

@Serializable
data class SpotifyImportProgress(
    val playlistName: String = "",
    val processed: Int = 0,
    val total: Int = 0,
    val matchedCount: Int = 0,
    val uncertainCount: Int = 0,
    val unmatchedCount: Int = 0,
    val duplicateCount: Int = 0,
    val isRunning: Boolean = false
)

@Serializable
data class SpotifyImportSummary(
    val createdPlaylistId: String? = null,
    val playlistName: String,
    val totalSourceTracks: Int,
    val importedCount: Int,
    val uncertainCount: Int,
    val unmatchedCount: Int,
    val duplicateCount: Int,
    val failedCount: Int,
    val matches: List<SpotifyTrackMatch> = emptyList()
)
