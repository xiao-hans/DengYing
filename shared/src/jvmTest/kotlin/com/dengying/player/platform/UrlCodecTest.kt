package com.dengying.player.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 校验 [UrlCodec] 的字节级编码语义，确保跨平台实现与签名计算、查询串约定一致。
 *
 * 重点锁定 `~`、`*`、`!`、`'`、`(`、`)` 等保留字符以及 `encodeForm`（`+`）与 `encode`（`%20`）的空格编码差异。
 */
class UrlCodecTest {

    @Test
    fun encode_space_becomes_percent20_not_plus() {
        assertEquals("a%20b", UrlCodec.encode("a b"))
        assertEquals("a+b", UrlCodec.encodeForm("a b"))
    }

    @Test
    fun encode_chinese_is_utf8_percent() {
        assertEquals(
            "%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%83",
            UrlCodec.encode("流浪地球"),
        )
        assertEquals("%E6%B5%81%E6%B5%AA%E5%9C%B0%E7%90%83", UrlCodec.encodeForm("流浪地球"))
    }

    @Test
    fun encode_keeps_unreserved_characters() {
        assertEquals("abcXYZ012", UrlCodec.encode("abcXYZ012"))
        assertEquals("a-b_c.d*e", UrlCodec.encode("a-b_c.d*e"))
    }

    @Test
    fun encode_escapes_tilde_and_reserved() {
        assertEquals("%7E", UrlCodec.encode("~"))
        assertEquals("%26", UrlCodec.encode("&"))
        assertEquals("%3D", UrlCodec.encode("="))
        assertEquals("%3F", UrlCodec.encode("?"))
        assertEquals("%23", UrlCodec.encode("#"))
        assertEquals("%2F", UrlCodec.encode("/"))
        assertEquals("%3A", UrlCodec.encode(":"))
        assertEquals("%2B", UrlCodec.encode("+"))
    }

    @Test
    fun encode_escapes_quotes_and_brackets() {
        assertEquals("%22", UrlCodec.encode("\""))
        assertEquals("%27", UrlCodec.encode("'"))
        assertEquals("%5B", UrlCodec.encode("["))
        assertEquals("%5D", UrlCodec.encode("]"))
        assertEquals("%7B", UrlCodec.encode("{"))
        assertEquals("%7D", UrlCodec.encode("}"))
        assertEquals("%7C", UrlCodec.encode("|"))
        assertEquals("%5C", UrlCodec.encode("\\"))
        assertEquals("%5E", UrlCodec.encode("^"))
        assertEquals("%60", UrlCodec.encode("`"))
    }

    @Test
    fun encode_escapes_control_and_non_ascii_punctuation() {
        assertEquals("%09", UrlCodec.encode("\t"))
        assertEquals("%0A", UrlCodec.encode("\n"))
        assertEquals("%0D", UrlCodec.encode("\r"))
        assertEquals("%00", UrlCodec.encode("\u0000"))
        assertEquals("%EF%BC%8C", UrlCodec.encode("，"))
        assertEquals("%E2%80%94", UrlCodec.encode("—"))
    }

    @Test
    fun encode_empty_string_is_empty() {
        assertEquals("", UrlCodec.encode(""))
        assertEquals("", UrlCodec.encodeForm(""))
    }

    @Test
    fun encodeForm_uses_plus_for_space_and_percent2B_for_literal_plus() {
        assertEquals("a+b", UrlCodec.encodeForm("a b"))
        assertEquals("a%2Bb", UrlCodec.encodeForm("a+b"))
    }

    @Test
    fun encodeForm_only_differs_from_encode_on_space() {
        val samples = listOf(
            "", " ", "a", "a b", "流浪地球", "~!*()'", "&=?#/:+", "中文 English 混合",
            "https://example.com/a/b?x=1&y=2", "\t\n\r", "100%",
        )
        for (s in samples) {
            val form = UrlCodec.encodeForm(s)
            val plain = UrlCodec.encode(s)
            assertEquals(
                form.replace("+", "%20"),
                plain,
                "form/plain 只在空格处应有差别，输入=<$s>",
            )
        }
    }

    @Test
    fun encode_round_trips_through_percent_decode() {
        val samples = listOf("流浪地球", "a b", "a+b", "x&y=z", "https://e.com/p?q=1")
        for (s in samples) {
            val enc = UrlCodec.encode(s)
            val back = java.net.URLDecoder.decode(enc.replace("+", "%2B"), "UTF-8")
            assertEquals(s, back, "输入=<$s> 编码=<$enc>")
        }
    }

    @Test
    fun encode_matches_java_urlencoder_byte_for_byte() {
        val chars = " !\"#$%&'()*+,-./0123456789:;<=>?@AZ[\\]^_`az{|}~" +
            "流浪地球三体黑暗森林\u0000\t\n\r，—"
        for (c in chars) {
            val s = c.toString()
            val expected = java.net.URLEncoder.encode(s, "UTF-8")
            assertEquals(expected, UrlCodec.encodeForm(s), "encodeForm(<$s>)")
            assertEquals(expected.replace("+", "%20"), UrlCodec.encode(s), "encode(<$s>)")
        }
    }

    @Test
    fun encode_never_emits_plus_for_space_in_path_use() {
        val s = "第 1 集"
        val enc = UrlCodec.encode(s)
        assertTrue('+' !in enc, "路径编码不该出现 +，实际=<$enc>")
        assertEquals("%E7%AC%AC%201%20%E9%9B%86", enc)
    }
}
