package com.musify.platform.ios

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.security.PlatformSecureRandom
import com.musify.data.local.CachedHomeData
import com.musify.data.local.CatalogCacheStore
import com.musify.data.local.LocalAccountStore
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.local.StoredAccountRecord
import com.musify.data.remote.MusifyJson
import com.musify.domain.model.Album
import com.musify.domain.model.AppSettings
import com.musify.domain.model.Artist
import com.musify.domain.model.CacheStats
import com.musify.domain.model.Playlist
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SearchResults
import com.musify.domain.model.Track
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LocalMusicProvider
import com.musify.domain.repository.LibraryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults

class IosUserDefaultsStores :
    CatalogCacheStore,
    PlaybackSessionStore,
    LocalAccountStore,
    SettingsStore,
    ConnectivityStatusProvider,
    LocalMusicProvider {

    private val defaults = NSUserDefaults.standardUserDefaults

    private val _settings = MutableStateFlow(loadSettings())
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _isOnline = MutableStateFlow(true)
    override val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private fun loadSettings(): AppSettings {
        val raw = defaults.stringForKey("musify_settings_v1") ?: return AppSettings()
        return runCatching { MusifyJson.decodeFromString<AppSettings>(raw) }.getOrElse { AppSettings() }
    }

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        defaults.setObject(MusifyJson.encodeToString(updated), forKey = "musify_settings_v1")
    }

    override suspend fun getHomeCache(): CachedHomeData? {
        val raw = defaults.stringForKey("musify_home_cache_v1") ?: return null
        return runCatching { MusifyJson.decodeFromString<CachedHomeData>(raw) }.getOrNull()
    }

    override suspend fun saveHomeCache(data: CachedHomeData) {
        defaults.setObject(MusifyJson.encodeToString(data), forKey = "musify_home_cache_v1")
    }

    override suspend fun getSearchCache(cacheKey: String): SearchResults? = null
    override suspend fun saveSearchCache(cacheKey: String, results: SearchResults) {}

    override suspend fun clearCatalogAndArtworkCache(): Long {
        defaults.removeObjectForKey("musify_home_cache_v1")
        return 0L
    }

    override suspend fun getCacheStats(): CacheStats = CacheStats()

    override suspend fun loadSession(): SavedPlaybackSession? {
        val raw = defaults.stringForKey("musify_session_v1") ?: return null
        return runCatching { MusifyJson.decodeFromString<SavedPlaybackSession>(raw) }.getOrNull()
    }

    override suspend fun saveSession(session: SavedPlaybackSession) {
        defaults.setObject(MusifyJson.encodeToString(session), forKey = "musify_session_v1")
    }

    override suspend fun clearSession() {
        defaults.removeObjectForKey("musify_session_v1")
    }

    override suspend fun findAccountByEmail(email: String): StoredAccountRecord? {
        val map = loadAccounts()
        return map[email.trim().lowercase()]
    }

    override suspend fun saveAccount(record: StoredAccountRecord) {
        val map = loadAccounts().toMutableMap()
        map[record.email.trim().lowercase()] = record
        defaults.setObject(MusifyJson.encodeToString(map), forKey = "musify_accounts_v1")
    }

    override suspend fun deleteAccount(accountId: String) {
        val map = loadAccounts().toMutableMap()
        map.remove(accountId.trim().lowercase())
        defaults.setObject(MusifyJson.encodeToString(map), forKey = "musify_accounts_v1")
    }

    override suspend fun getActiveAccountId(): String? = defaults.stringForKey("musify_active_email_v1")

    override suspend fun setActiveAccountId(accountId: String?) {
        if (accountId == null) defaults.removeObjectForKey("musify_active_email_v1")
        else defaults.setObject(accountId, forKey = "musify_active_email_v1")
    }

    override suspend fun hasPermission(): Boolean = false
    override suspend fun scanLocalTracks(): AppResult<List<Track>> = AppResult.Success(emptyList())

    private fun loadAccounts(): Map<String, StoredAccountRecord> {
        val raw = defaults.stringForKey("musify_accounts_v1") ?: return emptyMap()
        return runCatching { MusifyJson.decodeFromString<Map<String, StoredAccountRecord>>(raw) }
            .getOrElse { emptyMap() }
    }
}

class IosLibraryRepository : LibraryRepository {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val likedFlow = MutableStateFlow(loadList<Track>("musify_ios_liked"))
    private val historyFlow = MutableStateFlow(loadList<Track>("musify_ios_history"))
    private val playlistsFlow = MutableStateFlow(loadList<Playlist>("musify_ios_playlists"))
    private val artistsFlow = MutableStateFlow(loadList<Artist>("musify_ios_artists"))
    private val albumsFlow = MutableStateFlow(loadList<Album>("musify_ios_albums"))
    private val searchFlow = MutableStateFlow(loadList<String>("musify_ios_search"))

    override fun observeLikedTracks(): Flow<List<Track>> = likedFlow
    override fun observeLikedTrackIds(): Flow<Set<String>> = MutableStateFlow(likedFlow.value.map { it.id }.toSet())
    override fun observeRecentlyPlayed(): Flow<List<Track>> = historyFlow
    override fun observeUserPlaylists(): Flow<List<Playlist>> = playlistsFlow
    override fun observeFollowedArtists(): Flow<List<Artist>> = artistsFlow
    override fun observeSavedAlbums(): Flow<List<Album>> = albumsFlow
    override fun observeSearchHistory(): Flow<List<String>> = searchFlow

    override suspend fun toggleLike(track: Track): Boolean {
        val current = likedFlow.value.toMutableList()
        val removed = current.removeAll { it.id == track.id }
        if (!removed) current.add(0, track)
        likedFlow.value = current
        saveList("musify_ios_liked", current)
        return !removed
    }

    override suspend fun recordPlayHistory(track: Track) {
        val current = historyFlow.value.filterNot { it.id == track.id }.toMutableList()
        current.add(0, track)
        val trimmed = current.take(50)
        historyFlow.value = trimmed
        saveList("musify_ios_history", trimmed)
    }

    override suspend fun createPlaylist(name: String, description: String?, isLocalOnly: Boolean): AppResult<Playlist> {
        val clean = name.trim()
        if (clean.isEmpty()) return AppResult.Error(AppError.ValidationError("Playlist name required."))
        val created = Playlist(
            id = "ios_pl_${PlatformSecureRandom.nextHexBytes(6)}",
            name = clean,
            description = description,
            ownerName = if (isLocalOnly) "Local Device" else "You",
            isUserCreated = true,
            isLocalOnly = isLocalOnly
        )
        val next = listOf(created) + playlistsFlow.value
        playlistsFlow.value = next
        saveList("musify_ios_playlists", next)
        return AppResult.Success(created)
    }

    override suspend fun renamePlaylist(playlistId: String, newName: String): AppResult<Unit> {
        val next = playlistsFlow.value.map { if (it.id == playlistId) it.copy(name = newName.trim()) else it }
        playlistsFlow.value = next
        saveList("musify_ios_playlists", next)
        return AppResult.Success(Unit)
    }

    override suspend fun updatePlaylistArtwork(playlistId: String, artworkUri: String?): AppResult<Unit> {
        val next = playlistsFlow.value.map { if (it.id == playlistId) it.copy(customArtworkUri = artworkUri) else it }
        playlistsFlow.value = next
        saveList("musify_ios_playlists", next)
        return AppResult.Success(Unit)
    }

    override suspend fun deletePlaylist(playlistId: String): AppResult<Unit> {
        val next = playlistsFlow.value.filterNot { it.id == playlistId }
        playlistsFlow.value = next
        saveList("musify_ios_playlists", next)
        return AppResult.Success(Unit)
    }

    override suspend fun addTrackToPlaylist(playlistId: String, track: Track): AppResult<Unit> {
        val next = playlistsFlow.value.map { pl ->
            if (pl.id == playlistId && pl.tracks.none { it.id == track.id }) {
                val updatedTracks = pl.tracks + track
                pl.copy(
                    tracks = updatedTracks,
                    trackCount = updatedTracks.size,
                    trackArtworkUrls = updatedTracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)
                )
            } else pl
        }
        playlistsFlow.value = next
        saveList("musify_ios_playlists", next)
        return AppResult.Success(Unit)
    }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String): AppResult<Unit> {
        val next = playlistsFlow.value.map { pl ->
            if (pl.id == playlistId) {
                val updatedTracks = pl.tracks.filterNot { it.id == trackId }
                pl.copy(
                    tracks = updatedTracks,
                    trackCount = updatedTracks.size,
                    trackArtworkUrls = updatedTracks.mapNotNull { it.artwork.bestForThumbnail() }.distinct().take(4)
                )
            } else pl
        }
        playlistsFlow.value = next
        saveList("musify_ios_playlists", next)
        return AppResult.Success(Unit)
    }

    override suspend fun reorderPlaylistTracks(playlistId: String, fromIndex: Int, toIndex: Int): AppResult<Unit> {
        val next = playlistsFlow.value.map { pl ->
            if (pl.id == playlistId && fromIndex in pl.tracks.indices && toIndex in pl.tracks.indices) {
                val list = pl.tracks.toMutableList()
                val item = list.removeAt(fromIndex)
                list.add(toIndex, item)
                pl.copy(tracks = list)
            } else pl
        }
        playlistsFlow.value = next
        saveList("musify_ios_playlists", next)
        return AppResult.Success(Unit)
    }

    override suspend fun getPlaylistById(playlistId: String): Playlist? =
        playlistsFlow.value.firstOrNull { it.id == playlistId }

    override suspend fun toggleFollowArtist(artist: Artist): Boolean {
        val current = artistsFlow.value.toMutableList()
        val removed = current.removeAll { it.id == artist.id }
        if (!removed) current.add(0, artist)
        artistsFlow.value = current
        saveList("musify_ios_artists", current)
        return !removed
    }

    override suspend fun toggleSaveAlbum(album: Album): Boolean {
        val current = albumsFlow.value.toMutableList()
        val removed = current.removeAll { it.id == album.id }
        if (!removed) current.add(0, album)
        albumsFlow.value = current
        saveList("musify_ios_albums", current)
        return !removed
    }

    override suspend fun recordSearchQuery(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val next = (listOf(clean) + searchFlow.value.filterNot { it.equals(clean, ignoreCase = true) }).take(20)
        searchFlow.value = next
        saveList("musify_ios_search", next)
    }

    override suspend fun removeSearchQuery(query: String) {
        val next = searchFlow.value.filterNot { it.equals(query, ignoreCase = true) }
        searchFlow.value = next
        saveList("musify_ios_search", next)
    }

    override suspend fun clearSearchHistory() {
        searchFlow.value = emptyList()
        defaults.removeObjectForKey("musify_ios_search")
    }

    private inline fun <reified T> loadList(key: String): List<T> {
        val raw = defaults.stringForKey(key) ?: return emptyList()
        return runCatching { MusifyJson.decodeFromString<List<T>>(raw) }.getOrElse { emptyList() }
    }

    private inline fun <reified T> saveList(key: String, list: List<T>) {
        defaults.setObject(MusifyJson.encodeToString(list), forKey = key)
    }
}
