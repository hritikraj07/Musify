package com.musify.data.repository

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.security.PlatformSecureRandom
import com.musify.core.security.Sha256
import com.musify.data.local.LocalAccountStore
import com.musify.data.local.StoredAccountRecord
import com.musify.data.remote.auth.EmailOtpAuthClient
import com.musify.domain.model.OtpChallengeInfo
import com.musify.domain.model.UserAccount
import com.musify.domain.repository.AccountAndEntitlementRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AccountAndEntitlementRepositoryImpl(
    private val localAccountStore: LocalAccountStore,
    private val authClient: EmailOtpAuthClient? = null
) : AccountAndEntitlementRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _currentUser = MutableStateFlow<UserAccount?>(null)
    override val currentUser: StateFlow<UserAccount?> = _currentUser.asStateFlow()

    private var pendingRegistrationEmail: String? = null
    private var pendingRegistrationName: String? = null
    private var pendingRegistrationPassword: String? = null
    private var pendingOtpIdempotencyKey: String? = null

    private val emailRegex = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    init {
        scope.launch {
            restoreSignedInUserIfAny()
        }
    }

    override suspend fun requestRegistrationOtp(
        email: String,
        password: String,
        confirmPassword: String,
        displayName: String
    ): AppResult<OtpChallengeInfo> {
        val cleanEmail = email.trim().lowercase()
        val cleanName = displayName.trim()

        if (cleanName.length < 2) {
            return AppResult.Error(AppError.ValidationError("Enter your name (at least 2 characters)."))
        }
        if (!emailRegex.matches(cleanEmail)) {
            return AppResult.Error(AppError.ValidationError("Enter a valid email address."))
        }
        if (password.length < 8) {
            return AppResult.Error(AppError.ValidationError("Password must be at least 8 characters."))
        }
        if (password != confirmPassword) {
            return AppResult.Error(AppError.ValidationError("Passwords do not match."))
        }

        val client = authClient ?: return AppResult.Error(
            AppError.ProviderUnavailable(
                "Auth",
                "Email verification service is not configured."
            )
        )

        val idemKey = if (pendingRegistrationEmail == cleanEmail && pendingOtpIdempotencyKey != null) {
            pendingOtpIdempotencyKey!!
        } else {
            "otp-${PlatformSecureRandom.nextHexBytes(12)}".also {
                pendingOtpIdempotencyKey = it
            }
        }

        val res = client.requestRegistrationOtp(cleanName, cleanEmail, password, idempotencyKey = idemKey)
        if (res is AppResult.Success) {
            pendingRegistrationEmail = cleanEmail
            pendingRegistrationName = cleanName
            pendingRegistrationPassword = password
        }
        return res
    }

    override suspend fun verifyRegistrationOtp(
        challengeId: String,
        otpCode: String
    ): AppResult<UserAccount> {
        val cleanCode = otpCode.trim()
        if (cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
            return AppResult.Error(AppError.ValidationError("Enter the 6-digit verification code."))
        }
        val client = authClient ?: return AppResult.Error(
            AppError.ProviderUnavailable("Auth", "Email verification service is not configured.")
        )

        return when (val res = client.verifyRegistrationOtp(challengeId, cleanCode)) {
            is AppResult.Success -> {
                val verifiedUser = res.data.user.copy(isSignedIn = true, isEmailVerified = true)
                val password = pendingRegistrationPassword
                if (password != null) {
                    val salt = PlatformSecureRandom.nextHexBytes(16)
                    val hash = Sha256.stretchedPasswordHash(password, salt)
                    localAccountStore.saveAccount(
                        StoredAccountRecord(
                            id = verifiedUser.id,
                            email = verifiedUser.email.trim().lowercase(),
                            displayName = verifiedUser.displayName,
                            saltHex = salt,
                            passwordHashHex = hash,
                            createdAtMs = verifiedUser.createdAtMs,
                            isEmailVerified = true
                        )
                    )
                }
                pendingRegistrationPassword = null
                pendingRegistrationEmail = null
                pendingRegistrationName = null
                pendingOtpIdempotencyKey = null
                localAccountStore.saveSessionToken(res.data.sessionToken)
                localAccountStore.setActiveAccountId(verifiedUser.email.trim().lowercase())
                _currentUser.value = verifiedUser
                AppResult.Success(verifiedUser)
            }
            is AppResult.Error -> res
        }
    }

    override suspend fun resendRegistrationOtp(challengeId: String): AppResult<OtpChallengeInfo> {
        val client = authClient ?: return AppResult.Error(
            AppError.ProviderUnavailable("Auth", "Email verification service is not configured.")
        )
        return client.resendRegistrationOtp(challengeId)
    }

    override suspend fun signIn(email: String, password: String): AppResult<UserAccount> {
        val cleanEmail = email.trim().lowercase()
        if (!emailRegex.matches(cleanEmail)) {
            return AppResult.Error(AppError.ValidationError("Enter a valid email address."))
        }
        if (password.isEmpty()) {
            return AppResult.Error(AppError.ValidationError("Enter your password."))
        }

        // Preserve existing locally verified accounts
        val localRecord = localAccountStore.findAccountByEmail(cleanEmail)
        if (localRecord != null) {
            if (!localRecord.isEmailVerified) {
                return AppResult.Error(AppError.Unauthorized("Please verify your email address before signing in."))
            }
            val computedHash = Sha256.stretchedPasswordHash(password, localRecord.saltHex)
            if (!Sha256.constantTimeEquals(computedHash, localRecord.passwordHashHex)) {
                return AppResult.Error(AppError.Unauthorized("Invalid email or password."))
            }
            localAccountStore.setActiveAccountId(cleanEmail)
            val account = UserAccount(
                id = localRecord.id,
                email = localRecord.email,
                displayName = localRecord.displayName,
                createdAtMs = localRecord.createdAtMs,
                isSignedIn = true,
                isEmailVerified = true
            )
            _currentUser.value = account
            return AppResult.Success(account)
        }

        // Otherwise verify credentials against backend auth service
        val client = authClient ?: return AppResult.Error(
            AppError.Unauthorized("Invalid email or password.")
        )
        return when (val remoteRes = client.signIn(cleanEmail, password)) {
            is AppResult.Success -> {
                val user = remoteRes.data.user.copy(isSignedIn = true, isEmailVerified = true)
                val salt = PlatformSecureRandom.nextHexBytes(16)
                val hash = Sha256.stretchedPasswordHash(password, salt)
                localAccountStore.saveAccount(
                    StoredAccountRecord(
                        id = user.id,
                        email = cleanEmail,
                        displayName = user.displayName,
                        saltHex = salt,
                        passwordHashHex = hash,
                        createdAtMs = user.createdAtMs,
                        isEmailVerified = true
                    )
                )
                localAccountStore.saveSessionToken(remoteRes.data.sessionToken)
                localAccountStore.setActiveAccountId(cleanEmail)
                _currentUser.value = user
                AppResult.Success(user)
            }
            is AppResult.Error -> remoteRes
        }
    }

    suspend fun restoreSignedInUserIfAny() {
        val activeEmail = localAccountStore.getActiveAccountId() ?: return
        val record = localAccountStore.findAccountByEmail(activeEmail) ?: return
        if (!record.isEmailVerified) return
        _currentUser.value = UserAccount(
            id = record.id,
            email = record.email,
            displayName = record.displayName,
            createdAtMs = record.createdAtMs,
            isSignedIn = true,
            isEmailVerified = true
        )
    }

    override suspend fun signOut() {
        val token = localAccountStore.getSessionToken()
        authClient?.signOut(token)
        localAccountStore.saveSessionToken(null)
        localAccountStore.setActiveAccountId(null)
        pendingRegistrationPassword = null
        pendingOtpIdempotencyKey = null
        _currentUser.value = null
    }

    override suspend fun deleteAccount(): AppResult<Unit> {
        val user = _currentUser.value
            ?: return AppResult.Error(AppError.Unauthorized("No signed-in account to delete."))
        val token = localAccountStore.getSessionToken()
        authClient?.deleteRemoteAccount(token)
        localAccountStore.saveSessionToken(null)
        localAccountStore.deleteAccount(user.email)
        localAccountStore.setActiveAccountId(null)
        pendingRegistrationPassword = null
        pendingOtpIdempotencyKey = null
        _currentUser.value = null
        return AppResult.Success(Unit)
    }
}
