package com.musify.core.time

expect fun currentTimeMillis(): Long

expect fun localDateKey(epochMs: Long): String

fun formatDurationMs(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSeconds = durationMs / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    val secStr = seconds.toString().padStart(2, '0')
    return if (hours > 0L) {
        val minStr = minutes.toString().padStart(2, '0')
        "$hours:$minStr:$secStr"
    } else {
        "$minutes:$secStr"
    }
}

fun formatYearFromIso(isoDate: String?): String? {
    if (isoDate.isNullOrBlank()) return null
    val trimmed = isoDate.trim()
    return if (trimmed.length >= 4 && trimmed.substring(0, 4).all { it.isDigit() }) {
        trimmed.substring(0, 4)
    } else {
        null
    }
}
