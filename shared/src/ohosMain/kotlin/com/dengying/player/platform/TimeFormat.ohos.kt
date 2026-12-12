package com.dengying.player.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.localtime_r
import platform.posix.strftime
import platform.posix.tm
import platform.posix.time_tVar

/**
 * `[TimeFormat]` 的 OHOS 实现，基于线程安全的 POSIX `localtime_r` 与 `strftime`。
 *
 * 使用 `%Y%m%d%H%M%S` 格式并遵循进程默认时区，行为与 JVM 实现一致。
 */
@OptIn(ExperimentalForeignApi::class)
actual object TimeFormat {

    actual fun compactLocalTimestamp(epochMs: Long): String = memScoped {
        val tt = alloc<time_tVar>()
        tt.value = epochMs / 1000L
        val tm = alloc<tm>()
        localtime_r(tt.ptr, tm.ptr)
        val buf = allocArray<ByteVar>(32)
        strftime(buf, 32u, "%Y%m%d%H%M%S", tm.ptr)
        buf.toKString()
    }
}
