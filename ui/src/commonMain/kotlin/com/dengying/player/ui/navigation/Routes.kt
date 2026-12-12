package com.dengying.player.ui.navigation

import com.dengying.player.platform.UrlCodec
import com.dengying.player.platform.percentDecode

/**
 * 应用路由常量与参数编解码工具。
 *
 * 所有字符串参数须经 [enc] 编码后拼入路径，数组参数使用 `\u0001` 分隔，禁止直接拼接含 `?`、`&`、`#`、`%` 的原始 URL。
 */
object Routes {
    const val INDEX = "index"
    const val SEARCH = "search"

    /** 构造带可选初始关键词的搜索页路由；当 [keyword] 为空白时返回裸 [SEARCH] 路由。 */
    fun search(keyword: String = ""): String =
        if (keyword.isBlank()) SEARCH else "$SEARCH?kw=${enc(keyword)}"
    const val DETAIL = "detail"
    const val PLAYER = "player"
    const val FAVORITES = "favorites"
    const val HISTORY = "history"
    const val SOURCE_STATUS = "source_status"
    /** Hululu007 编译期直播频道清单入口 */
    const val LIVE_CHANNELS = "live_channels"
    /** 直播直达新全屏 UI 的独立路由 */
    const val LIVE_PLAYER = "live_player"
    const val SETTINGS = "settings"
    const val DOWNLOADS = "downloads"
    /** AH 账号体系：独立登录 / 注册页，无参数（从「我的」页进入） */
    const val LOGIN = "login"
    const val REGISTER = "register"

    fun detail(
        vodId: Long,
        source: String,
        name: String,
        pic: String,
        vodUri: String = "",
        resumeEpisode: Int = -1,
        autoPlay: Boolean = false,
        /** 发现页平滑交接：当前已播到的位置（ms）。-1 = 无交接，详情页按自身逻辑播。 */
        startAtMs: Long = -1L,
        /** 豆瓣首页卡年份；0 = 源站未提供，桥接时只按标题精确匹配。 */
        year: Int = 0,
    ): String =
        "$DETAIL?vodId=$vodId&source=${enc(source)}&name=${enc(name)}&pic=${enc(pic)}" +
            "&vodUri=${enc(vodUri)}&resumeEpisode=$resumeEpisode&autoPlay=$autoPlay&startAtMs=$startAtMs" +
            (if (year > 0) "&year=$year" else "")

    fun livePlayer(url: String, name: String, source: String, headers: String = ""): String =
        "$LIVE_PLAYER?url=${enc(url)}&name=${enc(name)}&source=${enc(source)}&headers=${enc(headers)}"

    fun player(
        url: String,
        title: String,
        vodId: Long,
        source: String,
        vodName: String,
        vodPic: String,
        vodUri: String,
        lineFrom: String,
        episodeIndex: Int,
        episodeName: String,
        altUrls: List<String>,
        epUrls: List<String>,
        epNames: List<String>,
        /** 起播位置（毫秒），用于在详情页内嵌播放切全屏等场景延续当前进度，默认为 0 表示从头播放。 */
        startAtMs: Long = 0L,
        /** 源适配器解析出的配套请求头 JSON 字符串；内嵌态切换全屏时随地址透传，避免播放页重复解析换链。 */
        headersJson: String = "",
        localFile: Boolean = false,
        live: Boolean = false,
    ): String {
        val sb = StringBuilder("$PLAYER?url=${enc(url)}&title=${enc(title)}&vodId=$vodId")
        sb.append("&source=").append(enc(source))
        sb.append("&vodName=").append(enc(vodName))
        sb.append("&vodPic=").append(enc(vodPic))
        sb.append("&vodUri=").append(enc(vodUri))
        sb.append("&lineFrom=").append(enc(lineFrom))
        sb.append("&episodeIndex=").append(episodeIndex)
        sb.append("&episodeName=").append(enc(episodeName))
        sb.append("&altUrls=").append(enc(altUrls.joinToString(SEP)))
        sb.append("&epUrls=").append(enc(epUrls.joinToString(SEP)))
        sb.append("&epNames=").append(enc(epNames.joinToString(SEP)))
        sb.append("&startAtMs=").append(startAtMs)
        sb.append("&headersJson=").append(enc(headersJson))
        sb.append("&localFile=").append(localFile)
        sb.append("&live=").append(live)
        return sb.toString()
    }

    /** 数组分隔符：Unicode 控制字符，不可能出现在片名/地址里 */
    const val SEP = "\u0001"
}

/** URL 编码（含 `+` 的空格处理：路由里空格必须是 %20，不能是 +） */
fun enc(s: String): String = UrlCodec.encode(s)

/**
 * 对路由参数执行宽松 URL 解码，输入为 `null` 时返回空串。
 *
 * 委托 [percentDecode] 保留字面 `+` 与非法 `%XX` 序列而不抛出异常。
 */
fun dec(s: String?): String {
    if (s == null) return ""
    return percentDecode(s)
}

/** 把查询串解析成 map（同名键取第一个） */
fun queryOf(s: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (pair in s.split("&")) {
        if (pair.isEmpty()) continue
        val i = pair.indexOf('=')
        if (i < 0) continue
        val k = pair.substring(0, i)
        val v = pair.substring(i + 1)
        if (!out.containsKey(k)) out[k] = v
    }
    return out
}

/** 分隔符串 → 列表（空串 → 空列表） */
fun splitList(s: String): List<String> =
    if (s.isEmpty()) emptyList() else s.split(Routes.SEP)
