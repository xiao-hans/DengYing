package com.dengying.player.ui.pages

import com.dengying.player.core.VideoItem
import com.dengying.player.core.capsOf
import kotlin.random.Random

/** 发现页无限流：每批追加的条数（滚近尾部 +1 批） */
internal const val DISCOVER_BATCH = 9

/**
 * 发现页单条视频卡片的数据封装。
 *
 * @property vod 影片信息
 * @property round 洗牌轮次，编码进 [key] 以区分同一影片在不同轮次中的展示项并避免列表键冲突
 */
internal data class DiscoverEntry(val vod: VideoItem, val round: Int) {
    val key: String get() = "$round:${vod.vod_id}"
}

/**
 * 发现页纯逻辑取片器：在单轮内按洗牌顺序无重复遍历当前片池，取尽后递增轮次并重新洗牌。
 *
 * 每次取批时读取最新片池以吸纳分页扩容，不持有 Compose 状态以便单测。
 */
internal class DiscoverFeedSource(
    private val batch: Int = DISCOVER_BATCH,
    /** 洗牌函数（注入以便单测确定性；默认按 round 作种子） */
    private val shuffle: (List<VideoItem>, Int) -> List<VideoItem> = { pool, round ->
        pool.shuffled(Random(round))
    },
) {
    private var round = -1
    private var order: List<VideoItem> = emptyList()
    private var cursor = 0

    /** 当前轮次（尚未开始为 -1） */
    val currentRound: Int get() = round

    /** 取下一批卡片；池子为空返回空表（调用方继续显示空态，不放宽） */
    fun nextBatch(pool: List<VideoItem>): List<DiscoverEntry> {
        val unique = pool.distinctBy { it.vod_id }
        if (unique.isEmpty()) return emptyList()
        val out = ArrayList<DiscoverEntry>(batch)
        var guard = 0
        while (out.size < batch && guard++ < batch) {
            if (round < 0 || cursor >= order.size) startRound(unique)
            while (cursor < order.size && out.size < batch) {
                val v = order[cursor++]
                if (unique.none { it.vod_id == v.vod_id }) continue
                out += DiscoverEntry(v, round)
            }
        }
        return out
    }

    private fun startRound(unique: List<VideoItem>) {
        round++
        order = shuffle(unique, round)
        cursor = 0
    }
}

/** 判断影片条目是否准入发现页推荐流：仅当其来源在 [repo] 中处于启用状态且无已知播放缺口（`playGap`）时返回 `true`。 */
internal fun playableInDiscover(
    item: VideoItem,
    repo: com.dengying.player.data.source.SourceRepository,
): Boolean {
    val key = item._source ?: return false
    val src = com.dengying.player.core.CmsSources.byKey(key) ?: return false
    return repo.isSourceEnabled(src) && src.playGap.isNullOrEmpty() && capsOf(src).detail
}
