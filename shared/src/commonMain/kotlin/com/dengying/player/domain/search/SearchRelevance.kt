package com.dengying.player.domain.search

import com.dengying.player.core.VideoItem

/**
 * 对多源聚合后的搜索结果按关键词匹配度进行稳定重排。
 *
 * 按归一化标题命中档位计基础分（精确 100 / 前缀 80 / 子串 60 / 分词覆盖率最高 40），辅以年份（+3）和至少 2 字符匹配的演职员（+2）弱加成，同分项严格保留原始输入顺序。
 */
object SearchRelevance {

    /**
     * 按关键词相关度对结果重排，返回新列表；输入列表与元素均不修改。
     * 关键词为空（归一化后）时原样返回，避免空词把所有分数打成 0 后仍做一次无意义排序。
     */
    fun rank(items: List<VideoItem>, keyword: String): List<VideoItem> {
        val kw = TitleKey.normalizeTitle(keyword)
        if (kw.isEmpty() || items.isEmpty()) return items

        data class Scored(val item: VideoItem, val score: Int, val index: Int)

        return items
            .mapIndexed { index, item -> Scored(item, score(item, kw), index) }
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.index })
            .map { it.item }
    }

    private fun score(item: VideoItem, kw: String): Int {
        val title = TitleKey.normalizeTitle(item.vod_name)
        val base = when {
            title == kw -> 100
            title.startsWith(kw) -> 80
            title.contains(kw) -> 60
            else -> {
                val tokens = kw.split(' ', '\t', '\n', '\r').filter { it.isNotEmpty() }
                if (tokens.isEmpty()) 0
                else {
                    val hit = tokens.count { title.contains(it) }
                    val tokenScore = (40.0 * hit / tokens.size).toInt()
                    val charScore = if (kw.length >= 2 && !kw.contains(' ')) {
                        val matched = kw.count { title.contains(it) }
                        (30.0 * matched / kw.length).toInt()
                    } else 0
                    maxOf(tokenScore, charScore)
                }
            }
        }

        var bonus = 0
        val kwYear = TitleKey.parseYear(kw)
        if (kwYear > 0 && TitleKey.parseYear(item.vod_year) == kwYear) bonus += 3
        if (kw.length >= 2) {
            if (item.vod_actor?.let { TitleKey.normalizeTitle(it).contains(kw) } == true) bonus += 2
            if (item.vod_director?.let { TitleKey.normalizeTitle(it).contains(kw) } == true) bonus += 2
        }
        return base + bonus
    }
}
