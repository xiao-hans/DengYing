package com.dengying.player.data.net

import com.dengying.player.domain.playback.HlsVariants

/**
 * HLS 播放列表与分享页地址解析工具。
 *
 * 负责从 HTML 分享页提取媒体地址，并将 master playlist 主动下钻为纯媒体列表，减少播放器内部请求并支持变体选择。
 */
object HlsUtil {

    /** 判断是否为 m3u8 直链 */
    fun isM3u8(url: String): Boolean =
        url.split("?")[0].lowercase().endsWith(".m3u8")

    /** 判断是否为分享页 */
    fun isSharePage(url: String): Boolean {
        if (url.isEmpty()) return false
        val bare = url.split("?")[0].lowercase()
        if (bare.endsWith(".m3u8") || bare.endsWith(".mp4") ||
            bare.endsWith(".flv") || bare.endsWith(".ts")
        ) {
            return false
        }
        return url.contains("/share/") || url.contains("/play/") || bare.endsWith(".html")
    }

    /** 取 base 地址（用于拼接相对路径） */
    private fun baseOf(url: String): String {
        val q = url.indexOf('?')
        val clean = if (q >= 0) url.substring(0, q) else url
        val idx = clean.lastIndexOf('/')
        return if (idx >= 0) clean.substring(0, idx + 1) else clean
    }

    /** 取 origin（协议+主机） */
    fun originOf(url: String): String =
        Regex("^(https?://[^/]+)").find(url)?.groupValues?.getOrNull(1) ?: ""

    /** 抓取文本（失败返回空串） */
    private suspend fun fetchText(url: String): String {
        val r = HttpClient.get(
            url,
            mapOf("User-Agent" to HttpClient.UA_SYSTEM),
            10000, 10000,
        )
        return if (r.status == 200) r.body else ""
    }

    /**
     * 从 HTML 分享页中提取真实媒体播放地址，依次尝试变量赋值、引号内完整 URL、JSON `url` 字段及相对路径。
     *
     * @return 解析出的绝对地址；无法提取时原样返回入参地址
     */
    suspend fun resolveSharePage(url: String): String {
        val html = fetchText(url)
        if (html.isEmpty()) return url
        val origin = originOf(url)

        val patterns = listOf(
            Regex(
                "(?:const|var|let)\\s+[A-Za-z_$][\\w$]*\\s*=\\s*[\"'`]\\s*" +
                    "(https?://[^\"'`\\s]+?\\.(?:m3u8|mp4|flv|ts)(?:\\?[^\"'`\\s]*)?)\\s*[\"'`]"
            ),
            Regex(
                "[\"'`](https?://[^\"'`\\s]+?\\.(?:m3u8|mp4|flv)(?:\\?[^\"'`\\s]*)?)[\"'`]"
            ),
            Regex("\"url\"\\s*:\\s*\"([^\"]+)\""),
            Regex("[\"'`](/[^\"'`\\s]*\\.(?:m3u8|mp4|flv)[^\"'`\\s]*)[\"'`]"),
        )
        val real = patterns.firstNotNullOfOrNull { re ->
            re.find(html)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotEmpty() && it != "//" }
        } ?: return url

        return when {
            real.startsWith("//") -> "https:$real"
            real.startsWith("/") -> origin + real
            !real.startsWith("http") -> "$origin/$real"
            else -> real
        }
    }

    /** 分享页结构诊断结果，仅记录各类地址线索的存在性而不包含实际内容。 */
    data class SharePageFacts(
        val htmlLen: Int,
        val hasM3u8: Boolean,
        val hasMp4: Boolean,
        val hasIframe: Boolean,
        val hasPlayerKeyword: Boolean,
        val hasScript: Boolean,
        val matched: Boolean,
    )

    /** 抓一次分享页并给出结构特征（供调用方写诊断日志） */
    suspend fun inspectSharePage(url: String): SharePageFacts {
        val html = fetchText(url)
        return SharePageFacts(
            htmlLen = html.length,
            hasM3u8 = html.contains(".m3u8"),
            hasMp4 = html.contains(".mp4"),
            hasIframe = html.contains("<iframe"),
            hasPlayerKeyword = html.contains("player", ignoreCase = true),
            hasScript = html.contains("<script"),
            matched = false,
        )
    }

    /** 将 HLS master playlist 下钻到带宽最高的子媒体列表；非 m3u8 或非主列表时原样返回原地址。 */
    suspend fun resolveMasterPlaylist(url: String): String {
        if (!isM3u8(url)) return url
        val text = fetchText(url)
        if (text.isEmpty()) return url
        if (text.contains("#EXTINF")) return url
        val best = HlsVariants.pickDefault(HlsVariants.parseVariants(text, url))
            ?: return url
        return best.url
    }

    /** 播放地址解析结果，包含最终地址及其所属主列表的码率变体清单。 */
    data class ResolvedPlay(
        val url: String,
        /** `variants` 为空表示不支持多码率，调用方据此**不显示清晰度入口** */
        val variants: List<HlsVariants.Variant> = emptyList(),
        /** 当前选中的变体地址；单码率时为空串 */
        val selected: String = "",
    )

    /** 执行分享页提取与主列表下钻，并返回包含最终播放地址及上一层可用变体清单的 [ResolvedPlay]；未经过主列表下钻时变体列表为空。 */
    suspend fun resolvePlayUrlDetailed(url: String): ResolvedPlay {
        var cur = url
        if (isSharePage(cur)) cur = resolveSharePage(cur)
        if (!isM3u8(cur)) return ResolvedPlay(cur)

        val text = fetchText(cur)
        if (text.isEmpty() || text.contains("#EXTINF")) return ResolvedPlay(cur)

        val variants = HlsVariants.parseVariants(text, cur)
        if (variants.isEmpty()) return ResolvedPlay(cur)
        val best = HlsVariants.pickDefault(variants)
            ?: return ResolvedPlay(cur)
        return ResolvedPlay(url = best.url, variants = variants, selected = best.url)
    }

    /**
     * 从已确定的最终播放地址抓取并解析 HLS 码率变体清单。
     *
     * 独立于解析链并依据响应内容而非 URL 扩展名判定主列表，以兼容无 `.m3u8` 后缀的动态地址。
     */
    suspend fun loadVariants(url: String): List<HlsVariants.Variant> {
        if (url.isEmpty()) return emptyList()
        val text = fetchText(url)
        if (text.isEmpty() || text.contains("#EXTINF")) return emptyList()
        return HlsVariants.parseVariants(text, url)
    }

    /** 完整解析链：分享页 → m3u8 → 下钻主列表 */
    suspend fun resolvePlayUrl(url: String): String {
        var cur = url
        if (isSharePage(cur)) cur = resolveSharePage(cur)
        return resolveMasterPlaylist(cur)
    }

    /**
     * 播放地址解析结果，包含输出地址与解析成败标记。
     *
     * @property resolved 为 `false` 表示地址为分享页但未能提取出媒体地址，调用方应直接换线而非交给播放器
     */
    data class ResolveOutcome(val url: String, val resolved: Boolean)

    /** 解析链（带成败标记）：分享页 → m3u8 → 下钻主列表 */
    suspend fun resolvePlayUrlOrFail(url: String): ResolveOutcome {
        var cur = url
        if (!cur.contains("://")) {
            return ResolveOutcome(cur, resolved = false)
        }
        if (isSharePage(cur)) {
            val real = resolveSharePage(cur)
            if (real.isEmpty() || real == cur) {
                return ResolveOutcome(cur, resolved = false)
            }
            cur = real
        }
        return ResolveOutcome(resolveMasterPlaylist(cur), resolved = true)
    }

    /** 基于当前设备网络栈探测 m3u8 列表及首个分片可达性的诊断结果，用于区分源不可达与播放器异常。 */
    data class ReachResult(
        val m3u8Ok: Boolean,
        val m3u8Status: Int,
        val segOk: Boolean,
        val segStatus: Int,
        val segHost: String,
    )

    suspend fun probeReachability(m3u8Url: String): ReachResult {
        val text = fetchText(m3u8Url)
        if (text.isEmpty()) {
            return ReachResult(false, 0, false, 0, "")
        }
        val m3u8Ok = true
        val m3u8Status = 200

        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (!line.contains(".ts") && !line.contains(".m3u8")) continue

            val seg = when {
                line.startsWith("//") -> "https:$line"
                line.startsWith("/") -> originOf(m3u8Url) + line
                !line.startsWith("http") -> baseOf(m3u8Url) + line
                else -> line
            }
            val segHost = originOf(seg)
            val ok = headOk(seg)
            return ReachResult(m3u8Ok, m3u8Status, ok, if (ok) 200 else -1, segHost)
        }
        return ReachResult(m3u8Ok, m3u8Status, false, 0, "")
    }

    /** 通过不带 `Range` 头的 GET 请求探测分片可达性，收到任意 2xx 状态码即视为可达。 */
    private suspend fun headOk(url: String): Boolean {
        val r = HttpClient.get(
            url,
            mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36"),
            8000, 8000,
        )
        return r.status in 200..299
    }
}
