package com.dengying.player.platform

import platform.Foundation.NSDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.timeIntervalSince1970

/**
 * [Clock] 的 iOS 实现。
 *
 * `nowMs` 基于 `NSDate` 提供受系统校时影响的墙钟时间；`elapsedMs` 基于 `NSProcessInfo.systemUptime` 提供单调递增时钟，仅用于计算时间差。
 */
actual object Clock {

    actual fun nowMs(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

    actual fun elapsedMs(): Long =
        (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()
}
