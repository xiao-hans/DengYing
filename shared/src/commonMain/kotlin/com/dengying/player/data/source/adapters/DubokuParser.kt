package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.source.crypto.Digest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 独播库（dbokutv）响应的纯解析器，不涉及网络请求。
 *
 * 支持裸数组搜索响应（[JsonX.parseArray]）、基于 [Digest.dubokuUnscramble] 的字段解码，以及 `Tag` 缺失时回退为 `Rating` 的备注格式。
 */
object DubokuParser {

    /** 详情线路名（源展示名，不是接口字段） */
    private const val PLAY_FROM = "独播库"

    fun failed(
        source: CmsSource,
        page: Int,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ) = FetchResult(outcome = outcome, page = page, sourceName = source.name, err = err)

    /** 提取路径末尾最后一个 `/` 之后的数字 ID，去空白后解析失败则返回 `0`（不穿透查询串，语义不同于 `WebParser.trailingNumber`）。 */
    fun trailingNumber(path: String): Long {
        if (path.isEmpty()) return 0
        val idx = path.lastIndexOf('/')
        val tail = if (idx >= 0) path.substring(idx + 1) else path
        return tail.trim().toLongOrNull() ?: 0L
    }

    /**
     * 解析裸数组结构的搜索响应 `[{Name, Rating, Tag, DId, TnId}, ...]`。
     *
     * 顶层非数组时返回 [RequestOutcome.ParseFailed]，空数组返回 [RequestOutcome.SuccessNoData]。
     */
    fun parseSearch(source: CmsSource, body: String?): FetchResult {
        val arr = JsonX.parseArray(body)
            ?: return failed(source, 1, "响应非数组", RequestOutcome.ParseFailed)

        val items = ArrayList<VideoItem>(JsonX.len(arr))
        for (i in 0 until JsonX.len(arr)) {
            val row = JsonX.optObjectAt(arr, i) ?: continue
            val detailPath = Digest.dubokuUnscramble(JsonX.str(row, "DId", ""))
            val vodId = trailingNumber(detailPath)
            if (vodId <= 0) continue
            items += VideoItem(
                vod_id = vodId,
                vod_name = JsonX.str(row, "Name", ""),
                vod_pic = Digest.dubokuUnscramble(JsonX.str(row, "TnId", "")),
                vod_remarks = ratingOf(row),
                _source = source.key,
            )
        }
        val outcome =
            if (items.isNotEmpty()) RequestOutcome.SuccessWithData else RequestOutcome.SuccessNoData
        return FetchResult(
            outcome = outcome, items = items, page = 1, pageCount = 1,
            total = items.size, sourceName = source.name,
        )
    }

    /** 计算 `vod_remarks` 的回退文本：`Tag` 非空时优先返回 `Tag`，否则将非空 `Rating` 格式化为「N 分」。 */
    private fun ratingOf(row: JsonObject): String {
        val tag = JsonX.str(row, "Tag", "")
        if (tag.isNotEmpty()) return tag
        val rating: JsonElement? = row["Rating"]
        if (rating == null || JsonX.isNull(rating)) return ""
        return "${JsonX.textOf(rating, "")} 分"
    }

    /**
     * 解析详情响应 `{Name, Playlist:[{EpisodeName, VId}], ...}` 为 [VideoItem]。
     *
     * 解码后的 `VId` 为相对路径时需补全 `${source.api}` 前缀，避免后续剧集 URL 校验将相对地址丢弃。
     */
    fun parseDetail(source: CmsSource, body: String?, vodId: Long): VideoItem? {
        if (vodId <= 0) return null
        val raw = JsonX.parseObject(body) ?: return null

        val actors = JsonX.optArray(raw, "Actor")
        val actorText = buildString {
            if (actors != null) {
                for (i in 0 until JsonX.len(actors)) {
                    if (i > 0) append(',')
                    append(JsonX.strAt(actors, i, ""))
                }
            }
        }

        val list = JsonX.optArray(raw, "Playlist")
        val parts = ArrayList<String>()
        if (list != null) {
            for (i in 0 until JsonX.len(list)) {
                val item = JsonX.optObjectAt(list, i) ?: continue
                val playPath = Digest.dubokuUnscramble(JsonX.str(item, "VId", ""))
                if (playPath.isEmpty()) continue
                val name = JsonX.str(item, "EpisodeName", "").ifEmpty { "第${i + 1}集" }
                parts += "$name\$${source.api}$playPath"
            }
        }

        val year = JsonX.str(raw, "ReleaseYear", "")
        val director = JsonX.str(raw, "Director", "")
        val remarks = if (director.isNotEmpty()) "$year 导演:$director" else year

        return VideoItem(
            vod_id = vodId,
            vod_name = JsonX.str(raw, "Name", ""),
            vod_pic = "",
            vod_remarks = remarks,
            vod_actor = actorText,
            vod_content = JsonX.str(raw, "Description", ""),
            vod_play_from = if (parts.isNotEmpty()) PLAY_FROM else "",
            vod_play_url = parts.joinToString("#"),
            _source = source.key,
        )
    }

    /**
     * 播放换链的响应：`GET {target}{sign}` → `{HId}`，解码即最终 m3u8 地址。
     *
     * 文才的 m3u8 直连不需要请求头，独播库同样返回空 headers。
     */
    fun parsePlay(body: String?): PlayResolveResult {
        val raw = JsonX.parseObject(body) ?: return PlayResolveResult()
        return PlayResolveResult(
            url = Digest.dubokuUnscramble(JsonX.str(raw, "HId", "")),
            headers = "",
        )
    }

    /**
     * 换链目标地址：token 是绝对地址就原样用，否则拼 `source.api` 前缀。
     *
     * 空 token 返回 `""`，调用方据此提前返回空 [PlayResolveResult]（不发请求）。
     */
    fun resolveTarget(source: CmsSource, token: String): String {
        if (token.isEmpty()) return ""
        return if (token.startsWith("http")) token else "${source.api}$token"
    }
}
