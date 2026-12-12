package com.dengying.player.data.cache

/**
 * [MediaCacheHost] 的 OHOS 占位实现，当前暂不支持本地媒体缓存。
 *
 * `supported` 与 `isReady()` 均返回 `false`，`hasFailed()` 亦返回 `false` 以表示未实现而非缓存初始化失败。
 */
actual object MediaCacheHost {
    actual val supported: Boolean = false

    actual fun getOrCreate(): Any? = null

    actual fun isReady(): Boolean = false

    actual fun hasFailed(): Boolean = false

    actual fun sizeBytes(): Long = 0L

    actual fun clear() {
    }
}
