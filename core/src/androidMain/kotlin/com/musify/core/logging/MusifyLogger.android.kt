package com.musify.core.logging

import android.util.Log

actual fun musifyPlatformLog(tag: String, message: String, isWarning: Boolean) {
    if (isWarning) {
        Log.w(tag, message)
    } else {
        Log.i(tag, message)
    }
}
