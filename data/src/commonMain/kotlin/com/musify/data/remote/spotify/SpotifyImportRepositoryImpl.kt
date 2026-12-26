package com.musify.data.remote.spotify

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.time.currentTimeMillis
import com.musify.data.local.PendingSpotifyPkce
import com.musify.data.local.SpotifyTokenStore
import com.musify.domain.model.SpotifyAuthState
import com.musify.domain.model.SpotifyAuthStatus
import com.musify.domain.model.SpotifyImportProgress
import com.musify.domain.model.SpotifyImportSummary
import com.musify.domain.model.SpotifyPlaylistSummary
import com.musify.domain.model.SpotifyTokenBundle
import com.musify.domain.model.SpotifyTrackMatch
import com.musify.domain.repository.SpotifyImportRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Orchestrates official Spotify OAuth 2.0 PKCE authentication, automatic token refresh,
 * paginated metadata reads, and strict matching into local Musify playlists.
 */
class SpotifyImportRepositoryImpl(
    private val client: SpotifyPkceClient,
    private val importer: SpotifyPlaylistImporter,
    private val tokenStore: SpotifyTokenStore,
    private val clockMs: () -> Long = { currentTimeMillis() }
) : SpotifyImportRepository {

    private val _authState = MutableStateFlow(
        SpotifyAuthState(
            status = if (client.isConfigured()) SpotifyAuthStatus.DISCONNECTED else SpotifyAuthStatus.NOT_CONFIGURED
        )
    )
    override val authState: StateFlow<SpotifyAuthState> = _authState.asStateFlow()

    override fun isConfigured(): Boolean = client.isConfigured()

    override suspend fun restoreSession() {
        if (!client.isConfigured()) {
            _authState.value = SpotifyAuthState(status = SpotifyAuthStatus.NOT_CONFIGURED)
            return
        }
        val stored = tokenStore.loadTokens()
        if (stored == null) {
            _authState.value = SpotifyAuthState(status = SpotifyAuthStatus.DISCONNECTED)
            return
        }
        if (stored.isExpired(clockMs())) {
            when (val refreshed = client.refreshAccessToken(stored)) {
                is AppResult.Success -> {
                    tokenStore.saveTokens(refreshed.data)
                    _authState.value = SpotifyAuthState(
                        status = SpotifyAuthStatus.CONNECTED,
                        userDisplayName = refreshed.data.userDisplayName
                    )
                }
                is AppResult.Error -> {
                    tokenStore.clearTokens()
                    _authState.value = SpotifyAuthState(
                        status = SpotifyAuthStatus.DISCONNECTED,
                        errorMessage = "Previous Spotify session expired. Connect again to import playlists."
                    )
                }
            }
        } else {
            _authState.value = SpotifyAuthState(
                status = SpotifyAuthStatus.CONNECTED,
                userDisplayName = stored.userDisplayName
            )
        }
    }

    override suspend fun beginAuthorizationUrl(): AppResult<String> {
        if (!client.isConfigured()) {
            _authState.value = SpotifyAuthState(status = SpotifyAuthStatus.NOT_CONFIGURED)
            return AppResult.Error(
                AppError.Unauthorized(
                    "Spotify Client ID is not configured. Add SPOTIFY_CLIENT_ID to local.properties and rebuild."
                )
            )
        }
        val challenge = SpotifyPkceGenerator.create()
        tokenStore.savePendingPkce(
            PendingSpotifyPkce(
                codeVerifier = challenge.codeVerifier,
                state = challenge.state,
                createdAtMs = clockMs()
            )
        )
        _authState.value = _authState.value.copy(
            status = SpotifyAuthStatus.AUTHENTICATING,
            errorMessage = null
        )
        return AppResult.Success(client.buildAuthorizeUrl(challenge))
    }

    override suspend fun handleAuthCallback(
        code: String?,
        state: String?,
        error: String?
    ): AppResult<Unit> {
        val pending = tokenStore.loadPendingPkce()
        tokenStore.savePendingPkce(null)

        if (!error.isNullOrBlank()) {
            val msg = "Spotify authorization cancelled or denied ($error)."
            _authState.value = SpotifyAuthState(status = SpotifyAuthStatus.ERROR, errorMessage = msg)
            return AppResult.Error(AppError.Unauthorized(msg))
        }
        if (pending == null || clockMs() - pending.createdAtMs > PKCE_MAX_AGE_MS) {
            val msg = "Authorization session expired. Please tap Connect Spotify again."
            _authState.value = SpotifyAuthState(status = SpotifyAuthStatus.ERROR, errorMessage = msg)
            return AppResult.Error(AppError.Unauthorized(msg))
        }
        if (state.isNullOrBlank() || state != pending.state) {
            val msg = "Spotify OAuth state mismatch — request rejected for security."
            _authState.value = SpotifyAuthState(status = SpotifyAuthStatus.ERROR, errorMessage = msg)
            return AppResult.Error(AppError.Unauthorized(msg))
        }
        val authCode = code?.takeIf { it.isNotBlank() }
            ?: run {
                val msg = "Missing authorization code from Spotify."
                _authState.value = SpotifyAuthState(status = SpotifyAuthStatus.ERROR, errorMessage = msg)
                return AppResult.Error(AppError.Unauthorized(msg))
            }

        return when (val exchanged = client.exchangeAuthorizationCode(authCode, pending.codeVerifier)) {
            is AppResult.Success -> {
                tokenStore.saveTokens(exchanged.data)
                _authState.value = SpotifyAuthState(
                    status = SpotifyAuthStatus.CONNECTED,
                    userDisplayName = exchanged.data.userDisplayName
                )
                AppResult.Success(Unit)
            }
            is AppResult.Error -> {
                _authState.value = SpotifyAuthState(
                    status = SpotifyAuthStatus.ERROR,
                    errorMessage = exchanged.error.message
                )
                exchanged
            }
        }
    }

    override suspend fun disconnect() {
        tokenStore.clearTokens()
        _authState.value = SpotifyAuthState(
            status = if (client.isConfigured()) SpotifyAuthStatus.DISCONNECTED else SpotifyAuthStatus.NOT_CONFIGURED
        )
    }

    override suspend fun loadUserPlaylists(): AppResult<List<SpotifyPlaylistSummary>> {
        return withValidToken { token ->
            client.fetchAllUserPlaylists(token.accessToken)
        }
    }

    override suspend fun previewAndMatchPlaylist(
        playlist: SpotifyPlaylistSummary,
        onProgress: (SpotifyImportProgress) -> Unit
    ): AppResult<List<SpotifyTrackMatch>> {
        val tracksResult = withValidToken { token ->
            client.fetchAllPlaylistTracks(token.accessToken, playlist.id)
        }
        return when (tracksResult) {
            is AppResult.Success -> {
                val matched = importer.matchPlaylistTracks(
                    playlistName = playlist.name,
                    sourceTracks = tracksResult.data,
                    onProgress = onProgress
                )
                AppResult.Success(matched)
            }
            is AppResult.Error -> tracksResult
        }
    }

    override suspend fun retryUnmatchedTrack(match: SpotifyTrackMatch): SpotifyTrackMatch =
        importer.matchSingleTrack(match.sourceTrack)

    override suspend fun commitPlaylist(
        playlist: SpotifyPlaylistSummary,
        matches: List<SpotifyTrackMatch>
    ): SpotifyImportSummary = importer.commitImportedPlaylist(playlist, matches)

    private suspend fun <T> withValidToken(
        block: suspend (SpotifyTokenBundle) -> AppResult<T>
    ): AppResult<T> {
        var token = tokenStore.loadTokens()
            ?: run {
                _authState.value = SpotifyAuthState(
                    status = if (client.isConfigured()) SpotifyAuthStatus.DISCONNECTED else SpotifyAuthStatus.NOT_CONFIGURED
                )
                return AppResult.Error(AppError.Unauthorized("Connect your Spotify account first."))
            }

        if (token.isExpired(clockMs())) {
            token = when (val refreshed = client.refreshAccessToken(token)) {
                is AppResult.Success -> {
                    tokenStore.saveTokens(refreshed.data)
                    refreshed.data
                }
                is AppResult.Error -> {
                    tokenStore.clearTokens()
                    _authState.value = SpotifyAuthState(
                        status = SpotifyAuthStatus.DISCONNECTED,
                        errorMessage = refreshed.error.message
                    )
                    return refreshed
                }
            }
        }

        val first = block(token)
        if (first is AppResult.Error && first.error is AppError.Unauthorized) {
            // Try one silent refresh on 401 before disconnecting
            val refreshed = client.refreshAccessToken(token)
            if (refreshed is AppResult.Success) {
                tokenStore.saveTokens(refreshed.data)
                return block(refreshed.data)
            }
            tokenStore.clearTokens()
            _authState.value = SpotifyAuthState(
                status = SpotifyAuthStatus.DISCONNECTED,
                errorMessage = "Spotify authorization expired. Please reconnect."
            )
        }
        return first
    }

    private companion object {
        const val PKCE_MAX_AGE_MS = 10 * 60_000L
    }
}
