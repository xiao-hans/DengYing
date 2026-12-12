package com.dengying.player.data.source.adapters

import com.dengying.player.data.net.HttpClient
import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.SourceSecrets
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.VideoItem
import com.dengying.player.data.source.crypto.Digest
import com.dengying.player.platform.Clock
import com.dengying.player.platform.UrlCodec
import kotlin.random.Random

/**
 * 米米4k（MINO）数据源适配器，负责搜索、详情拉取及 `/parse` 换链请求。
 *
 * 详情返回的播放地址为加密线路令牌，需携带 `X-Device-ID` 请求头经 `/parse` 换取最终流地址；请求参数中的 `vod_id` 必须为整数，配额耗尽时通过 [rotateDeviceId] 更换设备号重试。
 */
object MinoAdapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    private fun enc(s: String): String =
        UrlCodec.encode(s)

    /**
     * 游客设备标识（32 位十六进制字符串），用于填充 `X-Device-ID` 请求头以获取 `/parse` 免费解析配额。
     *
     * 按进程初始化，配额耗尽（错误码 `40311`）时由 [resolvePlay] 更换新标识并重试。
     */
    private var deviceId: String = newDeviceId()

    private fun newDeviceId(): String =
        Digest.md5Hex("mino-" + Clock.nowMs() + "-" + Random.nextInt(Int.MAX_VALUE))

    private fun headers(): Map<String, String> = mapOf(
        "User-Agent" to SourceSecrets.MINO_UA,
        "Accept" to "application/json",
        "X-Device-ID" to deviceId,
    )

    private fun failed(
        source: CmsSource,
        page: Int,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ) = FetchResult(outcome = outcome, page = page, sourceName = source.name, err = err)

    /** 搜索 */
    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val url = "${source.api}/search?wd=${enc(keyword)}&page=1&limit=20"
        val r = HttpClient.get(url, headers(), CONNECT_MS, READ_MS)
        if (r.status != 200) return failed(source, 1, "HTTP ${r.status}")

        return MinoParser.search(r.body, source)
    }

    /** 详情（播放地址为线路 token，需经 [resolvePlay] 换取） */
    suspend fun detail(source: CmsSource, vodId: Long): VideoItem? {
        val r = HttpClient.get("${source.api}/videos/$vodId", headers(), CONNECT_MS, READ_MS)
        if (r.status != 200) return null
        return MinoParser.detail(r.body, vodId, source)
    }

    /** 播放换链：POST /parse（`vod_id` 必须是整数；配额用尽自动换设备号重试一次） */
    suspend fun resolvePlay(
        source: CmsSource,
        vodId: Long,
        token: String,
        from: String,
    ): PlayResolveResult {
        if (token.isEmpty()) return PlayResolveResult()

        val payload = MinoParser.buildParseBody(token, from, vodId)
        fun parseHeaders(): Map<String, String> = mapOf(
            "User-Agent" to SourceSecrets.MINO_UA,
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "X-Device-ID" to deviceId,
        )
        var r = HttpClient.post("${source.api}/parse", payload, parseHeaders(), CONNECT_MS, READ_MS)
        if (MinoParser.quotaExceeded(r.body)) {
            deviceId = newDeviceId()
            r = HttpClient.post("${source.api}/parse", payload, parseHeaders(), CONNECT_MS, READ_MS)
        }
        if (r.status != 200) return PlayResolveResult()
        return MinoParser.parsePlay(r.body)
    }
}
