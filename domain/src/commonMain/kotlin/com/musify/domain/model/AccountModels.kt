package com.musify.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class UserAccount(
    val id: String,
    val email: String,
    val displayName: String,
    val createdAtMs: Long,
    val isSignedIn: Boolean = true,
    val isEmailVerified: Boolean = true
)

@Serializable
data class OtpChallengeInfo(
    val challengeId: String,
    val maskedEmail: String,
    val expiresInSeconds: Int,
    val resendCooldownSeconds: Int
)

@Serializable
enum class ThemeMode(val label: String) {
    SYSTEM("Follow system"),
    LIGHT("Light"),
    DARK("Dark")
}

@Serializable
enum class AudioQualityPreference(val label: String) {
    STANDARD("Standard stream"),
    HIGH_WHEN_AVAILABLE("Highest legitimate quality")
}

@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val audioQualityPreference: AudioQualityPreference = AudioQualityPreference.HIGH_WHEN_AVAILABLE,
    val resumeLastSessionOnStart: Boolean = true,
    val autoplayRadioEnabled: Boolean = true,
    val crossfadeSeconds: Int = 0,
    val skipSilenceEnabled: Boolean = true,
    val jamendoClientId: String = "",
    val audiusApiKey: String = "",
    val musixmatchApiKey: String = "",
    val youlyPlusBaseUrl: String = "",
    val discogsToken: String = "",
    val youtubeApiKey: String = "",
    val listenTogetherServerUrl: String = ""
)

@Serializable
data class CacheStats(
    val catalogCacheEntries: Int = 0,
    val searchHistoryEntries: Int = 0,
    val artworkDiskBytes: Long = 0L
)
