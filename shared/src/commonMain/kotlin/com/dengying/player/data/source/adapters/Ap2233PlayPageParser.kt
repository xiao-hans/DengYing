package com.dengying.player.data.source.adapters

import com.dengying.player.data.json.JsonX
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonObject

/**
 * Api2233 macCMS 播放页 HTML 解析器（纯 Kotlin，无平台依赖），与 [Ap2233PlayParser] 互补提取播放页结构化参数。
 * 通过跳过字符串字面量的花括号配平扫描提取 `var player_aaaa={…}`，避免嵌套对象导致正则提前截断。
 * 支持 macCMS `encrypt` 0/1/2 三级明文解码，不猜测 NBY/BBA 二层密文的 AES 密钥。
 */
object Ap2233PlayPageParser {

    /** 播放页里承载播放参数的脚本变量名 */
    const val PLAYER_VAR = "var player_aaaa"

    /** `encrypt = 0`：地址原样交给播放器脚本 */
    const val ENCRYPT_NONE = 0

    /** `encrypt = 1`：地址做过 `unescape`，需还原 */
    const val ENCRYPT_UNESCAPE = 1

    /** `encrypt = 2`：地址是 base64 后再 `unescape` */
    const val ENCRYPT_BASE64 = 2

    /**
     * macCMS 播放页的播放参数模型，字段与 `player_aaaa` 键名对应（`url_next` 映射为 [urlNext]）。
     * 缺失键一律回填零值且不抛异常，以容忍站点模板字段缺省。
     */
    data class PlayPage(
        /** 播放标志。 */
        val flag: String = "",
        /** 加密级别，0/1/2，见 [decodeUrl] */
        val encrypt: Int = ENCRYPT_NONE,
        /** 原始地址（未解码），加密源里是加密串 */
        val url: String = "",
        /** 下一集地址（原始形态） */
        val urlNext: String = "",
        /** 线路名，如 `NBY` / `BBA` / `dplayer` */
        val from: String = "",
        /** 影片 id（字符串，站点原样） */
        val vodId: String = "",
        /** 影片名 */
        val vodName: String = "",
        /** 线路序号 */
        val sid: Int = 0,
        /** 集序号 */
        val nid: Int = 0,
    ) {
        /** [url] 按 [encrypt] 解码后的地址；`encrypt = 0` 时与 [url] 相同 */
        val decodedUrl: String get() = decodeUrl(url, encrypt)

        /** [urlNext] 按 [encrypt] 解码后的地址 */
        val decodedUrlNext: String get() = decodeUrl(urlNext, encrypt)
    }

    /**
     * 解析播放页 HTML，提取并返回 [PlayPage]；无法提取或非合法 JSON 对象时返回 `null`。
     * 支持传入整页 HTML、`var player_aaaa={…}` 片段或纯 `{…}` JSON 对象；字段缺失时返回带零值的 [PlayPage]。
     */
    fun parse(html: String?): PlayPage? {
        val text = html ?: return null
        val block = extractObject(text) ?: text.trim()
        val obj = JsonX.parseObject(block) ?: return null
        return playPageOf(obj)
    }

    /**
     * 从 HTML 中截取 `var player_aaaa={…}` 的对象文本（含首尾花括号）。
     * 逐字符扫描并跳过字符串字面量与转义引号，未找到变量或括号未配平时返回 `null`。
     */
    fun extractObject(html: String?): String? {
        val text = html ?: return null
        val at = text.indexOf(PLAYER_VAR)
        if (at < 0) return null
        val start = text.indexOf('{', at + PLAYER_VAR.length)
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        var i = start
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) return text.substring(start, i + 1)
                    }
                }
            }
            i += 1
        }
        return null
    }

    /**
     * 按 macCMS `encrypt` 级别解码播放地址（仅明文级处理，不做 AES 解密）。
     * [ENCRYPT_NONE] 及未知值原样返回，[ENCRYPT_UNESCAPE] 执行 `unescape` 解码，[ENCRYPT_BASE64] 先 Base64 转 UTF-8 文本再执行 `unescape`。
     */
    fun decodeUrl(url: String, encrypt: Int): String = when (encrypt) {
        ENCRYPT_UNESCAPE -> unescape(url)
        ENCRYPT_BASE64 -> unescape(base64ToText(url))
        else -> url
    }

    /**
     * 还原 `%uXXXX`（UTF-16 码元）与 `%XX`（UTF-8 字节序列）编码，并将连续 `%XX` 归组按 UTF-8 解码以正确还原多字节字符。
     * 非法或截断的 `%` 序列原样保留，不抛异常。
     */
    fun unescape(value: String): String {
        if (value.indexOf('%') < 0) return value
        val sb = StringBuilder(value.length)
        val pending = ArrayList<Byte>(4)
        fun flush() {
            if (pending.isEmpty()) return
            val bytes = ByteArray(pending.size) { pending[it] }
            sb.append(bytes.decodeToString())
            pending.clear()
        }
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c != '%') {
                flush()
                sb.append(c)
                i += 1
                continue
            }
            if (i + 5 < value.length && (value[i + 1] == 'u' || value[i + 1] == 'U')) {
                val hex = value.substring(i + 2, i + 6)
                val code = hex.toIntOrNull(16)
                if (code != null) {
                    flush()
                    sb.append(code.toChar())
                    i += 6
                    continue
                }
            }
            if (i + 2 < value.length) {
                val code = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null) {
                    pending.add(code.toByte())
                    i += 3
                    continue
                }
            }
            flush()
            sb.append(c)
            i += 1
        }
        flush()
        return sb.toString()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun base64ToText(value: String): String {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            Base64.decode(padBase64(trimmed)).decodeToString()
        }.getOrDefault("")
    }

    /** 补回被去掉的 `=` 填充（macCMS 前端 base64 表里含 `=`，但前缀常被裁掉） */
    private fun padBase64(value: String): String {
        val rest = value.length % 4
        return if (rest == 0) value else value + "=".repeat(4 - rest)
    }

    private fun playPageOf(obj: JsonObject): PlayPage = PlayPage(
        flag = JsonX.str(obj, "flag", ""),
        encrypt = JsonX.int(obj, "encrypt", ENCRYPT_NONE),
        url = JsonX.str(obj, "url", ""),
        urlNext = JsonX.str(obj, "url_next", ""),
        from = JsonX.str(obj, "from", ""),
        vodId = JsonX.str(obj, "id", ""),
        vodName = JsonX.str(JsonX.optObject(obj, "vod_data"), "vod_name", ""),
        sid = JsonX.int(obj, "sid", 0),
        nid = JsonX.int(obj, "nid", 0),
    )
}
