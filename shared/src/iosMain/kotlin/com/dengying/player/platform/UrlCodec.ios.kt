package com.dengying.player.platform

/**
 * [UrlCodec] 的 iOS 实现，直接委托公共层的 [percentEncode]。
 *
 * 以此保证保留字符（如 `*`、`~`）与空格编码规则与 JVM `URLEncoder` 逐字节一致。
 */
actual object UrlCodec {

    actual fun encodeForm(s: String): String = percentEncode(s, spaceAsPlus = true)

    actual fun encode(s: String): String = percentEncode(s, spaceAsPlus = false)
}
