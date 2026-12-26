package com.musify.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ListenTogetherConnectionStatus {
    DISCONNECTED,
    NOT_CONFIGURED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR
}

@Serializable
enum class ListenTogetherPlaybackActionType {
    PLAY,
    PAUSE,
    SEEK,
    CHANGE_TRACK,
    QUEUE_UPDATE
}

@Serializable
data class SyncTrackRef(
    val id: String,
    val title: String,
    val artistName: String,
    val albumName: String? = null,
    val durationMs: Long = 0L,
    val provider: String = "CUSTOM",
    val artworkUrl: String? = null,
    val streamUrl: String? = null,
    val isPreviewOnly: Boolean = false
)

@Serializable
data class ListenTogetherParticipant(
    val userId: String,
    val displayName: String,
    val isHost: Boolean = false,
    val isConnected: Boolean = true,
    val isBuffering: Boolean = false
)

@Serializable
data class ListenTogetherPendingJoin(
    val requestId: String,
    val userId: String,
    val displayName: String,
    val requestedAtMs: Long = 0L
)

@Serializable
data class ListenTogetherRoomState(
    val roomCode: String,
    val hostUserId: String,
    val isPrivate: Boolean = true,
    val allowParticipantControl: Boolean = false,
    val participants: List<ListenTogetherParticipant> = emptyList(),
    val pendingJoins: List<ListenTogetherPendingJoin> = emptyList(),
    val currentTrack: SyncTrackRef? = null,
    val queue: List<SyncTrackRef> = emptyList(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val serverTimestampMs: Long = 0L,
    val sequence: Long = 0L,
    val waitingForBufferUserIds: List<String> = emptyList()
)

@Serializable
data class ListenTogetherClientState(
    val connectionStatus: ListenTogetherConnectionStatus = ListenTogetherConnectionStatus.DISCONNECTED,
    val serverUrl: String = "",
    val selfUserId: String? = null,
    val selfDisplayName: String = "",
    val sessionToken: String? = null,
    val room: ListenTogetherRoomState? = null,
    val pendingApprovalMessage: String? = null,
    val clockOffsetMs: Long = 0L,
    val lastLatencyMs: Long = 0L,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val compatibilityWarning: String? = null
) {
    val isInRoom: Boolean get() = room != null
    val isHost: Boolean get() = room != null && selfUserId != null && room.hostUserId == selfUserId
    val canControlPlayback: Boolean get() = isHost || (room?.allowParticipantControl == true)
    val inviteUri: String? get() = room?.roomCode?.let { "musify://listen-together?code=$it" }
}
