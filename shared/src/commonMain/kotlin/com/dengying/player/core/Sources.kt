package com.dengying.player.core

/**
 * 数据源配置模型，描述单条影视源的标识、地址、优先级及所属协议族。
 *
 * 按 `protocol` 分派至对应协议适配器，覆盖标准 CMS 采集源及多协议扩展源。
 */
data class CmsSource(
    /** 唯一标识 */
    val key: String,
    /** 显示名 */
    val name: String,
    /** 采集接口基址 */
    val api: String,
    /** 响应速度参考值，数值越小优先级越高。 */
    val speed: Int,
    /** 是否返回直链（false 表示返回分享页/token，需解析） */
    val direct: Boolean,
    /** 基线启用状态 */
    val enabled: Boolean,
    /** 源优先级分级：1 为优选（分片可直连），2 为一般，3 为备用。 */
    val tier: Int = 2,
    /** 协议族，缺省 Cms */
    val protocol: SourceProtocol = SourceProtocol.Cms,
    /** 能力位，缺省 = CMS 全能力 */
    val caps: SourceCaps = CAPS_CMS,
    /** 非标搜索端点模板：`{kw}` / `{page}` 占位 */
    val searchUrl: String? = null,
    /** 备用根地址（按序容灾） */
    val mirrors: List<String> = emptyList(),
    /** HTML 抓取规则（protocol=Html） */
    val rule: WebRule? = null,
    /** 播放链缺口说明：非空 = 该源当前不可播，UI 必须显式提示而不是静默失败 */
    val playGap: String? = null,
    /** 源可用性与接入状态的补充说明。 */
    val note: String? = null,
)

/** 直链源（预置播放地址） */
data class DirectSource(
    val key: String,
    val name: String,
    /** 完整 m3u8 地址 */
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    /** 归属分组名 */
    val group: String,
)

/** 取源能力位（缺省 = CMS 全能力） */
fun capsOf(source: CmsSource): SourceCaps = source.caps

/** 取协议族 */
fun protocolOf(source: CmsSource): SourceProtocol = source.protocol

object CmsSources {

    /** 蓝光4k 源接口常量，采用标准 `provide/vod` 详情端点与非标搜索端点。 */
    private const val AP2233_BASE = "https://api2233.yiys06.com/api.php/provide/vod"
    private const val AP2233_SEARCH =
        "https://api2233.yiys06.com/api.php/search/index?wd={kw}&module=vod&page={page}"

    /** 奇优（wdbay）网页抓取规则，统一使用 HTTPS 端点。 */
    private val QIYOU_RULE = WebRule(
        search = WebSearchRule(
            method = "POST",
            url = "https://www.wdbay.com/search.php",
            field = "searchword",
            itemPattern = "<a[^>]*class=\"v-thumb[^\"]*\"[^>]*data-original=\"([^\"]*)\"[^>]*href=\"([^\"]*)\"" +
                "[^>]*title=\"([^\"]*)\"[\\s\\S]{0,200}?pic-text[^>]*>([^<]*)<",
            base = "https://www.wdbay.com",
        ),
        item = WebItemRule(nameGroup = 3, hrefGroup = 2, picGroup = 1, statusGroup = 4),
        line = WebLineRule(
            pattern = "<a[^>]*href=\"#(down\\d+)\"[^>]*>([^<]*)</a>",
            nameGroup = 2,
            anchorGroup = 1,
        ),
        episode = WebEpisodeRule(
            pattern = "<li><a[^>]*href=\"([^\"]+)\"[^>]*title=\"([^\"]*)\"",
            hrefGroup = 1, nameGroup = 2, lineGroup = 0, epGroup = 0,
        ),
        play = WebPlayRule(
            iframePattern = "src=\"(https://meizi[^\"]+)\"",
            urlConstPattern = "const Url\\s*=\\s*\"([^\"]+)\"",
            signConstPattern = "const Sign\\s*=\\s*\"([^\"]+)\"",
            fromConstPattern = "const From\\s*=\\s*\"([^\"]+)\"",
            mediaUrlTemplate = "{origin}/player/api.php?url={url}&sign={sign}&t={from}",
            headers = mapOf("Referer" to "{page}"),
            jsonUrlKey = "url",
        ),
        sniff = listOf("mp4", "m3u8", "1ljx"),
    )

    /**
     * 两个BT 网页抓取规则，无独立详情页，搜索结果直达 `/play/<slug>` 播放页。
     *
     * 使用 `SlugHash` 生成条目 ID 与 `tokenPlay` 签名换链（算法见 [com.dengying.player.data.source.adapters.BttwoSign]），`dataIdPattern` 须通过 `{path}` 锚定当前剧集。
     */
    private val BTTWO_RULE = WebRule(
        search = WebSearchRule(
            method = "GET",
            url = "https://www.bttwo.life/search?q={kw}",
            field = "q",
            itemPattern = "<div class=\"group relative\">\\s*<a href=\"([^\"]+)\"[\\s\\S]{0,300}?" +
                "<img data-src=\"([^\"]+)\"[\\s\\S]{0,200}?alt=\"([^\"]*)\"",
            base = "https://www.bttwo.life",
            idMode = WebIdMode.SlugHash,
        ),
        item = WebItemRule(nameGroup = 3, hrefGroup = 1, picGroup = 2, statusGroup = 0),
        line = WebLineRule(pattern = "", nameGroup = 0, anchorGroup = 0),
        episode = WebEpisodeRule(
            pattern = "<a href=\"([^\"]+)\"[^>]*data-line=\"(\\d+)\"[^>]*data-episode=\"(\\d+)\"",
            hrefGroup = 1, nameGroup = 0, lineGroup = 2, epGroup = 3,
        ),
        tokenPlay = WebTokenPlayRule(
            userlinkPattern = "userlink:'([^']+)'",
            dataIdPattern = "<a href=\"{path}\"[^>]*?dataid=\"(\\d+)\"",
            endpoint = "/video/play",
            quality = "1080",
            alg = WebTokenPlayAlg.BttwoV1,
        ),
        sniff = listOf("mp4", "m3u8"),
    )

    /**
     * 农民影视网页抓取规则，基于苹果CMS10 模板，从 `var player_aaaa` 提取播放地址。
     *
     * 详情页按容器切分多条线路并与标签条 `data-dropdown-value` 按序配对；非 `http` 开头的相对令牌视为不可播并回落嗅探。
     */
    private val NONGMIN_RULE = WebRule(
        search = WebSearchRule(
            method = "GET",
            url = "https://nmystv.com/index.php/vod/search/wd/{kw}.html",
            field = "wd",
            itemPattern = "href=\"(/index\\.php/vod/detail/id/\\d+\\.html)\"[^>]*class=\"module-card-item-poster\"" +
                "[\\s\\S]{0,400}?module-item-note\">([^<]*)<[\\s\\S]{0,300}?data-original=\"([^\"]*)\"" +
                "[\\s\\S]{0,600}?<strong>([^<]*)</strong>",
            base = "https://nmystv.com",
        ),
        item = WebItemRule(nameGroup = 4, hrefGroup = 1, picGroup = 3, statusGroup = 2),
        line = WebLineRule(
            pattern = "data-dropdown-value=\"([^\"]*)\"",
            nameGroup = 1,
            anchorGroup = 0,
        ),
        episode = WebEpisodeRule(
            pattern = "<a\\s+class=\"module-play-list-link\" href=\"([^\"]+)\"[^>]*>\\s*<span>([^<]*)</span>",
            hrefGroup = 1, nameGroup = 2, lineGroup = 0, epGroup = 0,
        ),
        seasonListPattern = "<div class=\"module-play-list-content[^\"]*\">([\\s\\S]*?)</div>",
        playerAaaa = true,
        sniff = listOf("mp4", "m3u8"),
    )

    /** 素白白网页抓取规则；目标站点可能返回 JS 反爬挑战页。 */
    private val SUBAIBAI_RULE = WebRule(
        search = WebSearchRule(
            method = "GET",
            url = "https://www.subaibai.com/search?q={kw}",
            field = "q",
            itemPattern = "<img[^>]*class=\"thumb lazy\"[^>]*data-original=\"([^\"]*)\"[\\s\\S]{0,200}?alt=\"([^\"]*)\"",
            base = "https://www.subaibai.com",
        ),
        item = WebItemRule(nameGroup = 2, hrefGroup = 0, picGroup = 1, statusGroup = 0),
        line = WebLineRule(pattern = "", nameGroup = 0, anchorGroup = 0),
        episode = WebEpisodeRule(
            pattern = "<a[^>]*href=\"([^\"]+)\"[^>]*>([^<]*)</a>",
            hrefGroup = 1, nameGroup = 2, lineGroup = 0, epGroup = 0,
        ),
        sniff = listOf("mp4", "m3u8"),
    )

    /**
     * 内置采集与多协议影视源配置列表。
     *
     * 按 `tier` 分级管理：1 级优先直连可播，2 级常规可用，3 级保留配置但默认停用。
     */
    val ALL: List<CmsSource> = listOf(
        CmsSource(
            key = "jyzy", name = "金鹰资源",
            api = "https://jyzyapi.com/provide/vod/",
            speed = 1, direct = true, enabled = true, tier = 1,
        ),
        CmsSource(
            key = "huyazy", name = "虎牙资源",
            api = "https://huyazy.net/api.php/provide/vod/",
            speed = 2, direct = true, enabled = true, tier = 1,
        ),
        CmsSource(
            key = "hhzy", name = "火狐资源",
            api = "https://hhzyapi.com/api.php/provide/vod/",
            speed = 3, direct = true, enabled = true, tier = 1,
        ),

        CmsSource(
            key = "baofeng", name = "暴风资源",
            api = "https://bfzyapi.com/api.php/provide/vod/",
            speed = 3, direct = true, enabled = true, tier = 2,
        ),
        CmsSource(
            key = "dbzy", name = "豆瓣资源",
            api = "https://dbzy.tv/api.php/provide/vod/",
            speed = 4, direct = true, enabled = false, tier = 2,
        ),
        CmsSource(
            key = "tv189", name = "天翼超高清",
            api = "https://h5.tv189.com",
            speed = 7, direct = false, enabled = true, tier = 2,
            protocol = SourceProtocol.Tv189,
            caps = SourceCaps(search = true, category = true, detail = true, token = true, home = true),
            note = "2026-10-24 全链路通；2026-11-08 补搜索与首页版块",
        ),
        CmsSource(
            key = "lzi", name = "量子资源",
            api = "https://cj.lziapi.com/api.php/provide/vod/",
            speed = 5, direct = false, enabled = true, tier = 2,
        ),
        CmsSource(
            key = "douban_home", name = "豆瓣热榜",
            api = "https://frodo.douban.com",
            speed = 4, direct = false, enabled = true, tier = 1,
            protocol = SourceProtocol.Douban,
            caps = SourceCaps(search = false, category = false, detail = false, token = false, home = true),
            playGap = "仅提供元信息与海报，不含播放地址；点开走同名资源搜索",
            note = "2026-11-29 复核：frodo subject_collection / recommend 均 200，详情接口本机 200；仅首页发现流，首页不拉详情，不参与搜索聚合",
        ),
        CmsSource(
            key = "sdzy", name = "闪电资源",
            api = "https://sdzyapi.com/api.php/provide/vod/",
            speed = 6, direct = true, enabled = false, tier = 2,
        ),
        CmsSource(
            key = "sdzy2", name = "闪电资源(备)",
            api = "https://sdzyapi.com/api.php/provide/vod/",
            speed = 8, direct = true, enabled = false, tier = 2,
        ),

        CmsSource(
            key = "guangsu", name = "光速资源",
            api = "https://api.guangsuapi.com/api.php/provide/vod/",
            speed = 9, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "mdzy", name = "魔都资源",
            api = "https://www.mdzyapi.com/api.php/provide/vod/",
            speed = 10, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "tyys", name = "天涯影视",
            api = "https://tyyszyapi.com/api.php/provide/vod/",
            speed = 11, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "iqiyizy", name = "爱奇艺采集",
            api = "https://iqiyizyapi.com/api.php/provide/vod",
            speed = 12, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "bdzy", name = "百度云资源",
            api = "https://api.apibdzy.com/api.php/provide/vod/",
            speed = 13, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "360zy", name = "360资源",
            api = "https://360zy.com/api.php/provide/vod/",
            speed = 14, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "ruyi", name = "如意资源",
            api = "https://cj.rycjapi.com/api.php/provide/vod/",
            speed = 15, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "ikun", name = "iKun资源",
            api = "https://ikunzyapi.com/api.php/provide/vod/",
            speed = 16, direct = true, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "ffzy", name = "非凡资源",
            api = "https://cj.ffzyapi.com/api.php/provide/vod/",
            speed = 17, direct = false, enabled = false, tier = 3,
        ),
        CmsSource(
            key = "jisu", name = "极速资源",
            api = "https://jszyapi.com/api.php/provide/vod/",
            speed = 18, direct = false, enabled = false, tier = 3,
        ),

        CmsSource(
            key = "ah_wencai", name = "文才",
            api = "https://y2s52n7.com",
            speed = 20, direct = false, enabled = true, tier = 2,
            protocol = SourceProtocol.Wencai,
            caps = CAPS_TOKEN_SEARCH,
            note = "2026-10-04 实测：搜索「流浪地球」code:200 / 107 条；详情与播放走 t+sign（SHA1(MD5(参数串&key&t))）",
        ),
        CmsSource(
            key = "ah_duboku", name = "独播库",
            api = "https://api.dbokutv.com",
            speed = 21, direct = false, enabled = true, tier = 2,
            protocol = SourceProtocol.Duboku,
            caps = CAPS_TOKEN_SEARCH,
            mirrors = listOf("https://w.duboku.io", "https://www.duboku.tv"),
            note = "2026-10-04 实测：Java LCG 签名链全通（搜索→/voddetail/4570→/vodplay/4570-1-1→HId 解码得 m3u8）；" +
                "2026-10-27 复核把「三入口全死」是**误测**——400「Failure」正是**不带签名**时的固定返回（清单 §1.11 实测口径），站点活着；" +
                "2026-10-31 复核（对照 AH 清单第四轮）：带上 LCG 三件套签名后三层全 200 真数据，d(HId) 解码 m3u8 实拉 81 分片，端到端定级 T3。" +
                "2026-12-06 复核：api.dbokutv.com 本机直连 TLS 握手 1.6–2.8s，可达，但比其它源慢约 1 个数量级；" +
                "历史记录里曾观察到直连握手超时、必须走代理的个例，该个例未复现。代码里没有 duboku 专属代理分支。",
        ),
        CmsSource(
            key = "ah_qiyou", name = "奇优",
            api = "https://www.wdbay.com",
            speed = 22, direct = false, enabled = true, tier = 3,
            protocol = SourceProtocol.Html,
            caps = CAPS_WEB,
            rule = QIYOU_RULE,
            playGap = null,
            note = "2026-10-04 实测：搜索 3 条命中（庆余年 1/2 季、粤语）；播放链 = 播放页→播放器 iframe→const Url/Sign/From→换链接口直出媒体；" +
                "2026-10-27 复核把换链判死是**误测**：抓到的 139700 B「MP4」是 meizi 站 artplayer.js 的伪装文件，不是换链端点；" +
                "2026-10-31 复核（对照 AH 清单第四轮）换链闭环实证：播放页 iframe（meizi.yongfan99.com/content.php?vid=…）→ 页内 const Url/Sign/From（From 实测=\"m3u8\"）→ GET {iframe 源}/player/api.php?url&sign&t=m3u8 → dytt-cinema m3u8 实拉 #EXTM3U（金样本 qiyou_player*）；" +
                "注意老片播放页会 404「此影片已做删除处理」（站点清理行为，用新热片验证）",
        ),
        CmsSource(
            key = "ah_ap2233", name = "蓝光4k",
            api = AP2233_BASE,
            speed = 23, direct = true, enabled = true, tier = 3,
            protocol = SourceProtocol.Api2233,
            caps = CAPS_CMS.copy(home = true),
            searchUrl = AP2233_SEARCH,
            playGap = "播放链未闭环：该源只下发加密 token（BBA 形态 ETH-+hex / NBY 形态 NBY-XMYAES+hex|hex），且站点自己的 /static/player/NBY.js 与 BBA.js 是 0 字节空文件，二层密文在客户端不可解",
            note = "2026-10-04 复核：ac=list / ac=videolist / ac=detail / search-index 四端点全部 200 可用（total=7874、pagecount=394），此前记录的「ac=list/ac=detail 返回 closed」已失效；但 vod_play_url 里没有明文媒体地址，每集是加密 token（BBA 长 420、NBY 长 139，全样本 0 段含 http/m3u8），nby.php / bba.php 只回 base64 密文 → 浏览 / 搜索 / 详情可用，播放不可用；2026-10-27 补测：站点前端 /static/player/NBY.js 与 BBA.js 均为 HTTP 200 但 Content-Length: 0 的空文件（同目录 dplayer.js 297 B、iva.js 1859 B 等均正常），故二层密文在客户端不可解，已停止猜解密法；新增 Ap2233PlayPageParser 解析 macCMS 播放页 player_aaaa（见 docs/04 §15.5）",
        ),
        CmsSource(
            key = "ah_bttwo", name = "两个BT",
            api = "https://www.bttwo.life",
            speed = 24, direct = false, enabled = true, tier = 3,
            protocol = SourceProtocol.Html,
            caps = CAPS_WEB,
            rule = BTTWO_RULE,
            playGap = null,
            note = "2026-10-08 实测：搜索 3 条命中（/play/<slug>）、播放页含 dataid 与 userlink；播放链闭环——wasm 签名已逆向为纯 Kotlin（HMAC-SHA256，48 组交叉验证 + 真实端点 200）",
        ),
        CmsSource(
            key = "ah_mimi4k", name = "米米4k",
            api = "http://43.248.128.122:8080/api",
            speed = 25, direct = false, enabled = true, tier = 3,
            protocol = SourceProtocol.Mino,
            caps = CAPS_TOKEN_SEARCH,
            note = "2026-10-04 实测：服务在（/api/search 返回 code:0）但任何关键词 total:0，内容池空壳；" +
                "2026-10-27 复核：内容池已非空壳（搜索/详情真数据），但 POST /api/parse 一律 code:40110「请登录后观看」⇒ 误判为登录墙停用；" +
                "2026-10-31 复核（对照 AH 清单第四轮）：40110 根因=请求缺 X-Device-ID 头，补上（任意 32 位 hex）即免登录可播——" +
                "实测 /api/parse 出 cibn-edge-5g.1ljx.com m3u8 真 200 #EXTM3U，bilibili/youku/qq/qiyi 四线可用（mgtv/duanju 线坏）；" +
                "游客每日约 2 次配额绑在 X-Device-ID 上（code:40311 用尽），换新设备号即重置，适配器已实现自动换号重试",
        ),
        CmsSource(
            key = "ah_juzhi", name = "桔子",
            api = "http://103.36.167.27:18004",
            speed = 26, direct = false, enabled = true, tier = 3,
            protocol = SourceProtocol.Juzhi,
            caps = CAPS_TOKEN_SEARCH,
            note = "2026-10-04 实测全链路通：zone 二级公钥 → search 10 条 → getDetail 8 线路/289 集 → videoUsableUrl 换出 m3u8（直连 200 #EXTM3U）。两处与逆向规则不符，以实测为准：搜索 id 是 varint（规则当字符串读会得空）、换链 vodPlayFrom 必须传 Vid；" + "2026-10-27 复核：裸 IP api（http://103.36.167.27:18004）确实 502，但它不是业务入口——真实入口由 JuzhiRoot 读 ross.txt 动态下发（本次实测 ross.txt 200 / 98 B：domain=http://fuckducai.biosyne.cn, enabled=true, offlineUrl=https://juzhi7777.app）；新根域 POST /api/proto/v5/drama/search 返回 200「公共参数请求头不能为空」⇒ 端点活着、只缺 AES 公共参数头，源未死，保持 enabled=true",
        ),
        CmsSource(
            key = "ah_guapi", name = "瓜皮影视",
            api = "https://sdapi.e2wu4ht.com",
            speed = 27, direct = false, enabled = true, tier = 3,
            protocol = SourceProtocol.Guapi,
            caps = CAPS_TOKEN_SEARCH,
            mirrors = listOf(
                "https://api.w32z7vtd.com", "https://api.6a7nnf7.com",
                "https://api.umygrx3.com", "https://api.rmedphk.com",
            ),
            note = "2026-10-04/10-27 两轮把鉴权链判死是**误测**（10-27 探的 /api/* 根本不是该站的路由，业务路径在 /App/…；" +
                "10-04 缺全套协议头走进服务端异常分支）；2026-10-31 复核（对照 AH 清单第四轮 + tools/guazi_run.py 实测）：全链 T3——" +
                "新设备 signIn 恒 403 属预期，signUp 用随机 40 位大写 hex 自动注册拿 token（无限可注册），findMoreVod 99 条、" +
                "Vurl/show 36 集、showOne 换出 vd.wmvbo.com m3u8 200 #EXTM3U（真信封金样本 guapi_*2.json）；" +
                "caps 从 SEARCH_ONLY 修正为 TOKEN_SEARCH（此前 detail 实为不可用才标的）；播放需带 Referer=http://WJiZxLXA2.com/ + Lavf UA（适配器已带）",
        ),
        CmsSource(
            key = "ah_shanzha", name = "山楂4k",
            api = "http://qkys.qukanwh.com/api/",
            speed = 28, direct = false, enabled = false, tier = 3,
            protocol = SourceProtocol.Shanzha,
            caps = CAPS_SEARCH_ONLY,
            note = "2026-10-04 实测：POST /api/v1/app/search/searchMovie 返回 502 Bad Gateway（上游不可达），保留配置；" + "2026-10-27 复核：根路径 /api/ 仍 502 ⇒ 维持停用",
        ),
        CmsSource(
            key = "ah_nongmin", name = "农民影视",
            api = "https://nmystv.com",
            speed = 29, direct = false, enabled = false, tier = 3,
            protocol = SourceProtocol.Html,
            caps = CAPS_WEB,
            rule = NONGMIN_RULE,
            note = "2026-10-04/10-27 两次实测：老域 vip.wwgz.cn:5200 模板损坏（「缺少文件 …vod_search.html」）判死不变；" +
                "2026-10-31 复核（对照 AH 清单第四轮）：站点迁移新域 nmystv.com，全链 T3 实证——搜索/详情/播放页 player_aaaa 真数据，" +
                "1080zyk 线 m3u8 实拉分片 magic=0x47（庆余年 681 段/狂飙 1210 段/三体 345 段；master playlist 由播放器自动下钻）；" +
                "dbm3u8 线 404、nmdvd 线是相对令牌不可播。" +
                "【停用原因】站点 TLS 证书（Let's Encrypt 90 天，CN=www.nmystv.com）2026-10-29 07:59 GMT 到期未续，且 http 301 强跳 https；" +
                "App 传输层按契约校验证书（不放宽，ADR-0006 边界）→ 页面请求全部握手失败；流媒体 CDN（high26-playback.com 等）证书有效不受影响。" +
                "证书续期后把 enabled 改回 true 即可——规则、playerAaaa 播放链与金样本（nongmin2_*）均已就绪",
        ),
        CmsSource(
            key = "ah_subaibai", name = "素白白",
            api = "https://www.subaibai.com",
            speed = 30, direct = false, enabled = false, tier = 3,
            protocol = SourceProtocol.Html,
            caps = CAPS_WEB,
            rule = SUBAIBAI_RULE,
            note = "2026-10-04 实测：HTTPS 握手失败 / HTTP 返回 JS 反爬挑战页（_0x 混淆），未做绕过（ADR-0006 边界）；" + "2026-10-27 复核：HTTPS 仍 TLS 握手失败（UNEXPECTED_EOF_WHILE_READING），HTTP 返回 _0xcc9b 混淆挑战页（body 仅 <a id='baidu'> 与一段混淆 JS）⇒ 维持停用，不绕过",
        ),
        CmsSource(
            key = "hulu_huya", name = "虎牙采集",
            api = "https://www.huyaapi.com/api.php/provide/vod/",
            speed = 40, direct = true, enabled = true, tier = 3,
            note = "2026-11-20 Hululu007 tvbox-api-backup-- 聚合筛选：list/videolist/detail(ids)/detail(wd) 四端点 JSON 200，class=44，videolist=20，ids 与庆余年搜索均返回 vod_id/vod_play_url（m3u8 直链）；首页样本未见成人条目",
        ),
        CmsSource(
            key = "hulu_ikun", name = "ikun采集",
            api = "https://ikunzyapi.com/api.php/provide/vod/",
            speed = 41, direct = true, enabled = true, tier = 3,
            note = "2026-11-20 Hululu007 tvbox-api-backup-- 聚合筛选：list/videolist/detail(ids)/detail(wd) 四端点 JSON 200，class=53，videolist=20，ids 与庆余年搜索均返回 vod_id/vod_play_url（m3u8 直链）",
        ),
        CmsSource(
            key = "hulu_subo", name = "速播采集",
            api = "https://subocaiji.com/api.php/provide/vod/",
            speed = 42, direct = true, enabled = true, tier = 3,
            note = "2026-11-20 Hululu007 tvbox-api-backup-- 聚合筛选：list/videolist/detail(ids)/detail(wd) 四端点 JSON 200，class=44，videolist=20，ids 与庆余年搜索均返回 vod_id/vod_play_url（m3u8 直链）",
        ),
        CmsSource(
            key = "hulu_ffzy", name = "非凡资源",
            api = "https://api.ffzyapi.com/api.php/provide/vod/",
            speed = 23, direct = false, enabled = true, tier = 3,
            note = "2026-11-21 实测（https api.ffzyapi.com）：ac=list total=99215/pagecount=4961、31 分类，" +
                "ac=detail 字段齐全，vod_play_url 每集为 https 分享页，故 direct=false；" +
                "40 部蓝光4k 同名样本 38 部搜索命中（95%）；搜索走默认 ac=detail&wd=",
        ),
        CmsSource(
            key = "hulu_mdzy", name = "魔都影视",
            api = "https://www.mdzyapi.com/api.php/provide/vod",
            speed = 44, direct = true, enabled = true, tier = 3,
            note = "2026-11-20 Hululu007 tvbox-api-backup-- 聚合筛选：list/videolist/detail(ids)/detail(wd) 四端点 JSON 200，class=42，videolist=20，ids 与庆余年搜索均返回 vod_id/vod_play_url（m3u8 直链）",
        ),
        CmsSource(
            key = "hulu_xptv_cg", name = "橙果短剧",
            api = "https://chengguodj.com",
            speed = 45, direct = false, enabled = false, tier = 3,
            protocol = SourceProtocol.Xptv,
            caps = CAPS_XPTV,
            note = "2026-11-21 停用：站点内容不符合接入规范，XptvParser 标题黑名单覆盖不到整站内容",
        ),

        CmsSource(
            key = "hulu_hongniu", name = "红牛资源",
            api = "https://www.hongniuzy2.com/api.php/provide/vod/",
            speed = 46, direct = false, enabled = true, tier = 3,
            note = "2026-11-21 实测：ac=list 118333 条 2.3s；搜索「庆余年」8 条 36 集；首行是 /play/ 分享页，由 HlsUtil.resolveSharePage 换 m3u8",
        ),
        CmsSource(
            key = "hulu_aidan", name = "艾旦影视",
            api = "https://lovedan.net/api.php/provide/vod",
            speed = 47, direct = false, enabled = true, tier = 3,
            note = "2026-11-21 实测：ac=list 190257 条 4.2s；搜索「庆余年」12 条 36 集，播放链直接给 hd.ijycnd.com 的 m3u8",
        ),
        CmsSource(
            key = "hulu_xinlang", name = "新浪资源",
            api = "https://api.xinlangapi.com/xinlangapi.php/provide/vod",
            speed = 48, direct = false, enabled = true, tier = 3,
            note = "2026-11-21 实测：ac=list 118956 条 2.8s；搜索「流浪地球」5 条（「庆余年」该站索引为空）；首行 /play/ 分享页，第二行直连 m3u8",
        ),
        CmsSource(
            key = "hulu_uku", name = "U酷资源",
            api = "https://api.ukuapi.com/api.php/provide/vod",
            speed = 49, direct = false, enabled = true, tier = 3,
            note = "2026-11-21 实测：ac=list 60984 条 9.9s（较慢）；搜索「庆余年」3 条 71 集；首行 /share/ 分享页，第二行直连 m3u8",
        ),
        CmsSource(
            key = "hulu_qilin", name = "麒麟资源",
            api = "https://www.qlys.cc/api.php/provide/vod/",
            speed = 50, direct = true, enabled = true, tier = 3,
            note = "2026-12-13 中国大陆直连实测（220.203.175.44）：ac=list 24 分类/59758 条（0 违规分类）；搜索「庆余年」1.33s 出 4 条，直连 svip.xgplay7.com m3u8 实拉 0x47 TS 分片（海外出口不可达）",
        ),
        CmsSource(
            key = "hulu_freeok", name = "FreeOK",
            api = "https://www.freeokk.pro/api.php/provide/vod/",
            speed = 51, direct = true, enabled = true, tier = 3,
            note = "2026-12-13 中国大陆直连实测（220.203.175.44）：ac=list 4 分类（电影/剧集/综艺/动漫）/93235 条（0 违规分类）；搜索「庆余年」4.37s 出 7 条，直连 s3.bfllvip.com m3u8（2739s 完整剧集）实拉 0x47 TS 分片（海外出口不可达）",
        ),
    )

    /**
     * 编译期内置直链直播频道列表。
     *
     * 仅用于直播频道入口直接播放，不参与搜索与分类聚合。
     */
    val DIRECT: List<DirectSource> = listOf(
        DirectSource(
            key = "live_hulu_cctv1", name = "CCTV-1 综合",
            url = "http://58.54.146.106:85/tsfile/live/0001_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv2", name = "CCTV-2 财经",
            url = "http://58.54.146.106:85/tsfile/live/0002_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv3", name = "CCTV-3 综艺",
            url = "http://39.165.39.49:19901/tsfile/live/1003_1.m3u8",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv4", name = "CCTV-4 中文国际",
            url = "http://58.54.146.106:85/tsfile/live/0004_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv5", name = "CCTV-5 体育",
            url = "http://39.165.39.49:19901/tsfile/live/1005_1.m3u8",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv5p", name = "CCTV-5+ 体育赛事",
            url = "http://39.165.39.49:85/tsfile/live/1089_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv6", name = "CCTV-6 电影",
            url = "http://58.54.146.106:85/tsfile/live/0006_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv7", name = "CCTV-7 国防军事",
            url = "http://gaoyitv.6600.org:9901/tsfile/live/faacts/0007_1.m3u8",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv8", name = "CCTV-8 电视剧",
            url = "http://58.54.146.106:85/tsfile/live/0008_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv9", name = "CCTV-9 纪录",
            url = "http://39.165.39.49:85/tsfile/live/1009_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv10", name = "CCTV-10 科教",
            url = "http://39.165.39.49:85/tsfile/live/1010_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv12", name = "CCTV-12 社会与法",
            url = "http://39.165.39.49:85/tsfile/live/1000_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv13", name = "CCTV-13 新闻",
            url = "http://39.165.39.49:85/tsfile/live/1084_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv14", name = "CCTV-14 少儿",
            url = "http://gaoyitv.6600.org:9901/tsfile/live/faacts/0014_1.m3u8",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cctv15", name = "CCTV-15 音乐",
            url = "http://39.165.39.49:85/tsfile/live/1086_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "央视",
        ),
        DirectSource(
            key = "live_hulu_cgtn", name = "CGTN 英语",
            url = "https://english-livebkali.cgtn.com/live/encgtn_0.m3u8",
            group = "国际",
        ),
        DirectSource(
            key = "live_hulu_hunan", name = "湖南卫视",
            url = "http://222.223.41.27:8888/hls/27/index.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_zhejiang", name = "浙江卫视",
            url = "https://ali-m-l.cztv.com/channels/lantian/channel001/1080p.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_jiangsu", name = "江苏卫视",
            url = "http://39.165.39.49:19901/tsfile/live/1129_1.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_dongfang", name = "东方卫视",
            url = "http://39.165.39.49:19901/tsfile/live/1128_1.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_beijing", name = "北京卫视",
            url = "http://39.165.39.49:19901/tsfile/live/1130_1.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_shenzhen", name = "深圳卫视",
            url = "http://39.165.39.49:85/tsfile/live/1141_1.m3u8?key=txiptv&playlive=1&authid=0",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_guangdong", name = "广东卫视",
            url = "https://h5cul1yar48um3t.wcetv.com/hls/gdsatellite.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_anhui", name = "安徽卫视",
            url = "http://222.223.41.27:8888/hls/30/index.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_heilongjiang", name = "黑龙江卫视",
            url = "https://idclive.hljtv.com:4430/live/hljws_own.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_yanbian", name = "延边卫视",
            url = "https://srs.iyb983.cn:443/video/CYS/index.m3u8",
            group = "卫视",
        ),
        DirectSource(
            key = "live_hulu_cctvplus1", name = "CCTV+ 1",
            url = "https://cd-live-stream.news.cctvplus.com/live/smil:CHANNEL1.smil/playlist.m3u8",
            group = "国际",
        ),
        DirectSource(
            key = "live_hulu_cctvplus2", name = "CCTV+ 2",
            url = "https://cd-live-stream.news.cctvplus.com/live/smil:CHANNEL2.smil/playlist.m3u8",
            group = "国际",
        ),
        DirectSource(
            key = "live_hulu_cgtn_biz", name = "CGTN Global Biz",
            url = "https://fastlive.cctvplus.com/out/v1/2b3d8a0c805d437f9dc85b764c2ac599/index.m3u8",
            group = "国际",
        ),
        DirectSource(
            key = "live_hulu_cgtn_doc", name = "CGTN 纪录",
            url = "https://english-livetx.cgtn.com/hls/yypdjlctzb_hd.m3u8",
            group = "国际",
        ),
        DirectSource(
            key = "live_hulu_hlj_dushi", name = "黑龙江都市",
            url = "https://idclive.hljtv.com:4430/live/dushi_hd.m3u8",
            group = "地方",
        ),
        DirectSource(
            key = "live_hulu_hlj_wenti", name = "黑龙江文体",
            url = "https://idclive.hljtv.com:4430/live/hljwy_hd.m3u8",
            group = "地方",
        ),
        DirectSource(
            key = "live_hulu_changli", name = "昌黎综合",
            url = "https://jwcdnqx.hebyun.com.cn/live/clzhpd/1500k/tzwj_video.m3u8?zhebd",
            group = "地方",
        ),
    )

    /** 首页分类标签列表，名称必须与采集源返回分类严格一致（例如使用「电视剧」「记录片」）。 */
    val HOME_CATEGORIES: List<String> = listOf(
        "电影", "电视剧", "综艺", "动漫", "短剧", "记录片",
    )

    /** 分类名别名映射（若某些源用了不同叫法，在此统一） */
    val CATEGORY_ALIAS: Map<String, List<String>> = mapOf(
        "电视剧" to listOf("电视剧", "剧集", "连续剧", "电视节目"),
        "电影" to listOf("电影", "影片"),
        "综艺" to listOf("综艺", "综艺节目"),
        "动漫" to listOf("动漫", "动画", "动画片"),
        "短剧" to listOf("短剧", "微短剧"),
        "记录片" to listOf("记录片", "纪录片", "纪实"),
    )

    /** 按唯一标识 `key` 查找源配置，未知标识返回 `null`（不回落默认项）。 */
    fun byKey(key: String?): CmsSource? = ALL.firstOrNull { it.key == key }

    /** 全部源的 api 主机集合（供 URL 校验） */
    fun apiHosts(): List<String> = ALL.map { it.api }.filter { it.isNotEmpty() }

    /** 全部源的基线（供覆盖层） */
    fun baselines(): List<com.dengying.player.domain.source.SourceOverrideRules.Baseline> =
        ALL.map { com.dengying.player.domain.source.SourceOverrideRules.Baseline(it.key, it.enabled) }
}
