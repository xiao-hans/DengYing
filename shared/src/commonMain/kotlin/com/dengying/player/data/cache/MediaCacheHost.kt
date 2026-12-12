package com.dengying.player.data.cache

/**
 * 平台媒体缓存实例持有者，在进程内以单例管理缓存生命周期。
 *
 * 通过 [cacheHandle] 返回不透明句柄隔离具体平台类型；[getOrCreate] 须在 IO 线程调用且幂等，失败时置位 [hasFailed] 并返回 `null` 而不抛异常；[clear] 释放实例、删除磁盘数据并重置失败状态；[sizeBytes] 在未就绪时返回 `0` 且不触发初始化。
 */
expect object MediaCacheHost {

    /** 当前平台是否已实现媒体磁盘缓存，未实现平台上的 [MediaCache.isEnabled] 恒为 `false`。 */
    val supported: Boolean

    /**
     * 取（必要时创建）平台缓存实例。
     *
     * 必须在 IO 线程调用。失败返回 null 并记下失败标记，后续调用不再重试。
     */
    fun getOrCreate(): Any?

    /** 实例是否已就绪（不触发初始化）。 */
    fun isReady(): Boolean

    /** 是否已初始化失败过（不触发初始化）。 */
    fun hasFailed(): Boolean

    /** 当前占用字节数；未就绪返回 0。 */
    fun sizeBytes(): Long

    /** 释放实例并删除磁盘数据，同时重置失败标记。 */
    fun clear()
}
