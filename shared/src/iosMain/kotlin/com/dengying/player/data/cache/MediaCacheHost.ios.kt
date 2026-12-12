package com.dengying.player.data.cache

/**
 * [MediaCacheHost] 的 iOS 平台空实现桩。
 *
 * 因 iOS 媒体缓存方案尚未接入，`supported` 与 `hasFailed` 均恒为 `false`，避免影响 [MediaCache.warmUp] 的后续启用判断。
 */
actual object MediaCacheHost {
    actual val supported: Boolean = false


    actual fun getOrCreate(): Any? = null

    actual fun isReady(): Boolean = false

    actual fun hasFailed(): Boolean = false

    actual fun sizeBytes(): Long = 0L

    actual fun clear() = Unit
}
