package com.dengying.player.platform

/**
 * 按 URL 路径解码语义执行百分号解码（不将 `+` 转为空格，遇非法转义如 `%ZZ` 或末尾裸 `%` 时保留字面 `%` 且不抛异常）。
 *
 * 先完整收集字面字符与 `%XX` 字节流再统一按 UTF-8 解码（非法字节序列替换为 U+FFFD），确保跨转义段的多字节字符正确还原。
 */
fun percentDecode(s: String): String {
    if (s.isEmpty()) return s
    val bytes = ArrayList<Byte>(s.length)

    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '%' && i + 2 < s.length) {
            val hi = hexValue(s[i + 1])
            val lo = hexValue(s[i + 2])
            if (hi >= 0 && lo >= 0) {
                bytes.add(((hi shl 4) or lo).toByte())
                i += 3
                continue
            }
            bytes.add('%'.code.toByte())
            i++
            continue
        }
        if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
            for (b in s.substring(i, i + 2).encodeToByteArray()) bytes.add(b)
            i += 2
            continue
        }
        for (b in c.toString().encodeToByteArray()) bytes.add(b)
        i++
    }

    return bytes.toByteArray().decodeToString()
}

/** 将十六进制字符转换为对应数值；仅识别 ASCII `0-9a-fA-F`，非十六进制字符返回 -1。 */
private fun hexValue(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}
