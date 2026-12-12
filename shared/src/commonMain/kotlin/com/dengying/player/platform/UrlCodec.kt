package com.dengying.player.platform

/**
 * 跨平台 URL 百分号编码门面。
 *
 * 提供表单编码（空格转为 `+`）与 URL 编码（空格转为 `%20`）两条路径，各平台实现需与 UTF-8 `URLEncoder` 字节语义保持一致。
 */
expect object UrlCodec {

    /**
     * 执行 `application/x-www-form-urlencoded` 表单编码（空格编码为 `+`），语义等价于 UTF-8 `URLEncoder.encode`。
     */
    fun encodeForm(s: String): String

    /** 执行 URL 路径段与查询值编码（空格编码为 `%20`），语义等价于 UTF-8 `URLEncoder.encode` 并将 `+` 替换为 `%20`。 */
    fun encode(s: String): String
}
