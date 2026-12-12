package com.dengying.player.domain.page

import com.dengying.player.core.CmsSource
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import com.dengying.player.core.capsOf

/** 详情缓存的条目合并与预取筛选规则，不依赖 UI 或网络。 */
object DetailCacheRules {

    /**
     * 合并待写入 `detailCache` 的新旧条目，避免列表或推荐条目覆盖已预取的完整播放信息。
     *
     * 当已有条目的 `vod_play_url` 非空且新条目为空时保留已有条目，否则返回新条目。
     */
    fun mergeForCache(existing: VideoItem?, incoming: VideoItem): VideoItem {
        if (existing != null && !existing.vod_play_url.isNullOrBlank() && incoming.vod_play_url.isNullOrBlank()) {
            return existing
        }
        return incoming
    }

    /**
     * 判断指定源是否支持写入 `detailCache` 或参与详情预取。
     *
     * 排除 `SourceProtocol.Douban` 及不支持详情能力（`caps.detail == false`）的源。
     */
    fun supportsDetailCache(source: CmsSource): Boolean =
        source.protocol != SourceProtocol.Douban && capsOf(source).detail
}
