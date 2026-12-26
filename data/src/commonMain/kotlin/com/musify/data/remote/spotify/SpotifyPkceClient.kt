package com.musify.data.remote.spotify

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.core.security.PlatformSecureRandom
import com.musify.core.security.Sha256
import com.musify.core.time.currentTimeMillis
import com.musify.data.remote.MusifyJson
import com.musify.domain.model.SpotifyPlaylistSummary
import com.musify.domain.model.SpotifyTokenBundle
import com.musify.domain.model.SpotifyTrackItem
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLQueryComponent
import io.ktor.http.parameters
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class SpotifyPkceChallenge(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String
)

/**
 * Pure Kotlin/KMP RFC 7636 PKCE helper using Musify's existing SHA-256 & secure random primitives.
 * Never embeds or requires a Spotify client secret.
 */
object SpotifyPkceGenerator {
    private const val BASE64_URL_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun create(): SpotifyPkceChallenge {
        // 64 hex chars = 32 random bytes; base64url encoded stays within RFC 7636 43..128 chars.
        val verifier = PlatformSecureRandom.nextHexBytes(32)
        val challenge = base64UrlNoPadding(Sha256.digest(verifier.encodeToByteArray()))
        val state = PlatformSecureRandom.nextHexBytes(16)
        return SpotifyPkceChallenge(
            codeVerifier = verifier,
            codeChallenge = challenge,
            state = state
        )
    }

    fun base64UrlNoPadding(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val hasB1 = i + 1 < bytes.size
            val hasB2 = i + 2 < bytes.size
            val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(BASE64_URL_CHARS[b0 ushr 2])
            sb.append(BASE64_URL_CHARS[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (hasB1) sb.append(BASE64_URL_CHARS[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            if (hasB2) sb.append(BASE64_URL_CHARS[b2 and 0x3F])
            i += 3
        }
        return sb.toString()
    }
}

@Serializable
private data class SpotifyTokenResponseDto(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("token_type") val tokenType: String = "",
    val scope: String = "",
    @SerialName("expires_in") val expiresIn: Long = 3600L,
    @SerialName("refresh_token") val refreshToken: String? = null
)

@Serializable
private data class SpotifyProfileDto(
    @SerialName("display_name") val displayName: String? = null,
    val id: String = ""
)

@Serializable
private data class SpotifyPlaylistsPageDto(
    val items: List<SpotifyPlaylistDto> = emptyList(),
    val next: String? = null,
    val total: Int = 0
)

@Serializable
private data class SpotifyPlaylistDto(
    val id: String = "",
    val name: String = "",
    val description: String? = null,
    val owner: SpotifyOwnerDto? = null,
    val images: List<SpotifyImageDto> = emptyList(),
    val tracks: SpotifyTracksRefDto? = null
)

@Serializable
private data class SpotifyOwnerDto(@SerialName("display_name") val displayName: String? = null)

@Serializable
private data class SpotifyImageDto(val url: String = "", val width: Int? = null, val height: Int? = null)

@Serializable
private data class SpotifyTracksRefDto(val total: Int = 0)

@Serializable
private data class SpotifyPlaylistTracksPageDto(
    val items: List<SpotifyPlaylistTrackEntryDto> = emptyList(),
    val next: String? = null,
    val total: Int = 0
)

@Serializable
private data class SpotifyPlaylistTrackEntryDto(
    val track: SpotifyTrackDto? = null,
    @SerialName("is_local") val isLocal: Boolean = false
)

@Serializable
private data class SpotifyTrackDto(
    val id: String? = null,
    val name: String? = null,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    val artists: List<SpotifyArtistDto> = emptyList(),
    val album: SpotifyAlbumDto? = null,
    @SerialName("external_ids") val externalIds: SpotifyExternalIdsDto? = null,
    @SerialName("is_local") val isLocal: Boolean = false
)

@Serializable
private data class SpotifyArtistDto(val name: String = "")

@Serializable
private data class SpotifyAlbumDto(
    val name: String? = null,
    val images: List<SpotifyImageDto> = emptyList()
)

@Serializable
private data class SpotifyExternalIdsDto(val isrc: String? = null)

/**
 * Official Spotify Web API client using Authorization Code with PKCE.
 * Only imports playlist & track metadata — never downloads or streams Spotify audio.
 */
class SpotifyPkceClient(
    private val httpClient: HttpClient,
    private val clientIdProvider: () -> String,
    private val clockMs: () -> Long = { currentTimeMillis() },
    private val accountsBaseUrl: String = "https://accounts.spotify.com",
    private val apiBaseUrl: String = "https://api.spotify.com/v1",
    val redirectUri: String = DEFAULT_REDIRECT_URI
) {
    fun isConfigured(): Boolean = clientIdProvider().trim().isNotEmpty()

    fun buildAuthorizeUrl(challenge: SpotifyPkceChallenge): String {
        val cid = clientIdProvider().trim()
        val scope = "playlist-read-private playlist-read-collaborative"
        return "$accountsBaseUrl/authorize" +
            "?client_id=${cid.encodeURLQueryComponent()}" +
            "&response_type=code" +
            "&redirect_uri=${redirectUri.encodeURLQueryComponent()}" +
            "&code_challenge_method=S256" +
            "&code_challenge=${challenge.codeChallenge.encodeURLQueryComponent()}" +
            "&state=${challenge.state.encodeURLQueryComponent()}" +
            "&scope=${scope.encodeURLQueryComponent()}"
    }

    suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String
    ): AppResult<SpotifyTokenBundle> {
        val cid = clientIdProvider().trim()
        if (cid.isEmpty()) {
            return AppResult.Error(AppError.Unauthorized("SPOTIFY_CLIENT_ID is not configured."))
        }
        return try {
            val res = httpClient.submitForm(
                url = "$accountsBaseUrl/api/token",
                formParameters = parameters {
                    append("grant_type", "authorization_code")
                    append("code", code)
                    append("redirect_uri", redirectUri)
                    append("client_id", cid)
                    append("code_verifier", codeVerifier)
                }
            )
            if (res.status != HttpStatusCode.OK) {
                return AppResult.Error(AppError.Unauthorized("Spotify rejected authorization (HTTP ${res.status.value})."))
            }
            val dto = MusifyJson.decodeFromString<SpotifyTokenResponseDto>(res.bodyAsText())
            if (dto.accessToken.isBlank()) {
                return AppResult.Error(AppError.Unauthorized("Spotify returned an empty access token."))
            }
            val displayName = fetchUserDisplayName(dto.accessToken)
            AppResult.Success(
                SpotifyTokenBundle(
                    accessToken = dto.accessToken,
                    refreshToken = dto.refreshToken,
                    expiresAtMs = clockMs() + dto.expiresIn * 1000L,
                    scope = dto.scope,
                    userDisplayName = displayName
                )
            )
        } catch (e: Throwable) {
            AppResult.Error(AppError.NetworkUnavailable("Could not reach Spotify OAuth: ${e.message ?: "network error"}"))
        }
    }

    suspend fun refreshAccessToken(current: SpotifyTokenBundle): AppResult<SpotifyTokenBundle> {
        val cid = clientIdProvider().trim()
        val refresh = current.refreshToken?.takeIf { it.isNotBlank() }
            ?: return AppResult.Error(AppError.Unauthorized("Spotify session expired. Please reconnect."))
        if (cid.isEmpty()) {
            return AppResult.Error(AppError.Unauthorized("SPOTIFY_CLIENT_ID is not configured."))
        }
        return try {
            val res = httpClient.submitForm(
                url = "$accountsBaseUrl/api/token",
                formParameters = parameters {
                    append("grant_type", "refresh_token")
                    append("refresh_token", refresh)
                    append("client_id", cid)
                }
            )
            if (res.status != HttpStatusCode.OK) {
                return AppResult.Error(AppError.Unauthorized("Spotify session expired (HTTP ${res.status.value}). Please sign in again."))
            }
            val dto = MusifyJson.decodeFromString<SpotifyTokenResponseDto>(res.bodyAsText())
            AppResult.Success(
                SpotifyTokenBundle(
                    accessToken = dto.accessToken,
                    refreshToken = dto.refreshToken ?: refresh,
                    expiresAtMs = clockMs() + dto.expiresIn * 1000L,
                    scope = dto.scope.ifBlank { current.scope },
                    userDisplayName = current.userDisplayName
                )
            )
        } catch (e: Throwable) {
            AppResult.Error(AppError.NetworkUnavailable("Failed to refresh Spotify session: ${e.message ?: "network error"}"))
        }
    }

    suspend fun fetchAllUserPlaylists(accessToken: String): AppResult<List<SpotifyPlaylistSummary>> {
        val collected = mutableListOf<SpotifyPlaylistSummary>()
        var nextUrl: String? = "$apiBaseUrl/me/playlists?limit=50&offset=0"
        var guard = 0
        return try {
            while (nextUrl != null && guard < MAX_PAGES) {
                guard++
                val res = httpClient.get(nextUrl) {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                }
                when (res.status) {
                    HttpStatusCode.Unauthorized ->
                        return AppResult.Error(AppError.Unauthorized("Spotify token expired or revoked."))
                    HttpStatusCode.Forbidden ->
                        return AppResult.Error(AppError.Unauthorized("Missing Spotify playlist read permissions."))
                    HttpStatusCode.TooManyRequests ->
                        return AppResult.Error(AppError.RateLimited("Spotify"))
                    !in listOf(HttpStatusCode.OK) ->
                        return AppResult.Error(AppError.ProviderUnavailable("Spotify", "Spotify returned HTTP ${res.status.value}"))
                    else -> Unit
                }
                val page = MusifyJson.decodeFromString<SpotifyPlaylistsPageDto>(res.bodyAsText())
                page.items.filter { it.id.isNotBlank() }.forEach { dto ->
                    collected += SpotifyPlaylistSummary(
                        id = dto.id,
                        name = dto.name.ifBlank { "Untitled Playlist" },
                        description = dto.description?.takeIf { it.isNotBlank() },
                        ownerName = dto.owner?.displayName,
                        imageUrl = dto.images.firstOrNull { (it.width ?: 0) in 200..640 }?.url
                            ?: dto.images.firstOrNull()?.url,
                        trackCount = dto.tracks?.total ?: 0
                    )
                }
                nextUrl = page.next?.takeIf { it.startsWith("https://") }
            }
            AppResult.Success(collected)
        } catch (e: Throwable) {
            AppResult.Error(AppError.NetworkUnavailable("Failed to load Spotify playlists: ${e.message ?: "network error"}"))
        }
    }

    suspend fun fetchAllPlaylistTracks(
        accessToken: String,
        playlistId: String
    ): AppResult<List<SpotifyTrackItem>> {
        val collected = mutableListOf<SpotifyTrackItem>()
        var nextUrl: String? = "$apiBaseUrl/playlists/$playlistId/tracks?limit=100&offset=0"
        var guard = 0
        var order = 0
        return try {
            while (nextUrl != null && guard < MAX_PAGES) {
                guard++
                val res = httpClient.get(nextUrl) {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    if (guard == 1) {
                        parameter(
                            "fields",
                            "next,total,items(is_local,track(id,name,duration_ms,is_local,artists(name),album(name,images(url,width,height)),external_ids(isrc)))"
                        )
                    }
                }
                when (res.status) {
                    HttpStatusCode.Unauthorized ->
                        return AppResult.Error(AppError.Unauthorized("Spotify token expired or revoked."))
                    HttpStatusCode.Forbidden ->
                        return AppResult.Error(AppError.Unauthorized("You do not have access to this Spotify playlist."))
                    HttpStatusCode.NotFound ->
                        return AppResult.Error(AppError.NotFound("Spotify playlist not found."))
                    HttpStatusCode.TooManyRequests ->
                        return AppResult.Error(AppError.RateLimited("Spotify"))
                    !in listOf(HttpStatusCode.OK) ->
                        return AppResult.Error(AppError.ProviderUnavailable("Spotify", "Spotify returned HTTP ${res.status.value}"))
                    else -> Unit
                }
                val page = MusifyJson.decodeFromString<SpotifyPlaylistTracksPageDto>(res.bodyAsText())
                for (entry in page.items) {
                    val t = entry.track ?: continue
                    val title = t.name?.trim().orEmpty()
                    if (title.isBlank()) continue
                    val art = t.album?.images?.firstOrNull { (it.width ?: 0) in 200..640 }?.url
                        ?: t.album?.images?.firstOrNull()?.url
                    collected += SpotifyTrackItem(
                        spotifyId = t.id?.takeIf { it.isNotBlank() } ?: "local_$order",
                        title = title,
                        artists = t.artists.map { it.name.trim() }.filter { it.isNotBlank() },
                        albumName = t.album?.name?.takeIf { it.isNotBlank() },
                        durationMs = t.durationMs.coerceAtLeast(0L),
                        isrc = t.externalIds?.isrc?.takeIf { it.isNotBlank() },
                        artworkUrl = art,
                        orderIndex = order++
                    )
                }
                nextUrl = page.next?.takeIf { it.startsWith("https://") }
            }
            AppResult.Success(collected)
        } catch (e: Throwable) {
            AppResult.Error(AppError.NetworkUnavailable("Failed to load Spotify playlist tracks: ${e.message ?: "network error"}"))
        }
    }

    private suspend fun fetchUserDisplayName(accessToken: String): String? = runCatching {
        val res = httpClient.get("$apiBaseUrl/me") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
        }
        if (res.status == HttpStatusCode.OK) {
            MusifyJson.decodeFromString<SpotifyProfileDto>(res.bodyAsText()).displayName
        } else null
    }.getOrNull()

    companion object {
        const val DEFAULT_REDIRECT_URI = "musify://spotify-callback"
        private const val MAX_PAGES = 20
    }
}
