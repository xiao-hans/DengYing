package com.dengying.player.data.source.adapters

import com.dengying.player.data.net.HttpClient
import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.VideoItem
import com.dengying.player.core.WebRule
import com.dengying.player.core.WebTokenPlayAlg
import com.dengying.player.core.WebTokenPlayRule
import com.dengying.player.platform.Clock
import com.dengying.player.platform.UrlCodec

/**
 * 网站型数据源适配器，负责 HTML 站点搜索、详情与播放页的 HTTP 控制流。
 *
 * 解析播放地址时依次尝试签名换链（[WebTokenPlayRule]）、播放器 iframe 自解析（[WebPlayRule]）与 `player_aaaa` 变量解码（复用 [Ap2233PlayPageParser]），均未命中时回退页内关键字嗅探；纯文本解析委托给 `WebParser`。
 */
object WebAdapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    private fun enc(s: String): String =
        UrlCodec.encode(s)

    /** 搜索 */
    suspend fun search(source: CmsSource, keyword: String, rule: WebRule): FetchResult {
        val encoded = enc(keyword)
        if (rule.search.method == "POST") {
            val body = "${rule.search.field}=$encoded"
            val r = HttpClient.post(
                rule.search.url, body,
                mapOf(
                    "User-Agent" to HttpClient.UA_PC,
                    "Content-Type" to "application/x-www-form-urlencoded",
                ),
                CONNECT_MS, READ_MS, "text/html",
            )
            if (r.status != 200) return WebParser.failed(source, 1, "HTTP ${r.status}")
            return WebParser.parseSearchHtml(source, r.body, rule)
        }
        val url = rule.search.url.replace("{kw}", encoded).replace("{field}", rule.search.field)
        val r = HttpClient.get(
            url, mapOf("User-Agent" to HttpClient.UA_PC, "Accept" to "text/html,*/*"),
            CONNECT_MS, READ_MS,
        )
        if (r.status != 200) return WebParser.failed(source, 1, "HTTP ${r.status}")
        return WebParser.parseSearchHtml(source, r.body, rule)
    }

    /** 详情：优先用 `vodUri`（原站详情链接），否则由数字 id 反推（站点模板见规则 base） */
    suspend fun detail(
        source: CmsSource,
        vodId: Long,
        rule: WebRule,
        vodUri: String,
    ): VideoItem? {
        if (vodUri.isEmpty()) return null
        val r = HttpClient.get(
            vodUri, mapOf("User-Agent" to HttpClient.UA_PC, "Accept" to "text/html,*/*"),
            CONNECT_MS, READ_MS,
        )
        if (r.status != 200) return null
        return WebParser.parseDetailHtml(source, r.body, rule, vodId)
    }

    /**
     * 从播放页解析最终媒体地址，依次执行播放器页自解析链与媒体链接嗅探兜底。
     *
     * 仅当命中 iframe 且播放器页返回 200 并提取出完整常量时采用自解析结果，否则回退到嗅探。
     */
    suspend fun resolvePlay(
        source: CmsSource,
        pageUrl: String,
        rule: WebRule,
    ): PlayResolveResult {
        if (pageUrl.isEmpty()) return PlayResolveResult()
        val page = HttpClient.get(
            pageUrl, mapOf("User-Agent" to HttpClient.UA_PC, "Accept" to "text/html,*/*"),
            CONNECT_MS, READ_MS,
        )
        if (page.status != 200) return PlayResolveResult()
        val playCookie = BttwoAuth.cookieHeader()
            ?: BttwoAuth.parseSession(page.headers["set-cookie"])?.let { "nbmovie_session=$it" }

        val tokenRule = rule.tokenPlay
        if (tokenRule != null) {
            signedPlay(source, pageUrl, page.body, tokenRule, playCookie)?.let { return it }
            return PlayResolveResult()
        }

        val playRule = rule.play
        if (playRule != null) {
            val im = Regex(playRule.iframePattern).find(page.body)
            val iframeUrl = im?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }
            if (iframeUrl != null) {
                val player = HttpClient.get(
                    iframeUrl,
                    mapOf(
                        "User-Agent" to HttpClient.UA_PC,
                        "Referer" to pageUrl,
                        "Accept" to "text/html,*/*",
                    ),
                    CONNECT_MS, READ_MS,
                )
                if (player.status == 200) {
                    val built = WebParser.playFromPlayerPage(playRule, iframeUrl, player.body)
                    if (built != null) {
                        if (playRule.jsonUrlKey == null) return built
                        val api = HttpClient.get(
                            built.url,
                            mapOf(
                                "User-Agent" to HttpClient.UA_PC,
                                "Referer" to iframeUrl,
                                "Accept" to "application/json, text/plain, */*",
                            ),
                            CONNECT_MS, READ_MS,
                        )
                        if (api.status == 200) {
                            WebParser.playFromJsonResponse(playRule, api.body)?.let { return it }
                        }
                    }
                }
            }
        }

        if (rule.playerAaaa) {
            val media = Ap2233PlayPageParser.parse(page.body)?.decodedUrl ?: ""
            if (media.startsWith("http")) {
                return PlayResolveResult(url = media, headers = "")
            }
        }

        val sniffed = WebParser.sniffMedia(page.body, rule.sniff)
        val hdrs = if (sniffed.isNotEmpty()) {
            WebParser.sniffHeaders(HttpClient.UA_PC, pageUrl)
        } else {
            ""
        }
        return PlayResolveResult(url = sniffed, headers = hdrs)
    }

    /**
     * 执行签名换链流程，从播放页提取参数并请求换链接口以获取媒体地址。
     *
     * `userlink` 缺失时默认退化为 `"0"`；若 `dataid` 等必需参数缺失或请求解析失败则返回 `null`。
     */
    private suspend fun signedPlay(
        source: CmsSource,
        pageUrl: String,
        pageBody: String,
        rule: WebTokenPlayRule,
        cookie: String?,
    ): PlayResolveResult? {
        val dataId = WebParser.dataIdOf(rule, pageBody, pageUrl)
        if (dataId.isEmpty()) return null
        val v = WebParser.slugOf(pageUrl)
        if (v.isEmpty()) return null
        val userlink = WebParser.userlinkOf(rule, pageBody)
        val url = when (rule.alg) {
            WebTokenPlayAlg.BttwoV1 -> BttwoSign.playUrl(
                host = WebParser.originOf(pageUrl),
                dataId = dataId,
                v = v,
                quality = rule.quality,
                timestamp = Clock.nowMs(),
                userlink = userlink,
            )
        }
        val reqHeaders = buildMap {
            put("User-Agent", HttpClient.UA_PC)
            put("Referer", pageUrl)
            put("Accept", "application/json, text/plain, */*")
            if (!cookie.isNullOrEmpty()) put("Cookie", cookie)
        }
        val r = HttpClient.get(url, reqHeaders, CONNECT_MS, READ_MS)
        if (r.status != 200) return null
        return WebParser.playFromTokenResponse(rule, r.body)
    }
}
