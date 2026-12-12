package com.dengying.player.domain.search

import com.dengying.player.core.DiscoverFeed
import com.dengying.player.core.DiscoverItem

/** 发现层条目的展示与过滤纯规则集合，实体判定依据见 `DiscoverItem.isEntity`。 */
object DiscoverRules {

    /** 过滤搜索联想条目，仅保留具有实体链接的影视作品（`DiscoverItem.isEntity` 为 `true`）。 */
    fun suggestItems(feed: DiscoverFeed?): List<DiscoverItem> =
        feed?.items?.filter { it.isEntity } ?: emptyList()

    /** 过滤首页榜单条目，仅保留实体作品且封面 `pic` 非空的条目，确保海报卡片展示完整。 */
    fun rankingItems(feed: DiscoverFeed?): List<DiscoverItem> =
        feed?.items?.filter { it.isEntity && it.pic.isNotEmpty() } ?: emptyList()
}
