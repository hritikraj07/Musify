package com.musify.core.security

import platform.posix.arc4random_buf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned

actual object PlatformSecureRandom {
    @OptIn(ExperimentalForeignApi::class)
    actual fun nextHexBytes(byteCount: Int): String {
        if (byteCount <= 0) return ""
        val bytes = ByteArray(byteCount)
        bytes.usePinned { pinned ->
            arc4random_buf(pinned.addressOf(0), byteCount.toULong())
        }
        return bytes.toHex()
    }
}
