package com.dengying.player.platform

import java.net.URLEncoder

/** [UrlCodec] 的 JVM 与 Android 共用实现，直接委托 `java.net.URLEncoder` 按 UTF-8 执行表单 URL 编码。 */
actual object UrlCodec {

    actual fun encodeForm(s: String): String = URLEncoder.encode(s, "UTF-8")

    actual fun encode(s: String): String = encodeForm(s).replace("+", "%20")
}
