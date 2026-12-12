package com.dengying.player.core

/**
 * CMS 采集协议的视频条目数据模型。
 *
 * 字段名保持协议原始 `vod_*` 命名不变，避免映射歧义并与本地持久化结构保持一致。
 */
data class VideoItem(
    val vod_id: Long = 0,
    val vod_name: String = "",
    val vod_pic: String = "",
    /** 横版海报（豆瓣 cover_url / 推荐位 large）；空串 = 回落到 [vod_pic] */
    val vod_pic_land: String = "",
    /** 豆瓣 card_subtitle 原串（如 `2026 / 美国 / 科幻 惊悚 / 导演 / 演员`），整串直传 */
    val vod_subtitle: String = "",
    /** 评分文本；空串 = 无评分（不显示 0 分） */
    val vod_rating: String = "",
    /** 类型角标（豆瓣取 card_subtitle 第三段第一个类型，如 `科幻`）；空串 = 不显示 */
    val vod_genre: String = "",
    /** 附加状态角标，如 `新上架`；空串 = 不显示 */
    val vod_badge: String = "",
    /** 更新状态，如 "更新至40集" */
    val vod_remarks: String? = null,
    val vod_year: String? = null,
    val vod_area: String? = null,
    val vod_lang: String? = null,
    val vod_actor: String? = null,
    val vod_director: String? = null,
    /** 简介 */
    val vod_content: String? = null,
    /** 播放源组名，多个用 $$$ 分隔 */
    val vod_play_from: String? = null,
    /** 剧集列表，格式: 第01集$url#第02集$url */
    val vod_play_url: String? = null,
    val type_name: String? = null,
    /** 原站寻址串（详情页绝对地址）：数字 id 无法寻址的源（如 slug 型路径）用它取详情 */
    val vod_uri: String? = null,
    /** 来源标识（本地附加，协议里没有这个字段） */
    val _source: String? = null,
)

/** 单集 */
data class Episode(
    val name: String,
    val url: String,
)

/** 播放线路 */
data class PlayLine(
    val name: String,
    val episodes: List<Episode>,
)

/** CMS 接口响应 */
data class CmsResponse(
    val code: Int = 0,
    val msg: String = "",
    val page: Int = 0,
    val pagecount: Int = 0,
    val limit: String = "",
    val total: Int = 0,
    val list: List<VideoItem> = emptyList(),
    val `class`: List<CmsClass> = emptyList(),
)

/** 分类 */
data class CmsClass(
    val type_id: Int = 0,
    val type_name: String = "",
    /** 父分类 id，顶级为 0；用于收集子分类 */
    val type_pid: Int? = null,
)

/** 收藏记录 */
data class FavoriteItem(
    val vod_id: Long = 0,
    val vod_name: String = "",
    val vod_pic: String = "",
    val source: String = "",
    val addTime: Long = 0,
    /** 原站寻址串，随条目一起落盘，保证 slug 型源也能从收藏直达详情 */
    val vod_uri: String? = null,
)

/** 播放历史 */
data class HistoryItem(
    val vod_id: Long = 0,
    val vod_name: String = "",
    val vod_pic: String = "",
    val source: String = "",
    val episodeIndex: Int = 0,
    val episodeName: String = "",
    /** 播放进度（毫秒） */
    val position: Long = 0,
    val duration: Long = 0,
    val updateTime: Long = 0,
    /** 原站寻址串，随历史一起落盘，保证 slug 型源也能续播 */
    val vod_uri: String? = null,
)

/**
 * 将 `$$$` 分隔的线路名与剧集地址字段解析为结构化 [PlayLine] 列表。
 *
 * 线路名缺失时按 1 起序号补全为 `线路N`；剧集项按首个 `$` 分割名称与地址，无有效剧集的线路整组丢弃。
 */
fun parsePlayLines(from: String?, url: String?): List<PlayLine> {
    if (url.isNullOrEmpty()) return emptyList()
    val fromNames: List<String> = if (from.isNullOrEmpty()) emptyList() else from.split("$$$")
    val urlGroups: List<String> = url.split("$$$")

    val lines = ArrayList<PlayLine>(urlGroups.size)
    for (i in urlGroups.indices) {
        val eps = parseEpisodes(urlGroups[i])
        if (eps.isEmpty()) continue
        lines += PlayLine(
            name = if (fromNames.size > i) fromNames[i] else "线路${i + 1}",
            episodes = eps,
        )
    }
    return lines
}

/**
 * 解析单组剧集字符串。
 *
 * 用 `indexOf('$')` 而非 `split('$')`：见 [parsePlayLines] 第 2 点。
 */
fun parseEpisodes(group: String?): List<Episode> {
    if (group.isNullOrEmpty()) return emptyList()
    val result = ArrayList<Episode>()
    for (part in group.split('#')) {
        if (part.isEmpty()) continue
        val idx = part.indexOf('$')
        if (idx < 0) continue
        val name = part.substring(0, idx)
        val url = part.substring(idx + 1)
        if (isPlayableEntry(url)) {
            result += Episode(name = name, url = url)
        }
    }
    return result
}

/** 形如 `/[\s<>"']/` 的空白与尖括号引号判定，用一次遍历避免建正则对象 */
private fun hasBadChar(url: String): Boolean {
    for (c in url) {
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r' ||
            c == '<' || c == '>' || c == '"' || c == '\''
        ) {
            return true
        }
    }
    return false
}

/**
 * 判断播放条目字符串是否为有效的可播入口或待换链标识。
 *
 * 接受 `http(s)://`、协议相对 `//` 地址，以及非空且不含空白或尖括号的源侧标识（播放前由 `resolveSourcePlay` 解析为真实地址）。
 */
fun isPlayableEntry(url: String?): Boolean {
    if (url.isNullOrEmpty()) return false
    if (url.startsWith("http") || url.startsWith("//")) return true
    return !hasBadChar(url)
}
