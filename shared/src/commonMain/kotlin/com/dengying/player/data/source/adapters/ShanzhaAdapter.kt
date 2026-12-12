package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.UrlCodec

/**
 * 山楂4k数据源适配器，负责搜索、详情与换链的 HTTP 控制流。
 *
 * 该源仅实现请求发送与明文解析，未实现响应解密；`source.api` 末尾需带斜杠，搜索请求中的 `condition.typeId` 须缺省。
 */
object ShanzhaAdapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val url = "${source.api}v1/app/search/searchMovie"
        val body = ShanzhaParser.searchBody(keyword)

        val r = HttpClient.post(
            url, body, mapOf("Content-Type" to "application/json"), CONNECT_MS, READ_MS,
        )
        if (r.status != 200) {
            return ShanzhaParser.failed(source, "HTTP ${r.status}（上游 2026-10-04 实测 502）")
        }

        return ShanzhaParser.parseSearch(source, r.body)
    }

    /** 换取播放地址：analysisMovieUrl（该接口给 url 与 playerId） */
    suspend fun resolvePlay(source: CmsSource, playerUrl: String, playerId: String): String {
        val url = "${source.api}v1/app/play/analysisMovieUrl" +
            "?playerUrl=${UrlCodec.encodeForm(playerUrl)}" +
            "&playerId=${UrlCodec.encodeForm(playerId)}"
        val r = HttpClient.get(url, null, CONNECT_MS, READ_MS)
        if (r.status != 200) return ""
        return ShanzhaParser.playUrl(r.body)
    }
}
