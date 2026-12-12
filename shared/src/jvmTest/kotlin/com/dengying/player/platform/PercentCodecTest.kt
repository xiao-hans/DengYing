package com.dengying.player.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证 [percentDecode] 的纯 Kotlin 百分号解码行为。
 *
 * 通过字面量断言锁定 `+` 号保留、非法转义及末尾裸 `%` 容错语义，并结合 [UrlCodec.encode] 验证路由参数字符集的编解码往返。
 */
class PercentCodecTest {

    /** Kotlin 字符串里 $ 是模板起始符，紧跟的字母会被当标识符，故用常量拼接 */
    private val DOLLAR = "$"

    @Test
    fun decodes_ascii_percent_escapes() {
        assertEquals("a b", percentDecode("a%20b"))
        assertEquals("a&b=c", percentDecode("a%26b%3Dc"))
        assertEquals("100%", percentDecode("100%25"))
    }

    @Test
    fun decodes_utf8_multibyte_sequences() {
        assertEquals("流浪地球", percentDecode("%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%83"))
        assertEquals("\uD83D\uDE00", percentDecode("%F0%9F%98%80"))
    }

    @Test
    fun mixed_literal_and_escaped_multibyte_decode_in_one_pass() {
        assertEquals("流球", percentDecode("%E6%B5%81%E7%90%83"))
        assertEquals("a流b球c", percentDecode("a%E6%B5%81b%E7%90%83c"))
        assertEquals("甲流乙球丙", percentDecode("甲%E6%B5%81乙%E7%90%83丙"))
        assertEquals("甲流", percentDecode("甲%E6%B5%81"))
    }

    @Test
    fun literal_plus_is_preserved_not_turned_into_space() {
        assertEquals("a+b", percentDecode("a+b"))
        assertEquals("a+b", percentDecode("a%2Bb"))
        assertEquals("a+b c", percentDecode("a+b%20c"))
    }

    @Test
    fun malformed_escape_keeps_literal_percent_and_does_not_throw() {
        assertEquals("%ZZ", percentDecode("%ZZ"))
        assertEquals("100%", percentDecode("100%"))
        assertEquals("%4", percentDecode("%4"))
        assertEquals("%A", percentDecode("%%41"))
    }

    @Test
    fun lowercase_hex_is_accepted() {
        assertEquals("A", percentDecode("%41"))
        assertEquals("J", percentDecode("%4A"))
        assertEquals("J", percentDecode("%4a"))
        assertEquals("j", percentDecode("%6a"))
    }

    @Test
    fun non_ascii_digits_are_not_treated_as_hex() {
        assertEquals("%ＦＦ", percentDecode("%ＦＦ"))
    }

    @Test
    fun empty_input_returns_empty() {
        assertEquals("", percentDecode(""))
    }

    @Test
    fun text_without_escapes_is_unchanged() {
        assertEquals("hello 世界", percentDecode("hello 世界"))
        assertEquals("a/b?c=d&e=f#g", percentDecode("a/b?c=d&e=f#g"))
    }

    @Test
    fun lone_surrogate_becomes_replacement_char_not_crash() {
        val out = percentDecode("\uD83D")
        assertTrue(out.isNotEmpty())
    }

    @Test
    fun round_trip_with_encode_for_route_parameters() {
        val cases = listOf(
            "流浪地球2",
            "https://example.com/a/b?x=1&y=2#frag",
            "第1集" + DOLLAR + "https://cdn.example.com/v.m3u8",
            "a b+c",
            "100%",
            "",
            "粤语/国语 双音轨",
        )
        for (s in cases) {
            assertEquals(s, percentDecode(UrlCodec.encode(s)), "往返失败：$s")
        }
    }

    @Test
    fun round_trip_of_separator_joined_lists() {
        val joined = listOf("https://a/1.m3u8", "https://b/2.m3u8").joinToString("\u0001")
        val back = percentDecode(UrlCodec.encode(joined))
        assertEquals(joined, back)
        assertEquals(2, back.split("\u0001").size)
    }
}
