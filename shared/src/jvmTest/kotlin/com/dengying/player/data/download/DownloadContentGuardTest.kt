package com.dengying.player.data.download

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 下载内容守卫单元测试，验证当上游异常返回 HTML 播放页而非视频流时的识别与拦截规则。 */
class DownloadContentGuardTest {

    @Test
    fun htmlDocumentIsRejected() {
        val html = "<!DOCTYPE html><html lang=\"zh-CN\"><head>".encodeToByteArray()
        assertTrue(DownloadCenter.looksLikeHtmlPage(html))
    }

    @Test
    fun htmlWithoutDoctypeIsRejected() {
        val html = "<html><body>播放页</body></html>".encodeToByteArray()
        assertTrue(DownloadCenter.looksLikeHtmlPage(html))
    }

    @Test
    fun scriptOnlyLandingPageIsRejected() {
        val page = (
            "<script>sessionStorage.x5referer = window.location.href;var url = " +
                "window.location.protocol + \"//v.youku.com//v_show/id_X"
            ).encodeToByteArray()
        assertTrue(DownloadCenter.looksLikeHtmlPage(page))
    }

    @Test
    fun xmlDocumentIsRejected() {
        assertTrue(DownloadCenter.looksLikeHtmlPage("<?xml version=\"1.0\"?><rss>".encodeToByteArray()))
    }

    @Test
    fun mp4HeaderIsAccepted() {
        val mp4 = byteArrayOf(0, 0, 0, 0x18) + "ftypisom".encodeToByteArray() + ByteArray(32)
        assertFalse(DownloadCenter.looksLikeHtmlPage(mp4))
    }

    @Test
    fun emptyBytesAreAcceptedByThisGuard() {
        assertFalse(DownloadCenter.looksLikeHtmlPage(ByteArray(0)))
    }
}
