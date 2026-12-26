package com.musify.backend.auth

import com.musify.backend.sync.ClientSessionSink
import com.musify.backend.sync.ListenTogetherHub
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

@Serializable
data class RequestOtpBody(
    val displayName: String = "",
    val email: String = "",
    val password: String = ""
)

@Serializable
data class VerifyOtpBody(
    val challengeId: String = "",
    val otpCode: String = ""
)

@Serializable
data class ResendOtpBody(
    val challengeId: String = ""
)

@Serializable
data class SignInBody(
    val email: String = "",
    val password: String = ""
)

@Serializable
data class DeleteAccountBody(
    val email: String? = null,
    val password: String? = null
)

@Serializable
data class ErrorBody(
    val errorCode: String,
    val message: String,
    val remainingAttempts: Int? = null,
    val retryAfterSeconds: Int? = null
)

@Serializable
data class HealthBody(
    val status: String,
    val emailConfigured: Boolean
)

@Serializable
data class RouteLatencySummary(
    val route: String,
    val count: Long,
    val errors: Long,
    val p50Ms: Long,
    val p95Ms: Long,
    val p99Ms: Long
)

/**
 * Lightweight bounded in-memory rolling latency tracker for p50/p95/p99 endpoint monitoring.
 */
class AuthLatencyTracker(private val windowSize: Int = 500) {
    private val durationsByRoute = ConcurrentHashMap<String, ConcurrentLinkedDeque<Long>>()
    private val totalByRoute = ConcurrentHashMap<String, AtomicLong>()
    private val errorsByRoute = ConcurrentHashMap<String, AtomicLong>()

    fun record(route: String, durationMs: Long, statusCode: Int) {
        totalByRoute.computeIfAbsent(route) { AtomicLong() }.incrementAndGet()
        if (statusCode >= 500) {
            errorsByRoute.computeIfAbsent(route) { AtomicLong() }.incrementAndGet()
        }
        val dq = durationsByRoute.computeIfAbsent(route) { ConcurrentLinkedDeque() }
        dq.addLast(durationMs)
        while (dq.size > windowSize) {
            dq.pollFirst()
        }
    }

    fun snapshot(): List<RouteLatencySummary> = totalByRoute.keys.sorted().map { route ->
        val samples = durationsByRoute[route]?.toList()?.sorted().orEmpty()
        fun pct(p: Double): Long {
            if (samples.isEmpty()) return 0L
            val idx = ((samples.size - 1) * p).toInt().coerceIn(0, samples.lastIndex)
            return samples[idx]
        }
        RouteLatencySummary(
            route = route,
            count = totalByRoute[route]?.get() ?: 0L,
            errors = errorsByRoute[route]?.get() ?: 0L,
            p50Ms = pct(0.50),
            p95Ms = pct(0.95),
            p99Ms = pct(0.99)
        )
    }
}

private fun ApplicationCall.resolveClientIp(trustProxy: Boolean): String {
    if (trustProxy) {
        val xff = request.header("X-Forwarded-For")
            ?.split(',')
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (xff != null) return xff
    }
    return request.local.remoteHost
}

private fun ApplicationCall.extractBearerToken(): String? {
    val auth = request.header(HttpHeaders.Authorization)?.trim() ?: return null
    return if (auth.startsWith("Bearer ", ignoreCase = true)) {
        auth.substring(7).trim().takeIf { it.isNotEmpty() }
    } else {
        null
    }
}

private fun logStructuredRequest(route: String, requestId: String, status: Int, durationMs: Long) {
    println("{\"ts\":${System.currentTimeMillis()},\"component\":\"backend-auth\",\"reqId\":\"$requestId\",\"route\":\"$route\",\"status\":$status,\"durationMs\":$durationMs}")
}

fun Application.configureMusifyAuthRoutes(
    service: EmailOtpAuthService,
    emailConfigured: Boolean,
    trustProxy: Boolean = System.getenv("MUSIFY_TRUST_PROXY")?.equals("true", ignoreCase = true) == true,
    metricsToken: String? = System.getenv("MUSIFY_METRICS_TOKEN")?.trim()?.takeIf { it.isNotEmpty() },
    latencyTracker: AuthLatencyTracker = AuthLatencyTracker(),
    syncHub: ListenTogetherHub = ListenTogetherHub()
) {
    install(ContentNegotiation) {
        json(
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        )
    }
    install(WebSockets) {
        pingPeriod = 20.seconds
        timeout = 30.seconds
        maxFrameSize = 256L * 1024L
        masking = false
    }

    suspend fun timedRoute(call: ApplicationCall, route: String, block: suspend (String) -> Int) {
        val reqId = call.request.header("X-Request-Id")
            ?.replace(Regex("[^A-Za-z0-9._-]"), "")
            ?.take(64)
            ?.takeIf { it.isNotEmpty() }
            ?: UUID.randomUUID().toString()
        call.response.header("X-Request-Id", reqId)
        val start = System.currentTimeMillis()
        val status = block(reqId)
        val durationMs = (System.currentTimeMillis() - start).coerceAtLeast(0L)
        latencyTracker.record(route, durationMs, status)
        logStructuredRequest(route, reqId, status, durationMs)
    }

    routing {
        get("/health") {
            call.respond(HttpStatusCode.OK, HealthBody(status = "ok", emailConfigured = emailConfigured))
        }

        get("/sync/rooms/{code}") {
            val code = call.parameters["code"].orEmpty()
            val info = syncHub.getPublicRoomInfo(code)
                ?: return@get call.respond(HttpStatusCode.NotFound, ErrorBody("ROOM_NOT_FOUND", "Room not found."))
            call.respond(HttpStatusCode.OK, info)
        }

        webSocket("/ws/listen-together") {
            val connId = "ws_${UUID.randomUUID()}"
            val sink = object : ClientSessionSink {
                override val connectionId: String = connId
                override suspend fun sendJson(payload: String) {
                    send(Frame.Text(payload))
                }
                override suspend fun close(reason: String) {
                    this@webSocket.close(CloseReason(CloseReason.Codes.NORMAL, reason.take(120)))
                }
            }
            try {
                for (frame in incoming) {
                    if (frame is Frame.Text) {
                        syncHub.handleMessage(sink, frame.readText())
                    }
                }
            } finally {
                syncHub.handleDisconnect(connId)
            }
        }

        get("/metrics/summary") {
            val expected = metricsToken
            if (expected.isNullOrBlank()) {
                return@get call.respond(HttpStatusCode.NotFound)
            }
            val supplied = call.extractBearerToken().orEmpty()
            val ok = MessageDigest.isEqual(
                supplied.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8)
            )
            if (!ok) {
                return@get call.respond(HttpStatusCode.Unauthorized, ErrorBody("UNAUTHORIZED", "Invalid metrics token."))
            }
            call.respond(HttpStatusCode.OK, latencyTracker.snapshot())
        }

        post("/auth/register/request-otp") {
            timedRoute(call, "POST /auth/register/request-otp") {
                val req = runCatching { call.receive<RequestOtpBody>() }.getOrNull()
                if (req == null) {
                    call.respond(HttpStatusCode.BadRequest, ErrorBody("BAD_REQUEST", "Invalid JSON payload."))
                    return@timedRoute 400
                }
                val ip = call.resolveClientIp(trustProxy)
                val idemKey = call.request.header("Idempotency-Key")
                when (val res = service.requestRegistrationOtp(req.displayName, req.email, req.password, ip, idemKey)) {
                    is AuthOutcome.Ok -> {
                        call.respond(HttpStatusCode.OK, res.data)
                        200
                    }
                    is AuthOutcome.Err -> {
                        call.respond(
                            HttpStatusCode.fromValue(res.httpStatus),
                            ErrorBody(res.errorCode, res.message, res.remainingAttempts, res.retryAfterSeconds)
                        )
                        res.httpStatus
                    }
                }
            }
        }

        post("/auth/register/verify-otp") {
            timedRoute(call, "POST /auth/register/verify-otp") {
                val req = runCatching { call.receive<VerifyOtpBody>() }.getOrNull()
                if (req == null) {
                    call.respond(HttpStatusCode.BadRequest, ErrorBody("BAD_REQUEST", "Invalid JSON payload."))
                    return@timedRoute 400
                }
                val ip = call.resolveClientIp(trustProxy)
                when (val res = service.verifyRegistrationOtp(req.challengeId, req.otpCode, ip)) {
                    is AuthOutcome.Ok -> {
                        call.respond(HttpStatusCode.OK, res.data)
                        200
                    }
                    is AuthOutcome.Err -> {
                        call.respond(
                            HttpStatusCode.fromValue(res.httpStatus),
                            ErrorBody(res.errorCode, res.message, res.remainingAttempts, res.retryAfterSeconds)
                        )
                        res.httpStatus
                    }
                }
            }
        }

        post("/auth/register/resend-otp") {
            timedRoute(call, "POST /auth/register/resend-otp") {
                val req = runCatching { call.receive<ResendOtpBody>() }.getOrNull()
                if (req == null) {
                    call.respond(HttpStatusCode.BadRequest, ErrorBody("BAD_REQUEST", "Invalid JSON payload."))
                    return@timedRoute 400
                }
                val ip = call.resolveClientIp(trustProxy)
                when (val res = service.resendRegistrationOtp(req.challengeId, ip)) {
                    is AuthOutcome.Ok -> {
                        call.respond(HttpStatusCode.OK, res.data)
                        200
                    }
                    is AuthOutcome.Err -> {
                        call.respond(
                            HttpStatusCode.fromValue(res.httpStatus),
                            ErrorBody(res.errorCode, res.message, res.remainingAttempts, res.retryAfterSeconds)
                        )
                        res.httpStatus
                    }
                }
            }
        }

        post("/auth/signin") {
            timedRoute(call, "POST /auth/signin") {
                val req = runCatching { call.receive<SignInBody>() }.getOrNull()
                if (req == null) {
                    call.respond(HttpStatusCode.BadRequest, ErrorBody("BAD_REQUEST", "Invalid JSON payload."))
                    return@timedRoute 400
                }
                val ip = call.resolveClientIp(trustProxy)
                when (val res = service.signIn(req.email, req.password, ip)) {
                    is AuthOutcome.Ok -> {
                        call.respond(HttpStatusCode.OK, res.data)
                        200
                    }
                    is AuthOutcome.Err -> {
                        call.respond(
                            HttpStatusCode.fromValue(res.httpStatus),
                            ErrorBody(res.errorCode, res.message, res.remainingAttempts, res.retryAfterSeconds)
                        )
                        res.httpStatus
                    }
                }
            }
        }

        post("/auth/signout") {
            timedRoute(call, "POST /auth/signout") {
                service.signOut(call.extractBearerToken())
                call.respond(HttpStatusCode.NoContent)
                204
            }
        }

        delete("/auth/account") {
            timedRoute(call, "DELETE /auth/account") {
                val token = call.extractBearerToken()
                val req = runCatching { call.receive<DeleteAccountBody>() }.getOrNull()
                val ip = call.resolveClientIp(trustProxy)
                when (val res = service.deleteAccountAuthenticated(req?.email, req?.password, token, ip)) {
                    is AuthOutcome.Ok -> {
                        call.respond(HttpStatusCode.NoContent)
                        204
                    }
                    is AuthOutcome.Err -> {
                        call.respond(
                            HttpStatusCode.fromValue(res.httpStatus),
                            ErrorBody(res.errorCode, res.message, res.remainingAttempts, res.retryAfterSeconds)
                        )
                        res.httpStatus
                    }
                }
            }
        }
    }
}

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val storePath = System.getenv("MUSIFY_AUTH_STORE_PATH")?.takeIf { it.isNotBlank() }
        ?: "build/musify-auth-users.json"
    val userStore = FileBackedUserStore(File(storePath))
    val emailSender = EnvConfiguredEmailSender()
    val service = EmailOtpAuthService(userStore = userStore, emailSender = emailSender)

    embeddedServer(CIO, port = port) {
        configureMusifyAuthRoutes(service = service, emailConfigured = emailSender.isConfigured)
    }.start(wait = true)
}
