package com.dengying.player.ui.components

/**
 * 海报原始字节的跨平台下载门面，因图床依赖 302 跳转而独立于不跟随重定向的 `HttpTransport` 实现。
 *
 * 各平台 `actual` 须在内部切换后台线程执行阻塞 IO，跟随重定向并无条件释放连接；非 2xx、空响应体、超时或任意异常一律返回 `null`。
 */
expect object PosterFetch {
    /**
     * 下载指定 URL 的海报原始字节。
     *
     * @param url 绝对 URL（`http://` 或 `https://`）
     * @return 响应体字节数组；请求失败或响应无效时返回 `null`
     */
    suspend fun fetch(url: String): ByteArray?
}

/**
 * 返回指定海报 URL 所需的防盗链 `Referer` 请求头；无需防盗链校验的域名返回 `null`。
 *
 * 仅对已知校验 `Referer` 的域名（如豆瓣图床）按域名补充，避免统一附加导致其他图床误判。
 */
internal fun posterReferer(url: String): String? {
    val host = url.substringAfter("://", url).substringBefore('/')
    return when {
        host == "doubanio.com" || host.endsWith(".doubanio.com") -> "https://movie.douban.com/"
        else -> null
    }
}
