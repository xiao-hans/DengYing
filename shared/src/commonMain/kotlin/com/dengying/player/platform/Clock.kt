package com.dengying.player.platform

/**
 * 跨平台时间门面，区分墙钟时间与单调计时。
 *
 * [nowMs] 返回可随系统时间跳变的墙钟毫秒，适用于时间展示与比较；[elapsedMs] 返回不受系统校时影响的单调毫秒，适用于网络耗时与缓存年龄计算。
 */
expect object Clock {

    /** 墙钟当前毫秒（Unix epoch）。等价于 JVM 的 `System.currentTimeMillis()`。 */
    fun nowMs(): Long

    /** 单调递增的纳秒/毫秒计数，只用于计算**时间差**，绝对值无意义。 */
    fun elapsedMs(): Long
}
