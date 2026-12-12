package com.dengying.player.platform

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [TimeFormat] 的 JVM 与 Android 共用实现，使用设备默认时区按 `yyyyMMddHHmmss` 格式输出时间戳。
 *
 * 固定使用 `Locale.US` 输出 ASCII 数字，每次调用新建 `SimpleDateFormat` 实例以保证线程安全。
 */
actual object TimeFormat {

    actual fun compactLocalTimestamp(epochMs: Long): String =
        SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date(epochMs))
}
