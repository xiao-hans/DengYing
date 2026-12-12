package com.dengying.player.data.cache

/**
 * [MediaCacheHost] 的 JVM 空实现，用于无 Android 运行时的纯 JVM 单元测试。
 *
 * 该平台不支持媒体缓存：`supported` 恒为 `false`，`getOrCreate()` 恒返回 `null`，`hasFailed()` 恒返回 `false`。
 */
actual object MediaCacheHost {
    actual val supported: Boolean = false


    actual fun getOrCreate(): Any? = null

    actual fun isReady(): Boolean = false

    actual fun hasFailed(): Boolean = false

    actual fun sizeBytes(): Long = 0L

    actual fun clear() = Unit
}
