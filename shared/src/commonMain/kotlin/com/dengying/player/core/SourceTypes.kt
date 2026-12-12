package com.dengying.player.core

/** 源接入层内部使用的协议枚举与结果传输模型定义，不依赖网络或界面层。 */
enum class SourceProtocol {
    /** 苹果CMS/海洋CMS 标准 provide/vod */
    Cms,

    /** provide/vod 详情（非标搜索端点已不用；沿用以保留首页分类合成） */
    Api2233,

    /** 米米4k：普通 JSON + /parse 换链 */
    Mino,

    /** 文才：MD5+SHA1 签名 JSON */
    Wencai,

    /** 独播库：Java LCG 签名 JSON + 自定义解码 */
    Duboku,

    /** 网站型：HTML 正则抽取（奇优/农民影视/两个BT/素白白） */
    Html,

    /** 桔子：protobuf + AES + RSA */
    Juzhi,

    /** 瓜皮：AES + RSA + 设备鉴权 */
    Guapi,

    /** 山楂4k：RSA 加密体 */
    Shanzha,

    /** 天翼视讯：h5.tv189.com BFF 接口，无密钥 MD5 签名（搜索/分类/详情/换链/首页版块） */
    Tv189,

    /** XPTV csp 脚本型站点：HTML 内嵌 __NUXT_DATA__，播放链需二次解析 */
    Xptv,

    /** 豆瓣 frodo 首页：只提供发现流元信息，不含播放地址 */
    Douban,
}

/** 源能力位 —— 聚合层按能力挑选源，缺能力不参与对应路径 */
data class SourceCaps(
    /** 支持关键词搜索 */
    val search: Boolean,
    /** 支持按分类取列表（需要 ac=list 类分类表） */
    val category: Boolean,
    /** 支持按 id 取详情 */
    val detail: Boolean,
    /** 播放地址是 token，必须经适配器二次换取（`direct == false` 的语义来源） */
    val token: Boolean,
    /** 是否支持服务端编排首页（含导航标签与版块流），默认 `false`。 */
    val home: Boolean = false,
)

/** CMS 全能力 */
val CAPS_CMS = SourceCaps(search = true, category = true, detail = true, token = false)

/** 仅搜索（详情不可用，如蓝光4k 的 provide/vod 已 closed） */
val CAPS_SEARCH_ONLY = SourceCaps(search = true, category = false, detail = false, token = false)

/** 搜索 + token 换链 */
val CAPS_TOKEN_SEARCH = SourceCaps(search = true, category = false, detail = true, token = true)

/** 网站型（搜索 + 详情 + token 换链） */
val CAPS_WEB = SourceCaps(search = true, category = false, detail = true, token = true)

/** XPTV 站点（分类 + 搜索 + 详情 + token 换链） */
val CAPS_XPTV = SourceCaps(search = true, category = true, detail = true, token = true)

/** 单次源请求的内部返回结果，以 [outcome] 区分正常无数据与请求或解析失败。 */
data class FetchResult(
    /** 四态判定结果——**权威** */
    val outcome: RequestOutcome,
    val items: List<VideoItem> = emptyList(),
    val page: Int = 1,
    val pageCount: Int = 0,
    val total: Int = 0,
    val sourceName: String = "",
    val err: String? = null,
) {
    /** 便捷判定：是否拿到数据 */
    val hasData: Boolean get() = outcome == RequestOutcome.SuccessWithData

    /** 便捷判定：是否算"源本身是好的" */
    val sourceHealthy: Boolean get() = outcome.isSourceHealthy()
}

/** 播放地址换取结果 */
data class PlayResolveResult(
    val url: String = "",
    /** 播放该地址需要的自定义请求头（JSON 串），无则空串 */
    val headers: String = "",
    /**
     * 试看链标记：地址能播但只是片段（如 tv189 免登录的 `end=300` 授权链，
     * 全片 143 分钟只给 300 秒）。resolvePlayChain 见此标记会**先跨源找全片**，
     * 找不到才回落这条试看链。
     */
    val previewOnly: Boolean = false,
)

/** HTML 抓取：搜索请求形态 */
data class WebSearchRule(
    /** 'GET' | 'POST' */
    val method: String,
    /** 支持 `{kw}` 占位；GET 时参数直接拼在 URL 上 */
    val url: String,
    /** POST 表单字段名（method=POST 时用） */
    val field: String,
    /** 结果条目正则（捕获组下标由 item 指定） */
    val itemPattern: String,
    /** 详情链接基础地址（补全相对路径） */
    val base: String,
    /** 条目 id 提取方式；slug 型路径（如 `/play/ch2mo68f3`）没有数字尾巴，必须换方式 */
    val idMode: WebIdMode = WebIdMode.TrailingNumber,
)

/**
 * 网页条目标识符（ID）的提取模式。
 *
 * `TrailingNumber` 提取链接末尾数字，`SlugHash` 对整条链接计算稳定哈希；本地收藏与历史依赖该值，哈希算法不可变更。
 */
enum class WebIdMode {
    TrailingNumber,
    SlugHash,
}

/** HTML 抓取：结果条目字段下标（1 起，0 表示无此字段） */
data class WebItemRule(
    val nameGroup: Int,
    val hrefGroup: Int,
    val picGroup: Int,
    val statusGroup: Int,
)

/** HTML 抓取：线路标签 */
data class WebLineRule(
    /** 线路标签正则；`nameGroup` 取线路名，`anchorGroup` 取面板锚点（0 表示无面板） */
    val pattern: String,
    val nameGroup: Int,
    val anchorGroup: Int,
)

/** HTML 抓取：剧集条目 */
data class WebEpisodeRule(
    /** 剧集正则；`hrefGroup` 必填，`nameGroup` / `lineGroup` / `epGroup` 可 0 */
    val pattern: String,
    val hrefGroup: Int,
    val nameGroup: Int,
    val lineGroup: Int,
    val epGroup: Int,
)

/** HTML 抓取：播放页 → 媒体地址（站点播放器自解析链） */
data class WebPlayRule(
    /** 播放页里的播放器 iframe 正则（1 组） */
    val iframePattern: String,
    /** 播放器页常量正则（各 1 组）：{url} {sign} {from} 占位替换用 */
    val urlConstPattern: String,
    val signConstPattern: String,
    val fromConstPattern: String,
    /** 媒体地址模板：支持 {origin} {url} {sign} {from} 占位；为空表示该源播放链未闭环 */
    val mediaUrlTemplate: String,
    /** 播放请求头（{page} 占位 = 播放器页地址） */
    val headers: Map<String, String>,
    /** 两步换链时用于从 JSON 响应中提取最终媒体地址的键名；为 `null` 时表示 `mediaUrlTemplate` 直接指向媒体流。 */
    val jsonUrlKey: String? = null,
)

/**
 * HTML 抓取源的签名换链播放规则。
 *
 * 与 [WebPlayRule] 不同，本规则从播放页提取 `userlink` 与剧集 `dataid`，经站点算法签名后请求换链接口获取媒体地址。
 */
data class WebTokenPlayRule(
    /** 播放页里 userlink 的正则（1 组）。该值每次请求都变，必须现取，不能缓存 */
    val userlinkPattern: String,
    /** 播放页里本集 dataid 的正则（1 组）；`{path}` 占位 = 当前播放页路径 */
    val dataIdPattern: String,
    /** 换链接口路径（拼在源站根地址之后） */
    val endpoint: String,
    /** 画质位；站点只认 `1080` / `1` / 空，`4k` 须先归一为 `1` */
    val quality: String,
    /** 签名算法版本；新站点在此扩展，禁止按 source.key 分支 */
    val alg: WebTokenPlayAlg,
    /** 响应业务码字段；HTTP 200 但 code=401/403/404 也算失败 */
    val codeKey: String = "code",
    val okCode: Int = 200,
    /** 响应里媒体地址列表的容器键（形如 `data.<listKey>[0].<urlKey>`） */
    val listKey: String = "quality_urls",
    val urlKey: String = "url",
)

/** 签名换链算法版本 */
enum class WebTokenPlayAlg {
    /** 两个BT：`k = Base64(userlink XOR key)`、`s = HMAC-SHA256(key=v, msg="p:t:v")` */
    BttwoV1,
}

/** HTML 抓取规则全集 */
data class WebRule(
    val search: WebSearchRule,
    val item: WebItemRule,
    val line: WebLineRule,
    val episode: WebEpisodeRule,
    /** 播放链规则；缺省表示未闭环（只参与搜索/详情） */
    val play: WebPlayRule? = null,
    /** 签名换链型播放链（与 [play] 互斥，二者都为空 = 只走嗅探兜底） */
    val tokenPlay: WebTokenPlayRule? = null,
    /** 播放页媒体地址白名单关键字（嗅探兜底） */
    val sniff: List<String>,
    /**
     * 可选的详情页剧集列表容器切分正则（至少包含 1 个捕获组）。
     *
     * 非空时对每个匹配容器单独抽取剧集并生成独立线路（按序号命名），为空时走常规面板或无面板抽取逻辑。
     */
    val seasonListPattern: String = "",
    /** 剧集抽取后是否反转顺序，用于将页面末尾起排的第 1 集还原为正序。 */
    val reverseEpisodes: Boolean = false,
    /**
     * 是否按 macCMS 模板从播放页 `var player_aaaa` 变量提取并解码媒体地址（`encrypt` 0/1/2）。
     *
     * 解出非 `http` 开头地址时视为不可播并回落嗅探；与 [play]、[tokenPlay] 互斥使用。
     */
    val playerAaaa: Boolean = false,
)
