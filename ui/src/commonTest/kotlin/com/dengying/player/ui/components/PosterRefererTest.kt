package com.dengying.player.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 验证海报图片加载时的请求头 Referer 匹配规则，确保特定图床按要求携带或省略 Referer。 */
class PosterRefererTest {

    @Test
    fun `豆瓣图床带 movie 域 Referer`() {
        assertEquals(
            "https://movie.douban.com/",
            posterReferer("https://img9.doubanio.com/view/photo/s_ratio_poster/p1.jpg"),
        )
        assertEquals(
            "https://movie.douban.com/",
            posterReferer("https://img1.doubanio.com/f/movie/logo.png"),
        )
    }

    @Test
    fun `子域和裸域都命中`() {
        assertEquals("https://movie.douban.com/", posterReferer("https://doubanio.com/x.jpg"))
        assertEquals("https://movie.douban.com/", posterReferer("https://s3.doubanio.com/x.jpg"))
    }

    @Test
    fun `非豆瓣图床不加 Referer`() {
        assertNull(posterReferer("https://hhmage.com/a.jpg"))
        assertNull(posterReferer("https://img.example.com/p.jpg"))
        assertNull(posterReferer("https://evil-doubanio.com/a.jpg"))
        assertNull(posterReferer("https://doubanio.com.cn/a.jpg"))
    }

    @Test
    fun `无协议或无路径的 URL 不崩`() {
        assertNull(posterReferer(""))
        assertNull(posterReferer("not a url"))
        assertEquals("https://movie.douban.com/", posterReferer("https://img9.doubanio.com"))
    }
}
