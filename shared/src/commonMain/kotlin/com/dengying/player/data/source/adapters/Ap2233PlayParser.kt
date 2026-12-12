package com.dengying.player.data.source.adapters

/**
 * Api2233 播放串识别器（纯 Kotlin，无平台依赖），用于识别 `vod_play_url` 中的加密串种类而不执行猜测性解密。
 * 支持识别 `ETH-<hex>`（[TokenKind.Bba]）与 `NBY-XMYAES<hex>|<hex>`（[TokenKind.Nby]）形态，供上层提前提示不可播，避免无协议前缀的加密串流入 `UrlGuard` 触发误导性的协议错误。
 */
object Ap2233PlayParser {

    /** BBA 系加密串前缀 */
    const val PREFIX_BBA = "ETH-"

    /** NBY 系加密串前缀 */
    const val PREFIX_NBY = "NBY-XMYAES"

    /** NBY 系串体与尾部之间的分隔符 */
    const val SEP_NBY_TAIL = '|'

    /** BBA 系加密串共用的 32 位十六进制常量前缀，不可作为判定同一播放地址的依据（同片不同集共享该前缀）。 */
    const val BBA_CONST_PREFIX_HEX = "33663936373136656464613737633435"

    /** 播放串种类 */
    enum class TokenKind {
        /** `ETH-<hex>`，BBA 线路加密串 */
        Bba,

        /** `NBY-XMYAES<hex>|<hex>`，NBY 线路加密串 */
        Nby,

        /** 已是明文 `http` / `https` 播放地址。 */
        Url,

        /** 认不出来——既不是已知加密串也不是 http(s) 地址 */
        Unknown,
    }

    /** 单条 `vod_play_url` 中各播放串种类的统计结果，用于量化上游加密串与未识别形态分布。 */
    data class Scan(
        val total: Int,
        val bba: Int,
        val nby: Int,
        val url: Int,
        val unknown: Int,
    )

    /** 识别单集播放串的种类（按前缀判定，不做解码） */
    fun kindOf(token: String): TokenKind {
        val t = token.trim()
        return when {
            t.startsWith("http://", ignoreCase = true) ||
                t.startsWith("https://", ignoreCase = true) -> TokenKind.Url
            t.startsWith(PREFIX_BBA) -> TokenKind.Bba
            t.startsWith(PREFIX_NBY) -> TokenKind.Nby
            else -> TokenKind.Unknown
        }
    }

    /**
     * 取加密串里参与解密的「串体」hex（去掉已知前缀与 NBY 尾部）。
     *
     * 认不出来返回空串。BBA 额外剥掉 [BBA_CONST_PREFIX_HEX]；NBY 剥掉 `|` 及其后的尾部。
     */
    fun bodyHexOf(token: String): String {
        val t = token.trim()
        return when (kindOf(t)) {
            TokenKind.Bba -> {
                val rest = t.removePrefix(PREFIX_BBA)
                if (rest.startsWith(BBA_CONST_PREFIX_HEX)) {
                    rest.removePrefix(BBA_CONST_PREFIX_HEX)
                } else {
                    rest
                }
            }
            TokenKind.Nby -> {
                val rest = t.removePrefix(PREFIX_NBY)
                val bar = rest.indexOf(SEP_NBY_TAIL)
                if (bar < 0) rest else rest.substring(0, bar)
            }
            TokenKind.Url, TokenKind.Unknown -> ""
        }
    }

    /** 提取 NBY 系串体之后以 `|` 分隔的尾部十六进制串（为固定尾部而非分集独立密钥）；非 NBY 系返回空串。 */
    fun tailHexOf(token: String): String {
        val t = token.trim()
        if (kindOf(t) != TokenKind.Nby) return ""
        val rest = t.removePrefix(PREFIX_NBY)
        val bar = rest.indexOf(SEP_NBY_TAIL)
        return if (bar < 0) "" else rest.substring(bar + 1)
    }

    /**
     * 该播放串**是否值得交给播放器**。
     *
     * 只有 [TokenKind.Url] 值得。加密串与未知形态一律不交——见类注释的 `code=3003` 说明。
     */
    fun isPlayable(token: String): Boolean = kindOf(token) == TokenKind.Url

    /**
     * 不可播时的可行动提示；可播返回 `null`。
     *
     * 文案按「用户能做什么」写：加密串无法在 App 内解出，只能换源或换线路。
     */
    fun gapNoticeOf(token: String): String? = when (kindOf(token)) {
        TokenKind.Url -> null
        TokenKind.Bba, TokenKind.Nby ->
            "该线路地址为加密串，App 内无法解出媒体地址。请换一条线路或换源播放"
        TokenKind.Unknown ->
            "该线路地址无法识别，请换一条线路或换源播放"
    }

    /**
     * 统计 `vod_play_url` 中所有播放串的种类分布。
     * 按 `$$$` 拆线路、`#` 拆分集，并以每集最后一个 `$` 之后的部分作为播放串进行识别，以容忍集名中可能包含的 `$`。
     */
    fun scan(playUrl: String): Scan {
        var total = 0
        var bba = 0
        var nby = 0
        var url = 0
        var unknown = 0
        for (line in playUrl.split("$$$")) {
            for (ep in line.split("#")) {
                if (ep.isEmpty()) continue
                val cut = ep.lastIndexOf('$')
                val token = if (cut < 0) ep else ep.substring(cut + 1)
                if (token.isEmpty()) continue
                total++
                when (kindOf(token)) {
                    TokenKind.Bba -> bba++
                    TokenKind.Nby -> nby++
                    TokenKind.Url -> url++
                    TokenKind.Unknown -> unknown++
                }
            }
        }
        return Scan(total = total, bba = bba, nby = nby, url = url, unknown = unknown)
    }
}
