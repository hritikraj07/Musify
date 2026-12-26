package com.musify.platform.android.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.musify.data.local.PendingSpotifyPkce
import com.musify.data.local.SpotifyTokenStore
import com.musify.data.remote.MusifyJson
import com.musify.domain.model.SpotifyTokenBundle
import kotlinx.coroutines.flow.first

private val Context.spotifySecureDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "musify_spotify_secure"
)

/**
 * Encrypts Spotify OAuth PKCE access/refresh tokens and ephemeral PKCE verifiers
 * using Android Keystore AES-256-GCM before persisting in an isolated DataStore.
 */
class AndroidSpotifyTokenStore(
    private val context: Context
) : SpotifyTokenStore {

    private val tokensKey = stringPreferencesKey("spotify_tokens_enc_v1")
    private val pkceKey = stringPreferencesKey("spotify_pending_pkce_enc_v1")

    override suspend fun loadTokens(): SpotifyTokenBundle? {
        val raw = context.spotifySecureDataStore.data.first()[tokensKey] ?: return null
        val plain = MusifyKeystoreCipher.decryptOrNull(raw) ?: return null
        return runCatching { MusifyJson.decodeFromString<SpotifyTokenBundle>(plain) }.getOrNull()
    }

    override suspend fun saveTokens(bundle: SpotifyTokenBundle) {
        val sealed = MusifyKeystoreCipher.encrypt(MusifyJson.encodeToString(bundle))
        context.spotifySecureDataStore.edit { prefs ->
            prefs[tokensKey] = sealed
        }
    }

    override suspend fun clearTokens() {
        context.spotifySecureDataStore.edit { prefs ->
            prefs.remove(tokensKey)
            prefs.remove(pkceKey)
        }
    }

    override suspend fun savePendingPkce(pending: PendingSpotifyPkce?) {
        context.spotifySecureDataStore.edit { prefs ->
            if (pending == null) {
                prefs.remove(pkceKey)
            } else {
                prefs[pkceKey] = MusifyKeystoreCipher.encrypt(MusifyJson.encodeToString(pending))
            }
        }
    }

    override suspend fun loadPendingPkce(): PendingSpotifyPkce? {
        val raw = context.spotifySecureDataStore.data.first()[pkceKey] ?: return null
        val plain = MusifyKeystoreCipher.decryptOrNull(raw) ?: return null
        return runCatching { MusifyJson.decodeFromString<PendingSpotifyPkce>(plain) }.getOrNull()
    }
}
