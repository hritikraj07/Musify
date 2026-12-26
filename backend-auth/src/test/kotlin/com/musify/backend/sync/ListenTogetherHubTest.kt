package com.musify.backend.sync

import com.musify.backend.auth.EmailOtpAuthService
import com.musify.backend.auth.FileBackedUserStore
import com.musify.backend.auth.VerificationEmailSender
import com.musify.backend.auth.configureMusifyAuthRoutes
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ListenTogetherHubTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private class FakeSink(override val connectionId: String) : ClientSessionSink {
        val sent = mutableListOf<ServerEnvelope>()
        var closedReason: String? = null
        private val codec = Json { ignoreUnknownKeys = true }

        override suspend fun sendJson(payload: String) {
            sent += codec.decodeFromString<ServerEnvelope>(payload)
        }

        override suspend fun close(reason: String) {
            closedReason = reason
        }

        fun last(type: String): ServerEnvelope? = sent.lastOrNull { it.type == type }
    }

    private fun sampleTrack(id: String = "tr_1") = SyncTrackWire(
        id = id,
        title = "Midnight Echo",
        artistName = "Arijit Demo",
        durationMs = 210_000L,
        provider = "AUDIUS",
        streamUrl = "https://example.com/audio/$id.mp3"
    )

    @Test
    fun privateRoomApprovalPermissionsSyncBufferBarrierReconnectAndHostTransfer() = runTest {
        val now = AtomicLong(1_000_000L)
        val hub = ListenTogetherHub(clockMs = { now.get() }, maxMessagesPerWindow = 50)
        val host = FakeSink("c_host")
        val guest = FakeSink("c_guest")

        // 1. Host creates private room
        hub.handleMessage(
            host,
            json.encodeToString(ClientEnvelope(type = "create_room", displayName = "Host", isPrivate = true, allowParticipantControl = false))
        )
        val created = assertNotNull(host.last("room_created"))
        val code = assertNotNull(created.roomCode)
        assertEquals(6, code.length)

        // 2. Guest requests to join -> pending approval
        hub.handleMessage(
            guest,
            json.encodeToString(ClientEnvelope(type = "join_room", roomCode = code, displayName = "Guest"))
        )
        assertNotNull(guest.last("join_pending"))
        val reqId = assertNotNull(host.last("sync_state")?.room?.pendingJoins?.firstOrNull()?.requestId)

        // 3. Host approves guest
        hub.handleMessage(host, json.encodeToString(ClientEnvelope(type = "approve_join", requestId = reqId)))
        val guestJoined = assertNotNull(guest.last("sync_state"))
        val guestToken = assertNotNull(guestJoined.sessionToken)
        val guestId = assertNotNull(guestJoined.userId)
        assertNotNull(host.last("user_joined"))

        // 4. Guest cannot control playback or kick host while allowParticipantControl = false
        hub.handleMessage(
            guest,
            json.encodeToString(ClientEnvelope(type = "playback_action", action = "PLAY", positionMs = 0L))
        )
        assertEquals("FORBIDDEN", guest.last("error")?.errorCode)

        hub.handleMessage(
            guest,
            json.encodeToString(ClientEnvelope(type = "kick_user", targetUserId = created.userId))
        )
        assertEquals("FORBIDDEN", guest.last("error")?.errorCode)

        // 5. CHANGE_TRACK triggers BUFFER_WAIT until both send BUFFER_READY
        hub.handleMessage(
            host,
            json.encodeToString(ClientEnvelope(type = "playback_action", action = "CHANGE_TRACK", track = sampleTrack("tr_99"), isPlaying = true))
        )
        assertNotNull(host.last("buffer_wait"))
        assertNotNull(guest.last("buffer_wait"))
        hub.handleMessage(host, json.encodeToString(ClientEnvelope(type = "buffer_ready", trackId = "tr_99")))
        assertEquals(null, host.last("buffer_complete"))
        hub.handleMessage(guest, json.encodeToString(ClientEnvelope(type = "buffer_ready", trackId = "tr_99")))
        assertNotNull(host.last("buffer_complete"))
        assertNotNull(guest.last("buffer_complete"))

        // 6. Stale sequence is rejected
        hub.handleMessage(
            host,
            json.encodeToString(ClientEnvelope(type = "playback_action", action = "PAUSE", baseSequence = 1L))
        )
        assertEquals("STALE_SEQUENCE", host.sent.lastOrNull { it.type == "error" }?.errorCode)

        // 7. Reconnect restores guest membership cleanly
        val guestReconnect = FakeSink("c_guest_2")
        hub.handleDisconnect("c_guest")
        hub.handleMessage(
            guestReconnect,
            json.encodeToString(ClientEnvelope(type = "reconnect", roomCode = code, sessionToken = guestToken))
        )
        assertEquals(guestId, guestReconnect.last("sync_state")?.userId)

        // 8. Host disconnect auto-transfers host role to guest
        hub.handleDisconnect("c_host")
        assertEquals(guestId, guestReconnect.last("host_changed")?.newHostUserId)
    }

    @Test
    fun rateLimitingRejectsBurstSpam() = runTest {
        val hub = ListenTogetherHub(clockMs = { 50_000L }, maxMessagesPerWindow = 3, rateWindowMs = 5_000L)
        val sink = FakeSink("spammer")
        repeat(4) {
            hub.handleMessage(sink, json.encodeToString(ClientEnvelope(type = "ping", clientTimestampMs = 1L)))
        }
        assertEquals("RATE_LIMITED", sink.last("error")?.errorCode)
    }

    @Test
    fun realLocalhostKtorWebSocketSyncsTwoClientsOverTcp() = runBlocking(Dispatchers.IO) {
        val tempDir = Files.createTempDirectory("musify_sync_ws_test").toFile()
        val store = FileBackedUserStore(tempDir.resolve("users.json"))
        val dummyMailer = object : VerificationEmailSender {
            override val isConfigured: Boolean = false
            override suspend fun sendVerificationOtp(
                toEmail: String,
                recipientName: String,
                otpCode: String,
                expiresMinutes: Int
            ): Result<Unit> = Result.failure(IllegalStateException("unused"))
        }
        val authService = EmailOtpAuthService(userStore = store, emailSender = dummyMailer)
        val server = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            configureMusifyAuthRoutes(service = authService, emailConfigured = false)
        }.start(wait = false)

        val client = HttpClient { install(WebSockets) }
        try {
            val port = server.engine.resolvedConnectors().first().port
            val baseHttp = "http://127.0.0.1:$port"
            val wsUrl = "ws://127.0.0.1:$port/ws/listen-together"

            withTimeout(15.seconds) {
                coroutineScope {
                    client.webSocket(wsUrl) {
                        send(Frame.Text(json.encodeToString(ClientEnvelope(type = "create_room", displayName = "HostTCP", isPrivate = false))))
                        val createdMsg = json.decodeFromString<ServerEnvelope>((incoming.receive() as Frame.Text).readText())
                        assertEquals("room_created", createdMsg.type)
                        val roomCode = assertNotNull(createdMsg.roomCode)

                        // Verify REST public room metadata endpoint
                        val infoResp = client.get("$baseHttp/sync/rooms/$roomCode")
                        assertEquals(HttpStatusCode.OK, infoResp.status)
                        val info = json.decodeFromString<RoomPublicInfoBody>(infoResp.bodyAsText())
                        assertEquals(roomCode, info.roomCode)
                        assertEquals(1, info.participantCount)

                        val guestJob = async {
                            client.webSocket(wsUrl) {
                                send(Frame.Text(json.encodeToString(ClientEnvelope(type = "join_room", roomCode = roomCode, displayName = "GuestTCP"))))
                                val joined = json.decodeFromString<ServerEnvelope>((incoming.receive() as Frame.Text).readText())
                                assertEquals("sync_state", joined.type)

                                val waitFrame = json.decodeFromString<ServerEnvelope>((incoming.receive() as Frame.Text).readText())
                                assertEquals("buffer_wait", waitFrame.type)
                                send(Frame.Text(json.encodeToString(ClientEnvelope(type = "buffer_ready", trackId = "tcp_1"))))

                                val complete = json.decodeFromString<ServerEnvelope>((incoming.receive() as Frame.Text).readText())
                                assertEquals("buffer_complete", complete.type)
                                assertEquals("tcp_1", complete.room?.currentTrack?.id)
                            }
                        }

                        val userJoined = json.decodeFromString<ServerEnvelope>((incoming.receive() as Frame.Text).readText())
                        assertEquals("user_joined", userJoined.type)

                        send(Frame.Text(json.encodeToString(ClientEnvelope(type = "playback_action", action = "CHANGE_TRACK", track = sampleTrack("tcp_1"), isPlaying = true))))
                        val hostWait = json.decodeFromString<ServerEnvelope>((incoming.receive() as Frame.Text).readText())
                        assertEquals("buffer_wait", hostWait.type)
                        send(Frame.Text(json.encodeToString(ClientEnvelope(type = "buffer_ready", trackId = "tcp_1"))))

                        val hostComplete = json.decodeFromString<ServerEnvelope>((incoming.receive() as Frame.Text).readText())
                        assertEquals("buffer_complete", hostComplete.type)
                        assertTrue(hostComplete.room?.isPlaying == true)
                        guestJob.await()
                    }
                }
            }
        } finally {
            client.close()
            server.stop(200, 500)
            tempDir.deleteRecursively()
        }
    }
}
