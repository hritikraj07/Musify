package com.musify.data.local

import com.musify.domain.model.AppSettings
import com.musify.domain.model.CacheStats
import com.musify.domain.model.Playlist
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SearchResults
import com.musify.domain.model.Track
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class StoredAccountRecord(
    val id: String,
    val email: String,
    val displayName: String,
    val saltHex: String,
    val passwordHashHex: String,
    val createdAtMs: Long,
    val isEmailVerified: Boolean = true
)

@Serializable
data class CachedHomeData(
    val popularTracks: List<Track> = emptyList(),
    val newReleases: List<Track> = emptyList(),
    val trendingPlaylists: List<Playlist> = emptyList(),
    val recommendedTracks: List<Track> = emptyList(),
    val cachedAtMs: Long = 0L,
    val cacheVersion: Int = 1
)

interface CatalogCacheStore {
    suspend fun getHomeCache(): CachedHomeData?
    suspend fun saveHomeCache(data: CachedHomeData)
    suspend fun getSearchCache(cacheKey: String): SearchResults?
    suspend fun saveSearchCache(cacheKey: String, results: SearchResults)
    suspend fun clearCatalogAndArtworkCache(): Long
    suspend fun getCacheStats(): CacheStats
}

interface PlaybackSessionStore {
    suspend fun loadSession(): SavedPlaybackSession?
    suspend fun saveSession(session: SavedPlaybackSession)
    suspend fun clearSession()
}

interface LocalAccountStore {
    suspend fun findAccountByEmail(email: String): StoredAccountRecord?
    suspend fun saveAccount(record: StoredAccountRecord)
    suspend fun deleteAccount(accountId: String)
    suspend fun getActiveAccountId(): String?
    suspend fun setActiveAccountId(accountId: String?)
    suspend fun saveSessionToken(token: String?) {}
    suspend fun getSessionToken(): String? = null
}

interface SettingsStore {
    val settings: StateFlow<AppSettings>
    suspend fun updateSettings(transform: (AppSettings) -> AppSettings)
}

@Serializable
data class CachedLyricsRecord(
    val cacheKey: String,
    val trackName: String,
    val artistName: String,
    val source: String,
    val albumName: String? = null,
    val language: String? = null,
    val isInstrumental: Boolean = false,
    val syncedLines: List<com.musify.domain.model.SyncedLyricLine> = emptyList(),
    val plainText: String? = null,
    val copyrightAttribution: String? = null,
    val internalProvider: String? = null,
    val cachedAtMs: Long = 0L
)

interface LyricsCacheStore {
    suspend fun getLyrics(cacheKey: String): CachedLyricsRecord?
    suspend fun saveLyrics(record: CachedLyricsRecord)
    suspend fun clearLyricsCache()
}

@Serializable
data class PendingSpotifyPkce(
    val codeVerifier: String,
    val state: String,
    val createdAtMs: Long
)

interface SpotifyTokenStore {
    suspend fun loadTokens(): com.musify.domain.model.SpotifyTokenBundle?
    suspend fun saveTokens(bundle: com.musify.domain.model.SpotifyTokenBundle)
    suspend fun clearTokens()
    suspend fun savePendingPkce(pending: PendingSpotifyPkce?)
    suspend fun loadPendingPkce(): PendingSpotifyPkce?
}
