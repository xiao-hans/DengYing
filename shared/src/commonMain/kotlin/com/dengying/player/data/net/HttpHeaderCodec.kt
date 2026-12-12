package com.dengying.player.data.net

/**
 * 跨语言桥接层 HTTP 响应头的行格式编解码器，使用逐行 `name: value` 文本格式传输。
 *
 * 解析时将头名统一小写，同名多值以 `"; "` 拼接，忽略空行与无冒号行且绝不抛异常。
 */
object HttpHeaderCodec {

    /** 把桥传回的响应头文本解析成头表；空/畸形输入返回空表，绝不抛异常。 */
    fun decode(text: String?): Map<String, String> {
        if (text.isNullOrEmpty()) return emptyMap()
        val collected = LinkedHashMap<String, StringBuilder>()
        for (rawLine in text.split('\n')) {
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            if (name.isEmpty()) continue
            val value = line.substring(colon + 1).trim()
            val existing = collected[name]
            if (existing == null) {
                collected[name] = StringBuilder(value)
            } else {
                existing.append("; ").append(value)
            }
        }
        if (collected.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>(collected.size)
        for ((name, value) in collected) {
            result[name] = value.toString()
        }
        return result
    }
}
