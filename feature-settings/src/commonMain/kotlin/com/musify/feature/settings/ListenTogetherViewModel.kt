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
import com.musify.domain.repository.SettingsRepository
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
    val configuredServerUrl: String = "",
    val serverUrlInput: String = "",
    val isEditingServer: Boolean = true,
    val isConnectingServer: Boolean = false,
    val displayNameInput: String = "",
    val roomCodeInput: String = "",
    val isPrivateRoom: Boolean = true,
    val allowParticipantControl: Boolean = false,
    val localErrorMessage: String? = null
) {
    val requiresServerSetup: Boolean
        get() = configuredServerUrl.isBlank() || isEditingServer
}

/**
 * Bridges real-time Listen Together WebSocket room state with Musify's native [PlaybackController].
 * Persists user-configured server URLs via [SettingsRepository], verifies server connectivity
 * before saving, enforces monotonic sync sequence numbers, and prevents echo playback loops.
 */
class ListenTogetherViewModel(
    private val client: ListenTogetherClient,
    private val playbackController: PlaybackController,
    private val accountRepository: AccountAndEntitlementRepository,
    private val settingsRepository: SettingsRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastAppliedSequence: Long = -1L
    private var lastAppliedRoomCode: String? = null
    private var lastBufferReadyTrackId: String? = null
    private var isApplyingRemoteSync: Boolean = false

    private val initialUrl: String = (
        settingsRepository?.settings?.value?.listenTogetherServerUrl?.takeIf { it.isNotBlank() }
            ?: client.defaultServerUrl()
        ).trim()

    private val _uiState = MutableStateFlow(
        ListenTogetherUiState(
            clientState = client.state.value,
            configuredServerUrl = initialUrl,
            serverUrlInput = initialUrl,
            isEditingServer = initialUrl.isBlank(),
            displayNameInput = accountRepository.currentUser.value?.displayName.orEmpty()
        )
    )
    val uiState: StateFlow<ListenTogetherUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            client.state.collect { st ->
                _uiState.update { it.copy(clientState = st) }
                val room = st.room
                if (room != null) {
                    val isNewRoom = room.roomCode != lastAppliedRoomCode
                    if (isNewRoom || room.sequence > lastAppliedSequence) {
                        val prevSeq = if (isNewRoom) -1L else lastAppliedSequence
                        lastAppliedRoomCode = room.roomCode
                        lastAppliedSequence = room.sequence
                        if (!st.isHost || prevSeq == -1L) {
                            applyRemoteRoomState(st, room)
                        }
                    }
                } else {
                    lastAppliedRoomCode = null
                    lastAppliedSequence = -1L
                    lastBufferReadyTrackId = null
                }
            }
        }
        settingsRepository?.let { repo ->
            scope.launch {
                repo.settings.collect { settings ->
                    val saved = settings.listenTogetherServerUrl.trim()
                    if (saved.isNotBlank() && saved != _uiState.value.configuredServerUrl) {
                        _uiState.update {
                            it.copy(
                                configuredServerUrl = saved,
                                serverUrlInput = if (it.isEditingServer && it.serverUrlInput.isNotBlank()) it.serverUrlInput else saved,
                                isEditingServer = if (it.configuredServerUrl.isBlank()) false else it.isEditingServer
                            )
                        }
                    }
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

    fun openServerConfig() {
        _uiState.update {
            it.copy(
                isEditingServer = true,
                serverUrlInput = it.configuredServerUrl.ifBlank { it.serverUrlInput },
                localErrorMessage = null
            )
        }
    }

    fun cancelServerConfig(onExitIfUnconfigured: () -> Unit = {}) {
        val hasSaved = _uiState.value.configuredServerUrl.isNotBlank()
        if (hasSaved) {
            _uiState.update {
                it.copy(
                    isEditingServer = false,
                    serverUrlInput = it.configuredServerUrl,
                    localErrorMessage = null
                )
            }
        } else {
            onExitIfUnconfigured()
        }
    }

    fun connectToServer() {
        val target = _uiState.value.serverUrlInput.trim()
        if (target.isEmpty()) {
            _uiState.update { it.copy(localErrorMessage = "Enter a Listen Together server URL.") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(isConnectingServer = true, localErrorMessage = null) }
            client.clearMessages()
            when (val res = client.connect(target)) {
                is AppResult.Success -> {
                    val confirmedUrl = client.state.value.serverUrl.ifBlank { target }
                    settingsRepository?.setListenTogetherServerUrl(confirmedUrl)
                    _uiState.update {
                        it.copy(
                            configuredServerUrl = confirmedUrl,
                            serverUrlInput = confirmedUrl,
                            isEditingServer = false,
                            isConnectingServer = false,
                            localErrorMessage = null
                        )
                    }
                }
                is AppResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isConnectingServer = false,
                            localErrorMessage = res.error.message
                        )
                    }
                }
            }
        }
    }

    fun disconnectFromServer() {
        scope.launch {
            client.disconnect()
            _uiState.update { it.copy(localErrorMessage = null) }
        }
    }

    fun removeSavedServer() {
        scope.launch {
            client.leaveRoom()
            settingsRepository?.setListenTogetherServerUrl("")
            _uiState.update {
                it.copy(
                    configuredServerUrl = "",
                    serverUrlInput = "",
                    isEditingServer = true,
                    localErrorMessage = null
                )
            }
        }
    }

    fun onAppResumed() {
        scope.launch { client.reconnectIfNeeded() }
    }

    fun applyDeepLinkRoomCode(code: String) {
        val cleaned = code.trim().uppercase().filter { it.isLetterOrDigit() }.take(6)
        if (cleaned.length == 6) {
            _uiState.update { it.copy(roomCodeInput = cleaned, localErrorMessage = null) }
        }
    }

    fun createRoom() {
        val snapshot = _uiState.value
        val activeUrl = snapshot.configuredServerUrl.ifBlank { snapshot.serverUrlInput }.trim()
        if (activeUrl.isEmpty()) {
            _uiState.update { it.copy(isEditingServer = true, localErrorMessage = "Configure a Listen Together server URL first.") }
            return
        }
        val pb = playbackController.playbackState.value
        scope.launch {
            _uiState.update { it.copy(localErrorMessage = null) }
            val res = client.createRoom(
                serverUrl = activeUrl,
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
        val activeUrl = snapshot.configuredServerUrl.ifBlank { snapshot.serverUrlInput }.trim()
        if (activeUrl.isEmpty()) {
            _uiState.update { it.copy(isEditingServer = true, localErrorMessage = "Configure a Listen Together server URL first.") }
            return
        }
        scope.launch {
            _uiState.update { it.copy(localErrorMessage = null) }
            val res = client.joinRoom(
                serverUrl = activeUrl,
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
        if (isApplyingRemoteSync) return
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
        if (isApplyingRemoteSync) return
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
        if (isApplyingRemoteSync) return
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
        if (streamUrl.isNullOrBlank() || (!streamUrl.startsWith("https://") && !streamUrl.startsWith("http://"))) {
            client.setExternalTrackCompatibilityWarning(
                "\"${remoteTrack.title}\" is not available as a shared HTTPS stream (local-only or incompatible source)."
            )
            return
        }
        client.setExternalTrackCompatibilityWarning(null)

        isApplyingRemoteSync = true
        try {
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
        } finally {
            isApplyingRemoteSync = false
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
            isDownloadable = false,
            sourceType = TrackSourceType.STREAMING
        )
    }

    private companion object {
        const val SYNC_DRIFT_THRESHOLD_MS = 1_500L
    }
}
