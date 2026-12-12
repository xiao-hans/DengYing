package com.dengying.player.data.cache

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache

/**
 * 将跨平台缓存宿主 [MediaCacheHost] 提供的实例适配为 Media3 `DataSource.Factory`，作为 `:app` 层唯一的 Media3 缓存桥接点。
 */
@OptIn(UnstableApi::class)
object MediaCacheDataSource {

    /**
     * 用本地媒体缓存包装上游数据源工厂，默认启用 `FLAG_BLOCK_ON_CACHE` 与 `FLAG_IGNORE_CACHE_ON_ERROR`（缓存异常时直连上游）。
     *
     * @param upstream 原始网络数据源工厂
     * @return 带缓存的数据源工厂；缓存关闭、未就绪或类型不符时原样返回 `upstream`
     */
    fun wrap(upstream: DataSource.Factory): DataSource.Factory {
        if (!MediaCache.isEnabled) return upstream
        val cache = MediaCacheHost.getOrCreate() as? SimpleCache ?: return upstream
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(
                CacheDataSource.FLAG_BLOCK_ON_CACHE or
                    CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
            )
    }
}
