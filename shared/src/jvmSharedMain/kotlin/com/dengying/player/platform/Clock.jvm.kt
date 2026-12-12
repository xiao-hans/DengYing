package com.dengying.player.platform

/**
 * [Clock] 的 JVM 与 Android 共用实现，分别基于 `System.currentTimeMillis()` 与 `System.nanoTime()` 提供墙钟与单调时间。
 */
actual object Clock {

    actual fun nowMs(): Long = System.currentTimeMillis()

    /** 基于 `System.nanoTime()` 返回单调递增的毫秒数，不受系统校时影响；绝对值无实际意义，仅用于计算时间差。 */
    actual fun elapsedMs(): Long = System.nanoTime() / 1_000_000L
}
