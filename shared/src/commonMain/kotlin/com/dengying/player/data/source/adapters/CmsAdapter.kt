package com.dengying.player.data.source.adapters

import com.dengying.player.data.net.HttpClient
import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.CmsClass
import com.dengying.player.core.VideoItem
import com.dengying.player.platform.UrlCodec

/**
 * 苹果CMS 标准协议与 `api2233` 变体的网络适配器。
 *
 * 负责 `ac=list`、`ac=videolist`、`ac=detail` 及变体搜索端点的请求发送、URL 拼装与状态码判定，响应解析委托给 [CmsParser]。
 */
object CmsAdapter {

    private const val CONNECT_MS = 8000
    private const val READ_MS = 10000
    private const val SEARCH_CONNECT_MS = 4000
    private const val SEARCH_READ_MS = 5000

    /** 百分号编码（与 `encodeURIComponent` 的保留字符集一致） */
    private fun enc(s: String): String =
        UrlCodec.encode(s)

    /** 按分类取列表 */
    suspend fun list(source: CmsSource, typeId: Int?, page: Int): FetchResult {
        var url = "${source.api}?ac=videolist&pg=$page"
        if (typeId != null) url += "&t=$typeId"
        val r = HttpClient.get(url, null, CONNECT_MS, READ_MS)
        if (r.status != 200) return CmsParser.failed(source, page, "HTTP ${r.status}")
        return CmsParser.fill(r.body, source, page)
    }

    /**
     * 并行请求 `ac=detail&wd` 与 `ac=videolist&wd` 执行关键词搜索。
     *
     * 优先采用带完整详情的 `detail` 结果，若为空则回退到 `videolist` 结果；单源超时时间较短以避免不可用源阻塞。
     */
    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val kw = enc(keyword)
        val detailUrl = "${source.api}?ac=detail&wd=$kw"
        val listUrl = "${source.api}?ac=videolist&wd=$kw"

        val pair = Parallel.get(
            detailUrl to { HttpClient.getText(detailUrl, SEARCH_CONNECT_MS, SEARCH_READ_MS) },
            listUrl to { HttpClient.getText(listUrl, SEARCH_CONNECT_MS, SEARCH_READ_MS) },
        )

        return pickSearchResult(pair[0], pair[1], source)
    }

    /** 跨源候选搜索：只发 detail 端点，endpoint 没数据时才回落 videolist；非 200 直接失败，不补发第二请求。 */
    suspend fun searchQuick(source: CmsSource, keyword: String): FetchResult {
        val kw = enc(keyword)
        val detailUrl = "${source.api}?ac=detail&wd=$kw"
        val raw = HttpClient.get(detailUrl, null, SEARCH_CONNECT_MS, SEARCH_READ_MS)
        if (raw.status != 200) {
            val reason = if (raw.status == 0 && raw.elapsedMs == 0L) "cancelled" else "HTTP ${raw.status}"
            return CmsParser.failed(source, 1, reason)
        }
        val r1 = CmsParser.fill(raw.body, source, 1)
        if (r1.hasData) return r1
        val listUrl = "${source.api}?ac=videolist&wd=$kw"
        val rawList = HttpClient.get(listUrl, null, SEARCH_CONNECT_MS, SEARCH_READ_MS)
        if (rawList.status != 200) {
            val reason =
                if (rawList.status == 0 && rawList.elapsedMs == 0L) "cancelled"
                else "HTTP ${rawList.status}"
            return CmsParser.failed(source, 1, reason)
        }
        return pickSearchResult(
            detailText = "",
            listText = rawList.body,
            source = source,
            detailFallback = r1,
        )
    }

    /** 两端点响应的择优：detail 有数据即用；否则看 list；两者都没数据取更可诊断的一态 */
    private fun pickSearchResult(
        detailText: String,
        listText: String,
        source: CmsSource,
        detailFallback: FetchResult? = null,
    ): FetchResult {
        val r1 = detailFallback ?: CmsParser.fill(detailText, source, 1)
        if (r1.hasData) return r1
        val r2 = CmsParser.fill(listText, source, 1)
        if (r2.outcome != RequestOutcome.ParseFailed) return r2
        return CmsParser.failed(source, 1, "搜索无响应")
    }

    /** 详情 */
    suspend fun detail(source: CmsSource, vodId: Long): VideoItem? {
        val r = HttpClient.get("${source.api}?ac=detail&ids=$vodId", null, CONNECT_MS, READ_MS)
        if (r.status != 200) return null
        return CmsParser.detail(r.body, source, vodId)
    }

    /**
     * 通过 `?ac=detail&ids=...` 批量拉取影片完整详情。
     *
     * 入参为空或请求失败时返回空列表，由调用方回落到列表条目。
     */
    suspend fun details(source: CmsSource, vodIds: List<Long>): List<VideoItem> {
        if (vodIds.isEmpty()) return emptyList()
        val ids = vodIds.joinToString(",")
        val r = HttpClient.get("${source.api}?ac=detail&ids=$ids", null, CONNECT_MS, READ_MS)
        if (r.status != 200) return emptyList()
        return CmsParser.fill(r.body, source, 1).items
    }

    /**
     * 拉取站点分类表（`ac=list`），使用 3 秒连接与读取短超时。
     *
     * 非 200 响应或请求失败时返回空列表。
     */
    suspend fun classes(source: CmsSource): List<CmsClass> {
        val r = HttpClient.get("${source.api}?ac=list", null, 3000, 3000)
        if (r.status != 200) return emptyList()
        return CmsParser.classes(r.body)
    }

    /**
     * api2233 搜索：非标端点 + `info.vod.list` 嵌套。
     *
     * 该源是短剧站，长剧/老片 0 命中属内容池特征，不是故障——故空列表判 `SuccessNoData`。
     */
    suspend fun api2233Search(source: CmsSource, keyword: String): FetchResult {
        val tpl = source.searchUrl ?: ""
        if (tpl.isEmpty()) return CmsParser.failed(source, 1, "未配置搜索端点")
        val url = tpl.replace("{kw}", enc(keyword)).replace("{page}", "1")
        val r = HttpClient.get(url, null, SEARCH_CONNECT_MS, SEARCH_READ_MS)
        if (r.status != 200) return CmsParser.failed(source, 1, "HTTP ${r.status}")
        return CmsParser.api2233Search(r.body, source)
    }
}
