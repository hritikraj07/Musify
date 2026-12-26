package com.musify.feature.settings

import com.musify.core.result.AppResult
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.ListenTogetherClientState
import com.musify.domain.model.ListenTogetherPlaybackActionType
import com.musify.domain.model.ListenTogetherRoomState
import com.musify.domain.model.PlaybackStatus
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.SyncTrackRef
import com.musify.domain.model.Track
import com.musify.domain.model.TrackSourceType
import com.musify.domain.repository.AccountAndEntitlementRepository
import com.musify.domain.repository.ListenTogetherClient
import com.musify.domain.repository.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs

data class ListenTogetherUiState(
    val clientState: ListenTogetherClientState = ListenTogetherClientState(),
    val serverUrlInput: String = "",
    val displayNameInput: String = "",
    val roomCodeInput: String = "",
    val isPrivateRoom: Boolean = true,
    val allowParticipantControl: Boolean = false,
    val localErrorMessage: String? = null
)

/**
 * Bridges real-time Listen Together WebSocket room state with Musify's native [PlaybackController].
 * Verifies stream compatibility before syncing remote tracks and avoids applying echo updates.
 */
class ListenTogetherViewModel(
    private val client: ListenTogetherClient,
    private val playbackController: PlaybackController,
    private val accountRepository: AccountAndEntitlementRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastAppliedSequence: Long = -1L
    private var lastBufferReadyTrackId: String? = null

    private val _uiState = MutableStateFlow(
        ListenTogetherUiState(
            clientState = client.state.value,
            serverUrlInput = client.defaultServerUrl(),
            displayNameInput = accountRepository.currentUser.value?.displayName.orEmpty()
        )
    )
    val uiState: StateFlow<ListenTogetherUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            client.state.collect { st ->
                _uiState.update { it.copy(clientState = st) }
                val room = st.room
                if (room != null && room.sequence != lastAppliedSequence) {
                    val prevSeq = lastAppliedSequence
                    lastAppliedSequence = room.sequence
                    if (!st.isHost || prevSeq == -1L) {
                        applyRemoteRoomState(st, room)
                    }
                }
                if (room == null) {
                    lastAppliedSequence = -1L
                    lastBufferReadyTrackId = null
                }
            }
        }
        scope.launch {
            accountRepository.currentUser.collect { user ->
                if (user != null && _uiState.value.displayNameInput.isBlank()) {
                    _uiState.update { it.copy(displayNameInput = user.displayName) }
                }
            }
        }
    }

    fun updateServerUrl(value: String) = _uiState.update { it.copy(serverUrlInput = value, localErrorMessage = null) }
    fun updateDisplayName(value: String) = _uiState.update { it.copy(displayNameInput = value, localErrorMessage = null) }
    fun updateRoomCode(value: String) = _uiState.update {
        it.copy(roomCodeInput = value.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(6), localErrorMessage = null)
    }
    fun setPrivateRoom(value: Boolean) = _uiState.update { it.copy(isPrivateRoom = value) }
    fun setAllowParticipantControl(value: Boolean) = _uiState.update { it.copy(allowParticipantControl = value) }

    fun applyDeepLinkRoomCode(code: String) {
        val cleaned = code.trim().uppercase().filter { it.isLetterOrDigit() }.take(6)
        if (cleaned.length == 6) {
            _uiState.update { it.copy(roomCodeInput = cleaned, localErrorMessage = null) }
        }
    }

    fun createRoom() {
        val snapshot = _uiState.value
        val pb = playbackController.playbackState.value
        scope.launch {
            _uiState.update { it.copy(localErrorMessage = null) }
            val res = client.createRoom(
                serverUrl = snapshot.serverUrlInput,
                displayName = snapshot.displayNameInput,
                isPrivate = snapshot.isPrivateRoom,
                allowParticipantControl = snapshot.allowParticipantControl,
                initialTrack = pb.currentTrack,
                initialQueue = pb.queue.map { it.track },
                initialPositionMs = pb.positionMs,
                isPlaying = pb.isPlaying
            )
            if (res is AppResult.Error) {
                _uiState.update { it.copy(localErrorMessage = res.error.message) }
            }
        }
    }

    fun joinRoom() {
        val snapshot = _uiState.value
        scope.launch {
            _uiState.update { it.copy(localErrorMessage = null) }
            val res = client.joinRoom(
                serverUrl = snapshot.serverUrlInput,
                roomCode = snapshot.roomCodeInput,
                displayName = snapshot.displayNameInput
            )
            if (res is AppResult.Error) {
                _uiState.update { it.copy(localErrorMessage = res.error.message) }
            }
        }
    }

    fun leaveRoom() {
        scope.launch { client.leaveRoom() }
    }

    fun approveJoin(requestId: String) {
        scope.launch { client.approveJoin(requestId) }
    }

    fun rejectJoin(requestId: String) {
        scope.launch { client.rejectJoin(requestId) }
    }

    fun kickUser(userId: String) {
        scope.launch { client.kickUser(userId) }
    }

    fun transferHost(targetUserId: String) {
        scope.launch { client.transferHost(targetUserId) }
    }

    fun toggleRoomPrivacy(isPrivate: Boolean) {
        val allow = _uiState.value.clientState.room?.allowParticipantControl ?: _uiState.value.allowParticipantControl
        scope.launch { client.updateRoomSettings(isPrivate = isPrivate, allowParticipantControl = allow) }
    }

    fun toggleParticipantControl(allow: Boolean) {
        val priv = _uiState.value.clientState.room?.isPrivate ?: _uiState.value.isPrivateRoom
        scope.launch { client.updateRoomSettings(isPrivate = priv, allowParticipantControl = allow) }
    }

    fun broadcastCurrentTrack() {
        val pb = playbackController.playbackState.value
        val cur = pb.currentTrack ?: return
        scope.launch {
            client.sendPlaybackAction(
                action = ListenTogetherPlaybackActionType.CHANGE_TRACK,
                track = cur,
                queue = pb.queue.map { it.track },
                positionMs = pb.positionMs,
                isPlaying = pb.isPlaying
            )
        }
    }

    fun broadcastPlayPause() {
        val pb = playbackController.playbackState.value
        val action = if (pb.isPlaying) {
            ListenTogetherPlaybackActionType.PAUSE
        } else {
            ListenTogetherPlaybackActionType.PLAY
        }
        scope.launch {
            playbackController.togglePlayPause()
            client.sendPlaybackAction(
                action = action,
                positionMs = pb.positionMs,
                isPlaying = !pb.isPlaying
            )
        }
    }

    fun broadcastSeek(positionMs: Long) {
        scope.launch {
            playbackController.seekTo(positionMs)
            client.sendPlaybackAction(
                action = ListenTogetherPlaybackActionType.SEEK,
                positionMs = positionMs
            )
        }
    }

    fun requestResync() {
        scope.launch { client.requestSync() }
    }

    fun clearMessages() {
        _uiState.update { it.copy(localErrorMessage = null) }
        client.clearMessages()
    }

    private suspend fun applyRemoteRoomState(st: ListenTogetherClientState, room: ListenTogetherRoomState) {
        val remoteTrack = room.currentTrack ?: return
        val streamUrl = remoteTrack.streamUrl
        // Playback compatibility check: never pretend a local-only or non-streamable track plays remotely.
        if (streamUrl.isNullOrBlank() || (!streamUrl.startsWith("https://") && !streamUrl.startsWith("http://"))) {
            client.setExternalTrackCompatibilityWarning(
                "\"${remoteTrack.title}\" is not available as a shared HTTPS stream (local-only or incompatible source)."
            )
            return
        }
        client.setExternalTrackCompatibilityWarning(null)

        val pb = playbackController.playbackState.value
        val projectedPos = client.computeProjectedPositionMs(room.positionMs, room.serverTimestampMs, room.isPlaying)

        if (pb.currentTrack?.id != remoteTrack.id) {
            val mapped = remoteTrack.toTrack()
            playbackController.playTrack(mapped, listOf(mapped))
            if (projectedPos > 1_500L) {
                playbackController.seekTo(projectedPos)
            }
            if (!room.isPlaying || room.waitingForBufferUserIds.isNotEmpty()) {
                playbackController.pause()
            }
            if (room.waitingForBufferUserIds.contains(st.selfUserId) && lastBufferReadyTrackId != remoteTrack.id) {
                lastBufferReadyTrackId = remoteTrack.id
                client.sendBufferReady(remoteTrack.id)
            }
        } else {
            val driftMs = abs(pb.positionMs - projectedPos)
            if (driftMs > SYNC_DRIFT_THRESHOLD_MS) {
                playbackController.seekTo(projectedPos)
            }
            if (room.waitingForBufferUserIds.contains(st.selfUserId) && lastBufferReadyTrackId != remoteTrack.id) {
                lastBufferReadyTrackId = remoteTrack.id
                client.sendBufferReady(remoteTrack.id)
            }
            val shouldPlay = room.isPlaying && room.waitingForBufferUserIds.isEmpty()
            if (shouldPlay && pb.status != PlaybackStatus.PLAYING && pb.status != PlaybackStatus.BUFFERING) {
                playbackController.togglePlayPause()
            } else if (!shouldPlay && pb.isPlaying) {
                playbackController.pause()
            }
        }
    }

    private fun SyncTrackRef.toTrack(): Track {
        val mappedProvider = runCatching { ProviderSource.valueOf(provider) }.getOrDefault(ProviderSource.CUSTOM_CATALOG)
        return Track(
            id = id,
            providerId = id,
            provider = mappedProvider,
            title = title,
            displayTitle = title,
            artistId = "sync_${artistName.lowercase().replace(Regex("[^a-z0-9]"), "_").take(32)}",
            artistName = artistName,
            albumName = albumName,
            durationMs = durationMs,
            fullDurationMs = durationMs.takeIf { !isPreviewOnly && it > 0L },
            artwork = ArtworkUrls(small = artworkUrl, medium = artworkUrl, large = artworkUrl),
            streamUrl = streamUrl,
            isPreviewOnly = isPreviewOnly,
            sourceType = TrackSourceType.STREAMING
        )
    }

    private companion object {
        const val SYNC_DRIFT_THRESHOLD_MS = 1_500L
    }
}
