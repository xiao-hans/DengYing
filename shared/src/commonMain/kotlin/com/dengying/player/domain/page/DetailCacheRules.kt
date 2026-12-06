package com.dengying.player.domain.page

import com.dengying.player.core.CmsSource
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.VideoItem
import com.dengying.player.core.capsOf

/**
 * 详情缓存合并与预取筛选规则（计划 22 §2 C1/C2）—— 纯模块，不依赖 UI 或网络。
 */
object DetailCacheRules {

    /**
     * 合并待写入 `detailCache` 的新条目与已有缓存条目（C2）。
     *
     * 规则：已有条目 `vod_play_url` 非空（`!isNullOrBlank()`）而新条目为空（`isNullOrBlank()`）时，
     * 保留已有条目，防止列表/推荐播种把已预取的完整详情降级成残缺条目；否则用新条目覆盖。
     */
    fun mergeForCache(existing: VideoItem?, incoming: VideoItem): VideoItem {
        if (existing != null && !existing.vod_play_url.isNullOrBlank() && incoming.vod_play_url.isNullOrBlank()) {
            return existing
        }
        return incoming
    }

    /**
     * 该源是否适合写入 `detailCache` 或参与详情预取。
     *
     * 排除 `SourceProtocol.Douban` 与 `caps.detail == false` 的源，避免不承接详情的首页/纯搜源
     * 占满 `detailCache` 或耗尽 `PREFETCH_DETAIL_MAX` 预取名额。
     */
    fun supportsDetailCache(source: CmsSource): Boolean =
        source.protocol != SourceProtocol.Douban && capsOf(source).detail
}
