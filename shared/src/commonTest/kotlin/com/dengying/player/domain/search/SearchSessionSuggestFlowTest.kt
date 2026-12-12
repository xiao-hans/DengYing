package com.dengying.player.domain.search

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [SearchSession] 在搜索联想流程中的会话编排规格测试，验证异步联想请求与会话序号的协同语义。 */
class SearchSessionSuggestFlowTest {

    @Test
    fun `连续输入时只有最后一个词的会话被采用`() {
        val s = SearchSession()
        val tokens = "甄嬛传".map { s.begin("甄嬛传".takeWhileInclusive(it)) }

        val adopted = tokens.map { s.shouldAdopt(it, "甄嬛传".substring(0, tokens.indexOf(it) + 1)) }

        assertTrue(adopted.last(), "最后一个词的结果应当被采用")
        assertTrue(adopted.count { it } <= 1, "防抖/序号必须挡住中间字符的迟到结果")
    }

    @Test
    fun `用户清空输入时先开的会话不再被采用`() {
        val s = SearchSession()
        val token = s.begin("甄嬛")
        assertTrue(s.shouldAdopt(token, "甄嬛"), "此时仍是当前会话")

        val next = s.begin("如懿")
        assertFalse(s.shouldAdopt(token, "甄嬛"), "清空前那次请求迟到时必须丢弃")
        assertTrue(s.shouldAdopt(next, "如懿"))
    }

    @Test
    fun `两个独立会话互不干扰`() {
        val search = SearchSession()
        val suggest = SearchSession()

        val searchToken = search.begin("甄嬛传")
        suggest.begin("甄")
        suggest.begin("甄嬛")

        assertTrue(search.shouldAdopt(searchToken, "甄嬛传"), "联想连开两次会话不得让主搜索的结果被判过期")
        assertTrue(suggest.shouldAdopt(suggest.current(), "甄嬛"))
    }
}

private fun String.takeWhileInclusive(c: Char): String =
    substring(0, indexOf(c) + 1)
