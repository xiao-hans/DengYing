package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX

/**
 * 米米4k（MINO）纯 Kotlin 解析层，负责响应解析与请求体构造，不包含网络请求或平台依赖。
 *
 * 统一通过 [JsonX] 读取字段，以保持宽容默认值、字面量 `null` 及数字文本转换语义一致。
 */
object MinoParser {

    /** `/parse` 配额用尽业务码（40311「今日免费次数已用完」，换 X-Device-ID 即重置） */
    const val QUOTA_CODE = 40311

    /**
     * 将搜索响应 JSON 解析为 [FetchResult]。
     *
     * 兼容多候选字段命名（如 `vod_id`/`id`、`vod_pic`/`pic`）。
     */
    fun search(body: String, source: CmsSource): FetchResult {
        val raw = JsonX.parseObject(body)
            ?: return failed(source, "响应非 JSON", RequestOutcome.ParseFailed)
        val code = JsonX.int(raw, "code", 0)
        if (code != 0) return failed(source, "code $code")

        val data = JsonX.optObject(raw, "data")
        val rows = JsonX.optArray(data, "list")
        val items = ArrayList<VideoItem>(JsonX.len(rows))
        for (i in 0 until JsonX.len(rows)) {
            val row = JsonX.optObjectAt(rows, i) ?: continue
            val id = if (JsonX.has(row, "vod_id")) {
                JsonX.long(row, "vod_id", 0L)
            } else {
                JsonX.long(row, "id", 0L)
            }
            if (id <= 0) continue
            items += VideoItem(
                vod_id = id,
                vod_name = JsonX.str(row, "vod_name").ifEmpty { JsonX.str(row, "title") },
                vod_pic = JsonX.str(row, "vod_pic").ifEmpty { JsonX.str(row, "pic") },
                vod_remarks = JsonX.str(row, "vod_remarks")
                    .ifEmpty { JsonX.str(row, "vod_year").ifEmpty { "更新中" } },
                _source = source.key,
            )
        }
        val outcome =
            if (items.isNotEmpty()) RequestOutcome.SuccessWithData else RequestOutcome.SuccessNoData
        return FetchResult(
            outcome = outcome,
            items = items,
            page = 1,
            pageCount = 1,
            total = JsonX.int(data, "total", items.size),
            sourceName = source.name,
        )
    }

    /** 详情响应 → 条目；`code != 0` 或结构不合规返回 `null` */
    fun detail(body: String, vodId: Long, source: CmsSource): VideoItem? {
        val raw = JsonX.parseObject(body) ?: return null
        if (JsonX.int(raw, "code", 0) != 0) return null
        val v = JsonX.optObject(raw, "data") ?: return null

        return VideoItem(
            vod_id = vodId,
            vod_name = JsonX.str(v, "vod_name"),
            vod_pic = JsonX.str(v, "vod_pic"),
            vod_remarks = JsonX.str(v, "vod_remarks").ifEmpty { JsonX.str(v, "vod_year") },
            vod_actor = JsonX.str(v, "vod_actor").ifEmpty { JsonX.str(v, "vod_director") },
            vod_content = stripHtml(
                JsonX.str(v, "vod_content").ifEmpty { JsonX.str(v, "vod_blurb") }
            ),
            vod_play_from = JsonX.str(v, "vod_play_from"),
            vod_play_url = JsonX.str(v, "vod_play_url"),
            _source = source.key,
        )
    }

    /**
     * 构造 `/parse` 换链请求的 JSON 字符串。
     *
     * `vod_id` 字段必须序列化为整数类型，不能输出为字符串。
     */
    fun buildParseBody(token: String, from: String, vodId: Long): String =
        JsonX.buildObject(
            "url" to token,
            "from" to from,
            "vod_id" to vodId,
        ).toString()

    /** 判断 `/parse` 响应是否因游客每日免费配额耗尽而失败（业务码 `40311`）。 */
    fun quotaExceeded(body: String): Boolean {
        val raw = JsonX.parseObject(body) ?: return false
        return JsonX.int(raw, "code", 0) == QUOTA_CODE
    }

    /** `/parse` 响应 → 播放地址 */
    fun parsePlay(body: String): PlayResolveResult {
        val raw = JsonX.parseObject(body) ?: return PlayResolveResult()
        if (JsonX.int(raw, "code", 0) != 0) return PlayResolveResult()
        val d = JsonX.optObject(raw, "data") ?: return PlayResolveResult()
        val url = JsonX.str(d, "url")
            .ifEmpty { JsonX.str(d, "play_url") }
            .ifEmpty { JsonX.str(d, "playUrl") }
        return PlayResolveResult(url = url.trim(), headers = "")
    }

    /** 简介去 HTML（该源返回 `<p>`/`<br>` 标签） */
    fun stripHtml(value: String): String = value
        .replace(Regex("<[^>]*>"), "")
        .replace(Regex("&nbsp;", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("&amp;", RegexOption.IGNORE_CASE), "&")
        .trim()

    private fun failed(
        source: CmsSource,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ) = FetchResult(outcome = outcome, page = 1, sourceName = source.name, err = err)
}
