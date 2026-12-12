package com.dengying.player.data.cache

import com.dengying.player.platform.ioDispatcher
import kotlinx.coroutines.withContext

/**
 * 媒体数据磁盘缓存的跨平台决策层，首次启动默认关闭。
 *
 * 统一管理缓存开关、容量上限、预热时机与占用查询语义，底层磁盘缓存实例委托给 [MediaCacheHost] 各平台实现。
 */
object MediaCache {

    /** 缓存上限（MB） */
    const val LIMIT_MB = 500L

    /** 用户缓存偏好开关，默认关闭；实际是否生效需结合平台支持状态，见 [isEnabled]。 */
    private var enabled = false

    /** 当前是否真正启用缓存：用户已开启且平台实现了缓存。 */
    val isEnabled: Boolean
        get() = enabled && MediaCacheHost.supported

    /** 由设置层写入用户偏好；平台不支持时 [isEnabled] 仍为 false。 */
    fun setEnabled(on: Boolean) {
        enabled = on
    }

    /**
     * 预热平台缓存实例；因底层缓存构造同步阻塞，应在 IO 线程调用后再回主线程操作播放器。
     *
     * 缓存未启用、已就绪或初始化失败时直接返回。
     */
    suspend fun warmUp() {
        if (!isEnabled) return
        if (MediaCacheHost.isReady() || MediaCacheHost.hasFailed()) return
        withContext(ioDispatcher) { MediaCacheHost.getOrCreate() }
    }

    /**
     * 清空缓存（设置项用）。
     *
     * 即使当前开关关闭也允许清理历史缓存；平台不支持时无操作。
     */
    fun clear() {
        if (!MediaCacheHost.supported) return
        MediaCacheHost.clear()
    }

    /** 当前缓存占用字节数（供设置页显示）。平台不支持时恒为 0。 */
    fun sizeBytes(): Long =
        if (!MediaCacheHost.supported) 0L else MediaCacheHost.sizeBytes()
}
