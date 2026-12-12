package com.dengying.player.data.source.adapters

import com.dengying.player.data.net.HttpClient
import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.VideoItem
import com.dengying.player.data.source.crypto.JavaRandom
import com.dengying.player.platform.Clock
import com.dengying.player.platform.UrlCodec

/**
 * 独播库（dbokutv）网络适配器，基于 Java 48 位 LCG 签名与自定义路径解码编排搜索、详情与播放请求。
 *
 * 负责 HTTP 超时、参数编码（[UrlCodec]）、签名时间戳（[Clock.nowMs]）与请求头设置，响应解析与解码委托给 [DubokuParser]。
 */
object DubokuAdapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    private fun enc(s: String): String =
        UrlCodec.encode(s)

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to HttpClient.UA_PC,
        "Connection" to "Keep-Alive",
        "Referer" to "https://www.duboku.tv/",
    )

    /** 生成一次签名参数（同一请求内复用同一时间戳） */
    private fun signParam(): String {
        val nowMs = Clock.nowMs()
        val nowSec = nowMs / 1000
        return JavaRandom.dubokuSignParam(nowSec, nowMs)
    }

    /** 搜索：响应是**裸数组**，`DId`/`TnId` 均为编码路径 */
    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val url = "${source.api}/vodsearch${signParam()}&wd=${enc(keyword)}"
        val r = HttpClient.get(url, headers(), CONNECT_MS, READ_MS)
        if (r.status != 200) return DubokuParser.failed(source, 1, "HTTP ${r.status}")
        return DubokuParser.parseSearch(source, r.body)
    }

    /** 详情：按数字 id 直接取 `/voddetail/{id}` */
    suspend fun detail(source: CmsSource, vodId: Long): VideoItem? {
        if (vodId <= 0) return null
        val r = HttpClient.get(
            "${source.api}/voddetail/$vodId${signParam()}", headers(), CONNECT_MS, READ_MS,
        )
        if (r.status != 200) return null
        return DubokuParser.parseDetail(source, r.body, vodId)
    }

    /** 播放换链：token 即播放路径（绝对地址或 `/vodplay/...`），响应 `HId` 再解码 */
    suspend fun resolvePlay(
        source: CmsSource,
        vodId: Long,
        token: String,
        from: String,
    ): PlayResolveResult {
        val target = DubokuParser.resolveTarget(source, token)
        if (target.isEmpty()) return PlayResolveResult()
        val r = HttpClient.get("$target${signParam()}", headers(), CONNECT_MS, READ_MS)
        if (r.status != 200) return PlayResolveResult()
        return DubokuParser.parsePlay(r.body)
    }
}
