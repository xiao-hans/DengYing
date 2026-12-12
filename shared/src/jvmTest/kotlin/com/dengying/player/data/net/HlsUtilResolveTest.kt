package com.dengying.player.data.net

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** 验证解析链入口对无协议 URL 的快速失败校验逻辑（仅覆盖不触发网络请求的本地短路路径）。 */
class HlsUtilResolveTest {

    @Test
    fun `bare cid is rejected as unresolved`() = runBlocking {
        val oc = HlsUtil.resolvePlayUrlOrFail("C47346905")
        assertFalse(oc.resolved, "裸 CID 不能判 resolved=true（会原样进播放器）")
        assertEquals("C47346905", oc.url)
    }

    @Test
    fun `plain text without protocol is rejected as unresolved`() = runBlocking {
        val oc = HlsUtil.resolvePlayUrlOrFail("not-a-url")
        assertFalse(oc.resolved)
        assertEquals("not-a-url", oc.url)
    }

    @Test
    fun `empty input is rejected as unresolved`() = runBlocking {
        val oc = HlsUtil.resolvePlayUrlOrFail("")
        assertFalse(oc.resolved)
        assertEquals("", oc.url)
    }
}
