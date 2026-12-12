package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 文才（mw-movie 匿名接口）纯解析层，负责将响应体转换为领域对象。
 *
 * 不涉及网络请求与签名，统一基于 [JsonX] 进行宽松 JSON 取值，并对数字与字符串双态的 `nid` 做显式处理。
 */
object WencaiParser {

    /** 文才接口把 `code` 放在响应体外层，缺省按成功处理（与 `optInt("code", 200)` 一致） */
    const val OK_CODE = 200

    private const val PLAY_FROM = "文采蓝光"

    fun failed(
        source: CmsSource,
        page: Int,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ): FetchResult = FetchResult(
        outcome = outcome, page = page, sourceName = source.name, err = err,
    )

    /**
     * 将搜索响应解析为 [FetchResult]。
     *
     * 从 `data.result.list` 提取条目列表，总数取 `data.result.totalCount`（缺省时回退为列表长度）。
     */
    fun parseSearch(source: CmsSource, body: String?): FetchResult {
        val raw = JsonX.parseObject(body) ?: return failed(source, 1, "响应非 JSON")
        val code = JsonX.int(raw, "code", OK_CODE)
        if (code != OK_CODE) return failed(source, 1, "code $code")

        val block = JsonX.optObject(JsonX.optObject(raw, "data"), "result")
        val rows = JsonX.optArray(block, "list")

        val items = ArrayList<VideoItem>(JsonX.len(rows))
        for (i in 0 until JsonX.len(rows)) {
            val row = JsonX.optObjectAt(rows, i) ?: continue
            val id = JsonX.long(row, "vodId", 0L)
            if (id <= 0) continue
            items += VideoItem(
                vod_id = id,
                vod_name = JsonX.str(row, "vodName", ""),
                vod_pic = JsonX.str(row, "vodPic", ""),
                vod_remarks = JsonX.str(row, "vodRemarks", ""),
                _source = source.key,
            )
        }

        val outcome = if (items.isNotEmpty()) {
            RequestOutcome.SuccessWithData
        } else {
            RequestOutcome.SuccessNoData
        }
        return FetchResult(
            outcome = outcome,
            items = items,
            page = 1,
            pageCount = 1,
            total = JsonX.int(block, "totalCount", items.size),
            sourceName = source.name,
        )
    }

    /**
     * 将详情响应解析为 [VideoItem]。
     *
     * 以 `"$name$$$nid"` 拼接剧集换链 token，集名依次回落 `name`、`title` 或 `"第 N 集"`；业务码非 200、缺失 `data` 或剧集列表为空时返回 `null`。
     */
    fun parseDetail(source: CmsSource, body: String?, vodId: Long): VideoItem? {
        val raw = JsonX.parseObject(body) ?: return null
        val code = JsonX.int(raw, "code", OK_CODE)
        if (code != OK_CODE) return null
        val d = JsonX.optObject(raw, "data") ?: return null

        val eps = JsonX.optArray(d, "episodeList")
        val parts = ArrayList<String>(JsonX.len(eps))
        for (i in 0 until JsonX.len(eps)) {
            val e = JsonX.optObjectAt(eps, i) ?: continue
            val nid = nidOf(e)
            if (nid.isEmpty()) continue
            val name = JsonX.str(e, "name", "").ifEmpty {
                JsonX.str(e, "title", "").ifEmpty { "第${i + 1}集" }
            }
            parts += "$name\$$nid"
        }

        return VideoItem(
            vod_id = vodId,
            vod_name = JsonX.str(d, "vodName", ""),
            vod_pic = JsonX.str(d, "vodPic", ""),
            vod_actor = JsonX.str(d, "vodActor", ""),
            vod_remarks = JsonX.str(d, "vodRemarks", ""),
            vod_content = stripHtml(JsonX.str(d, "vodContent", "")),
            vod_play_from = if (parts.isNotEmpty()) PLAY_FROM else "",
            vod_play_url = parts.joinToString("#"),
            _source = source.key,
        )
    }

    /**
     * 提取数字或字符串双态的 `nid` 字段。
     *
     * 优先判断数值类型并走 `JsonX.longOf` 取整转文本，避免浮点数产生小数尾缀；其余情况走 `JsonX.textOf`。
     */
    fun nidOf(row: JsonObject?): String {
        val e = row?.get("nid") ?: return ""
        if (JsonX.isNull(e)) return ""
        val p = e as? JsonPrimitive
        if (p != null && p.isString) return p.content
        return JsonX.longOf(e, 0L).toString()
    }

    /**
     * 将播放换链响应解析为 [PlayResolveResult]。
     *
     * 提取并裁剪 `data.list[0].url`，直连播放地址不附加额外请求头。
     */
    fun parsePlay(body: String?): PlayResolveResult {
        val raw = JsonX.parseObject(body) ?: return PlayResolveResult()
        val list = JsonX.optArray(JsonX.optObject(raw, "data"), "list")
        if (JsonX.len(list) == 0) return PlayResolveResult()
        val u = JsonX.str(JsonX.optObjectAt(list, 0), "url", "").trim()
        return PlayResolveResult(url = u, headers = "")
    }

    /**
     * 从换链 token 里取出 `nid`：带 `http` 前缀时取最后一段路径，否则原样返回。
     *
     * 原实现写在内联 `if (token.startsWith("http"))`，这里提成函数便于单测。
     */
    fun nidOfToken(token: String): String {
        if (token.isEmpty()) return ""
        return if (token.startsWith("http")) {
            token.substringAfterLast('/').ifEmpty { token }
        } else {
            token
        }
    }

    /**
     * 清理片源简介中的 HTML 标签与实体（大小写不敏感）。
     *
     * 按固定顺序处理：换行标签转换行符、剔除其余标签、解码常见实体、压缩多余空行。
     */
    fun stripHtml(value: String): String = value
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("</p>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]*>"), "")
        .replace(Regex("&nbsp;", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("&amp;", RegexOption.IGNORE_CASE), "&")
        .replace(Regex("&lt;", RegexOption.IGNORE_CASE), "<")
        .replace(Regex("&gt;", RegexOption.IGNORE_CASE), ">")
        .replace(Regex("&quot;", RegexOption.IGNORE_CASE), "\"")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}
