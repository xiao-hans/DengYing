package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.SourceSecrets
import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.HttpClient
import com.dengying.player.data.source.crypto.Digest
import com.dengying.player.platform.Clock
import com.dengying.player.platform.UrlCodec

/**
 * 文才（mw-movie 匿名接口）适配器，负责请求签名、时间戳生成与 HTTP 调用。
 *
 * 签名算法为 `SHA1(MD5("<参数串>&key=<共享密钥>&t=<毫秒时间戳>"))`，其中签名参数串的 `keyword` 需保持未 URL 编码原文；响应解析委托给 [WencaiParser]。
 */
object WencaiAdapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    private fun enc(s: String): String =
        UrlCodec.encode(s)

    /**
     * 生成包含 `t`（墙钟毫秒时间戳）和 `sign`（`SHA1(MD5(参数串))`）的签名请求头。
     *
     * 计算哈希前先将参数串中的 `{t}` 替换为 [Clock.nowMs] 时间戳。
     */
    private fun signHeaders(raw: String): Map<String, String> {
        val ts = Clock.nowMs().toString()
        val body = raw.replace("{t}", ts)
        val md5 = Digest.md5Hex(body)
        val sign = Digest.sha1Hex(md5)
        return mapOf("t" to ts, "sign" to sign)
    }

    /** 搜索 */
    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val headers = signHeaders(SourceSecrets.wencaiSearchSignRaw(keyword, "{t}"))
        val url = "${source.api}/mw-movie/anonymous/video/searchByWord" +
            "?keyword=${enc(keyword)}&pageNum=1&pageSize=8"
        val r = HttpClient.get(url, headers, CONNECT_MS, READ_MS)
        if (r.status != 200) return WencaiParser.failed(source, 1, "HTTP ${r.status}")
        return WencaiParser.parseSearch(source, r.body)
    }

    /** 详情（播放地址是 `nid`，需经 [resolvePlay] 换取） */
    suspend fun detail(source: CmsSource, vodId: Long): VideoItem? {
        val headers = signHeaders(SourceSecrets.wencaiDetailSignRaw(vodId.toString(), "{t}"))
        val r = HttpClient.get(
            "${source.api}/mw-movie/anonymous/video/detail?id=$vodId", headers, CONNECT_MS, READ_MS,
        )
        if (r.status != 200) return null
        return WencaiParser.parseDetail(source, r.body, vodId)
    }

    /** 播放换链：episode/url → `data.list[0].url`（token 可能是纯 nid 或带前缀的绝对地址） */
    suspend fun resolvePlay(
        source: CmsSource,
        vodId: Long,
        token: String,
        from: String,
    ): PlayResolveResult {
        val nid = WencaiParser.nidOfToken(token)
        if (nid.isEmpty()) return PlayResolveResult()
        val headers = signHeaders(SourceSecrets.wencaiPlaySignRaw(vodId.toString(), nid, "{t}"))
        val url = "${source.api}/api/mw-movie/anonymous/v2/video/episode/url" +
            "?clientType=3&id=$vodId&nid=${enc(nid)}"
        val r = HttpClient.get(url, headers, CONNECT_MS, READ_MS)
        if (r.status != 200) return PlayResolveResult()
        return WencaiParser.parsePlay(r.body)
    }
}
