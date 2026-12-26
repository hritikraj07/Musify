package com.musify.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musify.designsystem.components.MusifyPrimaryButton
import com.musify.designsystem.components.MusifySecondaryButton
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.model.ThemeMode

/**
 * Cohesive MUSIFY Profile experience supporting both signed-out guests and signed-in listeners.
 * Serves as the primary hub for profile, account security, auth actions, and quick library shortcuts.
 */
@Composable
fun ProfileScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    onOpenAuth: () -> Unit,
    onOpenLikedSongs: () -> Unit,
    onOpenPlaylists: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenStatsAndWrapped: () -> Unit = {},
    onOpenSpotifyImport: () -> Unit = {},
    onOpenListenTogether: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    val user = state.currentUser
    var showPrivacyDialog by rememberSaveable { mutableStateOf(false) }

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
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = colors.textPrimary
                    )
                }
                Text(
                    text = "Profile",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary
                )
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    horizontal = MusifySpacing.md,
                    vertical = MusifySpacing.lg
                ),
                verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
            ) {
                if (user == null || !user.isSignedIn) {
                    // Signed-out guest experience
                    item(key = "guest_hero") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(MusifyRadii.container),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.border)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusifySpacing.lg, vertical = MusifySpacing.xl),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "MUSIFY",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 2.sp
                                    ),
                                    color = colors.primaryAccent
                                )
                                Spacer(modifier = Modifier.height(MusifySpacing.md))
                                Box(
                                    modifier = Modifier
                                        .size(76.dp)
                                        .clip(CircleShape)
                                        .background(colors.surfaceElevated)
                                        .border(1.5.dp, colors.border, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PersonOutline,
                                        contentDescription = null,
                                        tint = colors.textPrimary,
                                        modifier = Modifier.size(38.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(MusifySpacing.md))
                                Text(
                                    text = "Your music. Your collection.",
                                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                    color = colors.textPrimary,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(MusifySpacing.xs))
                                Text(
                                    text = "Sign in to keep your music preferences, playlists and favourites connected to your account.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(MusifySpacing.lg))
                                MusifyPrimaryButton(
                                    label = "Sign in",
                                    onClick = onOpenAuth,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(MusifySpacing.sm))
                                MusifySecondaryButton(
                                    label = "Create account",
                                    onClick = onOpenAuth,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    item(key = "guest_shortcuts_label") {
                        ProfileSectionLabel("Your device library")
                    }
                    item(key = "guest_shortcuts_card") {
                        ProfileGroupCard {
                            ProfileLinkRow(
                                icon = Icons.Outlined.FavoriteBorder,
                                title = "Liked Songs",
                                subtitle = "Browse songs you have favourited",
                                onClick = onOpenLikedSongs
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.LibraryMusic,
                                title = "Playlists",
                                subtitle = "Open and organize your playlists",
                                onClick = onOpenPlaylists
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.DownloadForOffline,
                                title = "Downloads",
                                subtitle = "Listen to saved offline tracks",
                                onClick = onOpenDownloads
                            )
                        }
                    }

                    item(key = "guest_features_label") {
                        ProfileSectionLabel("Insights & sync")
                    }
                    item(key = "guest_features_card") {
                        ProfileGroupCard {
                            ProfileLinkRow(
                                icon = Icons.Outlined.BarChart,
                                title = "Listening Stats & Wrapped",
                                subtitle = "Your real history, top tracks & shareable story",
                                onClick = onOpenStatsAndWrapped
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.Link,
                                title = "Import from Spotify",
                                subtitle = "Official OAuth PKCE playlist import",
                                onClick = onOpenSpotifyImport
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.Group,
                                title = "Listen Together",
                                subtitle = "Real-time synced rooms with friends",
                                onClick = onOpenListenTogether
                            )
                        }
                    }

                    item(key = "guest_legal") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            TextButton(onClick = { showPrivacyDialog = true }) {
                                Text("Privacy & Help", color = colors.textSecondary)
                            }
                        }
                    }
                } else {
                    // Signed-in profile dashboard
                    item(key = "signed_in_hero") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(MusifyRadii.container),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.border)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(MusifySpacing.md),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val initials = user.displayName
                                    .trim()
                                    .split(Regex("\\s+"))
                                    .filter { it.isNotBlank() }
                                    .take(2)
                                    .joinToString("") { it.first().uppercase() }
                                    .ifBlank { "M" }

                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(CircleShape)
                                        .background(colors.primaryAccent),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = initials,
                                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        color = colors.onPrimaryAccent
                                    )
                                }
                                Spacer(modifier = Modifier.width(MusifySpacing.md))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = user.displayName,
                                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = user.email,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (user.isEmailVerified) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.VerifiedUser,
                                                contentDescription = null,
                                                tint = colors.success,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = "Verified MUSIFY account",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.success
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "library_shortcuts_label") {
                        ProfileSectionLabel("Library shortcuts")
                    }
                    item(key = "library_shortcuts_card") {
                        ProfileGroupCard {
                            ProfileLinkRow(
                                icon = Icons.Outlined.FavoriteBorder,
                                title = "Liked Songs",
                                subtitle = "Your favourited tracks",
                                onClick = onOpenLikedSongs
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.LibraryMusic,
                                title = "Playlists",
                                subtitle = "Your custom and local playlists",
                                onClick = onOpenPlaylists
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.DownloadForOffline,
                                title = "Downloads",
                                subtitle = "Saved tracks available offline",
                                onClick = onOpenDownloads
                            )
                        }
                    }

                    item(key = "signed_in_features_label") {
                        ProfileSectionLabel("Insights & sync")
                    }
                    item(key = "signed_in_features_card") {
                        ProfileGroupCard {
                            ProfileLinkRow(
                                icon = Icons.Outlined.BarChart,
                                title = "Listening Stats & Wrapped",
                                subtitle = "Your real history, top tracks & shareable story",
                                onClick = onOpenStatsAndWrapped
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.Link,
                                title = "Import from Spotify",
                                subtitle = "Official OAuth PKCE playlist import",
                                onClick = onOpenSpotifyImport
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.Outlined.Group,
                                title = "Listen Together",
                                subtitle = "Real-time synced rooms with friends",
                                onClick = onOpenListenTogether
                            )
                        }
                    }

                    item(key = "prefs_label") {
                        ProfileSectionLabel("Listening preferences")
                    }
                    item(key = "prefs_card") {
                        ProfileGroupCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Radio,
                                        contentDescription = null,
                                        tint = colors.primaryAccent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(MusifySpacing.sm))
                                    Column {
                                        Text("Autoplay radio", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                        Text(
                                            "Play similar recommendations when queue ends",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary
                                        )
                                    }
                                }
                                Switch(
                                    checked = state.settings.autoplayRadioEnabled,
                                    onCheckedChange = viewModel::setAutoplayRadioEnabled,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = colors.onPrimaryAccent,
                                        checkedTrackColor = colors.primaryAccent
                                    ),
                                    modifier = Modifier.semantics { contentDescription = "Toggle autoplay radio" }
                                )
                            }
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.Palette,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(MusifySpacing.sm))
                                    Text("Theme", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                }
                                Spacer(modifier = Modifier.height(MusifySpacing.xs))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ThemeMode.entries.forEach { mode ->
                                        val selected = state.settings.themeMode == mode
                                        Surface(
                                            shape = CircleShape,
                                            color = if (selected) colors.primaryAccent else colors.surfaceElevated,
                                            border = BorderStroke(
                                                1.dp,
                                                if (selected) colors.primaryAccent else colors.border
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 38.dp)
                                                .clickable { viewModel.setThemeMode(mode) }
                                        ) {
                                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                                                Text(
                                                    text = when (mode) {
                                                        ThemeMode.SYSTEM -> "System"
                                                        ThemeMode.LIGHT -> "Light"
                                                        ThemeMode.DARK -> "Dark"
                                                    },
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = if (selected) colors.onPrimaryAccent else colors.textPrimary,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "security_label") {
                        ProfileSectionLabel("Account & security")
                    }
                    item(key = "security_card") {
                        ProfileGroupCard {
                            ProfileLinkRow(
                                icon = Icons.Outlined.Security,
                                title = "Manage account & security",
                                subtitle = "Session details or delete account",
                                onClick = onOpenAuth
                            )
                            HorizontalDivider(color = colors.border, thickness = 0.5.dp)
                            ProfileLinkRow(
                                icon = Icons.AutoMirrored.Outlined.Logout,
                                title = "Sign out",
                                subtitle = "Keep your local library and sign out safely",
                                tintAccent = false,
                                onClick = { viewModel.signOut() }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyDialog = false },
            containerColor = colors.surfaceElevated,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Privacy & Help") },
            text = {
                Text(
                    "MUSIFY stores your playlists, liked tracks, and listening history locally on your device. " +
                        "Account registration uses email OTP verification. You can manage or delete your account from your Profile at any time.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { showPrivacyDialog = false }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun ProfileSectionLabel(text: String) {
    val colors = MusifyThemeTokens.colors
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = colors.primaryAccent,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun ProfileGroupCard(content: @Composable () -> Unit) {
    val colors = MusifyThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(MusifyRadii.container),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun ProfileLinkRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    tintAccent: Boolean = true
) {
    val colors = MusifyThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (tintAccent) colors.primaryAccent else colors.error,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(MusifySpacing.sm))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (tintAccent) colors.textPrimary else colors.error
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(20.dp)
        )
    }
}
