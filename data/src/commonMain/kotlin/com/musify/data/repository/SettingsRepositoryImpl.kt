package com.musify.data.repository

import com.musify.core.result.AppResult
import com.musify.data.local.CatalogCacheStore
import com.musify.data.local.SettingsStore
import com.musify.domain.model.AppSettings
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.CacheStats
import com.musify.domain.model.ThemeMode
import com.musify.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.StateFlow

class SettingsRepositoryImpl(
    private val settingsStore: SettingsStore,
    private val catalogCacheStore: CatalogCacheStore
) : SettingsRepository {

    override val settings: StateFlow<AppSettings> = settingsStore.settings

    override suspend fun setThemeMode(mode: ThemeMode) {
        settingsStore.updateSettings { it.copy(themeMode = mode) }
    }

    override suspend fun setAudioQualityPreference(preference: AudioQualityPreference) {
        settingsStore.updateSettings { it.copy(audioQualityPreference = preference) }
    }

    override suspend fun setResumeLastSession(enabled: Boolean) {
        settingsStore.updateSettings { it.copy(resumeLastSessionOnStart = enabled) }
    }

    override suspend fun setAutoplayRadioEnabled(enabled: Boolean) {
        settingsStore.updateSettings { it.copy(autoplayRadioEnabled = enabled) }
    }

    override suspend fun setCrossfadeSeconds(seconds: Int) {
        val allowed = seconds.coerceIn(0, 12)
        settingsStore.updateSettings { it.copy(crossfadeSeconds = allowed) }
    }

    override suspend fun setSkipSilenceEnabled(enabled: Boolean) {
        settingsStore.updateSettings { it.copy(skipSilenceEnabled = enabled) }
    }

    override suspend fun setListenTogetherServerUrl(url: String) {
        settingsStore.updateSettings { it.copy(listenTogetherServerUrl = url.trim()) }
    }

    override suspend fun updateProviderCredentials(
        jamendoClientId: String,
        audiusApiKey: String,
        musixmatchApiKey: String,
        youlyPlusBaseUrl: String
    ) {
        settingsStore.updateSettings {
            it.copy(
                jamendoClientId = jamendoClientId.trim(),
                audiusApiKey = audiusApiKey.trim(),
                musixmatchApiKey = musixmatchApiKey.trim().ifBlank { it.musixmatchApiKey },
                youlyPlusBaseUrl = youlyPlusBaseUrl.trim().ifBlank { it.youlyPlusBaseUrl }
            )
        }
    }

    override suspend fun getCacheStats(): CacheStats = catalogCacheStore.getCacheStats()

    override suspend fun clearPermittedCache(): AppResult<Unit> {
        catalogCacheStore.clearCatalogAndArtworkCache()
        return AppResult.Success(Unit)
    }
}
