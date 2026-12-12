package com.dengying.player.data.source.discover

import com.dengying.player.core.DiscoverFeed
import com.dengying.player.core.DiscoverItem
import com.dengying.player.core.DiscoverKind
import com.dengying.player.data.json.JsonX

/**
 * 发现层纯解析器，将各平台发现接口响应统一转换为 [DiscoverItem] 列表。
 *
 * 不涉及平台网络依赖，统一通过 [JsonX] 读取 JSON 字段。
 */
object DiscoverParser {

    /** 爱奇艺联想成功码（**字符串**，不是数字 200） */
    const val IQIYI_OK_CODE: String = "A00000"

    /**
     * 解析爱奇艺搜索联想响应为 [DiscoverFeed]。
     *
     * 直接按 JSON 解析响应体（不依赖响应头 `Content-Type`），并以 `aid > 0` 区分视频实体与纯联想词以过滤无效年份。
     */
    fun parseIqiyiSuggest(body: String?): DiscoverFeed {
        val raw = JsonX.parseObject(body)
            ?: return DiscoverFeed(DiscoverKind.IqiyiSuggest, err = "响应非 JSON")
        val code = JsonX.str(raw, "code")
        if (code != IQIYI_OK_CODE) {
            return DiscoverFeed(DiscoverKind.IqiyiSuggest, err = "code $code")
        }

        val rows = JsonX.optArray(raw, "data")
        val items = ArrayList<DiscoverItem>(JsonX.len(rows))
        for (i in 0 until JsonX.len(rows)) {
            val row = JsonX.optObjectAt(rows, i) ?: continue
            val name = JsonX.str(row, "name")
            if (name.isEmpty()) continue
            val aid = JsonX.long(row, "aid", 0L)
            items += DiscoverItem(
                title = name,
                subtitle = JsonX.str(row, "cname"),
                pic = JsonX.str(row, "picture_url"),
                year = JsonX.str(row, "year"),
                link = JsonX.str(row, "link"),
                externalId = if (aid > 0L) aid.toString() else "",
                kind = DiscoverKind.IqiyiSuggest,
                isEntity = aid > 0L,
            )
        }
        return DiscoverFeed(kind = DiscoverKind.IqiyiSuggest, items = items)
    }

    /**
     * 解析豆瓣榜单响应为 [DiscoverFeed]。
     *
     * 响应条目不包含年份，[DiscoverItem.year] 恒为空；若缺失 `data` 字段且包含风控提示消息，则直接透传提示。
     */
    fun parseDoubanAnime(
        body: String?,
        page: Int = 0,
        /** 顶层数组键名。`new_search_subjects` 是 `data`，老端点 `search_subjects` 是 `subjects` */
        arrayKey: String = "data",
    ): DiscoverFeed {
        val raw = JsonX.parseObject(body)
            ?: return DiscoverFeed(DiscoverKind.DoubanAnime, page = page, err = "响应非 JSON")

        val rows = JsonX.optArray(raw, arrayKey)
        if (rows == null) {
            val msg = JsonX.str(raw, "msg")
            return DiscoverFeed(
                kind = DiscoverKind.DoubanAnime,
                page = page,
                err = msg.ifEmpty { "榜单暂不可用，请稍后再试" },
            )
        }

        val items = ArrayList<DiscoverItem>(JsonX.len(rows))
        for (i in 0 until JsonX.len(rows)) {
            val row = JsonX.optObjectAt(rows, i) ?: continue
            val title = JsonX.str(row, "title")
            if (title.isEmpty()) continue
            items += DiscoverItem(
                title = title,
                subtitle = JsonX.str(row, "rate"),
                pic = JsonX.str(row, "cover"),
                year = "",
                link = JsonX.str(row, "url"),
                externalId = JsonX.str(row, "id"),
                kind = DiscoverKind.DoubanAnime,
                isEntity = true,
            )
        }
        return DiscoverFeed(kind = DiscoverKind.DoubanAnime, items = items, page = page)
    }
}
