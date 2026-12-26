package com.musify.backend.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Base64
import java.util.UUID

interface ClientSessionSink {
    val connectionId: String
    suspend fun sendJson(payload: String)
    suspend fun close(reason: String)
}

/**
 * Server-authoritative Listen Together room coordinator.
 *
 * Guarantees:
 * - Room codes avoid ambiguous characters (O/0/I/1) and never expose session tokens publicly.
 * - Private rooms queue join requests until the host explicitly approves or rejects.
 * - Host-only actions (`approve_join`, `reject_join`, `kick_user`, `transfer_host`, `update_room_settings`)
 *   are enforced server-side.
 * - Playback controls require host role unless `allowParticipantControl` is enabled.
 * - Stale/out-of-order `baseSequence` playback commands are rejected cleanly.
 * - `CHANGE_TRACK` coordinates a `BUFFER_WAIT` / `BUFFER_READY` barrier across >=2 connected listeners.
 * - Leaving or disconnecting host auto-transfers ownership to the next connected listener.
 * - Per-connection sliding-window rate limiting guards against message spam.
 */
class ListenTogetherHub(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val maxMessagesPerWindow: Int = 30,
    private val rateWindowMs: Long = 5_000L,
    private val bufferWaitTimeoutMs: Long = 8_000L
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val random = SecureRandom()
    private val mutex = Mutex()

    private val rooms = HashMap<String, RoomState>()
    private val connectionToMember = HashMap<String, Pair<String, String>>() // connId -> (roomCode, userId)
    private val rateBuckets = HashMap<String, ArrayDeque<Long>>()

    private class MemberState(
        val userId: String,
        var displayName: String,
        val sessionToken: String,
        var connected: Boolean,
        var sink: ClientSessionSink?,
        var isBuffering: Boolean = false
    )

    private class PendingJoinState(
        val requestId: String,
        val userId: String,
        val displayName: String,
        val sessionToken: String,
        val requestedAtMs: Long,
        val sink: ClientSessionSink
    )

    private class RoomState(
        val roomCode: String,
        var hostUserId: String,
        var isPrivate: Boolean,
        var allowParticipantControl: Boolean,
        val members: LinkedHashMap<String, MemberState> = LinkedHashMap(),
        val pendingJoins: LinkedHashMap<String, PendingJoinState> = LinkedHashMap(),
        var currentTrack: SyncTrackWire? = null,
        var queue: List<SyncTrackWire> = emptyList(),
        var isPlaying: Boolean = false,
        var positionMs: Long = 0L,
        var lastUpdatedServerMs: Long = 0L,
        var sequence: Long = 0L,
        var waitingForBuffer: MutableSet<String> = LinkedHashSet(),
        var bufferWaitStartedMs: Long = 0L,
        var bufferWaitTrackId: String? = null
    ) {
        fun projectedPositionMs(nowMs: Long): Long {
            if (!isPlaying) return positionMs.coerceAtLeast(0L)
            val delta = (nowMs - lastUpdatedServerMs).coerceAtLeast(0L)
            val base = (positionMs + delta).coerceAtLeast(0L)
            val dur = currentTrack?.durationMs ?: 0L
            return if (dur > 0L) base.coerceAtMost(dur) else base
        }

        fun toSnapshot(nowMs: Long, includePendingJoins: Boolean): RoomSnapshotWire {
            val expiredWait = waitingForBuffer.isNotEmpty() && (nowMs - bufferWaitStartedMs >= 8_000L)
            if (expiredWait) {
                waitingForBuffer.clear()
                members.values.forEach { it.isBuffering = false }
            }
            return RoomSnapshotWire(
                roomCode = roomCode,
                hostUserId = hostUserId,
                isPrivate = isPrivate,
                allowParticipantControl = allowParticipantControl,
                participants = members.values.map {
                    ParticipantWire(
                        userId = it.userId,
                        displayName = it.displayName,
                        isHost = it.userId == hostUserId,
                        isConnected = it.connected,
                        isBuffering = it.isBuffering
                    )
                },
                pendingJoins = if (includePendingJoins) {
                    pendingJoins.values.map {
                        PendingJoinWire(
                            requestId = it.requestId,
                            userId = it.userId,
                            displayName = it.displayName,
                            requestedAtMs = it.requestedAtMs
                        )
                    }
                } else emptyList(),
                currentTrack = currentTrack,
                queue = queue,
                isPlaying = isPlaying,
                positionMs = projectedPositionMs(nowMs),
                serverTimestampMs = nowMs,
                sequence = sequence,
                waitingForBufferUserIds = waitingForBuffer.toList()
            )
        }
    }

    suspend fun getPublicRoomInfo(rawCode: String): RoomPublicInfoBody? = mutex.withLock {
        val code = normalizeRoomCode(rawCode) ?: return@withLock null
        val room = rooms[code] ?: return@withLock null
        RoomPublicInfoBody(
            roomCode = room.roomCode,
            isPrivate = room.isPrivate,
            participantCount = room.members.values.count { it.connected },
            hasActiveTrack = room.currentTrack != null
        )
    }

    suspend fun handleMessage(sink: ClientSessionSink, rawText: String) {
        if (rawText.length > MAX_RAW_MESSAGE_CHARS) {
            sendError(sink, "PAYLOAD_TOO_LARGE", "Message exceeds maximum allowed size.")
            return
        }
        val env = runCatching { json.decodeFromString<ClientEnvelope>(rawText) }.getOrNull()
        if (env == null || env.type.isBlank()) {
            sendError(sink, "BAD_REQUEST", "Malformed message payload.")
            return
        }

        val allowed = mutex.withLock { allowRate(sink.connectionId, clockMs()) }
        if (!allowed) {
            sendError(sink, "RATE_LIMITED", "Too many messages. Slow down and retry.")
            return
        }

        when (env.type.lowercase()) {
            "ping" -> send(
                sink,
                ServerEnvelope(
                    type = "pong",
                    clientTimestampMs = env.clientTimestampMs,
                    serverTimestampMs = clockMs()
                )
            )
            "create_room" -> handleCreateRoom(sink, env)
            "join_room" -> handleJoinRoom(sink, env)
            "reconnect" -> handleReconnect(sink, env)
            "leave_room" -> handleLeaveRoom(sink.connectionId)
            "approve_join" -> handleApproveJoin(sink, env)
            "reject_join" -> handleRejectJoin(sink, env)
            "kick_user" -> handleKickUser(sink, env)
            "transfer_host" -> handleTransferHost(sink, env)
            "update_room_settings" -> handleUpdateRoomSettings(sink, env)
            "playback_action" -> handlePlaybackAction(sink, env)
            "buffer_ready" -> handleBufferReady(sink, env)
            "request_sync" -> handleRequestSync(sink)
            else -> sendError(sink, "UNKNOWN_TYPE", "Unsupported message type: ${env.type}")
        }
    }

    suspend fun handleDisconnect(connectionId: String) {
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        mutex.withLock {
            rateBuckets.remove(connectionId)
            val mapping = connectionToMember.remove(connectionId)
            if (mapping != null) {
                val (code, userId) = mapping
                val room = rooms[code] ?: return@withLock
                val member = room.members[userId] ?: return@withLock
                if (member.sink?.connectionId == connectionId) {
                    member.connected = false
                    member.sink = null
                    member.isBuffering = false
                    room.waitingForBuffer.remove(userId)
                    val now = clockMs()
                    val anyConnected = room.members.values.any { it.connected }
                    if (!anyConnected) {
                        rooms.remove(code)
                        return@withLock
                    }
                    if (room.hostUserId == userId) {
                        val nextHost = room.members.values.firstOrNull { it.connected }
                        if (nextHost != null) {
                            room.hostUserId = nextHost.userId
                            room.sequence++
                            room.members.values.filter { it.connected && it.sink != null }.forEach { target ->
                                outbound += target.sink!! to ServerEnvelope(
                                    type = "host_changed",
                                    roomCode = room.roomCode,
                                    newHostUserId = nextHost.userId,
                                    room = room.toSnapshot(now, includePendingJoins = target.userId == room.hostUserId),
                                    serverTimestampMs = now
                                )
                            }
                        }
                    }
                    room.members.values.filter { it.connected && it.sink != null }.forEach { target ->
                        outbound += target.sink!! to ServerEnvelope(
                            type = "user_left",
                            roomCode = room.roomCode,
                            targetUserId = userId,
                            targetDisplayName = member.displayName,
                            room = room.toSnapshot(now, includePendingJoins = target.userId == room.hostUserId),
                            serverTimestampMs = now
                        )
                    }
                    if (room.waitingForBuffer.isEmpty() && room.bufferWaitTrackId != null) {
                        val doneTrack = room.bufferWaitTrackId
                        room.bufferWaitTrackId = null
                        room.lastUpdatedServerMs = now
                        room.sequence++
                        room.members.values.filter { it.connected && it.sink != null }.forEach { target ->
                            outbound += target.sink!! to ServerEnvelope(
                                type = "buffer_complete",
                                roomCode = room.roomCode,
                                trackId = doneTrack,
                                room = room.toSnapshot(now, includePendingJoins = target.userId == room.hostUserId),
                                serverTimestampMs = now
                            )
                        }
                    }
                }
            } else {
                // Remove abandoned pending join requests for this socket
                rooms.values.forEach { room ->
                    val removed = room.pendingJoins.values.filter { it.sink.connectionId == connectionId }
                    if (removed.isNotEmpty()) {
                        removed.forEach { room.pendingJoins.remove(it.requestId) }
                        val hostSink = room.members[room.hostUserId]?.sink
                        val now = clockMs()
                        if (hostSink != null) {
                            outbound += hostSink to ServerEnvelope(
                                type = "sync_state",
                                roomCode = room.roomCode,
                                room = room.toSnapshot(now, includePendingJoins = true),
                                serverTimestampMs = now
                            )
                        }
                    }
                }
            }
        }
        outbound.forEach { (sink, msg) -> send(sink, msg) }
    }

    private suspend fun handleCreateRoom(sink: ClientSessionSink, env: ClientEnvelope) {
        val displayName = sanitizeDisplayName(env.displayName)
            ?: return sendError(sink, "INVALID_NAME", "Display name must be 1–40 characters.")
        val initialQueue = env.queue?.take(MAX_QUEUE_SIZE)?.mapNotNull(::sanitizeTrack).orEmpty()
        val initialTrack = env.track?.let(::sanitizeTrack)
        val now = clockMs()

        val response = mutex.withLock {
            // Detach from any previous room if socket already bound
            connectionToMember.remove(sink.connectionId)?.let { (oldCode, oldUser) ->
                rooms[oldCode]?.members?.get(oldUser)?.let {
                    it.connected = false
                    it.sink = null
                }
            }
            var code = generateRoomCode()
            while (rooms.containsKey(code)) code = generateRoomCode()
            val userId = "u_${UUID.randomUUID().toString().take(8)}"
            val token = generateSessionToken()
            val member = MemberState(
                userId = userId,
                displayName = displayName,
                sessionToken = token,
                connected = true,
                sink = sink
            )
            val room = RoomState(
                roomCode = code,
                hostUserId = userId,
                isPrivate = env.isPrivate ?: true,
                allowParticipantControl = env.allowParticipantControl ?: false,
                currentTrack = initialTrack,
                queue = initialQueue,
                isPlaying = env.isPlaying ?: false,
                positionMs = (env.positionMs ?: 0L).coerceAtLeast(0L),
                lastUpdatedServerMs = now,
                sequence = 1L
            )
            room.members[userId] = member
            rooms[code] = room
            connectionToMember[sink.connectionId] = code to userId

            ServerEnvelope(
                type = "room_created",
                roomCode = code,
                userId = userId,
                sessionToken = token,
                room = room.toSnapshot(now, includePendingJoins = true),
                serverTimestampMs = now
            )
        }
        send(sink, response)
    }

    private suspend fun handleJoinRoom(sink: ClientSessionSink, env: ClientEnvelope) {
        val code = normalizeRoomCode(env.roomCode)
            ?: return sendError(sink, "INVALID_ROOM_CODE", "Enter a valid 6-character room code.")
        val displayName = sanitizeDisplayName(env.displayName)
            ?: return sendError(sink, "INVALID_NAME", "Display name must be 1–40 characters.")
        val now = clockMs()

        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        val err = mutex.withLock {
            val room = rooms[code] ?: return@withLock "ROOM_NOT_FOUND" to "Room $code does not exist or has closed."
            if (room.members.size >= MAX_ROOM_PARTICIPANTS) {
                return@withLock "ROOM_FULL" to "This room has reached its participant limit."
            }
            val userId = "u_${UUID.randomUUID().toString().take(8)}"
            val token = generateSessionToken()

            if (room.isPrivate) {
                val requestId = "req_${UUID.randomUUID().toString().take(8)}"
                room.pendingJoins[requestId] = PendingJoinState(
                    requestId = requestId,
                    userId = userId,
                    displayName = displayName,
                    sessionToken = token,
                    requestedAtMs = now,
                    sink = sink
                )
                outbound += sink to ServerEnvelope(
                    type = "join_pending",
                    roomCode = code,
                    userId = userId,
                    message = "Waiting for the host to approve your request...",
                    serverTimestampMs = now
                )
                room.members[room.hostUserId]?.sink?.let { hostSink ->
                    outbound += hostSink to ServerEnvelope(
                        type = "sync_state",
                        roomCode = code,
                        room = room.toSnapshot(now, includePendingJoins = true),
                        serverTimestampMs = now
                    )
                }
            } else {
                val member = MemberState(
                    userId = userId,
                    displayName = displayName,
                    sessionToken = token,
                    connected = true,
                    sink = sink
                )
                room.members[userId] = member
                connectionToMember[sink.connectionId] = code to userId
                room.sequence++

                outbound += sink to ServerEnvelope(
                    type = "sync_state",
                    roomCode = code,
                    userId = userId,
                    sessionToken = token,
                    room = room.toSnapshot(now, includePendingJoins = false),
                    serverTimestampMs = now
                )
                room.members.values.filter { it.userId != userId && it.connected && it.sink != null }.forEach { other ->
                    outbound += other.sink!! to ServerEnvelope(
                        type = "user_joined",
                        roomCode = code,
                        targetUserId = userId,
                        targetDisplayName = displayName,
                        room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                        serverTimestampMs = now
                    )
                }
            }
            null
        }
        if (err != null) {
            sendError(sink, err.first, err.second)
            return
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleReconnect(sink: ClientSessionSink, env: ClientEnvelope) {
        val code = normalizeRoomCode(env.roomCode)
            ?: return sendError(sink, "INVALID_ROOM_CODE", "Invalid room code.")
        val token = env.sessionToken?.takeIf { it.isNotBlank() }
            ?: return sendError(sink, "UNAUTHORIZED", "Missing session token.")
        val now = clockMs()
        val result = mutex.withLock {
            val room = rooms[code] ?: return@withLock null
            val member = room.members.values.firstOrNull { it.sessionToken == token } ?: return@withLock null
            member.connected = true
            member.sink = sink
            connectionToMember[sink.connectionId] = code to member.userId
            val targets = room.members.values.filter { it.connected && it.sink != null }.map { target ->
                target.sink!! to ServerEnvelope(
                    type = "sync_state",
                    roomCode = code,
                    userId = if (target.userId == member.userId) member.userId else null,
                    sessionToken = if (target.userId == member.userId) member.sessionToken else null,
                    room = room.toSnapshot(now, includePendingJoins = target.userId == room.hostUserId),
                    serverTimestampMs = now
                )
            }
            targets
        }
        if (result == null) {
            sendError(sink, "SESSION_INVALID", "Could not resume session. Please rejoin the room.")
            return
        }
        result.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleLeaveRoom(connectionId: String) {
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        mutex.withLock {
            val mapping = connectionToMember.remove(connectionId) ?: return@withLock
            val (code, userId) = mapping
            val room = rooms[code] ?: return@withLock
            val removed = room.members.remove(userId) ?: return@withLock
            room.waitingForBuffer.remove(userId)
            if (room.members.isEmpty()) {
                rooms.remove(code)
                return@withLock
            }
            val now = clockMs()
            if (room.hostUserId == userId) {
                val nextHost = room.members.values.firstOrNull { it.connected } ?: room.members.values.first()
                room.hostUserId = nextHost.userId
                room.sequence++
                room.members.values.filter { it.connected && it.sink != null }.forEach { target ->
                    outbound += target.sink!! to ServerEnvelope(
                        type = "host_changed",
                        roomCode = code,
                        newHostUserId = nextHost.userId,
                        room = room.toSnapshot(now, includePendingJoins = target.userId == room.hostUserId),
                        serverTimestampMs = now
                    )
                }
            }
            room.members.values.filter { it.connected && it.sink != null }.forEach { target ->
                outbound += target.sink!! to ServerEnvelope(
                    type = "user_left",
                    roomCode = code,
                    targetUserId = userId,
                    targetDisplayName = removed.displayName,
                    room = room.toSnapshot(now, includePendingJoins = target.userId == room.hostUserId),
                    serverTimestampMs = now
                )
            }
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleApproveJoin(sink: ClientSessionSink, env: ClientEnvelope) {
        val reqId = env.requestId?.takeIf { it.isNotBlank() }
            ?: return sendError(sink, "BAD_REQUEST", "Missing requestId.")
        val now = clockMs()
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        val err = mutex.withLock {
            val (room, actor) = requireHost(sink.connectionId) ?: return@withLock "FORBIDDEN" to "Only the host can approve join requests."
            val pending = room.pendingJoins.remove(reqId)
                ?: return@withLock "NOT_FOUND" to "Join request not found or expired."
            val member = MemberState(
                userId = pending.userId,
                displayName = pending.displayName,
                sessionToken = pending.sessionToken,
                connected = true,
                sink = pending.sink
            )
            room.members[member.userId] = member
            connectionToMember[pending.sink.connectionId] = room.roomCode to member.userId
            room.sequence++
            outbound += pending.sink to ServerEnvelope(
                type = "sync_state",
                roomCode = room.roomCode,
                userId = member.userId,
                sessionToken = member.sessionToken,
                room = room.toSnapshot(now, includePendingJoins = false),
                serverTimestampMs = now
            )
            room.members.values.filter { it.userId != member.userId && it.connected && it.sink != null }.forEach { other ->
                outbound += other.sink!! to ServerEnvelope(
                    type = "user_joined",
                    roomCode = room.roomCode,
                    actorUserId = actor.userId,
                    targetUserId = member.userId,
                    targetDisplayName = member.displayName,
                    room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                    serverTimestampMs = now
                )
            }
            null
        }
        if (err != null) {
            sendError(sink, err.first, err.second)
            return
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleRejectJoin(sink: ClientSessionSink, env: ClientEnvelope) {
        val reqId = env.requestId?.takeIf { it.isNotBlank() }
            ?: return sendError(sink, "BAD_REQUEST", "Missing requestId.")
        val now = clockMs()
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        val err = mutex.withLock {
            val (room, _) = requireHost(sink.connectionId) ?: return@withLock "FORBIDDEN" to "Only the host can reject join requests."
            val pending = room.pendingJoins.remove(reqId)
                ?: return@withLock "NOT_FOUND" to "Join request not found."
            outbound += pending.sink to ServerEnvelope(
                type = "error",
                roomCode = room.roomCode,
                errorCode = "JOIN_REJECTED",
                message = "The host declined your join request.",
                serverTimestampMs = now
            )
            room.members[room.hostUserId]?.sink?.let { hostSink ->
                outbound += hostSink to ServerEnvelope(
                    type = "sync_state",
                    roomCode = room.roomCode,
                    room = room.toSnapshot(now, includePendingJoins = true),
                    serverTimestampMs = now
                )
            }
            null
        }
        if (err != null) {
            sendError(sink, err.first, err.second)
            return
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleKickUser(sink: ClientSessionSink, env: ClientEnvelope) {
        val targetId = env.targetUserId?.takeIf { it.isNotBlank() }
            ?: return sendError(sink, "BAD_REQUEST", "Missing targetUserId.")
        val now = clockMs()
        var kickedSink: ClientSessionSink? = null
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        val err = mutex.withLock {
            val (room, host) = requireHost(sink.connectionId) ?: return@withLock "FORBIDDEN" to "Only the host can remove participants."
            if (targetId == host.userId) return@withLock "BAD_REQUEST" to "Host cannot kick themselves."
            val target = room.members.remove(targetId)
                ?: return@withLock "NOT_FOUND" to "Participant not found."
            room.waitingForBuffer.remove(targetId)
            target.sink?.let { s ->
                connectionToMember.remove(s.connectionId)
                kickedSink = s
            }
            room.sequence++
            room.members.values.filter { it.connected && it.sink != null }.forEach { other ->
                outbound += other.sink!! to ServerEnvelope(
                    type = "user_left",
                    roomCode = room.roomCode,
                    targetUserId = targetId,
                    targetDisplayName = target.displayName,
                    room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                    serverTimestampMs = now
                )
            }
            null
        }
        if (err != null) {
            sendError(sink, err.first, err.second)
            return
        }
        kickedSink?.let {
            send(it, ServerEnvelope(type = "kicked", message = "Removed from the room by the host.", serverTimestampMs = now))
            it.close("Kicked by host")
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleTransferHost(sink: ClientSessionSink, env: ClientEnvelope) {
        val targetId = env.targetUserId?.takeIf { it.isNotBlank() }
            ?: return sendError(sink, "BAD_REQUEST", "Missing targetUserId.")
        val now = clockMs()
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        val err = mutex.withLock {
            val (room, _) = requireHost(sink.connectionId) ?: return@withLock "FORBIDDEN" to "Only the host can transfer ownership."
            val nextHost = room.members[targetId]
                ?: return@withLock "NOT_FOUND" to "Target participant not found."
            if (!nextHost.connected) return@withLock "BAD_REQUEST" to "Target participant is not connected."
            room.hostUserId = nextHost.userId
            room.sequence++
            room.members.values.filter { it.connected && it.sink != null }.forEach { other ->
                outbound += other.sink!! to ServerEnvelope(
                    type = "host_changed",
                    roomCode = room.roomCode,
                    newHostUserId = nextHost.userId,
                    room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                    serverTimestampMs = now
                )
            }
            null
        }
        if (err != null) {
            sendError(sink, err.first, err.second)
            return
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleUpdateRoomSettings(sink: ClientSessionSink, env: ClientEnvelope) {
        val now = clockMs()
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        val err = mutex.withLock {
            val (room, _) = requireHost(sink.connectionId) ?: return@withLock "FORBIDDEN" to "Only the host can change room settings."
            env.isPrivate?.let { room.isPrivate = it }
            env.allowParticipantControl?.let { room.allowParticipantControl = it }
            room.sequence++
            room.members.values.filter { it.connected && it.sink != null }.forEach { other ->
                outbound += other.sink!! to ServerEnvelope(
                    type = "sync_state",
                    roomCode = room.roomCode,
                    room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                    serverTimestampMs = now
                )
            }
            null
        }
        if (err != null) {
            sendError(sink, err.first, err.second)
            return
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handlePlaybackAction(sink: ClientSessionSink, env: ClientEnvelope) {
        val action = env.action?.uppercase()
            ?: return sendError(sink, "BAD_REQUEST", "Missing playback action.")
        val now = clockMs()
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        val err = mutex.withLock {
            val mapping = connectionToMember[sink.connectionId]
                ?: return@withLock "NOT_IN_ROOM" to "Join a room first."
            val room = rooms[mapping.first] ?: return@withLock "ROOM_NOT_FOUND" to "Room closed."
            val actor = room.members[mapping.second] ?: return@withLock "NOT_IN_ROOM" to "Member not found."
            if (room.hostUserId != actor.userId && !room.allowParticipantControl) {
                return@withLock "FORBIDDEN" to "Only the host can control playback right now."
            }
            if (env.baseSequence != null && env.baseSequence < room.sequence) {
                return@withLock "STALE_SEQUENCE" to "Playback state changed; syncing latest state."
            }

            when (action) {
                "PLAY" -> {
                    room.positionMs = (env.positionMs ?: room.projectedPositionMs(now)).coerceAtLeast(0L)
                    room.isPlaying = true
                    room.lastUpdatedServerMs = now
                }
                "PAUSE" -> {
                    room.positionMs = (env.positionMs ?: room.projectedPositionMs(now)).coerceAtLeast(0L)
                    room.isPlaying = false
                    room.lastUpdatedServerMs = now
                }
                "SEEK" -> {
                    val pos = env.positionMs ?: return@withLock "BAD_REQUEST" to "Missing positionMs for SEEK."
                    val maxDur = room.currentTrack?.durationMs ?: 0L
                    room.positionMs = if (maxDur > 0L) pos.coerceIn(0L, maxDur) else pos.coerceAtLeast(0L)
                    room.lastUpdatedServerMs = now
                }
                "CHANGE_TRACK" -> {
                    val nextTrack = env.track?.let(::sanitizeTrack)
                        ?: return@withLock "BAD_REQUEST" to "Missing or invalid track for CHANGE_TRACK."
                    room.currentTrack = nextTrack
                    env.queue?.let { room.queue = it.take(MAX_QUEUE_SIZE).mapNotNull(::sanitizeTrack) }
                    room.positionMs = (env.positionMs ?: 0L).coerceAtLeast(0L)
                    room.isPlaying = env.isPlaying ?: true
                    room.lastUpdatedServerMs = now

                    val connectedMembers = room.members.values.filter { it.connected }
                    if (connectedMembers.size >= 2) {
                        room.waitingForBuffer = connectedMembers.mapTo(LinkedHashSet()) { it.userId }
                        room.bufferWaitStartedMs = now
                        room.bufferWaitTrackId = nextTrack.id
                        connectedMembers.forEach { it.isBuffering = true }
                        room.sequence++
                        connectedMembers.filter { it.sink != null }.forEach { other ->
                            outbound += other.sink!! to ServerEnvelope(
                                type = "buffer_wait",
                                roomCode = room.roomCode,
                                actorUserId = actor.userId,
                                trackId = nextTrack.id,
                                waitingUserIds = room.waitingForBuffer.toList(),
                                room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                                serverTimestampMs = now
                            )
                        }
                        return@withLock null
                    }
                }
                "QUEUE_UPDATE" -> {
                    room.queue = env.queue?.take(MAX_QUEUE_SIZE)?.mapNotNull(::sanitizeTrack).orEmpty()
                    room.lastUpdatedServerMs = now
                }
                else -> return@withLock "BAD_REQUEST" to "Unsupported playback action: $action"
            }

            room.sequence++
            room.members.values.filter { it.connected && it.sink != null }.forEach { other ->
                outbound += other.sink!! to ServerEnvelope(
                    type = "sync_playback",
                    roomCode = room.roomCode,
                    action = action,
                    actorUserId = actor.userId,
                    room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                    serverTimestampMs = now
                )
            }
            null
        }
        if (err != null) {
            sendError(sink, err.first, err.second)
            if (err.first == "STALE_SEQUENCE") {
                handleRequestSync(sink)
            }
            return
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleBufferReady(sink: ClientSessionSink, env: ClientEnvelope) {
        val trackId = env.trackId?.takeIf { it.isNotBlank() } ?: return
        val now = clockMs()
        val outbound = mutableListOf<Pair<ClientSessionSink, ServerEnvelope>>()
        mutex.withLock {
            val mapping = connectionToMember[sink.connectionId] ?: return@withLock
            val room = rooms[mapping.first] ?: return@withLock
            if (room.bufferWaitTrackId != trackId) return@withLock
            room.waitingForBuffer.remove(mapping.second)
            room.members[mapping.second]?.isBuffering = false

            val timedOut = now - room.bufferWaitStartedMs >= bufferWaitTimeoutMs
            if (room.waitingForBuffer.isEmpty() || timedOut) {
                room.waitingForBuffer.clear()
                room.members.values.forEach { it.isBuffering = false }
                room.bufferWaitTrackId = null
                room.lastUpdatedServerMs = now
                room.sequence++
                room.members.values.filter { it.connected && it.sink != null }.forEach { other ->
                    outbound += other.sink!! to ServerEnvelope(
                        type = "buffer_complete",
                        roomCode = room.roomCode,
                        trackId = trackId,
                        room = room.toSnapshot(now, includePendingJoins = other.userId == room.hostUserId),
                        serverTimestampMs = now
                    )
                }
            }
        }
        outbound.forEach { (target, msg) -> send(target, msg) }
    }

    private suspend fun handleRequestSync(sink: ClientSessionSink) {
        val now = clockMs()
        val env = mutex.withLock {
            val mapping = connectionToMember[sink.connectionId] ?: return@withLock null
            val room = rooms[mapping.first] ?: return@withLock null
            ServerEnvelope(
                type = "sync_state",
                roomCode = room.roomCode,
                userId = mapping.second,
                room = room.toSnapshot(now, includePendingJoins = mapping.second == room.hostUserId),
                serverTimestampMs = now
            )
        } ?: return sendError(sink, "NOT_IN_ROOM", "Not currently inside a room.")
        send(sink, env)
    }

    private fun requireHost(connectionId: String): Pair<RoomState, MemberState>? {
        val mapping = connectionToMember[connectionId] ?: return null
        val room = rooms[mapping.first] ?: return null
        val member = room.members[mapping.second] ?: return null
        if (room.hostUserId != member.userId) return null
        return room to member
    }

    private fun allowRate(connectionId: String, nowMs: Long): Boolean {
        val q = rateBuckets.getOrPut(connectionId) { ArrayDeque() }
        while (q.isNotEmpty() && nowMs - q.first > rateWindowMs) {
            q.removeFirst()
        }
        if (q.size >= maxMessagesPerWindow) return false
        q.addLast(nowMs)
        return true
    }

    private suspend fun send(sink: ClientSessionSink, envelope: ServerEnvelope) {
        runCatching { sink.sendJson(json.encodeToString(envelope)) }
    }

    private suspend fun sendError(sink: ClientSessionSink, code: String, message: String) {
        send(
            sink,
            ServerEnvelope(
                type = "error",
                errorCode = code,
                message = message,
                serverTimestampMs = clockMs()
            )
        )
    }

    private fun normalizeRoomCode(raw: String?): String? {
        val cleaned = raw?.trim()?.uppercase()?.filter { it.isLetterOrDigit() }.orEmpty()
        return cleaned.takeIf { it.length == 6 }
    }

    private fun sanitizeDisplayName(raw: String?): String? {
        val cleaned = raw?.trim()?.take(40).orEmpty()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun sanitizeTrack(track: SyncTrackWire): SyncTrackWire? {
        if (track.id.isBlank() || track.title.isBlank()) return null
        return track.copy(
            id = track.id.take(128),
            title = track.title.take(200),
            artistName = track.artistName.ifBlank { "Unknown Artist" }.take(160),
            albumName = track.albumName?.take(160),
            durationMs = track.durationMs.coerceAtLeast(0L),
            provider = track.provider.take(48),
            artworkUrl = track.artworkUrl?.take(512),
            streamUrl = track.streamUrl?.take(1024)
        )
    }

    private fun generateRoomCode(): String {
        val sb = StringBuilder(6)
        repeat(6) { sb.append(ROOM_CODE_ALPHABET[random.nextInt(ROOM_CODE_ALPHABET.length)]) }
        return sb.toString()
    }

    private fun generateSessionToken(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        private const val ROOM_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private const val MAX_ROOM_PARTICIPANTS = 25
        private const val MAX_QUEUE_SIZE = 200
        private const val MAX_RAW_MESSAGE_CHARS = 128_000
    }
}
