package com.dengying.player.platform

/**
 * 按 UTF-8 表单/URL 规范执行百分号编码，保证多端编码字节一致。
 *
 * 保留 ASCII 字母、数字及 `.` `-` `*` `_`，其余非空格字符按 UTF-8 字节编码为大写 `%XX`。
 *
 * @param spaceAsPlus `true` 为表单编码（空格编码为 `+`，对应 [UrlCodec.encodeForm]）；`false` 为 URL 编码（空格编码为 `%20`，对应 [UrlCodec.encode]）
 */
fun percentEncode(s: String, spaceAsPlus: Boolean): String {
    if (s.isEmpty()) return s
    val sb = StringBuilder(s.length + 8)
    for (raw in s.encodeToByteArray()) {
        val c = raw.toInt() and 0xFF
        when {
            c == 0x20 -> sb.append(if (spaceAsPlus) '+' else "%20")
            c in 'a'.code..'z'.code -> sb.append(c.toChar())
            c in 'A'.code..'Z'.code -> sb.append(c.toChar())
            c in '0'.code..'9'.code -> sb.append(c.toChar())
            c == '.'.code || c == '-'.code || c == '*'.code || c == '_'.code -> sb.append(c.toChar())
            else -> {
                sb.append('%')
                sb.append(HEX_UPPER[c ushr 4])
                sb.append(HEX_UPPER[c and 0x0F])
            }
        }
    }
    return sb.toString()
}

/** 大写十六进制表；JDK `URLEncoder` 输出大写，故不能复用 `Digest.toHex`（那个是小写） */
private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
