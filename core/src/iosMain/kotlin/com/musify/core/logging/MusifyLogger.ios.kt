package com.musify.core.logging

import platform.Foundation.NSLog

actual fun musifyPlatformLog(tag: String, message: String, isWarning: Boolean) {
    val level = if (isWarning) "W" else "I"
    NSLog("[$level/$tag] $message")
}
