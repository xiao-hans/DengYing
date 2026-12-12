package com.dengying.player.platform

/** [PlatformLock] 的 JVM 与 Android 共用实现，基于内置 `synchronized` 监视器锁保护短临界区，具备互斥与可重入语义。 */
actual class PlatformLock actual constructor() {

    private val monitor = Any()

    actual fun <T> withLock(block: () -> T): T = synchronized(monitor) { block() }
}
