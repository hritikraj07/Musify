package com.musify.data.remote.auth

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.security.PlatformSecureRandom
import com.musify.data.remote.MusifyJson
import com.musify.data.remote.audius.classifyNetworkError
import com.musify.domain.model.OtpChallengeInfo
import com.musify.domain.model.UserAccount
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.Serializable

@Serializable
data class RequestOtpPayload(
    val displayName: String,
    val email: String,
    val password: String
)

@Serializable
data class VerifyOtpPayload(
    val challengeId: String,
    val otpCode: String
)

@Serializable
data class ResendOtpPayload(
    val challengeId: String
)

@Serializable
data class SignInPayload(
    val email: String,
    val password: String
)

@Serializable
data class VerifiedSessionResponse(
    val id: String,
    val email: String,
    val displayName: String,
    val createdAtMs: Long,
    val isSignedIn: Boolean = true,
    val isEmailVerified: Boolean = true,
    val sessionToken: String? = null
)

data class AuthenticatedSession(
    val user: UserAccount,
    val sessionToken: String?
)

@Serializable
data class AuthErrorResponse(
    val errorCode: String = "",
    val message: String = "",
    val remainingAttempts: Int? = null,
    val retryAfterSeconds: Int? = null
)

/**
 * Client for the backend Email OTP authentication service.
 * Never generates, emails, or verifies OTPs on the client and never embeds SMTP/API secrets.
 * Sends Idempotency-Key on OTP requests and Bearer session tokens on sign-out/account deletion.
 */
class EmailOtpAuthClient(
    private val httpClient: HttpClient,
    private val baseUrlProvider: () -> String
) {
    private fun resolvedBaseUrl(): String? =
        baseUrlProvider().trim().trimEnd('/').takeIf { it.isNotEmpty() }

    suspend fun requestRegistrationOtp(
        displayName: String,
        email: String,
        password: String,
        idempotencyKey: String = "otp-${PlatformSecureRandom.nextHexBytes(12)}"
    ): AppResult<OtpChallengeInfo> {
        val baseUrl = resolvedBaseUrl() ?: return missingBackendError()
        return postJson(
            url = "$baseUrl/auth/register/request-otp",
            body = RequestOtpPayload(displayName, email, password),
            idempotencyKey = idempotencyKey
        )
    }

    suspend fun verifyRegistrationOtp(
        challengeId: String,
        otpCode: String
    ): AppResult<AuthenticatedSession> {
        val baseUrl = resolvedBaseUrl() ?: return missingBackendError()
        val res: AppResult<VerifiedSessionResponse> = postJson(
            url = "$baseUrl/auth/register/verify-otp",
            body = VerifyOtpPayload(challengeId, otpCode)
        )
        return res.mapToSession()
    }

    suspend fun resendRegistrationOtp(challengeId: String): AppResult<OtpChallengeInfo> {
        val baseUrl = resolvedBaseUrl() ?: return missingBackendError()
        return postJson("$baseUrl/auth/register/resend-otp", ResendOtpPayload(challengeId))
    }

    suspend fun signIn(email: String, password: String): AppResult<AuthenticatedSession> {
        val baseUrl = resolvedBaseUrl() ?: return missingBackendError()
        val res: AppResult<VerifiedSessionResponse> = postJson(
            url = "$baseUrl/auth/signin",
            body = SignInPayload(email, password)
        )
        return res.mapToSession()
    }

    suspend fun signOut(sessionToken: String?) {
        val baseUrl = resolvedBaseUrl() ?: return
        val token = sessionToken?.trim()?.takeIf { it.isNotEmpty() } ?: return
        runCatching {
            httpClient.post("$baseUrl/auth/signout") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
        }
    }

    suspend fun deleteRemoteAccount(sessionToken: String?): AppResult<Unit> {
        val baseUrl = resolvedBaseUrl() ?: return AppResult.Success(Unit)
        val token = sessionToken?.trim()?.takeIf { it.isNotEmpty() }
            ?: return AppResult.Success(Unit)
        return try {
            val res = httpClient.delete("$baseUrl/auth/account") {
                header(HttpHeaders.Authorization, "Bearer $token")
            }
            if (res.status == HttpStatusCode.OK || res.status == HttpStatusCode.NoContent || res.status == HttpStatusCode.NotFound) {
                AppResult.Success(Unit)
            } else {
                MusifyLogger.event(
                    component = "AuthClient",
                    operation = "deleteRemoteAccount",
                    outcome = "http_${res.status.value}",
                    isWarning = true
                )
                AppResult.Success(Unit)
            }
        } catch (e: Throwable) {
            AppResult.Error(classifyNetworkError("Authentication", e))
        }
    }

    private fun AppResult<VerifiedSessionResponse>.mapToSession(): AppResult<AuthenticatedSession> = when (this) {
        is AppResult.Success -> AppResult.Success(
            AuthenticatedSession(
                user = UserAccount(
                    id = data.id,
                    email = data.email,
                    displayName = data.displayName,
                    createdAtMs = data.createdAtMs,
                    isSignedIn = true,
                    isEmailVerified = data.isEmailVerified
                ),
                sessionToken = data.sessionToken
            )
        )
        is AppResult.Error -> this
    }

    private suspend inline fun <reified Req, reified Res> postJson(
        url: String,
        body: Req,
        idempotencyKey: String? = null
    ): AppResult<Res> = try {
        val reqId = "m-${PlatformSecureRandom.nextHexBytes(6)}"
        val response = httpClient.post(url) {
            contentType(ContentType.Application.Json)
            header("X-Request-Id", reqId)
            if (!idempotencyKey.isNullOrBlank()) {
                header("Idempotency-Key", idempotencyKey)
            }
            setBody(body)
        }
        val text = response.bodyAsText()
        if (response.status.value in 200..299) {
            AppResult.Success(MusifyJson.decodeFromString<Res>(text))
        } else {
            val err = runCatching { MusifyJson.decodeFromString<AuthErrorResponse>(text) }.getOrNull()
            val msg = err?.message?.takeIf { it.isNotBlank() } ?: "Authentication request failed (${response.status.value})."
            MusifyLogger.event(
                component = "AuthClient",
                operation = "post",
                outcome = "http_${response.status.value}",
                fields = mapOf("reqId" to reqId, "code" to err?.errorCode),
                isWarning = response.status.value >= 500
            )
            when (response.status) {
                HttpStatusCode.TooManyRequests -> AppResult.Error(
                    AppError.RateLimited("Authentication", err?.retryAfterSeconds, msg)
                )
                HttpStatusCode.Unauthorized -> AppResult.Error(AppError.Unauthorized(msg))
                HttpStatusCode.ServiceUnavailable -> AppResult.Error(AppError.ProviderUnavailable("Auth", msg))
                else -> if (err?.errorCode == "OTP_INVALID" || err?.errorCode == "OTP_EXPIRED") {
                    AppResult.Error(AppError.OtpInvalidOrExpired(err.remainingAttempts, msg))
                } else {
                    AppResult.Error(AppError.ValidationError(msg))
                }
            }
        }
    } catch (e: Throwable) {
        AppResult.Error(classifyNetworkError("Authentication", e))
    }

    private fun missingBackendError(): AppResult.Error = AppResult.Error(
        AppError.ProviderUnavailable(
            providerName = "Auth",
            message = "Email verification server is not configured. Start the auth backend with SMTP/Resend environment variables and set AUTH_BACKEND_BASE_URL in local.properties."
        )
    )
}
