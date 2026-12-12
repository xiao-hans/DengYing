package com.dengying.player.platform

/**
 * 跨平台可重入互斥锁，用于非挂起上下文的临界区保护。
 *
 * 同实例支持安全重入；禁止交叉嵌套不同锁实例，以免发生死锁。
 */
expect class PlatformLock() {

    /** 在锁内执行 [block] 并返回其结果；同实例重入安全 */
    fun <T> withLock(block: () -> T): T
}
