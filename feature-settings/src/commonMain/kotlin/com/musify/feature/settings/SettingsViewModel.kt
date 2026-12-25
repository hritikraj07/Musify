package com.musify.feature.settings

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.domain.model.AppSettings
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.CacheStats
import com.musify.domain.model.OtpChallengeInfo
import com.musify.domain.model.ThemeMode
import com.musify.domain.model.UserAccount
import com.musify.domain.repository.AccountAndEntitlementRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val currentUser: UserAccount? = null,
    val cacheStats: CacheStats = CacheStats(),
    val statusMessage: String? = null,
    val authErrorMessage: String? = null,
    val isAuthBusy: Boolean = false,
    val pendingOtpChallenge: OtpChallengeInfo? = null,
    val otpResendSecondsLeft: Int = 0,
    val otpRemainingAttempts: Int? = null,
    val otpVerificationSuccess: Boolean = false
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val libraryRepository: LibraryRepository,
    private val accountRepository: AccountAndEntitlementRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var countdownJob: Job? = null

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            combine(
                settingsRepository.settings,
                accountRepository.currentUser
            ) { settings, user ->
                _uiState.update {
                    it.copy(
                        settings = settings,
                        currentUser = user
                    )
                }
            }.collect {}
        }
        refreshCacheStats()
    }

    fun refreshCacheStats() {
        scope.launch {
            val stats = settingsRepository.getCacheStats()
            _uiState.update { it.copy(cacheStats = stats) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        scope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setAudioQuality(preference: AudioQualityPreference) {
        scope.launch { settingsRepository.setAudioQualityPreference(preference) }
    }

    fun setResumeLastSession(enabled: Boolean) {
        scope.launch { settingsRepository.setResumeLastSession(enabled) }
    }

    fun setAutoplayRadioEnabled(enabled: Boolean) {
        scope.launch { settingsRepository.setAutoplayRadioEnabled(enabled) }
    }

    fun setCrossfadeSeconds(seconds: Int) {
        scope.launch { settingsRepository.setCrossfadeSeconds(seconds) }
    }

    fun setSkipSilenceEnabled(enabled: Boolean) {
        scope.launch { settingsRepository.setSkipSilenceEnabled(enabled) }
    }

    fun clearSearchHistory() {
        scope.launch {
            libraryRepository.clearSearchHistory()
            refreshCacheStats()
            _uiState.update { it.copy(statusMessage = "Search history cleared.") }
        }
    }

    fun clearPermittedCache() {
        scope.launch {
            settingsRepository.clearPermittedCache()
            refreshCacheStats()
            _uiState.update { it.copy(statusMessage = "Cached metadata and artwork cleared.") }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null, authErrorMessage = null) }
    }

    fun requestRegistrationOtp(
        email: String,
        password: String,
        confirmPassword: String,
        displayName: String
    ) {
        scope.launch {
            _uiState.update {
                it.copy(
                    isAuthBusy = true,
                    authErrorMessage = null,
                    otpRemainingAttempts = null,
                    otpVerificationSuccess = false
                )
            }
            when (val res = accountRepository.requestRegistrationOtp(email, password, confirmPassword, displayName)) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            pendingOtpChallenge = res.data,
                            otpResendSecondsLeft = res.data.resendCooldownSeconds
                        )
                    }
                    startResendCountdown(res.data.resendCooldownSeconds)
                }
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            authErrorMessage = res.error.message
                        )
                    }
                }
            }
        }
    }

    fun verifyRegistrationOtp(otpCode: String) {
        val challenge = _uiState.value.pendingOtpChallenge ?: return
        scope.launch {
            _uiState.update { it.copy(isAuthBusy = true, authErrorMessage = null) }
            when (val res = accountRepository.verifyRegistrationOtp(challenge.challengeId, otpCode)) {
                is AppResult.Success -> {
                    countdownJob?.cancel()
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            pendingOtpChallenge = null,
                            otpResendSecondsLeft = 0,
                            otpRemainingAttempts = null,
                            authErrorMessage = null,
                            otpVerificationSuccess = true
                        )
                    }
                }
                is AppResult.Error -> {
                    val remaining = (res.error as? AppError.OtpInvalidOrExpired)?.remainingAttempts
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            authErrorMessage = res.error.message,
                            otpRemainingAttempts = remaining
                        )
                    }
                }
            }
        }
    }

    fun resendRegistrationOtp() {
        val challenge = _uiState.value.pendingOtpChallenge ?: return
        if (_uiState.value.otpResendSecondsLeft > 0) return
        scope.launch {
            _uiState.update { it.copy(isAuthBusy = true, authErrorMessage = null) }
            when (val res = accountRepository.resendRegistrationOtp(challenge.challengeId)) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            pendingOtpChallenge = res.data,
                            otpResendSecondsLeft = res.data.resendCooldownSeconds,
                            otpRemainingAttempts = null,
                            statusMessage = "A new verification code has been sent."
                        )
                    }
                    startResendCountdown(res.data.resendCooldownSeconds)
                }
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isAuthBusy = false,
                            authErrorMessage = res.error.message
                        )
                    }
                }
            }
        }
    }

    fun cancelOtpVerification() {
        countdownJob?.cancel()
        _uiState.update {
            it.copy(
                pendingOtpChallenge = null,
                otpResendSecondsLeft = 0,
                otpRemainingAttempts = null,
                authErrorMessage = null
            )
        }
    }

    fun clearVerificationSuccess() {
        _uiState.update { it.copy(otpVerificationSuccess = false) }
    }

    fun signIn(email: String, password: String, onSuccess: () -> Unit = {}) {
        scope.launch {
            _uiState.update { it.copy(isAuthBusy = true, authErrorMessage = null) }
            when (val res = accountRepository.signIn(email, password)) {
                is AppResult.Success -> {
                    _uiState.update { it.copy(isAuthBusy = false, authErrorMessage = null) }
                    onSuccess()
                }
                is AppResult.Error -> {
                    _uiState.update { it.copy(isAuthBusy = false, authErrorMessage = res.error.message) }
                }
            }
        }
    }

    fun signOut() {
        scope.launch {
            accountRepository.signOut()
            _uiState.update {
                it.copy(
                    statusMessage = "Signed out.",
                    pendingOtpChallenge = null,
                    otpVerificationSuccess = false
                )
            }
        }
    }

    fun deleteAccount() {
        scope.launch {
            when (val res = accountRepository.deleteAccount()) {
                is AppResult.Success -> _uiState.update {
                    it.copy(
                        statusMessage = "Account deleted from this device.",
                        pendingOtpChallenge = null,
                        otpVerificationSuccess = false
                    )
                }
                is AppResult.Error -> _uiState.update { it.copy(authErrorMessage = res.error.message) }
            }
        }
    }

    private fun startResendCountdown(seconds: Int) {
        countdownJob?.cancel()
        if (seconds <= 0) return
        countdownJob = scope.launch {
            var remaining = seconds
            while (remaining > 0) {
                delay(1_000L)
                remaining--
                _uiState.update { it.copy(otpResendSecondsLeft = remaining) }
            }
        }
    }
}
