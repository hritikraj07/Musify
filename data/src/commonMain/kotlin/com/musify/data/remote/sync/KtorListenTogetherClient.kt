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
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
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
 * Real-time Ktor WebSocket client for Musify Listen Together rooms (`WS /ws/listen-together`).
 *
 * - Validates server URLs strictly (`https://`, `http://`, `wss://`, `ws://` with valid host).
 * - Confirms server compatibility via `ping`/`pong` before reporting [ListenTogetherConnectionStatus.CONNECTED].
 * - Never logs session tokens, userinfo, or query-string secrets.
 * - Supports clean reconnect with backoff and foreground resume reconnection.
 */
class KtorListenTogetherClient(
    private val httpClient: HttpClient,
    private val defaultBaseUrlProvider: () -> String,
    private val clockMs: () -> Long = { currentTimeMillis() },
    private val connectHandshakeTimeoutMs: Long = 10_000L
) : ListenTogetherClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var connectionJob: Job? = null
    private var pingJob: Job? = null
    private var activeSession: DefaultClientWebSocketSession? = null
    private var activeWsUrl: String? = null
    private var userRequestedDisconnect: Boolean = false
    private var pongHandshake: CompletableDeferred<AppResult<Unit>>? = null

    private val _state = MutableStateFlow(
        ListenTogetherClientState(
            connectionStatus = if (defaultBaseUrlProvider().isBlank()) {
                ListenTogetherConnectionStatus.NOT_CONFIGURED
            } else {
                ListenTogetherConnectionStatus.DISCONNECTED
            },
            serverUrl = defaultBaseUrlProvider().trim()
        )
    )
    override val state: StateFlow<ListenTogetherClientState> = _state.asStateFlow()

    override fun defaultServerUrl(): String = defaultBaseUrlProvider().trim()

    override suspend fun connect(serverUrl: String): AppResult<Unit> {
        val normalizedBase = normalizeServerUrl(serverUrl)
            ?: return AppResult.Error(
                AppError.ValidationError("Enter a valid server URL starting with https://, http://, wss://, or ws://.")
            )
        val wsUrl = toWebSocketUrl(normalizedBase)
            ?: return AppResult.Error(
                AppError.ValidationError("Could not build WebSocket endpoint from that server URL.")
            )

        if (activeSession != null && activeWsUrl == wsUrl &&
            _state.value.connectionStatus == ListenTogetherConnectionStatus.CONNECTED
        ) {
            return AppResult.Success(Unit)
        }

        val handshake = CompletableDeferred<AppResult<Unit>>()
        pongHandshake = handshake
        startConnectionLoop(
            wsUrl = wsUrl,
            normalizedDisplayUrl = normalizedBase,
            displayName = _state.value.selfDisplayName,
            initialEnvelope = null
        )

        val result = withTimeoutOrNull(connectHandshakeTimeoutMs) {
            handshake.await()
        } ?: run {
            userRequestedDisconnect = true
            connectionJob?.cancel()
            pingJob?.cancel()
            activeSession = null
            activeWsUrl = null
            val timeoutErr = AppError.ProviderUnavailable(
                "Listen Together",
                "Timed out waiting for sync server (${sanitizeUrlForLog(normalizedBase)})."
            )
            _state.update {
                it.copy(
                    connectionStatus = ListenTogetherConnectionStatus.ERROR,
                    errorMessage = timeoutErr.message,
                    statusMessage = null
                )
            }
            AppResult.Error(timeoutErr)
        }
        if (pongHandshake === handshake) {
            pongHandshake = null
        }
        return result
    }

    override suspend fun disconnect() {
        userRequestedDisconnect = true
        val prev = activeSession
        activeSession = null
        activeWsUrl = null
        pongHandshake?.complete(AppResult.Error(AppError.Unknown("Disconnected by user.")))
        pongHandshake = null
        pingJob?.cancel()
        connectionJob?.cancel()
        runCatching { prev?.close() }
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

    override suspend fun reconnectIfNeeded() {
        if (userRequestedDisconnect) return
        val current = _state.value
        if (current.serverUrl.isBlank()) return
        if (activeSession != null && current.connectionStatus == ListenTogetherConnectionStatus.CONNECTED) return
        if (connectionJob?.isActive == true) return
        val shouldReconnect = current.room != null || current.connectionStatus == ListenTogetherConnectionStatus.RECONNECTING
        if (!shouldReconnect) return
        val wsUrl = toWebSocketUrl(current.serverUrl) ?: return
        startConnectionLoop(
            wsUrl = wsUrl,
            normalizedDisplayUrl = current.serverUrl,
            displayName = current.selfDisplayName,
            initialEnvelope = null
        )
    }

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
        val normalizedBase = normalizeServerUrl(serverUrl)
            ?: return AppResult.Error(
                AppError.ValidationError("Enter a valid Listen Together server URL (https://, http://, wss://, or ws://).")
            )
        val wsUrl = toWebSocketUrl(normalizedBase)
            ?: return AppResult.Error(AppError.ValidationError("Invalid server URL."))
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
        if (activeSession != null && activeWsUrl == wsUrl &&
            _state.value.connectionStatus == ListenTogetherConnectionStatus.CONNECTED
        ) {
            _state.update { it.copy(selfDisplayName = name, errorMessage = null, compatibilityWarning = null) }
            sendEnvelope(initialMessage)
            return AppResult.Success(Unit)
        }
        startConnectionLoop(
            wsUrl = wsUrl,
            normalizedDisplayUrl = normalizedBase,
            displayName = name,
            initialEnvelope = initialMessage
        )
        return AppResult.Success(Unit)
    }

    override suspend fun joinRoom(
        serverUrl: String,
        roomCode: String,
        displayName: String
    ): AppResult<Unit> {
        val normalizedBase = normalizeServerUrl(serverUrl)
            ?: return AppResult.Error(AppError.ValidationError("Enter a valid Listen Together server URL."))
        val wsUrl = toWebSocketUrl(normalizedBase)
            ?: return AppResult.Error(AppError.ValidationError("Invalid server URL."))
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
        if (activeSession != null && activeWsUrl == wsUrl &&
            _state.value.connectionStatus == ListenTogetherConnectionStatus.CONNECTED
        ) {
            _state.update { it.copy(selfDisplayName = name, errorMessage = null, compatibilityWarning = null) }
            sendEnvelope(initialMessage)
            return AppResult.Success(Unit)
        }
        startConnectionLoop(
            wsUrl = wsUrl,
            normalizedDisplayUrl = normalizedBase,
            displayName = name,
            initialEnvelope = initialMessage
        )
        return AppResult.Success(Unit)
    }

    private fun startConnectionLoop(
        wsUrl: String,
        normalizedDisplayUrl: String,
        displayName: String,
        initialEnvelope: ClientWsEnvelope?
    ) {
        userRequestedDisconnect = false
        connectionJob?.cancel()
        pingJob?.cancel()
        activeSession = null
        activeWsUrl = wsUrl

        _state.update {
            it.copy(
                connectionStatus = ListenTogetherConnectionStatus.CONNECTING,
                serverUrl = normalizedDisplayUrl,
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
            while (isActive && !userRequestedDisconnect) {
                var closedUnconfirmed = false
                try {
                    httpClient.webSocket(urlString = wsUrl) {
                        activeSession = this
                        activeWsUrl = wsUrl
                        attempt = 0

                        val token = _state.value.sessionToken
                        val roomCode = _state.value.room?.roomCode
                        if (!firstConnect && !token.isNullOrBlank() && !roomCode.isNullOrBlank()) {
                            sendEnvelope(
                                ClientWsEnvelope(
                                    type = "reconnect",
                                    roomCode = roomCode,
                                    sessionToken = token
                                )
                            )
                        } else if (initialEnvelope != null) {
                            sendEnvelope(initialEnvelope)
                        }
                        firstConnect = false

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
                        // Socket closed cleanly before pong confirmation -> fail handshake honestly.
                        val pending = pongHandshake
                        if (pending != null && !pending.isCompleted) {
                            val err = AppError.ProviderUnavailable(
                                "Listen Together",
                                "Server closed the connection without confirming the Musify sync protocol."
                            )
                            _state.update {
                                it.copy(
                                    connectionStatus = ListenTogetherConnectionStatus.ERROR,
                                    errorMessage = err.message,
                                    statusMessage = null
                                )
                            }
                            pending.complete(AppResult.Error(err))
                            closedUnconfirmed = true
                            return@webSocket
                        }
                    }
                    if (userRequestedDisconnect || closedUnconfirmed) break
                    if (_state.value.room == null) {
                        _state.update {
                            it.copy(
                                connectionStatus = ListenTogetherConnectionStatus.DISCONNECTED,
                                statusMessage = null
                            )
                        }
                        break
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Throwable) {
                    activeSession = null
                    if (userRequestedDisconnect) break
                    val safeMsg = sanitizeErrorMessage(e.message)
                    if (_state.value.room == null && attempt >= 1) {
                        val err = AppError.ProviderUnavailable(
                            "Listen Together",
                            "Could not connect to sync server: $safeMsg"
                        )
                        _state.update {
                            it.copy(
                                connectionStatus = ListenTogetherConnectionStatus.ERROR,
                                errorMessage = err.message,
                                statusMessage = null
                            )
                        }
                        pongHandshake?.complete(AppResult.Error(err))
                        break
                    }
                    if (_state.value.room == null && pongHandshake != null) {
                        val err = AppError.ProviderUnavailable(
                            "Listen Together",
                            "Could not connect to sync server: $safeMsg"
                        )
                        _state.update {
                            it.copy(
                                connectionStatus = ListenTogetherConnectionStatus.ERROR,
                                errorMessage = err.message,
                                statusMessage = null
                            )
                        }
                        pongHandshake?.complete(AppResult.Error(err))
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
                val clientSent = env.clientTimestampMs ?: clockMs()
                val serverTs = env.serverTimestampMs ?: clockMs()
                val now = clockMs()
                val rtt = (now - clientSent).coerceAtLeast(0L)
                val offset = serverTs - (clientSent + rtt / 2L)
                _state.update {
                    it.copy(
                        connectionStatus = ListenTogetherConnectionStatus.CONNECTED,
                        clockOffsetMs = offset,
                        lastLatencyMs = rtt,
                        statusMessage = if (it.statusMessage == "Connecting to sync server...") null else it.statusMessage,
                        errorMessage = null
                    )
                }
                pongHandshake?.complete(AppResult.Success(Unit))
            }
            "room_created" -> {
                _state.update {
                    it.copy(
                        connectionStatus = ListenTogetherConnectionStatus.CONNECTED,
                        selfUserId = env.userId ?: it.selfUserId,
                        sessionToken = env.sessionToken ?: it.sessionToken,
                        room = env.room?.toDomain() ?: it.room,
                        pendingApprovalMessage = null,
                        statusMessage = "Room ${env.roomCode} created.",
                        errorMessage = null
                    )
                }
                pongHandshake?.complete(AppResult.Success(Unit))
            }
            "join_pending" -> {
                _state.update {
                    it.copy(
                        connectionStatus = ListenTogetherConnectionStatus.CONNECTED,
                        selfUserId = env.userId ?: it.selfUserId,
                        pendingApprovalMessage = env.message ?: "Waiting for host approval...",
                        statusMessage = null
                    )
                }
            }
            "sync_state", "sync_playback", "buffer_wait", "buffer_complete" -> {
                _state.update { prev ->
                    val incomingRoom = env.room?.toDomain()
                    val existingRoom = prev.room
                    val acceptedRoom = when {
                        incomingRoom == null -> existingRoom
                        existingRoom != null &&
                            existingRoom.roomCode == incomingRoom.roomCode &&
                            incomingRoom.sequence < existingRoom.sequence -> existingRoom
                        else -> incomingRoom
                    }
                    prev.copy(
                        connectionStatus = ListenTogetherConnectionStatus.CONNECTED,
                        selfUserId = env.userId ?: prev.selfUserId,
                        sessionToken = env.sessionToken ?: prev.sessionToken,
                        room = acceptedRoom,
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
                _state.update {
                    it.copy(
                        room = null,
                        selfUserId = null,
                        sessionToken = null,
                        errorMessage = env.message ?: "You were removed from the room."
                    )
                }
            }
            "join_rejected" -> {
                _state.update {
                    it.copy(
                        room = null,
                        pendingApprovalMessage = null,
                        errorMessage = env.message ?: "Join request was declined."
                    )
                }
            }
            "error" -> {
                if (!env.message.isNullOrBlank() || !env.errorCode.isNullOrBlank()) {
                    _state.update { it.copy(errorMessage = env.message ?: env.errorCode) }
                }
            }
        }
    }

    override suspend fun leaveRoom() {
        val currentRoom = _state.value.room
        if (currentRoom != null) {
            runCatching { sendEnvelope(ClientWsEnvelope(type = "leave_room")) }
        }
        userRequestedDisconnect = true
        runCatching { activeSession?.close() }
        pingJob?.cancel()
        connectionJob?.cancel()
        activeSession = null
        activeWsUrl = null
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

    private fun sanitizeErrorMessage(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return "Server unavailable or connection refused."
        return cleaned
            .replace(Regex("sessionToken=[^&\\s]+", RegexOption.IGNORE_CASE), "sessionToken=<redacted>")
            .replace(Regex("token=[^&\\s]+", RegexOption.IGNORE_CASE), "token=<redacted>")
            .replace(Regex("://[^@/\\s]+@"), "://<redacted>@")
            .take(180)
    }

    companion object {
        private val VALID_HOST_REGEX = Regex("^[a-zA-Z0-9.-]+$|^\\[[a-fA-F0-9:]+]$")

        /**
         * Validates and normalizes user-entered HTTP(S) or WS(S) base URLs without appending query secrets.
         * Rejects blank values, whitespace, missing hosts, invalid ports, and unsupported schemes.
         */
        fun normalizeServerUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            val schemeEnd = trimmed.indexOf("://")
            if (schemeEnd <= 0) return null
            val scheme = trimmed.substring(0, schemeEnd).lowercase()
            if (scheme !in setOf("https", "http", "wss", "ws")) return null

            val afterScheme = trimmed.substring(schemeEnd + 3)
            if (afterScheme.isEmpty() || afterScheme.contains('@')) return null
            val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            if (authority.isEmpty()) return null

            val host: String
            val portPart: String?
            if (authority.startsWith('[')) {
                val close = authority.indexOf(']')
                if (close <= 1) return null
                host = authority.substring(0, close + 1)
                val rest = authority.substring(close + 1)
                portPart = if (rest.startsWith(':')) rest.substring(1) else if (rest.isEmpty()) null else return null
            } else {
                val parts = authority.split(':')
                if (parts.size > 2) return null
                host = parts[0]
                portPart = parts.getOrNull(1)
            }
            if (host.isEmpty() || !VALID_HOST_REGEX.matches(host)) return null
            if (portPart != null) {
                val port = portPart.toIntOrNull() ?: return null
                if (port !in 1..65535) return null
            }

            val pathRaw = afterScheme.substringAfter('/', missingDelimiterValue = "")
                .substringBefore('?')
                .substringBefore('#')
                .trimEnd('/')
                .removeSuffix("ws/listen-together")
                .trimEnd('/')

            return if (pathRaw.isEmpty()) {
                "$scheme://$authority"
            } else {
                "$scheme://$authority/$pathRaw"
            }
        }

        fun toWebSocketUrl(raw: String): String? {
            val normalized = normalizeServerUrl(raw) ?: return null
            val wsNormalized = when {
                normalized.startsWith("wss://", ignoreCase = true) || normalized.startsWith("ws://", ignoreCase = true) -> normalized
                normalized.startsWith("https://", ignoreCase = true) -> "wss://" + normalized.substring(8)
                normalized.startsWith("http://", ignoreCase = true) -> "ws://" + normalized.substring(7)
                else -> return null
            }
            return "$wsNormalized/ws/listen-together"
        }

        fun sanitizeUrlForLog(raw: String): String =
            raw.substringBefore('?').replace(Regex("://[^@/\\s]+@"), "://<redacted>@")
    }
}
