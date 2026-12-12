package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsClass
import com.dengying.player.core.CmsSource
import com.dengying.player.core.FetchResult
import com.dengying.player.core.HomeSection
import com.dengying.player.core.HomeTab
import com.dengying.player.core.PlayResolveResult
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.VideoItem
import com.dengying.player.data.json.JsonX
import com.dengying.player.data.source.crypto.Digest
import kotlinx.serialization.json.JsonArray

/**
 * 天翼视讯（tv189）纯解析层，提供静态分类表、签名原文拼接与各类响应解析，无平台及网络依赖。
 *
 * 统一通过 [JsonX] 读取字段，列表请求固定携带 [FREE_PRODUCT_ID] 以过滤收费试看内容。
 */
object Tv189Parser {

    /** 仅筛选全片免费内容的产品包 ID，用于避免列表返回仅支持试看截断的 VIP 影片。 */
    const val FREE_PRODUCT_ID = "1000000218"

    /** programsearch 每页条数（原实现硬编码 20，pageCount 也按 20 计算） */
    private const val PAGE_SIZE = 20

    /** 静态分类映射表，将应用标准分类名映射为天翼视讯对应的 `categoryId`。 */
    val CLASSES = listOf(
        CmsClass(type_id = 2, type_name = "电影"),
        CmsClass(type_id = 3, type_name = "电视剧"),
        CmsClass(type_id = 11, type_name = "综艺"),
        CmsClass(type_id = 6, type_name = "动漫"),
        CmsClass(type_id = 5214, type_name = "短剧"),
        CmsClass(type_id = 229, type_name = "记录片"),
    )

    /** 供聚合层静态分类分派使用（见 SourceRepository.fetchClasses） */
    fun classes(): List<CmsClass> = CLASSES

    /** 剥离 `contentId` 前缀 `C` 并解析为长整型数值，解析失败时返回 `0L`。 */
    fun cidToLong(cid: String): Long = cid.removePrefix("C").toLongOrNull() ?: 0L

    /**
     * 按参数名升序拼接 `k=v`（值不编码）并追加 `&cltts=<cltts>&`，生成无密钥 MD5 签名原文。
     *
     * @param params 请求参数集合（须包含参与排序的 `cltrid`）
     * @param cltts 请求时间戳字符串
     * @return 待计算 MD5 的签名原文
     */
    fun signRaw(params: Map<String, String>, cltts: String): String {
        val raw = params.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }
        return "$raw&cltts=$cltts&"
    }

    /** `cltkey = md5(签名原文)`（小写 hex，与 `Digest.md5Hex` 一致） */
    fun cltKey(params: Map<String, String>, cltts: String): String = Digest.md5Hex(signRaw(params, cltts))

    fun failed(source: CmsSource, page: Int, err: String): FetchResult = FetchResult(
        outcome = RequestOutcome.RequestFailed, page = page, sourceName = source.name, err = err,
    )

    /**
     * 分类列表（`/bff/apis/content/programsearch` 的响应体）。
     *
     * 形如 `{"code":0,"info":{"total":11857,"data":[{"contentId":"C47919262",...}]}}`。
     */
    fun parseList(source: CmsSource, body: String?, page: Int): FetchResult {
        val root = JsonX.parseObject(body) ?: return failed(source, page, "响应非 JSON")
        val code = JsonX.int(root, "code", -1)
        if (code != 0) return failed(source, page, "code ${JsonX.int(root, "code", 0)}")
        val info = JsonX.optObject(root, "info") ?: return failed(source, page, "无 info")

        val rows = JsonX.optArray(info, "data")
        val items = ArrayList<VideoItem>()
        if (rows != null) {
            for (i in 0 until JsonX.len(rows)) {
                val row = JsonX.optObjectAt(rows, i) ?: continue
                val cid = JsonX.str(row, "contentId", "")
                val id = cidToLong(cid)
                if (id <= 0) continue
                items += VideoItem(
                    vod_id = id,
                    vod_name = JsonX.str(row, "title", ""),
                    vod_pic = JsonX.str(row, "cover", "").ifEmpty { JsonX.str(row, "imgM8", "") },
                    vod_remarks = JsonX.int(row, "nowSeriesCount", 0).let { n ->
                        if (n > 0) "共${n}集" else "免费正片"
                    },
                    vod_year = JsonX.str(row, "releaseYear", ""),
                    type_name = JsonX.str(row, "categoryName", ""),
                    vod_uri = cid,
                    _source = source.key,
                )
            }
        }

        val total = JsonX.int(info, "total", items.size)
        val outcome = if (items.isEmpty()) RequestOutcome.SuccessNoData else RequestOutcome.SuccessWithData
        return FetchResult(
            outcome = outcome, items = items, page = page,
            pageCount = if (total > 0) (total + PAGE_SIZE - 1) / PAGE_SIZE else 0,
            total = total, sourceName = source.name,
        )
    }

    /**
     * 解析 `/bff/apis/content/vodmix/{contentId}` 详情响应为 [VideoItem]。
     *
     * 从 `contInfo` 提取元数据，从 `programList` 提取分集并按集名尾部数字稳定升序排列（无数字时键值为 `0`）。
     */
    fun parseDetail(source: CmsSource, body: String?, vodId: Long, vodUri: String): VideoItem? {
        val cid = vodUri.ifEmpty { "C$vodId" }
        val root = JsonX.parseObject(body) ?: return null
        if (JsonX.int(root, "code", -1) != 0) return null
        val info = JsonX.optObject(root, "info") ?: return null
        val ci = JsonX.optObject(info, "contInfo")

        val eps = ArrayList<Pair<String, String>>()
        val pl = JsonX.optObject(info, "programList")?.let { JsonX.optArray(it, "data") }
        if (pl != null) {
            for (i in 0 until JsonX.len(pl)) {
                val e = JsonX.optObjectAt(pl, i) ?: continue
                val ecid = JsonX.str(e, "contentId", "")
                if (cidToLong(ecid) <= 0) continue
                eps += JsonX.str(e, "title", "").ifEmpty { "第${i + 1}集" } to ecid
            }
        }
        if (eps.isEmpty()) eps += ("正片" to cid)
        val ordered = eps.sortedBy { (name, _) -> episodeNo(name) }

        return VideoItem(
            vod_id = vodId,
            vod_name = ci?.let { JsonX.str(it, "title", "") } ?: "",
            vod_pic = ci?.let { JsonX.str(it, "imgM8", "") } ?: "",
            vod_actor = ci?.let { JsonX.str(it, "cast", "").trim() },
            vod_director = ci?.let { JsonX.str(it, "director", "").trim() },
            vod_year = ci?.let { JsonX.str(it, "releaseYear", "") },
            vod_content = ci?.let { JsonX.str(it, "description", "").trim() },
            vod_play_from = "天翼免费",
            vod_play_url = ordered.joinToString("#") { (name, ecid) -> "$name$$ecid" },
            type_name = ci?.let { JsonX.str(it, "categoryName", "") },
            vod_uri = cid,
            _source = source.key,
        )
    }

    /** 提取剧集名称尾部的数字序号，无匹配数字时返回 `0`。 */
    fun episodeNo(name: String): Int =
        Regex("(\\d+)\\s*$").find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** 运营内部版块名 → 用户可见名（「KV图」= Key Visual 运营行话，不外露） */
    private val SECTION_NAME_ALIASES = mapOf(
        "推荐页KV图" to "今日焦点",
    )

    /**
     * 解析 `/bff/apis/content/authPlayVod` 换链响应，返回首个有效 HTTP `playUrl` 档位。
     *
     * 兼容全片流（`info.videoInfo.videos`）与顶层试看流（`videos`），当 `fullPlayable=false` 或 `trySeeLength > 0` 时设置 [PlayResolveResult.previewOnly]。
     */
    fun parsePlay(body: String?): PlayResolveResult {
        val root = JsonX.parseObject(body) ?: return PlayResolveResult()
        val videos = JsonX.optObject(root, "info")
            ?.let { JsonX.optObject(it, "videoInfo") }
            ?.let { JsonX.optArray(it, "videos") }
            ?: JsonX.optArray(root, "videos")
        val preview = !JsonX.bool(root, "fullPlayable", true) ||
            JsonX.int(root, "trySeeLength", 0) > 0
        if (videos != null) {
            for (i in 0 until JsonX.len(videos)) {
                val v = JsonX.optObjectAt(videos, i) ?: continue
                val playUrl = JsonX.str(v, "playUrl", "")
                if (playUrl.startsWith("http")) {
                    return PlayResolveResult(
                        url = playUrl,
                        previewOnly = preview || playUrl.contains("end="),
                    )
                }
            }
        }
        return PlayResolveResult()
    }

    /** 搜索固定只搜自营库（comeFrom=NEW_CPMS）的结果可播；外采（AQY）authPlayVod 必 6201 */
    const val SEARCH_COME_FROM = "NEW_CPMS"

    /**
     * 解析 `/bff/apis/content/keywordSearchCtyun` 关键词搜索响应为 [FetchResult]。
     *
     * 从 `data[].v` 解包条目并二次过滤 `comeFrom == NEW_CPMS` 的自营内容，排除无版权外采条目。
     */
    fun parseSearch(source: CmsSource, body: String?, page: Int): FetchResult {
        val root = JsonX.parseObject(body) ?: return failed(source, page, "响应非 JSON")
        val code = JsonX.int(root, "code", -1)
        if (code != 0) return failed(source, page, "code ${JsonX.int(root, "code", 0)}")
        val info = JsonX.optObject(root, "info") ?: return failed(source, page, "无 info")
        val rows = JsonX.optArray(info, "data")
        val items = ArrayList<VideoItem>()
        if (rows != null) {
            for (i in 0 until JsonX.len(rows)) {
                val v = JsonX.optObjectAt(rows, i)?.let { JsonX.optObject(it, "v") } ?: continue
                if (JsonX.str(v, "comeFrom", "") != SEARCH_COME_FROM) continue
                val cid = JsonX.str(v, "contentId", "")
                val id = cidToLong(cid)
                if (id <= 0) continue
                items += VideoItem(
                    vod_id = id,
                    vod_name = JsonX.str(v, "title", ""),
                    vod_pic = JsonX.str(v, "imgM8", "").ifEmpty { JsonX.str(v, "himgM8", "") },
                    vod_remarks = JsonX.int(v, "nowSerialCount", 0).let { n ->
                        if (n > 0) "共${n}集" else "免费正片"
                    },
                    vod_year = JsonX.str(v, "releaseYear", ""),
                    vod_actor = JsonX.str(v, "cast", "").trim(),
                    vod_director = JsonX.str(v, "director", "").trim(),
                    vod_content = JsonX.str(v, "description", "").trim(),
                    type_name = JsonX.str(v, "categoryName", ""),
                    vod_uri = cid,
                    _source = source.key,
                )
            }
        }
        val total = JsonX.int(info, "total", items.size)
        val outcome = if (items.isEmpty()) RequestOutcome.SuccessNoData else RequestOutcome.SuccessWithData
        return FetchResult(
            outcome = outcome, items = items, page = page,
            pageCount = if (total > 0) (total + PAGE_SIZE - 1) / PAGE_SIZE else 0,
            total = total, sourceName = source.name,
        )
    }

    /**
     * 导航 tab 的 jsondata path（app 前端 JS 里硬编码的两个入口常量）。
     * [NAV_PATH] 取 tab 配置，各 tab 再带自己的 path 取版块数据。
     */
    const val NAV_PATH = "/clt4/xtysxkhd/h5mh/dsy/sdh/index.json"
    /** 「推荐」tab 的版块数据 path（tab 列表里 name=推荐 那项的 path，常量备用） */
    const val HOME_PATH = "/clt4/xtysxkhd/h5mh/tjysy/index.json"

    /** 解析 `jsondata` 导航标签页列表，自动过滤 `areaType=130` 的站外 H5 外链标签。 */
    fun parseNavTabs(body: String?): List<HomeTab> {
        val root = JsonX.parseObject(body) ?: return emptyList()
        val tabs = JsonX.optArray(root, "tabs") ?: return emptyList()
        val out = ArrayList<HomeTab>()
        for (i in 0 until JsonX.len(tabs)) {
            val t = JsonX.optObjectAt(tabs, i) ?: continue
            val name = JsonX.str(t, "name", "")
            val path = JsonX.str(t, "path", "")
            if (name.isEmpty() || path.isEmpty()) continue
            if (JsonX.int(t, "areaType", 0) == 130) continue
            out += HomeTab(name = name, path = path)
        }
        return out
    }

    /**
     * 解析 `jsondata` 首页版块响应为 [HomeSection] 列表，按 `label.name > label > areaName` 确定栏目标题。
     *
     * 仅保留 `clickType == 0` 且标题非空的直出影视条目，忽略嵌套 `children` 与空版块，并将 `changeBat` 备用片接续在主列表末尾供 [com.dengying.player.ui.viewmodel.IndexViewModel] 轮换展示。
     */
    fun parseSections(source: CmsSource, body: String?): List<HomeSection> {
        val root = JsonX.parseObject(body) ?: return emptyList()
        val mods = JsonX.optArray(root, "data") ?: return emptyList()
        val out = ArrayList<HomeSection>()
        for (i in 0 until JsonX.len(mods)) {
            val mod = JsonX.optObjectAt(mods, i) ?: continue
            val inner = JsonX.optObject(mod, "data") ?: continue
            val rows = JsonX.optArray(inner, "data") ?: continue
            val items = collectItems(source, rows)
            val shown = items.map { it.vod_id }.toHashSet()
            for (extra in collectItems(source, JsonX.optArray(inner, "changeBat"))) {
                if (shown.add(extra.vod_id)) items += extra
            }
            if (items.isEmpty()) continue
            val labelName = inner["label"]?.let { JsonX.str(JsonX.obj(it), "name", "") } ?: ""
            val labelText = JsonX.textOf(inner["label"], "")
            val rawTitle = labelName.ifEmpty { labelText }.ifEmpty { JsonX.str(inner, "areaName", "") }
            val title = SECTION_NAME_ALIASES[rawTitle] ?: rawTitle
            out += HomeSection(title = title, items = items)
        }
        return out
    }

    /**
     * 版块条目 → VideoItem。只收 `clickType==0`（影视内容）、有标题、
     * contentId 能解析成 id 的条目，规则与 [parseSections] 原内联循环一致。
     */
    private fun collectItems(source: CmsSource, rows: JsonArray?): ArrayList<VideoItem> {
        val items = ArrayList<VideoItem>()
        for (j in 0 until JsonX.len(rows)) {
            val r = JsonX.optObjectAt(rows, j) ?: continue
            if (JsonX.int(r, "clickType", -1) != 0) continue
            val name = JsonX.str(r, "title", "")
            if (name.isEmpty()) continue
            val cid = JsonX.str(r, "contentId", "")
            val id = cidToLong(cid)
            if (id <= 0) continue
            items += VideoItem(
                vod_id = id,
                vod_name = name,
                vod_pic = JsonX.str(r, "cover", ""),
                vod_uri = cid,
                _source = source.key,
            )
        }
        return items
    }
}
