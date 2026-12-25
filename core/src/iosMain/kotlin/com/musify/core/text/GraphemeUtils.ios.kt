package com.musify.core.text

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSMakeRange
import platform.Foundation.NSString
import platform.Foundation.NSStringEnumerationByComposedCharacterSequences
import platform.Foundation.create
import platform.Foundation.enumerateSubstringsInRange

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun splitGraphemeClusters(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val ns = NSString.create(string = text)
    val result = mutableListOf<String>()
    ns.enumerateSubstringsInRange(
        range = NSMakeRange(0u, ns.length),
        options = NSStringEnumerationByComposedCharacterSequences
    ) { substring, _, _, _ ->
        if (substring != null) result.add(substring)
    }
    return result
}
