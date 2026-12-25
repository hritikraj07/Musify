package com.musify.backend.auth

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

@Serializable
data class ServerUserRecord(
    val id: String,
    val email: String,
    val displayName: String,
    val passwordSaltHex: String,
    val passwordHashHex: String,
    val createdAtMs: Long,
    val isEmailVerified: Boolean = true
)

@Serializable
data class ServerSessionRecord(
    val tokenHashHex: String,
    val userEmail: String,
    val userId: String,
    val createdAtMs: Long,
    val expiresAtMs: Long
)

@Serializable
data class AuthChallengeResponse(
    val challengeId: String,
    val maskedEmail: String,
    val expiresInSeconds: Int,
    val resendCooldownSeconds: Int
)

@Serializable
data class VerifiedUserResponse(
    val id: String,
    val email: String,
    val displayName: String,
    val createdAtMs: Long,
    val isSignedIn: Boolean = true,
    val isEmailVerified: Boolean = true,
    val sessionToken: String? = null
)

sealed interface AuthOutcome<out T> {
    data class Ok<T>(val data: T) : AuthOutcome<T>
    data class Err(
        val httpStatus: Int,
        val errorCode: String,
        val message: String,
        val remainingAttempts: Int? = null,
        val retryAfterSeconds: Int? = null
    ) : AuthOutcome<Nothing>
}

interface ServerUserStore {
    fun findByEmail(email: String): ServerUserRecord?
    fun save(user: ServerUserRecord)
    fun deleteByEmail(email: String): Boolean
}

class FileBackedUserStore(
    private val file: File
) : ServerUserStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val users = ConcurrentHashMap<String, ServerUserRecord>()

    init {
        if (file.exists()) {
            runCatching {
                json.decodeFromString<List<ServerUserRecord>>(file.readText())
            }.getOrNull()?.forEach { users[it.email.lowercase()] = it }
        }
    }

    @Synchronized
    override fun findByEmail(email: String): ServerUserRecord? = users[email.trim().lowercase()]

    @Synchronized
    override fun save(user: ServerUserRecord) {
        users[user.email.trim().lowercase()] = user
        persistAtomically()
    }

    @Synchronized
    override fun deleteByEmail(email: String): Boolean {
        val removed = users.remove(email.trim().lowercase()) != null
        if (removed) persistAtomically()
        return removed
    }

    /**
     * Writes to a sibling temp file and atomically replaces the target file so crashes
     * mid-write can never truncate or corrupt the user database.
     */
    private fun persistAtomically() {
        val parent = file.absoluteFile.parentFile
        parent?.mkdirs()
        val temp = File(parent ?: File("."), "${file.name}.tmp")
        temp.writeText(json.encodeToString(users.values.toList()))
        try {
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

class EmailOtpAuthService(
    private val userStore: ServerUserStore,
    private val emailSender: VerificationEmailSender,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val otpValidityMs: Long = 5 * 60_000L,
    private val resendCooldownMs: Long = 60_000L,
    private val maxIncorrectAttempts: Int = 5,
    private val maxRequestsPerWindow: Int = 5,
    private val rateWindowMs: Long = 15 * 60_000L,
    private val maxSignInFailuresPerWindow: Int = 10,
    private val sessionTtlMs: Long = 30L * 24L * 60L * 60L * 1000L,
    private val pbkdf2Iterations: Int = OWASP_PBKDF2_ITERATIONS
) {
    private data class PendingOtpChallenge(
        val challengeId: String,
        val email: String,
        val displayName: String,
        val passwordSaltHex: String,
        val passwordHashHex: String,
        val otpSaltHex: String,
        val otpHashHex: String,
        val createdAtMs: Long,
        val expiresAtMs: Long,
        val resendAllowedAtMs: Long,
        var attemptsUsed: Int = 0,
        var invalidated: Boolean = false
    )

    private data class CachedIdempotentChallenge(
        val response: AuthChallengeResponse,
        val expiresAtMs: Long
    )

    private val random = SecureRandom()
    private val challenges = ConcurrentHashMap<String, PendingOtpChallenge>()
    private val sessionsByHash = ConcurrentHashMap<String, ServerSessionRecord>()
    private val sendTimestampsByKey = ConcurrentHashMap<String, MutableList<Long>>()
    private val signInFailuresByKey = ConcurrentHashMap<String, MutableList<Long>>()
    private val idempotencyCache = ConcurrentHashMap<String, CachedIdempotentChallenge>()
    private val emailRegex = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    suspend fun requestRegistrationOtp(
        displayName: String,
        email: String,
        password: String,
        clientIp: String,
        idempotencyKey: String? = null
    ): AuthOutcome<AuthChallengeResponse> {
        val cleanName = displayName.trim()
        val cleanEmail = email.trim().lowercase()
        val now = clockMs()

        val idemKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }?.let { "$cleanEmail:$it" }
        if (idemKey != null) {
            pruneIdempotencyCache(now)
            idempotencyCache[idemKey]?.takeIf { it.expiresAtMs > now }?.let { cached ->
                return AuthOutcome.Ok(cached.response)
            }
        }

        if (cleanName.length < 2) {
            return AuthOutcome.Err(400, "VALIDATION", "Name must be at least 2 characters.")
        }
        if (!emailRegex.matches(cleanEmail)) {
            return AuthOutcome.Err(400, "VALIDATION", "Enter a valid email address.")
        }
        if (password.length < 8) {
            return AuthOutcome.Err(400, "VALIDATION", "Password must be at least 8 characters.")
        }
        if (!emailSender.isConfigured) {
            return AuthOutcome.Err(
                503,
                "EMAIL_NOT_CONFIGURED",
                "Email delivery is not configured on the server. Set SMTP or Resend environment variables."
            )
        }

        val rateCheck = checkRateLimits(sendTimestampsByKey, cleanEmail, clientIp, maxRequestsPerWindow, now)
        if (rateCheck != null) return rateCheck

        // Do not reveal whether the email is already registered with a distinct message
        if (userStore.findByEmail(cleanEmail) != null) {
            return AuthOutcome.Err(
                400,
                "UNABLE_TO_REGISTER",
                "Unable to start verification with these details. Try signing in instead."
            )
        }

        // Invalidate previous unverified challenges for the same email
        challenges.values.filter { it.email == cleanEmail }.forEach { it.invalidated = true }

        val pwSalt = randomHex(16)
        val pwHash = encodeVersionedPbkdf2(password, pwSalt, pbkdf2Iterations)
        val otpCode = generateSixDigitOtp()
        val otpSalt = randomHex(16)
        val otpHash = sha256Hex("$otpSalt:$otpCode")
        val challengeId = "otp_${randomHex(16)}"

        val challenge = PendingOtpChallenge(
            challengeId = challengeId,
            email = cleanEmail,
            displayName = cleanName,
            passwordSaltHex = pwSalt,
            passwordHashHex = pwHash,
            otpSaltHex = otpSalt,
            otpHashHex = otpHash,
            createdAtMs = now,
            expiresAtMs = now + otpValidityMs,
            resendAllowedAtMs = now + resendCooldownMs
        )

        val delivery = emailSender.sendVerificationOtp(
            toEmail = cleanEmail,
            recipientName = cleanName,
            otpCode = otpCode,
            expiresMinutes = (otpValidityMs / 60_000L).toInt().coerceAtLeast(1)
        )
        if (delivery.isFailure) {
            return AuthOutcome.Err(
                502,
                "EMAIL_DELIVERY_FAILED",
                "Failed to deliver verification email."
            )
        }

        challenges[challengeId] = challenge
        recordRateEvent(sendTimestampsByKey, cleanEmail, clientIp, now)

        val response = AuthChallengeResponse(
            challengeId = challengeId,
            maskedEmail = maskEmail(cleanEmail),
            expiresInSeconds = (otpValidityMs / 1000L).toInt(),
            resendCooldownSeconds = (resendCooldownMs / 1000L).toInt()
        )
        if (idemKey != null) {
            idempotencyCache[idemKey] = CachedIdempotentChallenge(response, now + otpValidityMs)
        }
        return AuthOutcome.Ok(response)
    }

    suspend fun resendRegistrationOtp(
        challengeId: String,
        clientIp: String
    ): AuthOutcome<AuthChallengeResponse> {
        val existing = challenges[challengeId.trim()]
            ?: return AuthOutcome.Err(400, "OTP_EXPIRED", "Verification session expired. Start registration again.")
        if (existing.invalidated) {
            return AuthOutcome.Err(400, "OTP_EXPIRED", "Verification session is no longer active.")
        }
        val now = clockMs()
        if (now < existing.resendAllowedAtMs) {
            val waitSec = ((existing.resendAllowedAtMs - now + 999L) / 1000L).toInt().coerceAtLeast(1)
            return AuthOutcome.Err(
                429,
                "RESEND_COOLDOWN",
                "Please wait ${waitSec}s before requesting another verification code.",
                retryAfterSeconds = waitSec
            )
        }
        val rateCheck = checkRateLimits(sendTimestampsByKey, existing.email, clientIp, maxRequestsPerWindow, now)
        if (rateCheck != null) return rateCheck

        val newOtp = generateSixDigitOtp()
        val newSalt = randomHex(16)
        val newHash = sha256Hex("$newSalt:$newOtp")

        val delivery = emailSender.sendVerificationOtp(
            toEmail = existing.email,
            recipientName = existing.displayName,
            otpCode = newOtp,
            expiresMinutes = (otpValidityMs / 60_000L).toInt().coerceAtLeast(1)
        )
        if (delivery.isFailure) {
            return AuthOutcome.Err(502, "EMAIL_DELIVERY_FAILED", "Unable to send new verification code.")
        }

        existing.invalidated = true
        val newChallengeId = "otp_${randomHex(16)}"
        val renewed = existing.copy(
            challengeId = newChallengeId,
            otpSaltHex = newSalt,
            otpHashHex = newHash,
            createdAtMs = now,
            expiresAtMs = now + otpValidityMs,
            resendAllowedAtMs = now + resendCooldownMs,
            attemptsUsed = 0,
            invalidated = false
        )
        challenges[newChallengeId] = renewed
        recordRateEvent(sendTimestampsByKey, existing.email, clientIp, now)

        return AuthOutcome.Ok(
            AuthChallengeResponse(
                challengeId = newChallengeId,
                maskedEmail = maskEmail(existing.email),
                expiresInSeconds = (otpValidityMs / 1000L).toInt(),
                resendCooldownSeconds = (resendCooldownMs / 1000L).toInt()
            )
        )
    }

    fun verifyRegistrationOtp(
        challengeId: String,
        otpCode: String,
        clientIp: String = "unknown"
    ): AuthOutcome<VerifiedUserResponse> {
        val now = clockMs()
        pruneExpiredChallenges(now)
        val challenge = challenges[challengeId.trim()]
            ?: return AuthOutcome.Err(400, "OTP_INVALID", "Invalid or expired verification code.")
        if (challenge.invalidated) {
            return AuthOutcome.Err(400, "OTP_EXPIRED", "This verification code is no longer valid.")
        }
        val ipCheck = checkRateLimits(signInFailuresByKey, challenge.email, clientIp, maxSignInFailuresPerWindow, now)
        if (ipCheck != null) return ipCheck

        if (now > challenge.expiresAtMs) {
            challenge.invalidated = true
            return AuthOutcome.Err(400, "OTP_EXPIRED", "Verification code expired. Request a new code.")
        }
        if (challenge.attemptsUsed >= maxIncorrectAttempts) {
            challenge.invalidated = true
            return AuthOutcome.Err(
                429,
                "OTP_LOCKED",
                "Too many incorrect attempts. Start registration again.",
                remainingAttempts = 0
            )
        }

        val cleanCode = otpCode.trim()
        val candidateHash = sha256Hex("${challenge.otpSaltHex}:$cleanCode")
        val matches = MessageDigest.isEqual(
            candidateHash.toByteArray(Charsets.UTF_8),
            challenge.otpHashHex.toByteArray(Charsets.UTF_8)
        )
        if (!matches) {
            challenge.attemptsUsed += 1
            recordRateEvent(signInFailuresByKey, challenge.email, clientIp, now)
            val remaining = (maxIncorrectAttempts - challenge.attemptsUsed).coerceAtLeast(0)
            if (remaining == 0) {
                challenge.invalidated = true
                return AuthOutcome.Err(
                    429,
                    "OTP_LOCKED",
                    "Too many incorrect attempts. Request a new code.",
                    remainingAttempts = 0
                )
            }
            return AuthOutcome.Err(
                400,
                "OTP_INVALID",
                "Incorrect verification code. $remaining attempt${if (remaining == 1) "" else "s"} left.",
                remainingAttempts = remaining
            )
        }

        // Single-use: invalidate immediately so OTP can never be replayed
        challenge.invalidated = true

        if (userStore.findByEmail(challenge.email) != null) {
            return AuthOutcome.Err(400, "UNABLE_TO_REGISTER", "Unable to complete registration. Try signing in.")
        }

        val userId = "usr_${sha256Hex("${challenge.email}:$now").take(16)}"
        val record = ServerUserRecord(
            id = userId,
            email = challenge.email,
            displayName = challenge.displayName,
            passwordSaltHex = challenge.passwordSaltHex,
            passwordHashHex = challenge.passwordHashHex,
            createdAtMs = now,
            isEmailVerified = true
        )
        userStore.save(record)
        val rawToken = issueSessionToken(record, now)

        return AuthOutcome.Ok(
            VerifiedUserResponse(
                id = record.id,
                email = record.email,
                displayName = record.displayName,
                createdAtMs = record.createdAtMs,
                isSignedIn = true,
                isEmailVerified = true,
                sessionToken = rawToken
            )
        )
    }

    fun signIn(
        email: String,
        password: String,
        clientIp: String = "unknown"
    ): AuthOutcome<VerifiedUserResponse> {
        val cleanEmail = email.trim().lowercase()
        val now = clockMs()
        val rateCheck = checkRateLimits(signInFailuresByKey, cleanEmail, clientIp, maxSignInFailuresPerWindow, now)
        if (rateCheck != null) return rateCheck

        val record = userStore.findByEmail(cleanEmail)
        if (record == null || !record.isEmailVerified) {
            recordRateEvent(signInFailuresByKey, cleanEmail, clientIp, now)
            return AuthOutcome.Err(401, "UNAUTHORIZED", "Invalid email or password.")
        }

        val (ok, needsUpgrade) = verifyVersionedPbkdf2(password, record.passwordSaltHex, record.passwordHashHex)
        if (!ok) {
            recordRateEvent(signInFailuresByKey, cleanEmail, clientIp, now)
            return AuthOutcome.Err(401, "UNAUTHORIZED", "Invalid email or password.")
        }

        // Upgrade legacy lower-iteration hashes transparently on successful sign-in
        if (needsUpgrade) {
            val newSalt = randomHex(16)
            val upgradedHash = encodeVersionedPbkdf2(password, newSalt, pbkdf2Iterations)
            userStore.save(record.copy(passwordSaltHex = newSalt, passwordHashHex = upgradedHash))
        }

        signInFailuresByKey.remove("email:$cleanEmail")
        val rawToken = issueSessionToken(record, now)
        return AuthOutcome.Ok(
            VerifiedUserResponse(
                id = record.id,
                email = record.email,
                displayName = record.displayName,
                createdAtMs = record.createdAtMs,
                isSignedIn = true,
                isEmailVerified = true,
                sessionToken = rawToken
            )
        )
    }

    fun signOut(bearerToken: String?) {
        val token = bearerToken?.trim()?.takeIf { it.isNotEmpty() } ?: return
        sessionsByHash.remove(sha256Hex(token))
    }

    /**
     * Requires authenticated proof of ownership via either:
     * 1. A valid non-expired Bearer session token issued to that user, OR
     * 2. Valid matching email + password credentials.
     * Prevents unauthenticated arbitrary account deletion.
     */
    fun deleteAccountAuthenticated(
        email: String?,
        password: String?,
        bearerToken: String?,
        clientIp: String = "unknown"
    ): AuthOutcome<Unit> {
        val now = clockMs()
        pruneExpiredSessions(now)

        val token = bearerToken?.trim()?.takeIf { it.isNotEmpty() }
        if (token != null) {
            val session = sessionsByHash[sha256Hex(token)]
            if (session != null && session.expiresAtMs > now) {
                val deleted = userStore.deleteByEmail(session.userEmail)
                revokeAllSessionsForUser(session.userEmail)
                return if (deleted) {
                    AuthOutcome.Ok(Unit)
                } else {
                    AuthOutcome.Err(404, "NOT_FOUND", "Account not found.")
                }
            }
        }

        val cleanEmail = email?.trim()?.lowercase().orEmpty()
        val rawPassword = password.orEmpty()
        if (cleanEmail.isEmpty() || rawPassword.isEmpty()) {
            return AuthOutcome.Err(401, "UNAUTHORIZED", "Authentication required to delete this account.")
        }

        val rateCheck = checkRateLimits(signInFailuresByKey, cleanEmail, clientIp, maxSignInFailuresPerWindow, now)
        if (rateCheck != null) return rateCheck

        val record = userStore.findByEmail(cleanEmail)
        if (record == null) {
            recordRateEvent(signInFailuresByKey, cleanEmail, clientIp, now)
            return AuthOutcome.Err(401, "UNAUTHORIZED", "Invalid credentials.")
        }
        val (ok, _) = verifyVersionedPbkdf2(rawPassword, record.passwordSaltHex, record.passwordHashHex)
        if (!ok) {
            recordRateEvent(signInFailuresByKey, cleanEmail, clientIp, now)
            return AuthOutcome.Err(401, "UNAUTHORIZED", "Invalid credentials.")
        }

        userStore.deleteByEmail(cleanEmail)
        revokeAllSessionsForUser(cleanEmail)
        return AuthOutcome.Ok(Unit)
    }

    private fun issueSessionToken(record: ServerUserRecord, now: Long): String {
        pruneExpiredSessions(now)
        val rawToken = "msf_${randomHex(32)}"
        val hash = sha256Hex(rawToken)
        sessionsByHash[hash] = ServerSessionRecord(
            tokenHashHex = hash,
            userEmail = record.email,
            userId = record.id,
            createdAtMs = now,
            expiresAtMs = now + sessionTtlMs
        )
        return rawToken
    }

    private fun revokeAllSessionsForUser(email: String) {
        val target = email.trim().lowercase()
        sessionsByHash.entries.removeIf { it.value.userEmail.equals(target, ignoreCase = true) }
    }

    private fun pruneExpiredSessions(now: Long) {
        sessionsByHash.entries.removeIf { it.value.expiresAtMs <= now }
    }

    private fun pruneExpiredChallenges(now: Long) {
        challenges.entries.removeIf { it.value.expiresAtMs + otpValidityMs < now }
    }

    private fun pruneIdempotencyCache(now: Long) {
        idempotencyCache.entries.removeIf { it.value.expiresAtMs <= now }
    }

    private fun checkRateLimits(
        bucket: ConcurrentHashMap<String, MutableList<Long>>,
        email: String,
        ip: String,
        limit: Int,
        now: Long
    ): AuthOutcome.Err? {
        for (key in listOf("email:$email", "ip:$ip")) {
            val history = bucket[key] ?: continue
            synchronized(history) {
                history.removeAll { it < now - rateWindowMs }
                if (history.size >= limit) {
                    val retrySec = ((history.first() + rateWindowMs - now + 999L) / 1000L).toInt().coerceAtLeast(1)
                    return AuthOutcome.Err(
                        429,
                        "RATE_LIMITED",
                        "Too many attempts. Try again in ${retrySec}s.",
                        retryAfterSeconds = retrySec
                    )
                }
            }
        }
        return null
    }

    private fun recordRateEvent(
        bucket: ConcurrentHashMap<String, MutableList<Long>>,
        email: String,
        ip: String,
        now: Long
    ) {
        for (key in listOf("email:$email", "ip:$ip")) {
            val list = bucket.computeIfAbsent(key) { mutableListOf() }
            synchronized(list) {
                list.removeAll { it < now - rateWindowMs }
                list.add(now)
            }
        }
    }

    private fun encodeVersionedPbkdf2(password: String, saltHex: String, iterations: Int): String {
        val derived = pbkdf2Hex(password, saltHex, iterations)
        return "$PBKDF2_PREFIX$iterations$$derived"
    }

    private fun verifyVersionedPbkdf2(
        password: String,
        saltHex: String,
        storedHash: String
    ): Pair<Boolean, Boolean> {
        return if (storedHash.startsWith(PBKDF2_PREFIX)) {
            val rest = storedHash.removePrefix(PBKDF2_PREFIX)
            val sep = rest.indexOf('$')
            val iterations = rest.substringBefore('$').toIntOrNull()
            if (sep <= 0 || iterations == null || iterations < 10_000) return false to false
            val expectedHex = rest.substring(sep + 1)
            val candidateHex = pbkdf2Hex(password, saltHex, iterations)
            val matches = MessageDigest.isEqual(
                candidateHex.toByteArray(Charsets.UTF_8),
                expectedHex.toByteArray(Charsets.UTF_8)
            )
            matches to (iterations < pbkdf2Iterations)
        } else {
            // Backward compatibility for legacy 65,536-iteration hashes
            val candidateHex = pbkdf2Hex(password, saltHex, LEGACY_PBKDF2_ITERATIONS)
            val matches = MessageDigest.isEqual(
                candidateHex.toByteArray(Charsets.UTF_8),
                storedHash.toByteArray(Charsets.UTF_8)
            )
            matches to matches
        }
    }

    private fun generateSixDigitOtp(): String {
        val code = 100_000 + random.nextInt(900_000)
        return code.toString()
    }

    private fun randomHex(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun pbkdf2Hex(password: String, saltHex: String, iterations: Int): String {
        val spec = PBEKeySpec(password.toCharArray(), saltHex.toByteArray(Charsets.UTF_8), iterations, 256)
        val encoded = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return encoded.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PBKDF2_PREFIX = "pbkdf2_sha256$"
        private const val LEGACY_PBKDF2_ITERATIONS = 65_536
        const val OWASP_PBKDF2_ITERATIONS = 310_000

        fun maskEmail(email: String): String {
            val parts = email.split("@")
            if (parts.size != 2) return "***"
            val local = parts[0]
            val domain = parts[1]
            val maskedLocal = when {
                local.length <= 2 -> "${local.firstOrNull() ?: '*'}***"
                else -> "${local.first()}${"*".repeat((local.length - 2).coerceIn(2, 5))}${local.last()}"
            }
            return "$maskedLocal@$domain"
        }
    }
}
