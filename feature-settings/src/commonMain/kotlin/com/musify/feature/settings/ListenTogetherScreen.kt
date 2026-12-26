package com.musify.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musify.designsystem.components.MusifyPrimaryButton
import com.musify.designsystem.components.MusifySecondaryButton
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.designsystem.theme.MusifyWaveLoader
import com.musify.domain.model.ListenTogetherConnectionStatus

@Composable
fun ListenTogetherScreen(
    viewModel: ListenTogetherViewModel,
    onBack: () -> Unit,
    onShareInvite: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val clientState = state.clientState
    val room = clientState.room
    val colors = MusifyThemeTokens.colors
    val activeError = state.localErrorMessage ?: clientState.errorMessage

    Surface(modifier = modifier.fillMaxSize(), color = colors.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        if (state.isEditingServer && state.configuredServerUrl.isNotBlank()) {
                            viewModel.cancelServerConfig()
                        } else {
                            onBack()
                        }
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            state.requiresServerSetup -> "Listen Together Setup"
                            room != null -> "Room ${room.roomCode}"
                            else -> "Listen Together"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary
                    )
                    Text(
                        text = when {
                            state.isConnectingServer || clientState.connectionStatus == ListenTogetherConnectionStatus.CONNECTING ->
                                "Connecting..."
                            clientState.connectionStatus == ListenTogetherConnectionStatus.CONNECTED ->
                                "Connected · ${clientState.lastLatencyMs} ms RTT"
                            clientState.connectionStatus == ListenTogetherConnectionStatus.RECONNECTING ->
                                "Reconnecting..."
                            clientState.connectionStatus == ListenTogetherConnectionStatus.NOT_CONFIGURED || state.configuredServerUrl.isBlank() ->
                                "Server URL required"
                            clientState.connectionStatus == ListenTogetherConnectionStatus.ERROR ->
                                "Connection error"
                            else -> "Disconnected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when (clientState.connectionStatus) {
                            ListenTogetherConnectionStatus.CONNECTED -> colors.success
                            ListenTogetherConnectionStatus.ERROR -> colors.error
                            else -> colors.textSecondary
                        }
                    )
                }
                if (room != null) {
                    IconButton(onClick = viewModel::requestResync, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Resync playback", tint = colors.textPrimary)
                    }
                }
            }

            activeError?.let { err ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    shape = RoundedCornerShape(MusifyRadii.control),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f))
                ) {
                    Row(modifier = Modifier.padding(MusifySpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = colors.error)
                        Spacer(modifier = Modifier.width(MusifySpacing.xs))
                        Text(err, style = MaterialTheme.typography.bodySmall, color = colors.textPrimary, modifier = Modifier.weight(1f))
                        IconButton(onClick = viewModel::clearMessages, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Dismiss", tint = colors.textMuted)
                        }
                    }
                }
            }

            clientState.compatibilityWarning?.let { warn ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    shape = RoundedCornerShape(MusifyRadii.control),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.5f))
                ) {
                    Text(
                        text = warn,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(MusifySpacing.sm)
                    )
                }
            }

            clientState.statusMessage?.let { info ->
                Text(
                    text = info,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primaryAccent,
                    modifier = Modifier.padding(horizontal = MusifySpacing.md, vertical = 2.dp)
                )
            }

            when {
                state.requiresServerSetup -> {
                    ServerSetupContent(
                        serverUrlInput = state.serverUrlInput,
                        hasSavedServer = state.configuredServerUrl.isNotBlank(),
                        isConnecting = state.isConnectingServer ||
                            clientState.connectionStatus == ListenTogetherConnectionStatus.CONNECTING,
                        onServerUrlChange = viewModel::updateServerUrl,
                        onConnect = viewModel::connectToServer,
                        onCancel = { viewModel.cancelServerConfig(onExitIfUnconfigured = onBack) },
                        onRemoveSaved = viewModel::removeSavedServer
                    )
                }
                room == null -> {
                    LazyColumn(
                        contentPadding = PaddingValues(MusifySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                    ) {
                        if (clientState.pendingApprovalMessage != null) {
                            item {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(MusifyRadii.container),
                                    color = colors.surface,
                                    border = BorderStroke(1.dp, colors.border)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(MusifySpacing.md),
                                        verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                    ) {
                                        Text(
                                            text = "Pending host approval",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = colors.textPrimary
                                        )
                                        Text(
                                            text = clientState.pendingApprovalMessage!!,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.textSecondary
                                        )
                                        MusifySecondaryButton(
                                            label = "Cancel request",
                                            onClick = viewModel::leaveRoom,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(MusifyRadii.container),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Column(
                                    modifier = Modifier.padding(MusifySpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Outlined.Dns, contentDescription = null, tint = colors.primaryAccent)
                                        Spacer(modifier = Modifier.width(MusifySpacing.xs))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Sync server", style = MaterialTheme.typography.labelLarge, color = colors.textSecondary)
                                            Text(
                                                text = state.configuredServerUrl,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        TextButton(onClick = viewModel::openServerConfig) {
                                            Text("Change", color = colors.primaryAccent)
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                                    ) {
                                        if (clientState.connectionStatus == ListenTogetherConnectionStatus.CONNECTED) {
                                            MusifySecondaryButton(
                                                label = "Disconnect",
                                                onClick = viewModel::disconnectFromServer,
                                                modifier = Modifier.weight(1f)
                                            )
                                        } else {
                                            MusifyPrimaryButton(
                                                label = if (clientState.connectionStatus == ListenTogetherConnectionStatus.ERROR) "Retry" else "Connect",
                                                onClick = viewModel::connectToServer,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    OutlinedTextField(
                                        value = state.displayNameInput,
                                        onValueChange = viewModel::updateDisplayName,
                                        label = { Text("Your display name") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }

                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(MusifyRadii.container),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Column(
                                    modifier = Modifier.padding(MusifySpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    Text("Create a room", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Private (require host approval)", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                                        Switch(
                                            checked = state.isPrivateRoom,
                                            onCheckedChange = viewModel::setPrivateRoom,
                                            modifier = Modifier.semantics { contentDescription = "Require host approval for private room" }
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("Allow participants to control", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                                        Switch(
                                            checked = state.allowParticipantControl,
                                            onCheckedChange = viewModel::setAllowParticipantControl,
                                            modifier = Modifier.semantics { contentDescription = "Allow participants to control playback" }
                                        )
                                    }
                                    MusifyPrimaryButton(
                                        label = "Create room",
                                        onClick = viewModel::createRoom,
                                        icon = Icons.Outlined.Group,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }

                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(MusifyRadii.container),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Column(
                                    modifier = Modifier.padding(MusifySpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    Text("Join a room", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                                    OutlinedTextField(
                                        value = state.roomCodeInput,
                                        onValueChange = viewModel::updateRoomCode,
                                        label = { Text("6-character room code") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    MusifySecondaryButton(
                                        label = "Join room",
                                        onClick = viewModel::joinRoom,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(MusifySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
                    ) {
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(MusifyRadii.container),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Column(
                                    modifier = Modifier.padding(MusifySpacing.md),
                                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Room code: ${room.roomCode}",
                                                style = MaterialTheme.typography.titleLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.textPrimary
                                            )
                                            Text(
                                                text = (if (room.isPrivate) "Private · Host approval required" else "Open room") +
                                                    if (clientState.isHost) " · You are host" else " · Participant",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textSecondary
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                val invite = "Join my Musify Listen Together room: ${room.roomCode}\n${clientState.inviteUri.orEmpty()}"
                                                onShareInvite(invite)
                                            },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(Icons.Outlined.Share, contentDescription = "Share room invite", tint = colors.primaryAccent)
                                        }
                                    }

                                    room.currentTrack?.let { tr ->
                                        HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = colors.primaryAccent)
                                            Spacer(modifier = Modifier.width(MusifySpacing.xs))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = tr.title,
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${tr.artistName} · ${if (room.isPlaying) "Playing" else "Paused"}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.textSecondary
                                                )
                                            }
                                        }
                                    }

                                    if (clientState.canControlPlayback) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                                        ) {
                                            MusifyPrimaryButton(
                                                label = if (room.isPlaying) "Pause" else "Play",
                                                icon = if (room.isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                                onClick = viewModel::broadcastPlayPause,
                                                modifier = Modifier.weight(1f)
                                            )
                                            MusifySecondaryButton(
                                                label = "Sync song",
                                                onClick = viewModel::broadcastCurrentTrack,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }

                                    if (clientState.isHost) {
                                        HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("Private room", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                                            Switch(
                                                checked = room.isPrivate,
                                                onCheckedChange = viewModel::toggleRoomPrivacy,
                                                modifier = Modifier.semantics { contentDescription = "Toggle private room" }
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("Participants can control", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                                            Switch(
                                                checked = room.allowParticipantControl,
                                                onCheckedChange = viewModel::toggleParticipantControl,
                                                modifier = Modifier.semantics { contentDescription = "Toggle participant playback control" }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (clientState.isHost && room.pendingJoins.isNotEmpty()) {
                            item {
                                Text("Pending requests", style = MaterialTheme.typography.labelLarge, color = colors.primaryAccent)
                            }
                            items(items = room.pendingJoins, key = { it.requestId }) { req ->
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(MusifyRadii.control),
                                    color = colors.surface,
                                    border = BorderStroke(1.dp, colors.border)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(MusifySpacing.sm),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(req.displayName, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary, modifier = Modifier.weight(1f))
                                        IconButton(onClick = { viewModel.approveJoin(req.requestId) }, modifier = Modifier.size(44.dp)) {
                                            Icon(Icons.Outlined.Check, contentDescription = "Approve", tint = colors.success)
                                        }
                                        IconButton(onClick = { viewModel.rejectJoin(req.requestId) }, modifier = Modifier.size(44.dp)) {
                                            Icon(Icons.Outlined.Close, contentDescription = "Reject", tint = colors.error)
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Text(
                                text = "Participants (${room.participants.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.primaryAccent
                            )
                        }
                        items(items = room.participants, key = { it.userId }) { p ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(MusifyRadii.control),
                                color = colors.surface,
                                border = BorderStroke(1.dp, colors.border)
                            ) {
                                Row(
                                    modifier = Modifier.padding(MusifySpacing.sm),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = p.displayName + if (p.isHost) " (Host)" else "",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = colors.textPrimary
                                        )
                                        Text(
                                            text = when {
                                                !p.isConnected -> "Reconnecting..."
                                                p.isBuffering -> "Buffering..."
                                                else -> "Synced"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary
                                        )
                                    }
                                    if (clientState.isHost && !p.isHost) {
                                        TextButton(onClick = { viewModel.transferHost(p.userId) }) {
                                            Text("Make host")
                                        }
                                        TextButton(onClick = { viewModel.kickUser(p.userId) }) {
                                            Text("Remove", color = colors.error)
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Spacer(modifier = Modifier.height(MusifySpacing.xs))
                            MusifySecondaryButton(
                                label = "Leave room",
                                onClick = viewModel::leaveRoom,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerSetupContent(
    serverUrlInput: String,
    hasSavedServer: Boolean,
    isConnecting: Boolean,
    onServerUrlChange: (String) -> Unit,
    onConnect: () -> Unit,
    onCancel: () -> Unit,
    onRemoveSaved: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    LazyColumn(
        contentPadding = PaddingValues(MusifySpacing.md),
        verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(MusifyRadii.container),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.border)
            ) {
                Column(
                    modifier = Modifier.padding(MusifySpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Dns, contentDescription = null, tint = colors.primaryAccent)
                        Spacer(modifier = Modifier.width(MusifySpacing.xs))
                        Text(
                            text = "Connect to a sync server",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                    }
                    Text(
                        text = "Enter the address of a compatible Musify Listen Together server (WebSocket endpoint /ws/listen-together). Musify saves the URL after confirming the connection.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    OutlinedTextField(
                        value = serverUrlInput,
                        onValueChange = onServerUrlChange,
                        label = { Text("Server URL") },
                        placeholder = { Text("https://your-listen-together-server.com") },
                        supportingText = { Text("Supports https://, http://, wss://, or ws://") },
                        singleLine = true,
                        enabled = !isConnecting,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isConnecting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                        ) {
                            MusifyWaveLoader(size = 18.dp, color = colors.primaryAccent)
                            Text(
                                text = "Verifying connection with server...",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MusifySpacing.xs)
                    ) {
                        MusifySecondaryButton(
                            label = "Cancel",
                            onClick = onCancel,
                            modifier = Modifier.weight(1f)
                        )
                        MusifyPrimaryButton(
                            label = if (isConnecting) "Connecting..." else "Connect",
                            onClick = { if (!isConnecting) onConnect() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (hasSavedServer) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = onRemoveSaved, enabled = !isConnecting) {
                                Text("Remove saved server", color = colors.error)
                            }
                        }
                    }
                }
            }
        }
    }
}
