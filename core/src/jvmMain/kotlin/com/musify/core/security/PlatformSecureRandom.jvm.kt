package com.musify.core.security

import java.security.SecureRandom

actual object PlatformSecureRandom {
    private val random = SecureRandom()

    actual fun nextHexBytes(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return bytes.toHex()
    }
}
