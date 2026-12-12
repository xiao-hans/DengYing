package com.dengying.player.core

import com.dengying.player.platform.UrlCodec

/**
 * 发现层条目来源类型。
 *
 * 与表示站内可换链播放源的 [CmsSource] 独立，发现层条目仅提供站外元数据及详情页地址。
 */
enum class DiscoverKind(
    /** 展示名 */
    val label: String,
) {
    /** 豆瓣动漫榜单（`movie.douban.com/j/new_search_subjects?tags=动漫`） */
    DoubanAnime("豆瓣动漫"),

    /** 爱奇艺搜索联想（`suggest.video.iqiyi.com`） */
    IqiyiSuggest("爱奇艺联想"),
}

/**
 * 发现层条目数据模型，独立于可播放的 [VideoItem]。
 *
 * 发现层条目既包含站外影视作品（字符串 ID、无 `_source` 源标识），也包含候选搜索联想词，具体形态差异由 [isEntity] 与 [year] 等字段显式区分。
 */
data class DiscoverItem(
    /** 显示名。豆瓣 `title`；爱奇艺 `name` */
    val title: String = "",
    /** 副标题。豆瓣 `rate`（字符串如 "9.0"，空串表示暂无评分）；爱奇艺空 */
    val subtitle: String = "",
    /** 封面。豆瓣 `cover`；爱奇艺 `picture_url`（联想词为空串） */
    val pic: String = "",
    /**
     * 年份。豆瓣**没有这个字段**（恒空串）；爱奇艺 `year`。
     *
     * 注意：爱奇艺联想词一律返回 `2026`（当前年），**不可信**，不要用它做筛选。
     */
    val year: String = "",
    /** 站外详情页地址。豆瓣 `url`；爱奇艺 `link`（联想词为空串） */
    val link: String = "",
    /**
     * 站外 id。豆瓣 `id`（字符串，如 "37421775"）；爱奇艺 `vid`（长整数，联想词为 0）。
     *
     * 统一成字符串保存，因为豆瓣的 id 天生是字符串，转 Long 会丢前导位风险。
     */
    val externalId: String = "",
    /** 来源 */
    val kind: DiscoverKind = DiscoverKind.IqiyiSuggest,
    /**
     * 标识当前条目是否为实体作品（豆瓣恒为 `true`，爱奇艺以 `aid > 0` 判定）。
     *
     * 为 `false` 时表示候选搜索联想词，UI 应渲染为可点击关键词而非作品卡片。
     */
    val isEntity: Boolean = true,
)

/**
 * 发现层单次拉取的结果封装。
 *
 * 不复用 [FetchResult]，以避免发现层外部限流或风控导致的暂态失败污染站内源健康度统计（`SourceHealthRules` / `SearchNotice`）；仅保留 [items] 与面向用户的错误提示 [err]。
 */
data class DiscoverFeed(
    val kind: DiscoverKind,
    val items: List<DiscoverItem> = emptyList(),
    /** 页号，从 0 起（豆瓣 `start` 就是 0 基数） */
    val page: Int = 0,
    /** 面向用户的失败说明；空表示成功 */
    val err: String = "",
) {
    val hasData: Boolean get() = items.isNotEmpty()
}

/**
 * 发现层端点 URL 构造 —— 单独成函数以便单测钉住拼接，
 * 避免 URL 拼装散落在解析代码里（P3 起全仓的既有约定）。
 */
object DiscoverQuery {

    const val IQIYI_SUGGEST_BASE: String = "https://suggest.video.iqiyi.com/"
    const val DOUBAN_SEARCH_BASE: String = "https://movie.douban.com/j/new_search_subjects"

    /** 豆瓣榜单查询接口的基础地址，作为 [DOUBAN_SEARCH_BASE] 的替代端点提供更稳定的分页响应。 */
    const val DOUBAN_SUBJECTS_BASE: String = "https://movie.douban.com/j/search_subjects"

    /** 豆瓣动漫榜单默认标签 */
    const val DOUBAN_ANIME_TAG: String = "动漫"

    /** 豆瓣榜单接口单页返回的默认条数上限。 */
    const val DOUBAN_PAGE_SIZE: Int = 20

    /** 构造爱奇艺搜索联想请求地址，`p=1` 与 `t=0` 为移动端接口固定参数。 */
    fun iqiyiSuggestUrl(keyword: String): String =
        IQIYI_SUGGEST_BASE +
            "?if=mobile&key=" + UrlCodec.encode(keyword) +
            "&p=1&t=0"

    /**
     * 豆瓣条目搜索（动漫标签）。
     *
     * [start] 是 0 基偏移量（不是页号）。`sort=U` = 按「近期热度」。
     */
    fun doubanAnimeUrl(start: Int = 0, tag: String = DOUBAN_ANIME_TAG): String {
        val s = if (start < 0) 0 else start
        return DOUBAN_SEARCH_BASE +
            "?sort=U&range=0," + DOUBAN_PAGE_SIZE +
            "&tags=" + UrlCodec.encode(tag) +
            "&start=" + s
    }

    /**
     * 构造豆瓣分类榜单请求地址（`search_subjects` 接口）。
     *
     * 条目字段与 [doubanAnimeUrl] 兼容，仅顶层数组名不同（`subjects` 与 `data`），共用同一解析器。
     *
     * @param type 豆瓣粗分类，`movie` 或 `tv`
     * @param tag 中文细分标签，如「热门」「综艺」「日本动画」
     * @param start 0 基偏移量
     */
    fun doubanRankingUrl(type: String, tag: String, start: Int = 0): String {
        val s = if (start < 0) 0 else start
        return DOUBAN_SUBJECTS_BASE +
            "?type=" + UrlCodec.encode(type) +
            "&tag=" + UrlCodec.encode(tag) +
            "&sort=recommend&page_limit=" + DOUBAN_PAGE_SIZE +
            "&page_start=" + s
    }

    /** 豆瓣 `start` 偏移量 → 页号（0 基） */
    fun doubanPageOf(start: Int): Int = if (start < 0) 0 else start / DOUBAN_PAGE_SIZE
}

/** 首页分类到豆瓣榜单 `(type, tag)` 的纯数据映射，供界面筛选与单元测试复用。 */
object DoubanRankingTag {

    /** 豆瓣 `type` 粗分类 */
    const val TYPE_MOVIE = "movie"
    const val TYPE_TV = "tv"
    /** 豆瓣「短片」粗分类，用于请求短剧榜单（`tv` 分类下无短剧数据）。 */
    const val TYPE_MV = "mv"

    /**
     * 分类名 → (type, tag)；未知分类返回 null（**不回落第一个**——与
     * `CmsSources.byKey` 同一口径：猜一个错的榜单比不显示更糟）。
     */
    fun of(category: String): Pair<String, String>? = when (category) {
        "电影" -> TYPE_MOVIE to "热门"
        "电视剧" -> TYPE_TV to "热门"
        "综艺" -> TYPE_TV to "综艺"
        "动漫" -> TYPE_TV to "日本动画"
        "短剧" -> TYPE_MV to "短剧"
        "记录片" -> TYPE_MOVIE to "纪录片"
        else -> null
    }
}
