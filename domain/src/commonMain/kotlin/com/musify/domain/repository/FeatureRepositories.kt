package com.musify.domain.repository

import com.musify.core.result.AppResult
import com.musify.domain.model.ListenTogetherClientState
import com.musify.domain.model.ListenTogetherPlaybackActionType
import com.musify.domain.model.SpotifyAuthState
import com.musify.domain.model.SpotifyImportProgress
import com.musify.domain.model.SpotifyImportSummary
import com.musify.domain.model.SpotifyPlaylistSummary
import com.musify.domain.model.SpotifyTrackMatch
import com.musify.domain.model.SyncTrackRef
import com.musify.domain.model.Track
import kotlinx.coroutines.flow.StateFlow

/**
 * Official Spotify OAuth 2.0 PKCE playlist import contract.
 * Imports metadata only and resolves matched playable tracks via Musify's authorized providers.
 */
interface SpotifyImportRepository {
    val authState: StateFlow<SpotifyAuthState>

    fun isConfigured(): Boolean
    suspend fun restoreSession()
    suspend fun beginAuthorizationUrl(): AppResult<String>
    suspend fun handleAuthCallback(code: String?, state: String?, error: String?): AppResult<Unit>
    suspend fun disconnect()

    suspend fun loadUserPlaylists(): AppResult<List<SpotifyPlaylistSummary>>
    suspend fun previewAndMatchPlaylist(
        playlist: SpotifyPlaylistSummary,
        onProgress: (SpotifyImportProgress) -> Unit = {}
    ): AppResult<List<SpotifyTrackMatch>>

    suspend fun retryUnmatchedTrack(match: SpotifyTrackMatch): SpotifyTrackMatch
    suspend fun commitPlaylist(
        playlist: SpotifyPlaylistSummary,
        matches: List<SpotifyTrackMatch>
    ): SpotifyImportSummary
}

/**
 * Real-time Listen Together WebSocket client contract backed by Musify's sync server.
 */
interface ListenTogetherClient {
    val state: StateFlow<ListenTogetherClientState>

    fun defaultServerUrl(): String
    suspend fun connect(serverUrl: String): AppResult<Unit> = AppResult.Success(Unit)
    suspend fun disconnect() {}
    suspend fun reconnectIfNeeded() {}
    suspend fun createRoom(
        serverUrl: String,
        displayName: String,
        isPrivate: Boolean,
        allowParticipantControl: Boolean,
        initialTrack: Track? = null,
        initialQueue: List<Track> = emptyList(),
        initialPositionMs: Long = 0L,
        isPlaying: Boolean = false
    ): AppResult<Unit>

    suspend fun joinRoom(
        serverUrl: String,
        roomCode: String,
        displayName: String
    ): AppResult<Unit>

    suspend fun leaveRoom()
    suspend fun approveJoin(requestId: String)
    suspend fun rejectJoin(requestId: String)
    suspend fun kickUser(userId: String)
    suspend fun transferHost(targetUserId: String)
    suspend fun updateRoomSettings(isPrivate: Boolean, allowParticipantControl: Boolean)
    suspend fun sendPlaybackAction(
        action: ListenTogetherPlaybackActionType,
        track: Track? = null,
        queue: List<Track>? = null,
        positionMs: Long? = null,
        isPlaying: Boolean? = null
    )
    suspend fun sendBufferReady(trackId: String)
    suspend fun requestSync()
    fun clearMessages()
    fun setExternalTrackCompatibilityWarning(message: String?)
    fun computeProjectedPositionMs(roomPositionMs: Long, serverTimestampMs: Long, isPlaying: Boolean): Long
    fun toSyncTrackRef(track: Track): SyncTrackRef
}
