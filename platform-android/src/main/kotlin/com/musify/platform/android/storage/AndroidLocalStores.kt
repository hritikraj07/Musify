package com.musify.platform.android.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.musify.core.logging.MusifyLogger
import com.musify.data.local.CachedHomeData
import com.musify.data.local.CachedLyricsRecord
import com.musify.data.local.CatalogCacheStore
import com.musify.data.local.LocalAccountStore
import com.musify.data.local.LyricsCacheStore
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.local.StoredAccountRecord
import com.musify.data.remote.MusifyJson
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.AppSettings
import com.musify.domain.model.CacheStats
import com.musify.domain.model.SavedPlaybackSession
import com.musify.domain.model.SearchResults
import com.musify.domain.model.Track
import com.musify.platform.android.db.CatalogCacheEntity
import com.musify.platform.android.db.LyricsCacheEntity
import com.musify.platform.android.db.MusifyDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.musifyDataStore: DataStore<Preferences> by preferencesDataStore(name = "musify_prefs")

class RoomCatalogCacheStore(
    private val context: Context,
    private val db: MusifyDatabase
) : CatalogCacheStore {

    private val cacheDao = db.catalogCacheDao()
    private val searchHistoryDao = db.searchHistoryDao()

    override suspend fun getHomeCache(): CachedHomeData? {
        val entity = cacheDao.get(KEY_HOME) ?: return null
        return runCatching { MusifyJson.decodeFromString<CachedHomeData>(entity.payloadJson) }.getOrNull()
    }

    override suspend fun saveHomeCache(data: CachedHomeData) {
        cacheDao.put(
            CatalogCacheEntity(
                cacheKey = KEY_HOME,
                payloadJson = MusifyJson.encodeToString(data),
                cachedAtMs = data.cachedAtMs
            )
        )
    }

    override suspend fun getSearchCache(cacheKey: String): SearchResults? {
        val entity = cacheDao.get("search:$cacheKey") ?: return null
        val ageMs = System.currentTimeMillis() - entity.cachedAtMs
        if (ageMs > SEARCH_CACHE_MAX_AGE_MS) {
            return null
        }
        return runCatching {
            val dto = MusifyJson.decodeFromString<CachedSearchResultsDto>(entity.payloadJson)
            SearchResults(
                query = dto.query,
                tracks = dto.tracks,
                artists = dto.artists,
                albums = dto.albums,
                playlists = dto.playlists,
                hasMoreTracks = dto.hasMoreTracks,
                nextOffset = dto.nextOffset
            )
        }.getOrNull()
    }

    override suspend fun saveSearchCache(cacheKey: String, results: SearchResults) {
        val now = System.currentTimeMillis()
        // Never allow stale/transient preview-only search hits to overwrite previously cached full-track entries
        val existingFresh = getSearchCache(cacheKey)
        val mergedTracks = if (existingFresh != null && existingFresh.tracks.isNotEmpty()) {
            preserveVerifiedFullTracks(results.tracks, existingFresh.tracks)
        } else {
            results.tracks
        }
        val dto = CachedSearchResultsDto(
            query = results.query,
            tracks = mergedTracks,
            artists = results.artists,
            albums = results.albums,
            playlists = results.playlists,
            hasMoreTracks = results.hasMoreTracks,
            nextOffset = results.nextOffset
        )
        cacheDao.put(
            CatalogCacheEntity(
                cacheKey = "search:$cacheKey",
                payloadJson = MusifyJson.encodeToString(dto),
                cachedAtMs = now
            )
        )
        // Enforce bounded cache size and evict expired entries
        runCatching {
            cacheDao.pruneOlderThan(now - SEARCH_CACHE_MAX_AGE_MS)
            cacheDao.pruneToMaxEntries(MAX_CATALOG_CACHE_ENTRIES)
        }
    }

    private fun preserveVerifiedFullTracks(incoming: List<Track>, existing: List<Track>): List<Track> {
        val dedup = TrackDeduplicator()
        val existingFullByKey = existing
            .filter { !it.isPreviewOnly && it.provider.supportsFullStream && !it.streamUrl.isNullOrBlank() }
            .associateBy { dedup.canonicalKey(it) }
        if (existingFullByKey.isEmpty()) return incoming
        return incoming.map { track ->
            if (track.isPreviewOnly) {
                existingFullByKey[dedup.canonicalKey(track)] ?: track
            } else {
                track
            }
        }
    }

    override suspend fun clearCatalogAndArtworkCache(): Long {
        cacheDao.clearAll()
        val imageCacheDir = File(context.cacheDir, "image_cache")
        val clearedBytes = directorySizeBytes(imageCacheDir)
        imageCacheDir.deleteRecursively()
        return clearedBytes
    }

    override suspend fun getCacheStats(): CacheStats {
        val imageCacheDir = File(context.cacheDir, "image_cache")
        return CacheStats(
            catalogCacheEntries = cacheDao.count(),
            searchHistoryEntries = searchHistoryDao.count(),
            artworkDiskBytes = directorySizeBytes(imageCacheDir)
        )
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    @kotlinx.serialization.Serializable
    private data class CachedSearchResultsDto(
        val query: String,
        val tracks: List<Track> = emptyList(),
        val artists: List<com.musify.domain.model.Artist> = emptyList(),
        val albums: List<com.musify.domain.model.Album> = emptyList(),
        val playlists: List<com.musify.domain.model.Playlist> = emptyList(),
        val hasMoreTracks: Boolean = false,
        val nextOffset: Int = 0
    )

    private companion object {
        const val KEY_HOME = "home_feed_v1"
        const val SEARCH_CACHE_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
        const val MAX_CATALOG_CACHE_ENTRIES = 80
    }
}

class RoomLyricsCacheStore(
    private val db: MusifyDatabase
) : LyricsCacheStore {
    private val dao = db.lyricsCacheDao()

    override suspend fun getLyrics(cacheKey: String): CachedLyricsRecord? {
        val entity = dao.get(cacheKey) ?: return null
        return runCatching { MusifyJson.decodeFromString<CachedLyricsRecord>(entity.payloadJson) }.getOrNull()
    }

    override suspend fun saveLyrics(record: CachedLyricsRecord) {
        dao.put(
            LyricsCacheEntity(
                cacheKey = record.cacheKey,
                payloadJson = MusifyJson.encodeToString(record),
                cachedAtMs = record.cachedAtMs
            )
        )
        runCatching { dao.pruneToMaxEntries(MAX_LYRICS_CACHE_ENTRIES) }
    }

    override suspend fun clearLyricsCache() {
        dao.clearAll()
    }

    private companion object {
        const val MAX_LYRICS_CACHE_ENTRIES = 250
    }
}

class DataStorePlaybackSessionStore(
    private val context: Context
) : PlaybackSessionStore {
    private val sessionKey = stringPreferencesKey("saved_playback_session_v1")

    override suspend fun loadSession(): SavedPlaybackSession? {
        val prefs = context.musifyDataStore.data.first()
        val raw = prefs[sessionKey] ?: return null
        return runCatching { MusifyJson.decodeFromString<SavedPlaybackSession>(raw) }.getOrNull()
    }

    override suspend fun saveSession(session: SavedPlaybackSession) {
        val encoded = MusifyJson.encodeToString(session)
        context.musifyDataStore.edit { prefs ->
            prefs[sessionKey] = encoded
        }
    }

    override suspend fun clearSession() {
        context.musifyDataStore.edit { prefs ->
            prefs.remove(sessionKey)
        }
    }
}

class DataStoreSettingsStore(
    private val context: Context,
    private val defaultJamendoClientId: String = "",
    private val defaultAudiusApiKey: String = "",
    private val defaultMusixmatchApiKey: String = "",
    private val defaultYouLyPlusBaseUrl: String = "",
    private val defaultDiscogsToken: String = "",
    private val defaultYoutubeApiKey: String = ""
) : SettingsStore {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settingsKey = stringPreferencesKey("app_settings_v1")

    private val _settings = MutableStateFlow(
        AppSettings(
            jamendoClientId = defaultJamendoClientId,
            audiusApiKey = defaultAudiusApiKey,
            musixmatchApiKey = defaultMusixmatchApiKey,
            youlyPlusBaseUrl = defaultYouLyPlusBaseUrl,
            discogsToken = defaultDiscogsToken,
            youtubeApiKey = defaultYoutubeApiKey
        )
    )
    override val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    init {
        scope.launch {
            context.musifyDataStore.data.collect { prefs ->
                val raw = prefs[settingsKey]
                val decoded = if (raw != null) {
                    runCatching { MusifyJson.decodeFromString<AppSettings>(raw) }.getOrNull()
                } else {
                    null
                }
                val merged = (decoded ?: AppSettings()).let { s ->
                    s.copy(
                        jamendoClientId = s.jamendoClientId.ifBlank { defaultJamendoClientId },
                        audiusApiKey = s.audiusApiKey.ifBlank { defaultAudiusApiKey },
                        musixmatchApiKey = s.musixmatchApiKey.ifBlank { defaultMusixmatchApiKey },
                        youlyPlusBaseUrl = s.youlyPlusBaseUrl.ifBlank { defaultYouLyPlusBaseUrl },
                        discogsToken = s.discogsToken.ifBlank { defaultDiscogsToken },
                        youtubeApiKey = s.youtubeApiKey.ifBlank { defaultYoutubeApiKey }
                    )
                }
                _settings.value = merged
            }
        }
    }

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        val encoded = MusifyJson.encodeToString(updated)
        context.musifyDataStore.edit { prefs ->
            prefs[settingsKey] = encoded
        }
    }
}

/**
 * Hardware/Android-Keystore-backed AES-256-GCM encryption helper for local account records
 * and bearer session tokens. Never stores raw passwords or plaintext tokens on disk.
 */
internal object MusifyKeystoreCipher {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "musify_account_master_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH_BYTES = 12
    private const val TAG_LENGTH_BITS = 128
    private const val ENCRYPTED_PREFIX = "enc_v1:"

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    fun isEncrypted(value: String): Boolean = value.startsWith(ENCRYPTED_PREFIX)

    fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        iv.copyInto(combined, 0)
        ciphertext.copyInto(combined, iv.size)
        return ENCRYPTED_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decryptOrNull(stored: String): String? {
        if (!isEncrypted(stored)) return stored
        return runCatching {
            val combined = Base64.decode(stored.removePrefix(ENCRYPTED_PREFIX), Base64.NO_WRAP)
            if (combined.size <= IV_LENGTH_BYTES) return@runCatching null
            val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
            val ciphertext = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.onFailure {
            MusifyLogger.w("KeystoreStore", "Failed to decrypt local account payload; clearing unreadable state")
        }.getOrNull()
    }
}

/**
 * Encrypts local account records and session bearer tokens using Android Keystore AES-256-GCM
 * before persisting to Preferences DataStore (excluded from Auto Backup).
 * Seamlessly migrates existing legacy plaintext records on first read without losing user state.
 */
class KeystoreBackedAccountStore(
    private val context: Context
) : LocalAccountStore {

    private val accountsMapKey = stringPreferencesKey("accounts_map_v1")
    private val activeEmailKey = stringPreferencesKey("active_account_email_v1")
    private val sessionTokenKey = stringPreferencesKey("session_token_enc_v1")

    override suspend fun findAccountByEmail(email: String): StoredAccountRecord? {
        val map = loadAccountsMap()
        return map[email.trim().lowercase()]
    }

    override suspend fun saveAccount(record: StoredAccountRecord) {
        val current = loadAccountsMap().toMutableMap()
        current[record.email.trim().lowercase()] = record
        persistAccountsMap(current)
    }

    override suspend fun deleteAccount(accountId: String) {
        val key = accountId.trim().lowercase()
        val current = loadAccountsMap().toMutableMap()
        current.remove(key)
        persistAccountsMap(current)
    }

    override suspend fun getActiveAccountId(): String? {
        val raw = context.musifyDataStore.data.first()[activeEmailKey] ?: return null
        val decoded = MusifyKeystoreCipher.decryptOrNull(raw) ?: return null
        if (!MusifyKeystoreCipher.isEncrypted(raw)) {
            runCatching { setActiveAccountId(decoded) }
        }
        return decoded
    }

    override suspend fun setActiveAccountId(accountId: String?) {
        context.musifyDataStore.edit { prefs ->
            if (accountId == null) {
                prefs.remove(activeEmailKey)
            } else {
                prefs[activeEmailKey] = MusifyKeystoreCipher.encrypt(accountId)
            }
        }
    }

    override suspend fun saveSessionToken(token: String?) {
        context.musifyDataStore.edit { prefs ->
            if (token.isNullOrBlank()) {
                prefs.remove(sessionTokenKey)
            } else {
                prefs[sessionTokenKey] = MusifyKeystoreCipher.encrypt(token)
            }
        }
    }

    override suspend fun getSessionToken(): String? {
        val raw = context.musifyDataStore.data.first()[sessionTokenKey] ?: return null
        return MusifyKeystoreCipher.decryptOrNull(raw)
    }

    private suspend fun loadAccountsMap(): Map<String, StoredAccountRecord> {
        val raw = context.musifyDataStore.data.first()[accountsMapKey] ?: return emptyMap()
        val json = MusifyKeystoreCipher.decryptOrNull(raw) ?: return emptyMap()
        val decoded = runCatching { MusifyJson.decodeFromString<Map<String, StoredAccountRecord>>(json) }
            .getOrElse { emptyMap() }
        // Migrate legacy plaintext records transparently into AES-256-GCM ciphertext
        if (!MusifyKeystoreCipher.isEncrypted(raw) && decoded.isNotEmpty()) {
            runCatching { persistAccountsMap(decoded) }
        }
        return decoded
    }

    private suspend fun persistAccountsMap(map: Map<String, StoredAccountRecord>) {
        val encoded = MusifyJson.encodeToString(map)
        val sealed = MusifyKeystoreCipher.encrypt(encoded)
        context.musifyDataStore.edit { prefs ->
            prefs[accountsMapKey] = sealed
        }
    }
}
