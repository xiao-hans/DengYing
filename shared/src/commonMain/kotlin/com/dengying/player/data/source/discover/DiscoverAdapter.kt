package com.dengying.player.data.source.discover

import com.dengying.player.core.DiscoverFeed
import com.dengying.player.core.DiscoverKind
import com.dengying.player.core.DiscoverQuery
import com.dengying.player.data.net.HttpClient

/**
 * 发现层适配器，负责发起榜单与联想请求并将解析委托给 [DiscoverParser]。
 *
 * 复用通用 `HttpClient` 拉取单次列表，失败结果不计入片源健康四态判定。
 */
object DiscoverAdapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    /** 请求爱奇艺搜索联想列表，附加 `Referer` 与 JSON `Accept` 请求头。 */
    suspend fun iqiyiSuggest(keyword: String): DiscoverFeed {
        val kw = keyword.trim()
        if (kw.isEmpty()) {
            return DiscoverFeed(DiscoverKind.IqiyiSuggest, err = "请输入关键词")
        }
        val r = HttpClient.get(
            DiscoverQuery.iqiyiSuggestUrl(kw),
            mapOf(
                "User-Agent" to HttpClient.UA_SYSTEM,
                "Referer" to "https://www.iqiyi.com/",
                "Accept" to "application/json, text/plain, */*",
            ),
            CONNECT_MS, READ_MS,
        )
        if (r.status != 200) {
            return DiscoverFeed(DiscoverKind.IqiyiSuggest, err = "HTTP ${r.status}")
        }
        return DiscoverParser.parseIqiyiSuggest(r.body)
    }

    /**
     * 请求豆瓣分类榜单（`search_subjects` 端点），响应解析复用 [DiscoverParser.parseDoubanAnime]。
     *
     * @param type 豆瓣粗分类，`movie` 或 `tv`
     * @param tag 细分标签（如「热门」「综艺」「日本动画」）
     */
    suspend fun doubanRanking(type: String, tag: String, start: Int = 0): DiscoverFeed {
        val page = DiscoverQuery.doubanPageOf(start)
        val r = HttpClient.get(
            DiscoverQuery.doubanRankingUrl(type, tag, start),
            mapOf(
                "User-Agent" to HttpClient.UA_PC,
                "Accept" to "application/json, text/javascript, */*; q=0.01",
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to "https://movie.douban.com/",
            ),
            CONNECT_MS, READ_MS,
        )
        if (r.status != 200) {
            return DiscoverFeed(DiscoverKind.DoubanAnime, page = page, err = "HTTP ${r.status}")
        }
        return DiscoverParser.parseDoubanAnime(r.body, page, arrayKey = "subjects")
    }

    /**
     * 请求豆瓣动漫榜单（`new_search_subjects` 端点）。
     *
     * 遇风控响应时直接返回提示，不自动重试或更换 UA。
     */
    suspend fun doubanAnime(start: Int = 0): DiscoverFeed {
        val page = DiscoverQuery.doubanPageOf(start)
        val r = HttpClient.get(
            DiscoverQuery.doubanAnimeUrl(start),
            mapOf(
                "User-Agent" to HttpClient.UA_PC,
                "Accept" to "application/json, text/javascript, */*; q=0.01",
                "X-Requested-With" to "XMLHttpRequest",
                "Referer" to "https://movie.douban.com/",
            ),
            CONNECT_MS, READ_MS,
        )
        if (r.status != 200) {
            return DiscoverFeed(DiscoverKind.DoubanAnime, page = page, err = "HTTP ${r.status}")
        }
        return DiscoverParser.parseDoubanAnime(r.body, page)
    }
}
