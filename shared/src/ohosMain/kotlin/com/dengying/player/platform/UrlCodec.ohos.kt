package com.dengying.player.platform

import com.dengying.player.platform.percentEncode

/**
 * `[UrlCodec]` 的 OHOS 实现，复用公共模块 `[percentEncode]`。
 *
 * 按表单编码规范放行 `A-Z a-z 0-9 . - * _` 并将空格编码为 `+`，保证各平台签名输入一致。
 */
actual object UrlCodec {

    actual fun encodeForm(s: String): String = percentEncode(s, spaceAsPlus = true)

    actual fun encode(s: String): String = percentEncode(s, spaceAsPlus = false)
}
