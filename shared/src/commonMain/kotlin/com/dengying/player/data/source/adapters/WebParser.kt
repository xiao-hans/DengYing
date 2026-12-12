package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.VideoItem
import com.dengying.player.core.WebIdMode
import com.dengying.player.core.WebPlayRule
import com.dengying.player.core.WebRule
import com.dengying.player.core.WebTokenPlayRule
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.source.crypto.Digest

/**
 * 网站型数据源纯解析层，基于多平台 `Regex` 与 [JsonX] 将 HTML 页面文本映射为业务模型，不包含网络请求。
 *
 * 请求头 JSON 统一通过 [JsonX.buildObject] 按插入顺序紧凑序列化，供播放组件读取。
 */
object WebParser {

    /** 失败结果（保留 `err` 供页面提示） */
    fun failed(
        source: CmsSource,
        page: Int,
        err: String,
        outcome: RequestOutcome = RequestOutcome.RequestFailed,
    ) = FetchResult(outcome = outcome, page = page, sourceName = source.name, err = err)

    /** 相对路径 → 绝对地址 */
    fun absolutize(base: String, href: String): String {
        if (href.isEmpty()) return ""
        if (href.startsWith("http://") || href.startsWith("https://")) return href
        if (href.startsWith("//")) return "https:$href"
        if (href.startsWith("/")) return "$base$href"
        return "$base/$href"
    }

    /**
     * 从链接尾部提取最后一段连续数字作为 ID（如 `/view/13691.html` 返回 `13691`），无数字时返回 `0L`。
     *
     * 使用负向先行断言 `(?!.*\d)` 适配带 `.html` 等后缀的链接。
     */
    fun trailingNumber(href: String): Long {
        val m = Regex("(\\d+)(?!.*\\d)").find(href) ?: return 0L
        return m.groupValues[1].toLongOrNull() ?: 0L
    }

    /**
     * 按 [WebRule] 规则解析搜索页 HTML 并映射为 [FetchResult]。
     *
     * 未匹配到任何条目时返回 `SuccessNoData` 而非失败状态。
     */
    fun parseSearchHtml(source: CmsSource, html: String, rule: WebRule): FetchResult {
        val items = ArrayList<VideoItem>()
        val re = Regex(rule.search.itemPattern)
        for (m in re.findAll(html)) {
            val groups = m.groupValues
            val name = if (rule.item.nameGroup > 0) groups.getOrElse(rule.item.nameGroup) { "" } else ""
            val href = if (rule.item.hrefGroup > 0) groups.getOrElse(rule.item.hrefGroup) { "" } else ""
            val pic = if (rule.item.picGroup > 0) groups.getOrElse(rule.item.picGroup) { "" } else ""
            val status = if (rule.item.statusGroup > 0) groups.getOrElse(rule.item.statusGroup) { "" } else ""
            val vodId = idOf(href, rule.search.idMode)
            if (name.isNotEmpty() && vodId > 0) {
                items += VideoItem(
                    vod_id = vodId,
                    vod_name = name,
                    vod_pic = absolutize(rule.search.base, pic),
                    vod_remarks = status,
                    vod_uri = absolutize(rule.search.base, href),
                    _source = source.key,
                )
            }
        }
        val outcome =
            if (items.isNotEmpty()) RequestOutcome.SuccessWithData else RequestOutcome.SuccessNoData
        return FetchResult(
            outcome = outcome, items = items, page = 1, pageCount = 1,
            total = items.size, sourceName = source.name,
        )
    }

    /**
     * 解析详情页 HTML 为线路与剧集列表，并将所有剧集链接补全为绝对地址。
     *
     * 面板型规则（`anchorGroup > 0`）按锚点切分 HTML 区间归属各线路；非面板型全页抽取并按线路号分组（无线索时统一归为 `1`）。
     */
    fun parseDetailHtml(
        source: CmsSource,
        html: String,
        rule: WebRule,
        vodId: Long,
    ): VideoItem? {
        val base = rule.search.base
        val lineNames = ArrayList<String>()
        val anchors = ArrayList<String>()

        if (rule.line.pattern.isNotEmpty()) {
            val lre = Regex(rule.line.pattern)
            for (m in lre.findAll(html)) {
                val g = m.groupValues
                lineNames += g.getOrElse(rule.line.nameGroup) { "" }.trim()
                anchors += if (rule.line.anchorGroup > 0) g.getOrElse(rule.line.anchorGroup) { "" } else ""
            }
        }

        val groups = LinkedHashMap<Int, MutableList<String>>()

        if (rule.seasonListPattern.isNotEmpty()) {
            val sre = Regex(rule.seasonListPattern)
            for ((a, m) in sre.findAll(html).withIndex()) {
                val g = m.groupValues
                val seg = if (g.size > 1) g[1] else m.value
                val eps = extractEpisodes(seg, rule, base)
                if (eps.isNotEmpty()) groups[a + 1] = eps.toMutableList()
            }
        } else if (rule.line.anchorGroup > 0 && anchors.isNotEmpty()) {
            for (a in anchors.indices) {
                val start = html.indexOf("id=\"${anchors[a]}\"")
                if (start < 0) continue
                var end = html.length
                for (b in (a + 1) until anchors.size) {
                    val next = html.indexOf("id=\"${anchors[b]}\"")
                    if (next > start) {
                        end = next
                        break
                    }
                }
                val seg = html.substring(start, end)
                val eps = extractEpisodes(seg, rule, base)
                if (eps.isNotEmpty()) groups[a + 1] = eps.toMutableList()
            }
        } else {
            for (one in extractEpisodes(html, rule, base)) {
                val seg = lineNoOf(rule)
                groups.getOrPut(seg) { ArrayList() }.add(one)
            }
        }

        if (groups.isEmpty()) return null

        val keys = groups.keys.sorted()
        val fromParts = ArrayList<String>(keys.size)
        val urlParts = ArrayList<String>(keys.size)
        for (k in keys) {
            val lnName = if (k in 1..lineNames.size) lineNames[k - 1] else "线路$k"
            fromParts += lnName.ifEmpty { "线路$k" }
            urlParts += (groups[k] ?: emptyList()).joinToString("#")
        }

        return VideoItem(
            vod_id = vodId,
            vod_name = "",
            vod_pic = "",
            vod_play_from = fromParts.joinToString("$$$"),
            vod_play_url = urlParts.joinToString("$$$"),
            _source = source.key,
        )
    }

    /** 从一段 HTML 抽剧集（返回 `集名$绝对链接`） */
    fun extractEpisodes(seg: String, rule: WebRule, base: String): List<String> {
        val out = ArrayList<String>()
        val ere = Regex(rule.episode.pattern)
        var n = 0
        for (m in ere.findAll(seg)) {
            val g = m.groupValues
            val href = if (rule.episode.hrefGroup > 0) g.getOrElse(rule.episode.hrefGroup) { "" } else ""
            if (href.isNotEmpty()) {
                n++
                val name = if (rule.episode.nameGroup > 0) {
                    g.getOrElse(rule.episode.nameGroup) { "" }.trim()
                } else ""
                val label = name.ifEmpty { "第${n}集" }
                out += "$label\$${absolutize(base, href)}"
            }
        }
        if (rule.reverseEpisodes) out.reverse()
        return out
    }

    /** 返回无面板型规则下的默认线路号 `1`，避免无线路捕获组时误分到不存在的线路。 */
    fun lineNoOf(rule: WebRule): Int = 1

    /** 取 URL 的 scheme://host:port */
    fun originOf(url: String): String =
        Regex("^(https?://[^/]+)").find(url)?.groupValues?.getOrNull(1) ?: ""

    /**
     * 从播放器页面正文中提取 `Url`、`Sign`、`From` 常量并按 `mediaUrlTemplate` 拼接最终媒体地址。
     *
     * 同时将请求头模板中的 `{page}` 替换为播放器 `iframeUrl`（用于防盗链校验）；缺少 `Url` 或 `Sign` 时返回 `null`。
     */
    fun playFromPlayerPage(
        rule: WebPlayRule,
        iframeUrl: String,
        playerBody: String,
    ): PlayResolveResult? {
        val u = Regex(rule.urlConstPattern).find(playerBody)?.groupValues?.getOrNull(1) ?: return null
        val s = Regex(rule.signConstPattern).find(playerBody)?.groupValues?.getOrNull(1) ?: return null
        val f = Regex(rule.fromConstPattern).find(playerBody)?.groupValues?.getOrNull(1)
        val media = rule.mediaUrlTemplate
            .replace("{origin}", originOf(iframeUrl))
            .replace("{url}", u)
            .replace("{sign}", s)
            .replace("{from}", f ?: "")
        return PlayResolveResult(url = media, headers = playHeaders(rule, iframeUrl))
    }

    /**
     * 解析换链接口 JSON 响应中 `jsonUrlKey` 指定的媒体地址字段。
     *
     * 若字段缺失或值不以 `http` 开头则返回 `null`，由调用方回退至嗅探。
     */
    fun playFromJsonResponse(rule: WebPlayRule, body: String): PlayResolveResult? {
        val key = rule.jsonUrlKey ?: return null
        val o = JsonX.parseObject(body) ?: return null
        val url = JsonX.str(o, key, "").trim()
        if (!url.startsWith("http")) return null
        return PlayResolveResult(url = url, headers = "")
    }

    /** 构造播放器解析链路的紧凑请求头 JSON，并将占位符 `{page}` 替换为 [iframeUrl]。 */
    fun playHeaders(rule: WebPlayRule, iframeUrl: String): String {
        val pairs = ArrayList<Pair<String, Any?>>(rule.headers.size)
        for ((k, v) in rule.headers) {
            pairs += k to v.replace("{page}", iframeUrl)
        }
        return JsonX.buildObject(*pairs.toTypedArray()).toString()
    }

    /** 构造嗅探兜底场景的请求头 JSON，包含传入的 `User-Agent` 与作为 `Referer` 的播放页地址。 */
    fun sniffHeaders(ua: String, pageUrl: String): String =
        JsonX.buildObject(
            "User-Agent" to ua,
            "Referer" to pageUrl,
        ).toString()

    /**
     * 从 HTML 正文中匹配并返回第一个 `.m3u8` 或 `.mp4` 媒体地址，未命中时返回空字符串。
     *
     * 保留 [sniff] 参数签名以维持接口兼容，当前实现不以该列表过滤候选地址。
     */
    fun sniffMedia(html: String, sniff: List<String>): String {
        val m = Regex("(https?://[^\"'\\s<>]+?\\.(?:m3u8|mp4)[^\"'\\s<>]*)", RegexOption.IGNORE_CASE)
            .find(html) ?: return ""
        return m.groupValues.getOrElse(1) { "" }
    }

    /**
     * 将详情链接换算成本地条目 ID。
     *
     * `TrailingNumber` 提取末尾数字；`SlugHash` 取链接 SHA-256 的前 15 个十六进制位生成 60 位正整数，用于无数字路径的站点且仅作本地键，算法不可变更。
     */
    fun idOf(href: String, mode: WebIdMode): Long = when (mode) {
        WebIdMode.TrailingNumber -> trailingNumber(href)
        WebIdMode.SlugHash -> slugId(href)
    }

    /** 链接 → 稳定正整数 id（算法冻结说明见 [idOf]） */
    fun slugId(href: String): Long {
        if (href.isEmpty()) return 0L
        val hex = Digest.sha256Hex(href).take(15)
        return hex.toLongOrNull(16) ?: 0L
    }

    /** 取 URL 的路径部分（去掉 scheme://host 与查询串） */
    fun pathOf(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val origin = originOf(noQuery)
        if (origin.isEmpty()) return noQuery
        return noQuery.removePrefix(origin)
    }

    /** 取 URL 路径末段（`/play/ch2mo68f3` → `ch2mo68f3`） */
    fun slugOf(url: String): String =
        pathOf(url).trimEnd('/').substringAfterLast('/')

    /**
     * 从播放页提取签名换链所需的 `userlink` 令牌。
     *
     * 每次请求都会变化，不可缓存或复用；未匹配时返回空串，由调用方回退为 `"0"`。
     */
    fun userlinkOf(rule: WebTokenPlayRule, html: String): String {
        if (rule.userlinkPattern.isEmpty()) return ""
        val m = Regex(rule.userlinkPattern).find(html) ?: return ""
        return m.groupValues.getOrElse(1) { "" }.trim()
    }

    /**
     * 从播放页提取当前分集的 `dataid`。
     *
     * 利用规则中的 `{path}` 占位符匹配当前页路径，从多集链接中精确锚定本集；未匹配时返回空串，不得猜测回退。
     */
    fun dataIdOf(rule: WebTokenPlayRule, html: String, pageUrl: String): String {
        if (rule.dataIdPattern.isEmpty()) return ""
        val path = pathOf(pageUrl)
        if (path.isEmpty()) return ""
        val pattern = rule.dataIdPattern.replace("{path}", escapeLiteral(path))
        val m = Regex(pattern).find(html) ?: return ""
        return m.groupValues.getOrElse(1) { "" }.trim()
    }

    /** 将字符串逐字符转义为跨平台兼容的正则表达式字面量，避免使用部分引擎不支持的 `\Q...\E` 语法。 */
    private fun escapeLiteral(s: String): String {
        val metas = "\\.^$|?*+()[]{}"
        val sb = StringBuilder(s.length + 8)
        for (c in s) {
            if (metas.indexOf(c) >= 0) sb.append('\\')
            sb.append(c)
        }
        return sb.toString()
    }

    /**
     * 将换链接口响应解析为 [PlayResolveResult]。
     *
     * 必须校验响应体内的业务状态码，部分错误响应（如 401/403/404）仍会返回 HTTP 200。
     */
    fun playFromTokenResponse(rule: WebTokenPlayRule, body: String): PlayResolveResult? {
        val o = JsonX.parseObject(body) ?: return null
        val code = JsonX.int(o, rule.codeKey, -1)
        if (code != rule.okCode) return null
        val list = JsonX.optArray(JsonX.optObject(o, "data"), rule.listKey) ?: return null
        for (i in 0 until list.size) {
            val quality = JsonX.optObjectAt(list, i) ?: continue
            if (JsonX.bool(quality, "locked", false)) continue
            val url = JsonX.str(quality, rule.urlKey, "").trim()
            if (url.isEmpty() || !url.contains("://")) continue
            return PlayResolveResult(url = url, headers = "")
        }
        return null
    }
}
