package com.musify.core.time

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun localDateKey(epochMs: Long): String {
    val formatter = NSDateFormatter().apply { dateFormat = "yyyy-MM-dd" }
    val date = NSDate.dateWithTimeIntervalSince1970(epochMs / 1000.0)
    return formatter.stringFromDate(date)
}
