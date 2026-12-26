package com.musify.backend.sync

import kotlinx.serialization.Serializable

/**
 * Shared typed JSON wire protocol for Musify Listen Together WebSocket sync.
 * Mirrors domain models cleanly without pulling Android/Compose dependencies into :backend-auth.
 */
@Serializable
data class SyncTrackWire(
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
data class ParticipantWire(
    val userId: String,
    val displayName: String,
    val isHost: Boolean = false,
    val isConnected: Boolean = true,
    val isBuffering: Boolean = false
)

@Serializable
data class PendingJoinWire(
    val requestId: String,
    val userId: String,
    val displayName: String,
    val requestedAtMs: Long = 0L
)

@Serializable
data class RoomSnapshotWire(
    val roomCode: String,
    val hostUserId: String,
    val isPrivate: Boolean = true,
    val allowParticipantControl: Boolean = false,
    val participants: List<ParticipantWire> = emptyList(),
    val pendingJoins: List<PendingJoinWire> = emptyList(),
    val currentTrack: SyncTrackWire? = null,
    val queue: List<SyncTrackWire> = emptyList(),
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val serverTimestampMs: Long = 0L,
    val sequence: Long = 0L,
    val waitingForBufferUserIds: List<String> = emptyList()
)

@Serializable
data class RoomPublicInfoBody(
    val roomCode: String,
    val isPrivate: Boolean,
    val participantCount: Int,
    val hasActiveTrack: Boolean
)

@Serializable
data class ClientEnvelope(
    val type: String,
    val displayName: String? = null,
    val roomCode: String? = null,
    val sessionToken: String? = null,
    val isPrivate: Boolean? = null,
    val allowParticipantControl: Boolean? = null,
    val requestId: String? = null,
    val targetUserId: String? = null,
    val action: String? = null,
    val track: SyncTrackWire? = null,
    val queue: List<SyncTrackWire>? = null,
    val positionMs: Long? = null,
    val isPlaying: Boolean? = null,
    val baseSequence: Long? = null,
    val trackId: String? = null,
    val clientTimestampMs: Long? = null
)

@Serializable
data class ServerEnvelope(
    val type: String,
    val roomCode: String? = null,
    val userId: String? = null,
    val sessionToken: String? = null,
    val room: RoomSnapshotWire? = null,
    val action: String? = null,
    val actorUserId: String? = null,
    val newHostUserId: String? = null,
    val targetUserId: String? = null,
    val targetDisplayName: String? = null,
    val trackId: String? = null,
    val waitingUserIds: List<String>? = null,
    val clientTimestampMs: Long? = null,
    val serverTimestampMs: Long? = null,
    val errorCode: String? = null,
    val message: String? = null
)
