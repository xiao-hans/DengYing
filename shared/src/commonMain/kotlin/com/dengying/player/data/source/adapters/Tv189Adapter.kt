package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsClass
import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.HomeSection
import com.dengying.player.core.HomeTab
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.VideoItem
import com.dengying.player.data.net.HttpClient
import com.dengying.player.platform.UrlCodec
import com.dengying.player.platform.Clock
import com.dengying.player.platform.TimeFormat

/**
 * 天翼视讯（tv189）数据源适配器，对接 `h5.tv189.com` BFF 接口并处理请求签名与 HTTP 控制流。
 *
 * 请求采用无密钥参数升序 MD5 签名（`cltkey`），搜索固定限定自营免费库（`comeFrom=NEW_CPMS`）；`contentId` 的数字部分映射至 [VideoItem.vod_id]，完整标识存放在 [VideoItem.vod_uri] 并优先用于详情与换链。
 */
object Tv189Adapter {

    private const val CONNECT_MS = 6000
    private const val READ_MS = 8000

    /** 只出全片免费内容的产品包 id（见 [Tv189Parser.FREE_PRODUCT_ID] 注释） */
    private const val FREE_PRODUCT_ID = Tv189Parser.FREE_PRODUCT_ID

    /** programsearch 每页条数（原实现硬编码 20，pageCount 也按 20 计算） */
    private const val PAGE_SIZE = 20
    /** 天翼视讯接口统一使用的移动端 `User-Agent` 请求头，用于通过 `jsondata` 等端点的 WAF 校验。 */
    private val UA_HEADERS = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 16; V2419A) AppleWebKit/537.36",
    )

    private fun enc(s: String): String =
        UrlCodec.encode(s)

    /**
     * 组带签名的完整 URL。签名值不 URL 编码（qs.stringify encode:false），
     * 签名原文用**未编码**的值；查询串里的值再经 [enc] 编码——中文关键词
     * （搜索）与带斜杠的 path（jsondata）靠这一步安全上线。
     */
    /** 生成用于 `cltrid` 参数的小写 8-4-4-4-12 格式随机 UUID v4 字符串。 */
    private fun randomUuid(): String {
        val b = ByteArray(16)
        kotlin.random.Random.nextBytes(b)
        b[6] = ((b[6].toInt() and 0x0F) or 0x40).toByte()
        b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
        val hex = "0123456789abcdef"
        val sb = StringBuilder(36)
        for (i in 0 until 16) {
            if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-')
            sb.append(hex[(b[i].toInt() shr 4) and 0x0F])
            sb.append(hex[b[i].toInt() and 0x0F])
        }
        return sb.toString()
    }

    private fun signedUrl(source: CmsSource, path: String, params: Map<String, String>): String {
        val p = LinkedHashMap<String, String>()
        p["cltrid"] = randomUuid()
        p.putAll(params)
        val cltts = TimeFormat.compactLocalTimestamp(Clock.nowMs())
        val cltkey = Tv189Parser.cltKey(p, cltts)
        val qs = (p + ("cltts" to cltts) + ("cltkey" to cltkey))
            .entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
        return "${source.api}$path?$qs"
    }

    /** 分类列表（programsearch；免签名接口，但统一走签名路径最省心） */
    suspend fun list(source: CmsSource, typeId: Int?, page: Int): FetchResult {
        val tid = typeId ?: return Tv189Parser.failed(source, page, "无分类 id")
        val url = signedUrl(
            source, "/bff/apis/content/programsearch",
            mapOf(
                "categoryId" to tid.toString(),
                "productId" to FREE_PRODUCT_ID,
                "pno" to page.toString(),
                "psize" to PAGE_SIZE.toString(),
            ),
        )
        val r = HttpClient.get(url, UA_HEADERS, CONNECT_MS, READ_MS)
        if (r.status != 200) return Tv189Parser.failed(source, page, "HTTP ${r.status}")
        return Tv189Parser.parseList(source, r.body, page)
    }

    /** 通过 `keywordSearchCtyun` 端点执行关键词搜索，按单页聚合模型固定请求 `pno = 1`。 */
    suspend fun search(source: CmsSource, keyword: String): FetchResult {
        val kw = keyword.trim()
        if (kw.isEmpty()) return Tv189Parser.failed(source, 1, "关键词为空")
        val url = signedUrl(
            source, "/bff/apis/content/keywordSearchCtyun",
            mapOf(
                "keyword" to kw,
                "pno" to "1",
                "psize" to PAGE_SIZE.toString(),
                "comeFrom" to Tv189Parser.SEARCH_COME_FROM,
            ),
        )
        val r = HttpClient.get(url, UA_HEADERS, CONNECT_MS, READ_MS)
        if (r.status != 200) return Tv189Parser.failed(source, 1, "HTTP ${r.status}")
        return Tv189Parser.parseSearch(source, r.body, 1)
    }

    /**
     * 获取首页导航标签页列表（`content/jsondata`），返回各标签名称及对应的版块数据路径。
     *
     * 该接口需携带完整签名请求，未签名会被 WAF 拦截返回非 JSON 挑战页。
     */
    suspend fun homeTabs(source: CmsSource): List<HomeTab> {
        val url = signedUrl(
            source, "/bff/apis/content/jsondata",
            mapOf("path" to Tv189Parser.NAV_PATH),
        )
        val r = HttpClient.get(url, UA_HEADERS, CONNECT_MS, READ_MS)
        if (r.status != 200) return emptyList()
        return Tv189Parser.parseNavTabs(r.body)
    }

    /** 首页版块（jsondata）：某 tab path 下的横滑版块列表（外链型条目已在解析层滤掉） */
    suspend fun homeSections(source: CmsSource, path: String): List<HomeSection> {
        if (path.isEmpty()) return emptyList()
        val url = signedUrl(source, "/bff/apis/content/jsondata", mapOf("path" to path))
        val r = HttpClient.get(url, UA_HEADERS, CONNECT_MS, READ_MS)
        if (r.status != 200) return emptyList()
        return Tv189Parser.parseSections(source, r.body)
    }

    /**
     * 详情（vodmix）：contInfo 出简介/演职员/封面，programList 出分集。
     * 分集倒序修正与集名排序在 [Tv189Parser.parseDetail] 内。
     */
    suspend fun detail(source: CmsSource, vodId: Long, vodUri: String): VideoItem? {
        val cid = vodUri.ifEmpty { "C$vodId" }
        val url = signedUrl(source, "/bff/apis/content/vodmix/$cid", emptyMap())
        val r = HttpClient.get(url, UA_HEADERS, CONNECT_MS, READ_MS)
        if (r.status != 200) return null
        return Tv189Parser.parseDetail(source, r.body, vodId, vodUri)
    }

    /**
     * 换播放链（authPlayVod）：返回 videos 里第一个带 playUrl 的档位。
     * 免费内容 code=0 无 `end=`；若返回 917 且带 playUrl（试看），照常返回——
     * 能播 300 秒好过直接报错，由用户自己决定看不看。
     */
    suspend fun resolvePlay(
        source: CmsSource,
        vodId: Long,
        token: String,
        from: String,
    ): PlayResolveResult {
        val cid = token.ifEmpty { "C$vodId" }
        val url = signedUrl(
            source, "/bff/apis/content/authPlayVod",
            mapOf("contentId" to cid, "isTryLook" to "1"),
        )
        val r = HttpClient.get(url, UA_HEADERS, CONNECT_MS, READ_MS)
        if (r.status != 200) return PlayResolveResult()
        return Tv189Parser.parsePlay(r.body)
    }

    /** 供聚合层静态分类分派使用（见 SourceRepository.fetchClasses） */
    fun classes(): List<CmsClass> = Tv189Parser.classes()
}
