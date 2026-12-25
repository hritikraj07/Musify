package com.musify.core.logging

actual fun musifyPlatformLog(tag: String, message: String, isWarning: Boolean) {
    val level = if (isWarning) "W" else "I"
    println("[$level/$tag] $message")
}
