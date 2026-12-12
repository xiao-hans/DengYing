package com.dengying.player.platform

import platform.Foundation.NSLog

/**
 * [Log] 的 iOS 实现，通过 `NSLog("%@", ...)` 将拼接后的标签与消息输出到系统日志。
 *
 * 格式化串固定为字面量 `"%@"` 以防止消息中的 `%` 被误解析为格式符；iOS 端不对 tag 长度作截断。
 */
actual object Log {

    actual fun w(tag: String, message: String) {
        NSLog("%@", "[$tag] $message")
    }

    actual fun w(tag: String, message: String, error: Throwable) {
        NSLog("%@", "[$tag] $message :: ${error::class.simpleName}: ${error.message ?: ""}")
    }
}
