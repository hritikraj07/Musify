package com.musify.data.remote.sync

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.time.currentTimeMillis
import com.musify.data.remote.MusifyJson
import com.musify.domain.model.ListenTogetherClientState
import com.musify.domain.model.ListenTogetherConnectionStatus
import com.musify.domain.model.ListenTogetherParticipant
import com.musify.domain.model.ListenTogetherPendingJoin
import com.musify.domain.model.ListenTogetherPlaybackActionType
import com.musify.domain.model.ListenTogetherRoomState
import com.musify.domain.model.SyncTrackRef
import com.musify.domain.model.Track
import com.musify.domain.repository.ListenTogetherClient
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
private data class ClientWsEnvelope(
    val type: String,
    val displayName: String? = null,
    val roomCode: String? = null,
    val sessionToken: String? = null,
    val isPrivate: Boolean? = null,
    val allowParticipantControl: Boolean? = null,
    val requestId: String? = null,
    val targetUserId: String? = null,
    val action: String? = null,
    val track: SyncTrackRef? = null,
    val queue: List<SyncTrackRef>? = null,
    val positionMs: Long? = null,
    val isPlaying: Boolean? = null,
    val baseSequence: Long? = null,
    val trackId: String? = null,
    val clientTimestampMs: Long? = null
)

@Serializable
private data class ServerWsEnvelope(
    val type: String,
    val roomCode: String? = null,
    val userId: String? = null,
    val sessionToken: String? = null,
    val room: RoomSnapshotDto? = null,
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

@Serializable
private data class RoomSnapshotDto(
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
) {
    fun toDomain(): ListenTogetherRoomState = ListenTogetherRoomState(
        roomCode = roomCode,
        hostUserId = hostUserId,
        isPrivate = isPrivate,
        allowParticipantControl = allowParticipantControl,
        participants = participants,
        pendingJoins = pendingJoins,
        currentTrack = currentTrack,
        queue = queue,
        isPlaying = isPlaying,
        positionMs = positionMs,
        serverTimestampMs = serverTimestampMs,
        sequence = sequence,
        waitingForBufferUserIds = waitingForBufferUserIds
    )
}

/**
 * Real-time Ktor WebSocket client for Musify Listen Together rooms.
 * Handles clock-offset estimation (PING/PONG), token-backed reconnection with backoff,
 * and server-authoritative playback synchronization.
 */
class KtorListenTogetherClient(
    private val httpClient: HttpClient,
    private val defaultBaseUrlProvider: () -> String,
    private val clockMs: () -> Long = { currentTimeMillis() }
) : ListenTogetherClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var connectionJob: Job? = null
    private var pingJob: Job? = null
    private var activeSession: DefaultClientWebSocketSession? = null
    private var userRequestedLeave: Boolean = false

    private val _state = MutableStateFlow(
        ListenTogetherClientState(
            connectionStatus = if (defaultBaseUrlProvider().isBlank()) {
                ListenTogetherConnectionStatus.NOT_CONFIGURED
            } else {
                ListenTogetherConnectionStatus.DISCONNECTED
            },
            serverUrl = defaultBaseUrlProvider()
        )
    )
    override val state: StateFlow<ListenTogetherClientState> = _state.asStateFlow()

    override fun defaultServerUrl(): String = defaultBaseUrlProvider().trim()

    override suspend fun createRoom(
        serverUrl: String,
        displayName: String,
        isPrivate: Boolean,
        allowParticipantControl: Boolean,
        initialTrack: Track?,
        initialQueue: List<Track>,
        initialPositionMs: Long,
        isPlaying: Boolean
    ): AppResult<Unit> {
        val wsUrl = toWebSocketUrl(serverUrl)
            ?: return AppResult.Error(AppError.ValidationError("Enter a valid Listen Together server URL (https:// or http:// or ws://)."))
        val name = displayName.trim().take(40)
        if (name.isEmpty()) {
            return AppResult.Error(AppError.ValidationError("Enter your display name."))
        }
        val initialMessage = ClientWsEnvelope(
            type = "create_room",
            displayName = name,
            isPrivate = isPrivate,
            allowParticipantControl = allowParticipantControl,
            track = initialTrack?.let(::toSyncTrackRef),
            queue = initialQueue.take(100).map(::toSyncTrackRef),
            positionMs = initialPositionMs.coerceAtLeast(0L),
            isPlaying = isPlaying
        )
        startConnectionLoop(wsUrl = wsUrl, normalizedHttpUrl = serverUrl.trim(), displayName = name, initialEnvelope = initialMessage)
        return AppResult.Success(Unit)
    }

    override suspend fun joinRoom(
        serverUrl: String,
        roomCode: String,
        displayName: String
    ): AppResult<Unit> {
        val wsUrl = toWebSocketUrl(serverUrl)
            ?: return AppResult.Error(AppError.ValidationError("Enter a valid Listen Together server URL."))
        val code = roomCode.trim().uppercase().filter { it.isLetterOrDigit() }
        if (code.length != 6) {
            return AppResult.Error(AppError.ValidationError("Enter the 6-character room code."))
        }
        val name = displayName.trim().take(40)
        if (name.isEmpty()) {
            return AppResult.Error(AppError.ValidationError("Enter your display name."))
        }
        val initialMessage = ClientWsEnvelope(
            type = "join_room",
            roomCode = code,
            displayName = name
        )
        startConnectionLoop(wsUrl = wsUrl, normalizedHttpUrl = serverUrl.trim(), displayName = name, initialEnvelope = initialMessage)
        return AppResult.Success(Unit)
    }

    private fun startConnectionLoop(
        wsUrl: String,
        normalizedHttpUrl: String,
        displayName: String,
        initialEnvelope: ClientWsEnvelope
    ) {
        userRequestedLeave = false
        connectionJob?.cancel()
        pingJob?.cancel()
        _state.update {
            it.copy(
                connectionStatus = ListenTogetherConnectionStatus.CONNECTING,
                serverUrl = normalizedHttpUrl,
                selfDisplayName = displayName,
                pendingApprovalMessage = null,
                errorMessage = null,
                statusMessage = "Connecting to sync server...",
                compatibilityWarning = null
            )
        }
        connectionJob = scope.launch {
            var attempt = 0
            var firstConnect = true
            while (isActive && !userRequestedLeave) {
                try {
                    httpClient.webSocket(urlString = wsUrl) {
                        activeSession = this
                        attempt = 0
                        _state.update {
                            it.copy(
                                connectionStatus = ListenTogetherConnectionStatus.CONNECTED,
                                statusMessage = null,
                                errorMessage = null
                            )
                        }
                        val token = _state.value.sessionToken
                        val roomCode = _state.value.room?.roomCode
                        val hello = if (!firstConnect && !token.isNullOrBlank() && !roomCode.isNullOrBlank()) {
                            ClientWsEnvelope(
                                type = "reconnect",
                                roomCode = roomCode,
                                sessionToken = token
                            )
                        } else {
                            initialEnvelope
                        }
                        firstConnect = false
                        sendEnvelope(hello)
                        sendEnvelope(ClientWsEnvelope(type = "ping", clientTimestampMs = clockMs()))
                        pingJob?.cancel()
                        pingJob = launch {
                            while (isActive) {
                                delay(15_000L)
                                sendEnvelope(ClientWsEnvelope(type = "ping", clientTimestampMs = clockMs()))
                            }
                        }
                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                handleServerFrame(frame.readText())
                            }
                        }
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Throwable) {
                    activeSession = null
                    if (userRequestedLeave) break
                    val msg = e.message ?: "Connection interrupted"
                    if (_state.value.room == null && attempt >= 1) {
                        _state.update {
                            it.copy(
                                connectionStatus = ListenTogetherConnectionStatus.ERROR,
                                errorMessage = "Could not connect to sync server: $msg",
                                statusMessage = null
                            )
                        }
                        break
                    }
                    attempt++
                    val backoffMs = (1_500L * attempt).coerceAtMost(8_000L)
                    _state.update {
                        it.copy(
                            connectionStatus = ListenTogetherConnectionStatus.RECONNECTING,
                            statusMessage = "Connection lost — reconnecting in ${backoffMs / 1000}s..."
                        )
                    }
                    delay(backoffMs)
                } finally {
                    activeSession = null
                    pingJob?.cancel()
                }
            }
        }
    }

    private fun handleServerFrame(rawText: String) {
        val env = runCatching { MusifyJson.decodeFromString<ServerWsEnvelope>(rawText) }.getOrNull() ?: return
        when (env.type) {
            "pong" -> {
                val clientSent = env.clientTimestampMs ?: return
                val serverTs = env.serverTimestampMs ?: return
                val now = clockMs()
                val rtt = (now - clientSent).coerceAtLeast(0L)
                // Estimate offset such that serverNow ≈ localNow + clockOffsetMs
                val offset = serverTs - (clientSent + rtt / 2L)
                _state.update { it.copy(clockOffsetMs = offset, lastLatencyMs = rtt) }
            }
            "room_created" -> {
                _state.update {
                    it.copy(
                        selfUserId = env.userId ?: it.selfUserId,
                        sessionToken = env.sessionToken ?: it.sessionToken,
                        room = env.room?.toDomain() ?: it.room,
                        pendingApprovalMessage = null,
                        statusMessage = "Room ${env.roomCode} created.",
                        errorMessage = null
                    )
                }
            }
            "join_pending" -> {
                _state.update {
                    it.copy(
                        selfUserId = env.userId ?: it.selfUserId,
                        pendingApprovalMessage = env.message ?: "Waiting for host approval...",
                        statusMessage = null
                    )
                }
            }
            "sync_state", "sync_playback", "buffer_wait", "buffer_complete" -> {
                _state.update {
                    it.copy(
                        selfUserId = env.userId ?: it.selfUserId,
                        sessionToken = env.sessionToken ?: it.sessionToken,
                        room = env.room?.toDomain() ?: it.room,
                        pendingApprovalMessage = null,
                        statusMessage = if (env.type == "buffer_wait") {
                            "Syncing playback buffer across listeners..."
                        } else null
                    )
                }
            }
            "user_joined" -> {
                _state.update {
                    it.copy(
                        room = env.room?.toDomain() ?: it.room,
                        statusMessage = env.targetDisplayName?.let { n -> "$n joined the room." }
                    )
                }
            }
            "user_left" -> {
                _state.update {
                    it.copy(
                        room = env.room?.toDomain() ?: it.room,
                        statusMessage = env.targetDisplayName?.let { n -> "$n left the room." }
                    )
                }
            }
            "host_changed" -> {
                _state.update {
                    it.copy(
                        room = env.room?.toDomain() ?: it.room,
                        statusMessage = if (env.newHostUserId == it.selfUserId) {
                            "You are now the host."
                        } else {
                            "Host role transferred."
                        }
                    )
                }
            }
            "kicked" -> {
                userRequestedLeave = true
                _state.update {
                    it.copy(
                        connectionStatus = ListenTogetherConnectionStatus.DISCONNECTED,
                        room = null,
                        sessionToken = null,
                        pendingApprovalMessage = null,
                        errorMessage = env.message ?: "You were removed from the room."
                    )
                }
            }
            "error" -> {
                if (env.errorCode == "JOIN_REJECTED" || env.errorCode == "ROOM_NOT_FOUND" || env.errorCode == "SESSION_INVALID") {
                    userRequestedLeave = true
                    _state.update {
                        it.copy(
                            connectionStatus = ListenTogetherConnectionStatus.ERROR,
                            room = null,
                            sessionToken = null,
                            pendingApprovalMessage = null,
                            errorMessage = env.message ?: env.errorCode
                        )
                    }
                } else {
                    _state.update { it.copy(errorMessage = env.message ?: env.errorCode) }
                }
            }
        }
    }

    override suspend fun leaveRoom() {
        userRequestedLeave = true
        runCatching {
            sendEnvelope(ClientWsEnvelope(type = "leave_room"))
            activeSession?.close()
        }
        pingJob?.cancel()
        connectionJob?.cancel()
        activeSession = null
        _state.update {
            it.copy(
                connectionStatus = if (it.serverUrl.isBlank()) {
                    ListenTogetherConnectionStatus.NOT_CONFIGURED
                } else {
                    ListenTogetherConnectionStatus.DISCONNECTED
                },
                room = null,
                selfUserId = null,
                sessionToken = null,
                pendingApprovalMessage = null,
                statusMessage = null,
                compatibilityWarning = null
            )
        }
    }

    override suspend fun approveJoin(requestId: String) {
        sendEnvelope(ClientWsEnvelope(type = "approve_join", requestId = requestId))
    }

    override suspend fun rejectJoin(requestId: String) {
        sendEnvelope(ClientWsEnvelope(type = "reject_join", requestId = requestId))
    }

    override suspend fun kickUser(userId: String) {
        sendEnvelope(ClientWsEnvelope(type = "kick_user", targetUserId = userId))
    }

    override suspend fun transferHost(targetUserId: String) {
        sendEnvelope(ClientWsEnvelope(type = "transfer_host", targetUserId = targetUserId))
    }

    override suspend fun updateRoomSettings(isPrivate: Boolean, allowParticipantControl: Boolean) {
        sendEnvelope(
            ClientWsEnvelope(
                type = "update_room_settings",
                isPrivate = isPrivate,
                allowParticipantControl = allowParticipantControl
            )
        )
    }

    override suspend fun sendPlaybackAction(
        action: ListenTogetherPlaybackActionType,
        track: Track?,
        queue: List<Track>?,
        positionMs: Long?,
        isPlaying: Boolean?
    ) {
        val currentSeq = _state.value.room?.sequence
        sendEnvelope(
            ClientWsEnvelope(
                type = "playback_action",
                action = action.name,
                track = track?.let(::toSyncTrackRef),
                queue = queue?.take(100)?.map(::toSyncTrackRef),
                positionMs = positionMs,
                isPlaying = isPlaying,
                baseSequence = currentSeq
            )
        )
    }

    override suspend fun sendBufferReady(trackId: String) {
        sendEnvelope(ClientWsEnvelope(type = "buffer_ready", trackId = trackId))
    }

    override suspend fun requestSync() {
        sendEnvelope(ClientWsEnvelope(type = "request_sync"))
    }

    override fun clearMessages() {
        _state.update { it.copy(errorMessage = null, statusMessage = null) }
    }

    override fun setExternalTrackCompatibilityWarning(message: String?) {
        _state.update { it.copy(compatibilityWarning = message) }
    }

    override fun computeProjectedPositionMs(
        roomPositionMs: Long,
        serverTimestampMs: Long,
        isPlaying: Boolean
    ): Long {
        if (!isPlaying) return roomPositionMs.coerceAtLeast(0L)
        val estimatedServerNow = clockMs() + _state.value.clockOffsetMs
        val elapsed = (estimatedServerNow - serverTimestampMs).coerceAtLeast(0L)
        return (roomPositionMs + elapsed).coerceAtLeast(0L)
    }

    override fun toSyncTrackRef(track: Track): SyncTrackRef = SyncTrackRef(
        id = track.id,
        title = track.displayTitle,
        artistName = track.artistName,
        albumName = track.albumName,
        durationMs = track.fullDurationMs ?: track.durationMs,
        provider = track.provider.name,
        artworkUrl = track.artwork.bestForFullScreen(),
        streamUrl = track.streamUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
        isPreviewOnly = track.isPreviewOnly
    )

    private suspend fun sendEnvelope(envelope: ClientWsEnvelope) {
        val session = activeSession ?: return
        runCatching { session.send(Frame.Text(MusifyJson.encodeToString(envelope))) }
    }

    private fun toWebSocketUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val normalized = when {
            trimmed.startsWith("wss://", ignoreCase = true) || trimmed.startsWith("ws://", ignoreCase = true) -> trimmed
            trimmed.startsWith("https://", ignoreCase = true) -> "wss://" + trimmed.removePrefix("https://").removePrefix("HTTPS://")
            trimmed.startsWith("http://", ignoreCase = true) -> "ws://" + trimmed.removePrefix("http://").removePrefix("HTTP://")
            else -> return null
        }
        return if (normalized.endsWith("/ws/listen-together")) normalized else "$normalized/ws/listen-together"
    }
}
