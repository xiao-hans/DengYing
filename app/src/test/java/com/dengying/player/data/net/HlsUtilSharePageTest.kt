package com.dengying.player.data.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分享页播放地址提取的正则契约测试。
 *
 * 锁定常见分享页 HTML（如基于 DPlayer 与 hls.js 的页面）的地址匹配规则，防止提取失效时静默回退为原始页面地址。
 */
class HlsUtilSharePageTest {

    /** 包含 `const vid = '...'` 赋值语句的典型分享页 HTML 测试样本。 */
    private val realPage = """
        <head>
            <script src="https://s2.pstatp.com/cdn/expire-1-M/hls.js/1.1.5/hls.min.js"></script>
        </head>
        <body>
            <div id="dplayer"></div>
        <script>
                const vid = 'https://hd.kuktxu.com/play/eERR6RNa/index.m3u8';

                const videoConfig = {
                    url: vid,
                    type: 'hls'
                };
        </script>
        </body>
    """.trimIndent()

    /**
     * 分享页提取逻辑的纯函数镜像实现，与 `HlsUtil.resolveSharePage` 中的正则列表一一对应。
     *
     * 用于在无网络环境的 JVM 单测中独立覆盖正则匹配分支，修改提取规则时需与生产实现同步更新。
     */
    private fun extract(html: String): String? {
        val patterns = listOf(
            Regex(
                "(?:const|var|let)\\s+[A-Za-z_$][\\w$]*\\s*=\\s*[\"'`]\\s*" +
                    "(https?://[^\"'`\\s]+?\\.(?:m3u8|mp4|flv|ts)(?:\\?[^\"'`\\s]*)?)\\s*[\"'`]"
            ),
            Regex(
                "[\"'`](https?://[^\"'`\\s]+?\\.(?:m3u8|mp4|flv)(?:\\?[^\"'`\\s]*)?)[\"'`]"
            ),
            Regex("\"url\"\\s*:\\s*\"([^\"]+)\""),
            Regex("[\"'`](/[^\"'`\\s]*\\.(?:m3u8|mp4|flv)[^\"'`\\s]*)[\"'`]"),
        )
        return patterns.firstNotNullOfOrNull { re ->
            re.find(html)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotEmpty() && it != "//" }
        }
    }

    @Test
    fun `真实页面 const vid 形态能提取`() {
        assertEquals("https://hd.kuktxu.com/play/eERR6RNa/index.m3u8", extract(realPage))
    }

    @Test
    fun `变量名为 url 的旧形态仍能提取`() {
        val html = """const url = 'https://a.com/x/index.m3u8';"""
        assertEquals("https://a.com/x/index.m3u8", extract(html))
    }

    @Test
    fun `任意变量名都能提取`() {
        val names = listOf("vid", "url", "src", "playUrl", "m3u8", "hlsUrl", "video_url", "\$v")
        for (n in names) {
            val html = "const $n = 'https://a.com/x.m3u8';"
            assertEquals("变量名 $n 应能提取", "https://a.com/x.m3u8", extract(html))
        }
    }

    @Test
    fun `三种引号都能提取`() {
        assertEquals("https://a.com/x.m3u8", extract("const v = 'https://a.com/x.m3u8'"))
        assertEquals("https://a.com/x.m3u8", extract("const v = \"https://a.com/x.m3u8\""))
        assertEquals("https://a.com/x.m3u8", extract("const v = `https://a.com/x.m3u8`"))
    }

    @Test
    fun `var 与 let 都能提取`() {
        assertEquals("https://a.com/x.m3u8", extract("var v = 'https://a.com/x.m3u8'"))
        assertEquals("https://a.com/x.m3u8", extract("let v = 'https://a.com/x.m3u8'"))
    }

    @Test
    fun `mp4 与 flv 也能提取`() {
        assertEquals("https://a.com/v.mp4", extract("const v = 'https://a.com/v.mp4'"))
        assertEquals("https://a.com/v.flv", extract("const v = 'https://a.com/v.flv'"))
    }

    @Test
    fun `带查询串的地址完整保留`() {
        val html = "const v = 'https://a.com/x.m3u8?sign=abc&t=1';"
        assertEquals("https://a.com/x.m3u8?sign=abc&t=1", extract(html))
    }

    @Test
    fun `JSON 风格 url 字段能提取`() {
        val html = """{"url":"https://a.com/x.m3u8","type":"hls"}"""
        assertEquals("https://a.com/x.m3u8", extract(html))
    }

    @Test
    fun `相对路径能提取`() {
        val html = """player.src("/hls/x.m3u8");"""
        assertEquals("/hls/x.m3u8", extract(html))
    }

    @Test
    fun `裸的完整 URL 不带变量名也能提取`() {
        val html = """<div data-src="https://a.com/x.m3u8"></div>"""
        assertEquals("https://a.com/x.m3u8", extract(html))
    }

    @Test
    fun `无媒体地址时返回 null`() {
        val html = """
            <script src="https://s2.pstatp.com/cdn/hls.min.js"></script>
            <script src="https://s2.pstatp.com/cdn/DPlayer.min.js"></script>
        """.trimIndent()
        assertEquals(null, extract(html))
    }

    @Test
    fun `空页面返回 null`() {
        assertEquals(null, extract(""))
    }

    @Test
    fun `变量名形态优先于裸 URL`() {
        val html = """
            const vid = 'https://real.com/a.m3u8';
            <a href="https://other.com/b.m3u8">link</a>
        """.trimIndent()
        assertEquals("https://real.com/a.m3u8", extract(html))
    }

    @Test
    fun `双斜线开头的地址会被跳过`() {
        val html = """const v = '//';"""
        assertEquals(null, extract(html))
    }

    @Test
    fun `只匹配媒体扩展名不误取图片`() {
        val html = """
            const pic = 'https://a.com/poster.jpg';
            const vid = 'https://a.com/v.m3u8';
        """.trimIndent()
        assertEquals("https://a.com/v.m3u8", extract(html))
    }

    @Test
    fun `不误取 CDN 上的 js`() {
        val html = """<script src="https://cdn.com/hls.min.js"></script>"""
        assertEquals(null, extract(html))
        assertTrue("js 不应被当成媒体", extract(html) == null)
    }
}
