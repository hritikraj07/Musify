package com.musify.backend.auth

import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthServiceTest {

    private data class SentEmail(
        val toEmail: String,
        val recipientName: String,
        val otpCode: String,
        val expiresMinutes: Int
    )

    private class FakeEmailSender(override var isConfigured: Boolean = true) : VerificationEmailSender {
        val sent = mutableListOf<SentEmail>()

        override suspend fun sendVerificationOtp(
            toEmail: String,
            recipientName: String,
            otpCode: String,
            expiresMinutes: Int
        ): Result<Unit> {
            sent += SentEmail(toEmail, recipientName, otpCode, expiresMinutes)
            return Result.success(Unit)
        }
    }

    private fun newStoreFile(): File {
        val dir = Files.createTempDirectory("musify-auth-test").toFile()
        return File(dir, "users.json")
    }

    private fun newStore(): ServerUserStore = FileBackedUserStore(newStoreFile())

    @Test
    fun `unconfigured email sender rejects otp request honestly with 503`() = runTest {
        val sender = FakeEmailSender(isConfigured = false)
        val service = EmailOtpAuthService(newStore(), sender, pbkdf2Iterations = 10_000)

        val result = service.requestRegistrationOtp("Aarav", "aarav@example.com", "strongPass9", "127.0.0.1")
        val err = assertIs<AuthOutcome.Err>(result)
        assertEquals(503, err.httpStatus)
        assertEquals("EMAIL_NOT_CONFIGURED", err.errorCode)
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun `successful registration issues masked email verifies otp once and signs in`() = runTest {
        val now = AtomicLong(1_000_000L)
        val sender = FakeEmailSender()
        val service = EmailOtpAuthService(newStore(), sender, clockMs = { now.get() }, pbkdf2Iterations = 10_000)

        val req = service.requestRegistrationOtp("Aarav Sharma", "aarav.sharma@example.com", "SecretPass123", "10.0.0.1")
        val challenge = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(req).data
        assertTrue(challenge.maskedEmail.contains("@example.com"))
        assertEquals(1, sender.sent.size)
        val otp = sender.sent.single().otpCode
        assertEquals(6, otp.length)

        val verified = assertIs<AuthOutcome.Ok<VerifiedUserResponse>>(
            service.verifyRegistrationOtp(challenge.challengeId, otp, "10.0.0.1")
        ).data
        assertTrue(verified.isEmailVerified)
        assertEquals("aarav.sharma@example.com", verified.email)
        assertNotNull(verified.sessionToken)

        // Single-use invalidation: replaying the same OTP must fail
        val replay = assertIs<AuthOutcome.Err>(service.verifyRegistrationOtp(challenge.challengeId, otp, "10.0.0.1"))
        assertEquals(400, replay.httpStatus)

        // Verified user can sign in with password and receives a bearer session token
        val signIn = assertIs<AuthOutcome.Ok<VerifiedUserResponse>>(
            service.signIn("aarav.sharma@example.com", "SecretPass123", "10.0.0.1")
        ).data
        assertEquals(verified.id, signIn.id)
        assertNotNull(signIn.sessionToken)
    }

    @Test
    fun `incorrect attempts lock out after max retries and expired otp fails`() = runTest {
        val now = AtomicLong(5_000_000L)
        val sender = FakeEmailSender()
        val service = EmailOtpAuthService(
            userStore = newStore(),
            emailSender = sender,
            clockMs = { now.get() },
            otpValidityMs = 300_000L,
            maxIncorrectAttempts = 3,
            pbkdf2Iterations = 10_000
        )

        val challenge = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.requestRegistrationOtp("Neha", "neha@example.com", "PassWord99", "10.0.0.2")
        ).data

        val err1 = assertIs<AuthOutcome.Err>(service.verifyRegistrationOtp(challenge.challengeId, "000000", "10.0.0.2"))
        assertEquals(2, err1.remainingAttempts)

        val err2 = assertIs<AuthOutcome.Err>(service.verifyRegistrationOtp(challenge.challengeId, "111111", "10.0.0.2"))
        assertEquals(1, err2.remainingAttempts)

        val err3 = assertIs<AuthOutcome.Err>(service.verifyRegistrationOtp(challenge.challengeId, "222222", "10.0.0.2"))
        assertEquals(429, err3.httpStatus)
        assertEquals(0, err3.remainingAttempts)

        // Even the real code cannot work after lockout
        val realCode = sender.sent.single().otpCode
        val postLock = assertIs<AuthOutcome.Err>(service.verifyRegistrationOtp(challenge.challengeId, realCode, "10.0.0.2"))
        assertEquals("OTP_EXPIRED", postLock.errorCode)

        // Start a fresh challenge and let it expire after 5 minutes
        val challenge2 = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.requestRegistrationOtp("Neha", "neha@example.com", "PassWord99", "10.0.0.2")
        ).data
        now.addAndGet(301_000L)
        val expired = assertIs<AuthOutcome.Err>(
            service.verifyRegistrationOtp(challenge2.challengeId, sender.sent.last().otpCode, "10.0.0.2")
        )
        assertEquals("OTP_EXPIRED", expired.errorCode)
    }

    @Test
    fun `resend respects cooldown invalidates previous code and rate limits floods`() = runTest {
        val now = AtomicLong(10_000_000L)
        val sender = FakeEmailSender()
        val service = EmailOtpAuthService(
            userStore = newStore(),
            emailSender = sender,
            clockMs = { now.get() },
            resendCooldownMs = 60_000L,
            maxRequestsPerWindow = 3,
            pbkdf2Iterations = 10_000
        )

        val first = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.requestRegistrationOtp("Rohan", "rohan@example.com", "StrongPw1", "10.0.0.3")
        ).data
        val firstOtp = sender.sent.last().otpCode

        // Immediate resend blocked by cooldown
        val tooSoon = assertIs<AuthOutcome.Err>(service.resendRegistrationOtp(first.challengeId, "10.0.0.3"))
        assertEquals(429, tooSoon.httpStatus)
        assertEquals("RESEND_COOLDOWN", tooSoon.errorCode)

        // Advance past 60s cooldown -> new challenge & invalidates old challenge
        now.addAndGet(61_000L)
        val second = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.resendRegistrationOtp(first.challengeId, "10.0.0.3")
        ).data
        assertNotEquals(first.challengeId, second.challengeId)
        val oldTry = assertIs<AuthOutcome.Err>(service.verifyRegistrationOtp(first.challengeId, firstOtp, "10.0.0.3"))
        assertEquals("OTP_EXPIRED", oldTry.errorCode)

        // Advance cooldown again and trigger rate limit at 4th request
        now.addAndGet(61_000L)
        assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.resendRegistrationOtp(second.challengeId, "10.0.0.3")
        )
        now.addAndGet(61_000L)
        val rateLimited = assertIs<AuthOutcome.Err>(
            service.requestRegistrationOtp("Rohan", "rohan2@example.com", "StrongPw1", "10.0.0.3")
        )
        assertEquals(429, rateLimited.httpStatus)
        assertEquals("RATE_LIMITED", rateLimited.errorCode)
    }

    @Test
    fun `unauthenticated delete is rejected and bearer token revocation works`() = runTest {
        val now = AtomicLong(20_000_000L)
        val sender = FakeEmailSender()
        val store = newStore()
        val service = EmailOtpAuthService(store, sender, clockMs = { now.get() }, pbkdf2Iterations = 10_000)

        val ch = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.requestRegistrationOtp("Priya", "priya@example.com", "PriyaPass9", "10.0.0.9")
        ).data
        val verified = assertIs<AuthOutcome.Ok<VerifiedUserResponse>>(
            service.verifyRegistrationOtp(ch.challengeId, sender.sent.single().otpCode, "10.0.0.9")
        ).data
        val token = assertNotNull(verified.sessionToken)

        // 1. Unauthenticated DELETE must fail closed
        val unauthDelete = assertIs<AuthOutcome.Err>(
            service.deleteAccountAuthenticated(email = "priya@example.com", password = "", bearerToken = null, clientIp = "10.0.0.8")
        )
        assertEquals(401, unauthDelete.httpStatus)
        assertNotNull(store.findByEmail("priya@example.com"))

        // 2. Wrong password DELETE must fail closed
        val wrongPwDelete = assertIs<AuthOutcome.Err>(
            service.deleteAccountAuthenticated(email = "priya@example.com", password = "WrongPassword", bearerToken = null, clientIp = "10.0.0.8")
        )
        assertEquals(401, wrongPwDelete.httpStatus)
        assertNotNull(store.findByEmail("priya@example.com"))

        // 3. Revoked token after sign-out must NOT allow delete
        service.signOut(token)
        val revokedDelete = assertIs<AuthOutcome.Err>(
            service.deleteAccountAuthenticated(email = null, password = null, bearerToken = token, clientIp = "10.0.0.9")
        )
        assertEquals(401, revokedDelete.httpStatus)

        // 4. Fresh sign-in bearer token deletes cleanly
        val signedIn = assertIs<AuthOutcome.Ok<VerifiedUserResponse>>(
            service.signIn("priya@example.com", "PriyaPass9", "10.0.0.9")
        ).data
        val okDelete = service.deleteAccountAuthenticated(null, null, signedIn.sessionToken, "10.0.0.9")
        assertIs<AuthOutcome.Ok<Unit>>(okDelete)
        assertNull(store.findByEmail("priya@example.com"))
    }

    @Test
    fun `idempotency key prevents duplicate otp emails and brute force signin rate limits`() = runTest {
        val now = AtomicLong(30_000_000L)
        val sender = FakeEmailSender()
        val service = EmailOtpAuthService(
            userStore = newStore(),
            emailSender = sender,
            clockMs = { now.get() },
            maxSignInFailuresPerWindow = 3,
            pbkdf2Iterations = 10_000
        )

        val first = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.requestRegistrationOtp("Dev", "dev@example.com", "DevPass123", "10.0.1.1", idempotencyKey = "idem-abc")
        ).data
        val retry = assertIs<AuthOutcome.Ok<AuthChallengeResponse>>(
            service.requestRegistrationOtp("Dev", "dev@example.com", "DevPass123", "10.0.1.1", idempotencyKey = "idem-abc")
        ).data
        assertEquals(first.challengeId, retry.challengeId)
        assertEquals(1, sender.sent.size)

        // Trigger sign-in brute-force rate limit
        assertEquals(401, assertIs<AuthOutcome.Err>(service.signIn("dev@example.com", "bad1", "10.0.1.2")).httpStatus)
        assertEquals(401, assertIs<AuthOutcome.Err>(service.signIn("dev@example.com", "bad2", "10.0.1.2")).httpStatus)
        assertEquals(401, assertIs<AuthOutcome.Err>(service.signIn("dev@example.com", "bad3", "10.0.1.2")).httpStatus)
        val limited = assertIs<AuthOutcome.Err>(service.signIn("dev@example.com", "bad4", "10.0.1.2"))
        assertEquals(429, limited.httpStatus)
        assertEquals("RATE_LIMITED", limited.errorCode)
    }

    @Test
    fun `legacy 65536 pbkdf2 hash verifies and upgrades to versioned format atomically`() = runTest {
        val storeFile = newStoreFile()
        val store = FileBackedUserStore(storeFile)
        val legacySalt = "0123456789abcdef0123456789abcdef"
        val spec = PBEKeySpec("LegacyPass8".toCharArray(), legacySalt.toByteArray(Charsets.UTF_8), 65_536, 256)
        val legacyHash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            .joinToString("") { "%02x".format(it) }
        store.save(
            ServerUserRecord(
                id = "usr_legacy",
                email = "legacy@example.com",
                displayName = "Legacy",
                passwordSaltHex = legacySalt,
                passwordHashHex = legacyHash,
                createdAtMs = 1L,
                isEmailVerified = true
            )
        )

        // Use real production OWASP iteration default (310,000) to confirm default & upgrade format
        val service = EmailOtpAuthService(store, FakeEmailSender())
        val signedIn = assertIs<AuthOutcome.Ok<VerifiedUserResponse>>(
            service.signIn("legacy@example.com", "LegacyPass8", "10.0.2.1")
        ).data
        assertEquals("usr_legacy", signedIn.id)
        val reloaded = FileBackedUserStore(storeFile).findByEmail("legacy@example.com")
        assertNotNull(reloaded)
        assertTrue(reloaded.passwordHashHex.startsWith("pbkdf2_sha256\$${EmailOtpAuthService.OWASP_PBKDF2_ITERATIONS}\$"))
    }

    @Test
    fun `latency tracker computes accurate percentiles and error counts`() {
        val tracker = AuthLatencyTracker(windowSize = 100)
        (1..20).forEach { i ->
            tracker.record("POST /auth/signin", (i * 10).toLong(), if (i == 20) 500 else 200)
        }
        val summary = tracker.snapshot().single()
        assertEquals(20L, summary.count)
        assertEquals(1L, summary.errors)
        assertTrue(summary.p50Ms in 90L..110L)
        assertTrue(summary.p95Ms >= 180L)
        assertTrue(summary.p99Ms >= 190L)
    }

    @Test
    fun `html verification email renders escaped name code and expiration`() {
        val html = EnvConfiguredEmailSender.buildMusifyOtpHtml("Aarav <dev>", "482910", 5)
        assertTrue(html.contains("MUSIFY"))
        assertTrue(html.contains("482910"))
        assertTrue(html.contains("5 minutes"))
        assertTrue(html.contains("Aarav &lt;dev&gt;"))
        assertTrue(html.contains("#DE5857"))
    }
}
