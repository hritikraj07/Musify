package com.musify.core.logging

import kotlin.concurrent.Volatile

expect fun musifyPlatformLog(tag: String, message: String, isWarning: Boolean = false)

/**
 * Structured, redacting logger shared across all KMP modules.
 * Automatically scrubs API keys, bearer tokens, passwords, OTP codes, session tokens,
 * and email addresses before emitting to platform logs.
 */
object MusifyLogger {
    private val sensitiveQueryRegex = Regex(
        "([?&](api_key|apikey|client_id|client_secret|token|access_token|refresh_token|session_token|sig|signature|key|password|otp)=)([^&\\s]+)",
        RegexOption.IGNORE_CASE
    )
    private val bearerHeaderRegex = Regex(
        "(Bearer\\s+)[A-Za-z0-9._~+/=-]+",
        RegexOption.IGNORE_CASE
    )
    private val sensitiveJsonRegex = Regex(
        "(\"(?:password|otpCode|otp|sessionToken|accessToken|refreshToken|apiKey|clientSecret|saltHex|passwordHashHex)\"\\s*:\\s*\")([^\"]*)(\")",
        RegexOption.IGNORE_CASE
    )
    private val emailRegex = Regex(
        "([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*(@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})"
    )

    @Volatile
    var verboseLoggingEnabled: Boolean = true

    fun i(tag: String, message: String) {
        if (!verboseLoggingEnabled) return
        musifyPlatformLog(tag, sanitize(message), isWarning = false)
    }

    fun w(tag: String, message: String) {
        musifyPlatformLog(tag, sanitize(message), isWarning = true)
    }

    fun event(
        component: String,
        operation: String,
        outcome: String,
        fields: Map<String, Any?> = emptyMap(),
        isWarning: Boolean = false
    ) {
        if (!isWarning && !verboseLoggingEnabled) return
        val rendered = buildString {
            append("comp=").append(component)
            append(" op=").append(operation)
            append(" outcome=").append(outcome)
            fields.forEach { (k, v) ->
                if (v != null) {
                    append(' ').append(k).append('=').append(v)
                }
            }
        }
        musifyPlatformLog("Musify/$component", sanitize(rendered), isWarning = isWarning)
    }

    fun sanitize(raw: String): String {
        return raw
            .replace(sensitiveQueryRegex) { m -> "${m.groupValues[1]}<redacted>" }
            .replace(bearerHeaderRegex) { m -> "${m.groupValues[1]}<redacted>" }
            .replace(sensitiveJsonRegex) { m -> "${m.groupValues[1]}<redacted>${m.groupValues[3]}" }
            .replace(emailRegex) { m -> "${m.groupValues[1]}***${m.groupValues[2]}" }
    }
}
