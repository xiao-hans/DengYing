package com.dengying.player.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.CLOCK_MONOTONIC
import platform.posix.clock_gettime
import platform.posix.gettimeofday
import platform.posix.timeval
import platform.posix.timespec

/**
 * [Clock] 的 OHOS 实现，基于 POSIX 时间接口提供毫秒级时钟。
 *
 * `nowMs()` 调用 `gettimeofday` 返回墙钟毫秒数；`elapsedMs()` 调用 `clock_gettime(CLOCK_MONOTONIC)` 返回单调递增时间，仅用于耗时差值计算。
 */
@OptIn(ExperimentalForeignApi::class)
actual object Clock {

    actual fun nowMs(): Long = memScoped {
        val tv = alloc<timeval>()
        gettimeofday(tv.ptr, null)
        tv.tv_sec * 1000L + tv.tv_usec / 1000L
    }

    actual fun elapsedMs(): Long = memScoped {
        val ts = alloc<timespec>()
        clock_gettime(CLOCK_MONOTONIC, ts.ptr)
        ts.tv_sec * 1000L + ts.tv_nsec / 1_000_000L
    }
}
