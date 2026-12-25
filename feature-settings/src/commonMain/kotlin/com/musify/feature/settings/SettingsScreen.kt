package com.musify.feature.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.musify.designsystem.components.MusifyPrimaryButton
import com.musify.designsystem.components.MusifySecondaryButton
import com.musify.designsystem.theme.MusifyRadii
import com.musify.designsystem.theme.MusifySpacing
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.model.AudioQualityPreference
import com.musify.domain.model.ThemeMode
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private enum class LegalDocType { PRIVACY, TERMS, ABOUT }

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    appVersion: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors
    var activeLegalDoc by rememberSaveable { mutableStateOf<LegalDocType?>(null) }

    Surface(modifier = modifier.fillMaxSize(), color = colors.background) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.xs, vertical = MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = colors.textPrimary)
                }
                Text("Settings", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)

            if (state.statusMessage != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surface)
                        .padding(horizontal = MusifySpacing.md, vertical = MusifySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(state.statusMessage.orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.primaryAccent)
                    TextButton(onClick = viewModel::clearStatusMessage) { Text("Dismiss") }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = MusifySpacing.xl)
            ) {
                // Appearance
                item(key = "sec_theme") { SectionTitle("Appearance") }
                item(key = "theme_modes") {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md)) {
                        ThemeMode.entries.forEach { mode ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { viewModel.setThemeMode(mode) },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = state.settings.themeMode == mode,
                                    onClick = { viewModel.setThemeMode(mode) },
                                    colors = RadioButtonDefaults.colors(selectedColor = colors.primaryAccent)
                                )
                                Spacer(modifier = Modifier.width(MusifySpacing.xs))
                                Text(mode.label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                            }
                        }
                    }
                }

                // Playback Preferences
                item(key = "sec_playback") { SectionTitle("Audio & playback") }
                item(key = "playback_prefs") {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md)) {
                        AudioQualityPreference.entries.forEach { pref ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { viewModel.setAudioQuality(pref) },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = state.settings.audioQualityPreference == pref,
                                    onClick = { viewModel.setAudioQuality(pref) },
                                    colors = RadioButtonDefaults.colors(selectedColor = colors.primaryAccent)
                                )
                                Spacer(modifier = Modifier.width(MusifySpacing.xs))
                                Text(pref.label, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Autoplay radio", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                Text("Keep playing similar songs when your queue ends", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            }
                            Switch(
                                checked = state.settings.autoplayRadioEnabled,
                                onCheckedChange = viewModel::setAutoplayRadioEnabled,
                                colors = SwitchDefaults.colors(checkedThumbColor = colors.onPrimaryAccent, checkedTrackColor = colors.primaryAccent),
                                modifier = Modifier.semantics { contentDescription = "Toggle autoplay radio" }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Skip dead silence", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                Text("Trim long blank gaps while preserving quiet intros", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            }
                            Switch(
                                checked = state.settings.skipSilenceEnabled,
                                onCheckedChange = viewModel::setSkipSilenceEnabled,
                                colors = SwitchDefaults.colors(checkedThumbColor = colors.onPrimaryAccent, checkedTrackColor = colors.primaryAccent),
                                modifier = Modifier.semantics { contentDescription = "Toggle skip dead silence" }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Resume last session", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                Text("Restore queue and position on launch", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            }
                            Switch(
                                checked = state.settings.resumeLastSessionOnStart,
                                onCheckedChange = viewModel::setResumeLastSession,
                                colors = SwitchDefaults.colors(checkedThumbColor = colors.onPrimaryAccent, checkedTrackColor = colors.primaryAccent),
                                modifier = Modifier.semantics { contentDescription = "Toggle resume last session" }
                            )
                        }

                        HorizontalDivider(color = colors.border, thickness = 0.5.dp, modifier = Modifier.padding(vertical = MusifySpacing.xs))

                        Column(modifier = Modifier.fillMaxWidth().padding(vertical = MusifySpacing.xs)) {
                            var sliderFloat by remember { mutableFloatStateOf(state.settings.crossfadeSeconds.toFloat()) }
                            var isDragging by remember { mutableStateOf(false) }

                            LaunchedEffect(state.settings.crossfadeSeconds) {
                                if (!isDragging) {
                                    sliderFloat = state.settings.crossfadeSeconds.toFloat()
                                }
                            }

                            val displayedSeconds = sliderFloat.roundToInt().coerceIn(0, 12)
                            val transitionDescriptor = when (displayedSeconds) {
                                0 -> "0 seconds — Disabled"
                                in 1..3 -> "$displayedSeconds ${if (displayedSeconds == 1) "second" else "seconds"} — Short transition"
                                in 4..6 -> "$displayedSeconds seconds — Moderate transition"
                                in 7..9 -> "$displayedSeconds seconds — Long transition"
                                else -> "$displayedSeconds seconds — Extended transition"
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Crossfade", style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
                                Text(
                                    text = if (displayedSeconds == 0) "Off" else "${displayedSeconds}s",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (displayedSeconds > 0) colors.primaryAccent else colors.textSecondary
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = transitionDescriptor,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                            Spacer(modifier = Modifier.height(MusifySpacing.xs))
                            Slider(
                                value = sliderFloat,
                                onValueChange = { raw ->
                                    isDragging = true
                                    sliderFloat = raw.coerceIn(0f, 12f)
                                    val rounded = sliderFloat.roundToInt().coerceIn(0, 12)
                                    if (rounded != state.settings.crossfadeSeconds) {
                                        viewModel.setCrossfadeSeconds(rounded)
                                    }
                                },
                                onValueChangeFinished = {
                                    val finalSecs = sliderFloat.roundToInt().coerceIn(0, 12)
                                    sliderFloat = finalSecs.toFloat()
                                    isDragging = false
                                    viewModel.setCrossfadeSeconds(finalSecs)
                                },
                                valueRange = 0f..12f,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.primaryAccent,
                                    activeTrackColor = colors.primaryAccent,
                                    inactiveTrackColor = colors.border
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics {
                                        contentDescription = "Crossfade duration $transitionDescriptor"
                                    }
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("0s", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                                Text("Current: ${displayedSeconds}s", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
                                Text("12s", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                            }
                        }
                    }
                }

                // Storage & Privacy
                item(key = "sec_storage") { SectionTitle("Storage & history") }
                item(key = "storage_actions") {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md), verticalArrangement = Arrangement.spacedBy(MusifySpacing.xs)) {
                        val artworkMb = (state.cacheStats.artworkDiskBytes / (1024.0 * 1024.0))
                        val formattedMb = ((artworkMb * 10).toInt() / 10.0).toString()
                        SettingsActionRow(
                            title = "Clear search history",
                            subtitle = "${state.cacheStats.searchHistoryEntries} saved queries",
                            onClick = viewModel::clearSearchHistory
                        )
                        SettingsActionRow(
                            title = "Clear permitted cache",
                            subtitle = "${state.cacheStats.catalogCacheEntries} metadata entries · $formattedMb MB artwork cache",
                            onClick = viewModel::clearPermittedCache
                        )
                    }
                }

                // Legal & About
                item(key = "sec_about") { SectionTitle("Legal & about") }
                item(key = "legal_rows") {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = MusifySpacing.md), verticalArrangement = Arrangement.spacedBy(MusifySpacing.xs)) {
                        SettingsActionRow("Privacy policy", "How MUSIFY handles data on your device", onClick = { activeLegalDoc = LegalDocType.PRIVACY })
                        SettingsActionRow("Terms of service", "Acceptable use and licensing terms", onClick = { activeLegalDoc = LegalDocType.TERMS })
                        SettingsActionRow("About MUSIFY", "Version $appVersion · Your music. Your space.", onClick = { activeLegalDoc = LegalDocType.ABOUT })
                    }
                }
            }
        }
    }

    activeLegalDoc?.let { doc ->
        LegalDocumentDialog(
            doc = doc,
            appVersion = appVersion,
            onDismiss = { activeLegalDoc = null }
        )
    }
}

@Composable
private fun SectionTitle(title: String) {
    val colors = MusifyThemeTokens.colors
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = colors.primaryAccent,
        modifier = Modifier.padding(start = MusifySpacing.md, end = MusifySpacing.md, top = MusifySpacing.lg, bottom = MusifySpacing.xs)
    )
}

@Composable
private fun SettingsActionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = MusifySpacing.xs)
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        Spacer(modifier = Modifier.height(MusifySpacing.xs))
        HorizontalDivider(color = colors.border, thickness = 0.5.dp)
    }
}

@Composable
private fun LegalDocumentDialog(
    doc: LegalDocType,
    appVersion: String,
    onDismiss: () -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val (title, body) = when (doc) {
        LegalDocType.PRIVACY -> "Privacy Policy" to
            "MUSIFY stores your liked tracks, playlists, listening history, and search history locally on your device. " +
            "We do not sell or share personal listening data. Account registration verifies your email address via a one-time passcode. " +
            "You can delete your account from Profile, and clear search history or cached metadata at any time in Settings."
        LegalDocType.TERMS -> "Terms of Service" to
            "MUSIFY provides free access to licensed streaming tracks, synchronised lyrics, downloads where permitted by rights holders, " +
            "and personal local music playback. Audio streams remain subject to each rights holder's license terms and are never downloaded without permission."
        LegalDocType.ABOUT -> "About MUSIFY" to
            "MUSIFY ($appVersion)\nYour music. Your space.\n\nBuilt with Kotlin Multiplatform, Compose Multiplatform, Material 3, Android Media3 ExoPlayer, Room, DataStore, and AVFoundation."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surfaceElevated,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = { Text(title) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun AccountAuthScreen(
    viewModel: SettingsViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsState()
    val colors = MusifyThemeTokens.colors

    var isRegisterMode by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var displayName by rememberSaveable { mutableStateOf("") }
    var otpCode by rememberSaveable { mutableStateOf("") }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    val otpChallenge = state.pendingOtpChallenge

    LaunchedEffect(state.otpVerificationSuccess) {
        if (state.otpVerificationSuccess) {
            delay(1_100L)
            viewModel.clearVerificationSuccess()
            onDismiss()
        }
    }

    Surface(modifier = modifier.fillMaxSize(), color = colors.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(MusifySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (otpChallenge != null) {
                                viewModel.cancelOtpVerification()
                            } else {
                                onDismiss()
                            }
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = if (otpChallenge != null) Icons.AutoMirrored.Outlined.ArrowBack else Icons.Outlined.Close,
                            contentDescription = if (otpChallenge != null) "Back" else "Close",
                            tint = colors.textPrimary
                        )
                    }
                    Text(
                        text = when {
                            otpChallenge != null -> "Verify your email"
                            state.currentUser != null -> "Account"
                            isRegisterMode -> "Create account"
                            else -> "Sign in"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                }
            }
            HorizontalDivider(color = colors.border, thickness = 0.5.dp)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(MusifySpacing.md),
                verticalArrangement = Arrangement.spacedBy(MusifySpacing.md)
            ) {
                AnimatedVisibility(
                    visible = state.otpVerificationSuccess,
                    enter = fadeIn() + scaleIn(initialScale = 0.9f)
                ) {
                    val pulse by animateFloatAsState(
                        targetValue = if (state.otpVerificationSuccess) 1f else 0.85f,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                        label = "otp_verified_scale"
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                scaleX = pulse
                                scaleY = pulse
                            },
                        shape = RoundedCornerShape(MusifyRadii.container),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.success)
                    ) {
                        Row(
                            modifier = Modifier.padding(MusifySpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = "Verified",
                                tint = colors.success,
                                modifier = Modifier.size(28.dp)
                            )
                            Column {
                                Text("Email verified", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                                Text("Your MUSIFY account is ready.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            }
                        }
                    }
                }

                val user = state.currentUser
                when {
                    otpChallenge != null -> {
                        Surface(
                            shape = RoundedCornerShape(MusifyRadii.container),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.border)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(MusifySpacing.md),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MarkEmailUnread,
                                    contentDescription = null,
                                    tint = colors.primaryAccent,
                                    modifier = Modifier.size(24.dp)
                                )
                                Column {
                                    Text(
                                        text = "Verify your email",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = "We've sent a verification code to your email address.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = otpChallenge.maskedEmail,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.primaryAccent
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = otpCode,
                            onValueChange = { input ->
                                otpCode = input.filter { it.isDigit() }.take(8)
                            },
                            label = { Text("Verification code") },
                            placeholder = { Text("Enter 6-digit OTP") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Text(
                            text = "Code expires in ${(otpChallenge.expiresInSeconds / 60).coerceAtLeast(1)} minutes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )

                        if (!state.authErrorMessage.isNullOrBlank()) {
                            Column {
                                Text(
                                    text = state.authErrorMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.error
                                )
                                state.otpRemainingAttempts?.let { left ->
                                    Text(
                                        text = "$left attempts remaining",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textMuted
                                    )
                                }
                            }
                        }

                        if (!state.statusMessage.isNullOrBlank()) {
                            Text(
                                text = state.statusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.success
                            )
                        }

                        MusifyPrimaryButton(
                            label = if (state.isAuthBusy) "Verifying..." else "Verify",
                            enabled = otpCode.trim().length >= 6,
                            isLoading = state.isAuthBusy,
                            onClick = { viewModel.verifyRegistrationOtp(otpCode) },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                enabled = !state.isAuthBusy && state.otpResendSecondsLeft <= 0,
                                onClick = viewModel::resendRegistrationOtp
                            ) {
                                val resendLabel = if (state.otpResendSecondsLeft > 0) {
                                    "Resend OTP in ${state.otpResendSecondsLeft}s"
                                } else {
                                    "Resend OTP"
                                }
                                Text(
                                    text = resendLabel,
                                    color = if (state.otpResendSecondsLeft > 0) colors.textMuted else colors.primaryAccent
                                )
                            }

                            TextButton(
                                enabled = !state.isAuthBusy,
                                onClick = {
                                    otpCode = ""
                                    viewModel.cancelOtpVerification()
                                }
                            ) {
                                Text("Change email", color = colors.textSecondary)
                            }
                        }
                    }

                    user == null -> {
                        Text(
                            text = if (isRegisterMode) "Create account" else "Sign in",
                            style = MaterialTheme.typography.headlineSmall,
                            color = colors.textPrimary
                        )

                        if (isRegisterMode) {
                            OutlinedTextField(
                                value = displayName,
                                onValueChange = { displayName = it },
                                label = { Text("Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        OutlinedTextField(
                            value = email,
                            onValueChange = { email = it },
                            label = { Text("Email address") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Password (min 8 characters)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (isRegisterMode) {
                            OutlinedTextField(
                                value = confirmPassword,
                                onValueChange = { confirmPassword = it },
                                label = { Text("Confirm password") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (!state.authErrorMessage.isNullOrBlank()) {
                            Text(
                                text = state.authErrorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.error
                            )
                        }

                        MusifyPrimaryButton(
                            label = when {
                                state.isAuthBusy -> "Please wait..."
                                isRegisterMode -> "Continue & verify email"
                                else -> "Sign in"
                            },
                            enabled = !state.isAuthBusy,
                            isLoading = state.isAuthBusy,
                            onClick = {
                                if (isRegisterMode) {
                                    otpCode = ""
                                    viewModel.requestRegistrationOtp(
                                        email = email,
                                        password = password,
                                        confirmPassword = confirmPassword,
                                        displayName = displayName
                                    )
                                } else {
                                    viewModel.signIn(email, password, onSuccess = onDismiss)
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        TextButton(
                            onClick = {
                                isRegisterMode = !isRegisterMode
                                viewModel.clearStatusMessage()
                            },
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        ) {
                            Text(
                                text = if (isRegisterMode) "Already have an account? Sign in" else "New to MUSIFY? Create an account",
                                color = colors.primaryAccent
                            )
                        }
                    }

                    else -> {
                        Surface(
                            shape = RoundedCornerShape(MusifyRadii.container),
                            color = colors.surface,
                            border = BorderStroke(1.dp, colors.border)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(MusifySpacing.md)) {
                                Text(user.displayName, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                                Text(user.email, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (user.isEmailVerified) "Email verified" else "Signed in",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.success
                                )
                                Spacer(modifier = Modifier.height(MusifySpacing.md))
                                Row(horizontalArrangement = Arrangement.spacedBy(MusifySpacing.sm)) {
                                    MusifySecondaryButton(
                                        label = "Sign out",
                                        onClick = viewModel::signOut,
                                        modifier = Modifier.weight(1f)
                                    )
                                    MusifySecondaryButton(
                                        label = "Delete account",
                                        onClick = { confirmDelete = true },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = colors.surfaceElevated,
            title = { Text("Delete account?") },
            text = { Text("This permanently removes your MUSIFY account credentials from this device and verification server.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    viewModel.deleteAccount()
                }) {
                    Text("Delete", color = colors.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }
}
