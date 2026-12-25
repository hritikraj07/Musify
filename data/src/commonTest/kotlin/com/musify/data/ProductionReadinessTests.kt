package com.musify.data

import com.musify.core.logging.MusifyLogger
import com.musify.core.result.AppResult
import com.musify.data.local.LocalAccountStore
import com.musify.data.local.StoredAccountRecord
import com.musify.data.remote.auth.EmailOtpAuthClient
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.repository.AccountAndEntitlementRepositoryImpl
import com.musify.data.source.SourceHealthMonitor
import com.musify.domain.model.ProviderSource
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProductionReadinessTests {

    private class FakeTokenAccountStore : LocalAccountStore {
        private val accounts = mutableMapOf<String, StoredAccountRecord>()
        private var activeEmail: String? = null
        var storedToken: String? = null

        override suspend fun findAccountByEmail(email: String) = accounts[email.trim().lowercase()]
        override suspend fun saveAccount(record: StoredAccountRecord) {
            accounts[record.email.trim().lowercase()] = record
        }
        override suspend fun deleteAccount(accountId: String) {
            accounts.remove(accountId.trim().lowercase())
        }
        override suspend fun getActiveAccountId(): String? = activeEmail
        override suspend fun setActiveAccountId(accountId: String?) { activeEmail = accountId }
        override suspend fun saveSessionToken(token: String?) { storedToken = token }
        override suspend fun getSessionToken(): String? = storedToken
    }

    @Test
    fun `logger sanitizes secrets bearer tokens json credentials and emails`() {
        val raw = """
            GET https://api.example.com/tracks?api_key=SECRET123&token=TOK456
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret.sig
            {"email":"hritik.user@gmail.com","password":"MyPassword9!","otpCode":"482910","sessionToken":"msf_deadbeef"}
        """.trimIndent()
        val sanitized = MusifyLogger.sanitize(raw)

        assertFalse(sanitized.contains("SECRET123"))
        assertFalse(sanitized.contains("TOK456"))
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(sanitized.contains("MyPassword9!"))
        assertFalse(sanitized.contains("482910"))
        assertFalse(sanitized.contains("msf_deadbeef"))
        assertFalse(sanitized.contains("hritik.user@gmail.com"))
        assertTrue(sanitized.contains("<redacted>"))
        assertTrue(sanitized.contains("h***@gmail.com"))
    }

    @Test
    fun `circuit breaker opens after repeated failures and closes after cooldown recovery`() {
        val monitor = SourceHealthMonitor(failureThreshold = 3, cooldownMs = 10_000L)
        assertTrue(monitor.isAvailable(ProviderSource.YOUTUBE_MUSIC, nowMs = 1_000L))

        monitor.recordFailure(ProviderSource.YOUTUBE_MUSIC, nowMs = 1_000L)
        monitor.recordFailure(ProviderSource.YOUTUBE_MUSIC, nowMs = 2_000L)
        assertTrue(monitor.isAvailable(ProviderSource.YOUTUBE_MUSIC, nowMs = 2_500L))

        monitor.recordFailure(ProviderSource.YOUTUBE_MUSIC, nowMs = 3_000L)
        assertFalse(monitor.isAvailable(ProviderSource.YOUTUBE_MUSIC, nowMs = 5_000L))
        assertFalse(monitor.isAvailable(ProviderSource.YOUTUBE_MUSIC, nowMs = 12_999L))

        // After cooldown window expires, probe is permitted
        assertTrue(monitor.isAvailable(ProviderSource.YOUTUBE_MUSIC, nowMs = 13_001L))

        // Successful probe closes circuit cleanly
        monitor.recordSuccess(ProviderSource.YOUTUBE_MUSIC, nowMs = 13_500L)
        assertTrue(monitor.isAvailable(ProviderSource.YOUTUBE_MUSIC, nowMs = 14_000L))
    }

    @Test
    fun `auth client sends idempotency key and bearer tokens and account repo manages session lifecycle`() = runTest {
        val seenRequests = mutableListOf<Triple<HttpMethod, String, Map<String, String?>>>()
        val mockEngine = MockEngine { req ->
            seenRequests += Triple(
                req.method,
                req.url.encodedPath,
                mapOf(
                    "Idempotency-Key" to req.headers["Idempotency-Key"],
                    "X-Request-Id" to req.headers["X-Request-Id"],
                    "Authorization" to req.headers[HttpHeaders.Authorization]
                )
            )
            when (req.url.encodedPath) {
                "/auth/register/request-otp" -> respond(
                    content = """{"challengeId":"otp_1","maskedEmail":"a***@example.com","expiresInSeconds":300,"resendCooldownSeconds":60}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/auth/signin" -> respond(
                    content = """{"id":"usr_1","email":"a@example.com","displayName":"Aarav","createdAtMs":100,"isSignedIn":true,"isEmailVerified":true,"sessionToken":"msf_secret_token"}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
                "/auth/signout" -> respond("", HttpStatusCode.NoContent)
                "/auth/account" -> respond("", HttpStatusCode.NoContent)
                else -> respond("Not found", HttpStatusCode.NotFound)
            }
        }

        val httpClient = createMusifyHttpClient(mockEngine)
        val authClient = EmailOtpAuthClient(httpClient) { "https://auth.musify.test" }
        val store = FakeTokenAccountStore()
        val repo = AccountAndEntitlementRepositoryImpl(store, authClient)

        val otpRes = repo.requestRegistrationOtp("a@example.com", "StrongPw1", "StrongPw1", "Aarav")
        assertIs<AppResult.Success<*>>(otpRes)
        assertNotNull(seenRequests.last().third["Idempotency-Key"])
        assertNotNull(seenRequests.last().third["X-Request-Id"])

        val signInRes = repo.signIn("a@example.com", "StrongPw1")
        assertIs<AppResult.Success<*>>(signInRes)
        assertEquals("msf_secret_token", store.storedToken)

        // Delete account sends Bearer token and clears local session token
        val delRes = repo.deleteAccount()
        assertIs<AppResult.Success<Unit>>(delRes)
        val delReq = seenRequests.last()
        assertEquals(HttpMethod.Delete, delReq.first)
        assertEquals("/auth/account", delReq.second)
        assertEquals("Bearer msf_secret_token", delReq.third["Authorization"])
        assertNull(store.storedToken)
        assertNull(repo.currentUser.value)

        // Re-signin and sign-out revokes server session token and clears local token
        assertIs<AppResult.Success<*>>(repo.signIn("a@example.com", "StrongPw1"))
        repo.signOut()
        val signOutReq = seenRequests.last()
        assertEquals(HttpMethod.Post, signOutReq.first)
        assertEquals("/auth/signout", signOutReq.second)
        assertEquals("Bearer msf_secret_token", signOutReq.third["Authorization"])
        assertNull(store.storedToken)
    }
}
