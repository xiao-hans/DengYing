package com.dengying.player.platform

import platform.Foundation.NSRecursiveLock

/**
 * [PlatformLock] 的 iOS 实现，封装 `NSRecursiveLock` 以在非挂起上下文中保护临界区。
 *
 * 支持同一线程重入，避免嵌套加锁导致自死锁。
 */
actual class PlatformLock {

    private val lock = NSRecursiveLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
