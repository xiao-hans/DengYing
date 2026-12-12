package com.dengying.player.platform

import android.util.Log as AndroidLog

/**
 * [Log] 的 Android 平台实现。
 *
 * 显式将日志 `tag` 截断至 23 个字符以内，兼容旧版本 `android.util.Log` 的长度限制以防止抛出 `IllegalArgumentException`。
 */
actual object Log {

    private const val MAX_TAG = 23

    actual fun w(tag: String, message: String) {
        AndroidLog.w(truncate(tag), message)
    }

    actual fun w(tag: String, message: String, error: Throwable) {
        AndroidLog.w(truncate(tag), message, error)
    }

    /** 截断到 [MAX_TAG]，两个重载共用，避免两处各写一遍边界判断 */
    private fun truncate(tag: String): String =
        if (tag.length <= MAX_TAG) tag else tag.substring(0, MAX_TAG)
}
