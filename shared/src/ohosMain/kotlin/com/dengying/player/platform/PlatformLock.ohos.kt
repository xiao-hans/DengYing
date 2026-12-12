package com.dengying.player.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.posix.PTHREAD_MUTEX_RECURSIVE
import platform.posix.pthread_mutex_destroy
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock
import platform.posix.pthread_mutexattr_destroy
import platform.posix.pthread_mutexattr_init
import platform.posix.pthread_mutexattr_settype
import platform.posix.pthread_mutexattr_t

/**
 * `[PlatformLock]` 的 OHOS 实现，基于可重入的 `PTHREAD_MUTEX_RECURSIVE`。
 *
 * 通过可重入属性与 `try/finally` 解锁对齐 JVM `synchronized` 语义，防止同线程重入或异常路径导致永久阻塞。
 */
@OptIn(ExperimentalForeignApi::class)
actual class PlatformLock actual constructor() {

    private val mutex = nativeHeap.alloc<pthread_mutex_t>()

    init {
        memScoped {
            val attr = alloc<pthread_mutexattr_t>()
            pthread_mutexattr_init(attr.ptr)
            pthread_mutexattr_settype(attr.ptr, PTHREAD_MUTEX_RECURSIVE)
            pthread_mutex_init(mutex.ptr, attr.ptr)
            pthread_mutexattr_destroy(attr.ptr)
        }
    }

    actual fun <T> withLock(block: () -> T): T {
        pthread_mutex_lock(mutex.ptr)
        return try {
            block()
        } finally {
            pthread_mutex_unlock(mutex.ptr)
        }
    }

    /**
     * 显式销毁底层 `pthread_mutex_t` 资源。
     *
     * 由于 Kotlin/Native 无可靠析构钩子，非常驻实例需主动调用；进程级长生命周期锁随进程退出回收。
     */
    fun dispose() {
        pthread_mutex_destroy(mutex.ptr)
    }
}
