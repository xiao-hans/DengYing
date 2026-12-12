package com.dengying.player.platform

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone

/**
 * [TimeFormat] 的 iOS 实现，按设备本地时区输出 `yyyyMMddHHmmss` 格式时间戳。
 *
 * Locale 固定为 `en_US_POSIX` 以确保使用公历与 ASCII 数字，每次调用新建 `NSDateFormatter` 以保证线程安全。
 */
actual object TimeFormat {

    private const val PATTERN = "yyyyMMddHHmmss"

    /**
     * Unix 纪元（1970-01-01）与 `NSDate` 参考纪元（2001-01-01）之间相差的秒数，用于将时间戳换算为 `timeIntervalSinceReferenceDate`。
     */
    private const val EPOCH_TO_REFERENCE_SECONDS = 978307200.0

    actual fun compactLocalTimestamp(epochMs: Long): String {
        val formatter = NSDateFormatter()
        formatter.dateFormat = PATTERN
        formatter.locale = NSLocale(localeIdentifier = "en_US_POSIX")
        formatter.timeZone = NSTimeZone.localTimeZone
        val date = NSDate(
            timeIntervalSinceReferenceDate = epochMs / 1000.0 - EPOCH_TO_REFERENCE_SECONDS,
        )
        return formatter.stringFromDate(date)
    }
}
