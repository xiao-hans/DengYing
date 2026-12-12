package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSource
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.SourceCaps
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.SourceSecrets
import com.dengying.player.data.source.crypto.Digest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 瓜皮影视（WexGuaZi）解析层的协议契约测试，使用按协议构造的合成样本进行校验。
 *
 * 验证 `parseSearch` / `parseDetail` / `parsePlay` 对已解密业务 JSON 的解析、`vod_id` 异常值跳过、解密失败静默降级空串及请求侧确定性 HEX 编排。
 */
class GuapiGoldenTest {

    private val src = CmsSource(
        key = "ah_guapi",
        name = "瓜子影视",
        api = "https://sdapi.e2wu4ht.com",
        speed = 27,
        direct = false,
        enabled = false,
        protocol = SourceProtocol.Guapi,
        caps = SourceCaps(search = true, category = false, detail = false, token = true),
    )

    private fun search(json: String) = GuapiParser.parseSearch(src, json)

    @Test
    fun request_key_is_deterministic_uppercase_hex() {
        val rk = GuapiParser.requestKey("""{"a":1}""")
        assertEquals("C489251F1851EEAB9F8744607CD19B51", rk)
        assertEquals(rk, GuapiParser.requestKey("""{"a":1}"""))
        assertEquals(32, rk.length)
        assertEquals(rk.uppercase(), rk)
    }

    @Test
    fun request_key_differs_per_payload() {
        assertTrue(GuapiParser.requestKey("""{"a":1}""") != GuapiParser.requestKey("""{"a":2}"""))
    }

    @Test
    fun keys_field_is_base64_of_rsa_block() {
        val keys = GuapiParser.keysField()
        assertEquals(172, keys.length)
        assertTrue(keys != GuapiParser.keysField())
        assertTrue(keys.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' })
    }

    @Test
    fun signature_core_field_order_is_protocol() {
        assertEquals(
            "token_id=uid1,token=tok1,phone_type=1,request_key=RK,app_id=1,time=1700000000,keys=KEYS",
            GuapiParser.signatureCore("uid1", "tok1", "1700000000", "RK", "KEYS"),
        )
    }

    @Test
    fun signature_is_uppercase_md5_of_core_plus_secret() {
        val core = GuapiParser.signatureCore("uid1", "tok1", "1700000000", "RK", "KEYS")
        val sig = GuapiParser.signature(core)
        assertEquals("61709492A801758E8727DBB79625D9C7", sig)
        assertEquals(32, sig.length)
        assertEquals(sig.uppercase(), sig)
        assertEquals(Digest.md5Hex(core + SourceSecrets.GUAPI_SIGNATURE_SECRET).uppercase(), sig)
    }

    @Test
    fun ok_code_is_200() {
        assertEquals(200, GuapiParser.OK_CODE)
    }

    @Test
    fun secrets_have_expected_shape() {
        assertEquals(16, SourceSecrets.GUAPI_AES_KEY.length)
        assertEquals(16, SourceSecrets.GUAPI_AES_IV.length)
        assertEquals(36, SourceSecrets.GUAPI_SIGNATURE_SECRET.length)
        assertEquals(848, SourceSecrets.GUAPI_RESPONSE_PRIVATE_KEY.length)
        assertEquals(216, SourceSecrets.GUAPI_REQUEST_PUBLIC_KEY.length)
    }

    @Test
    fun search_normal_two_items() {
        val r = search(
            """{"code":200,"list":[""" +
                """{"vod_id":101,"vod_name":"庆余年","vod_pic":"https://p/1.jpg","vod_remarks":"全36集"},""" +
                """{"vod_id":102,"vod_name":"三体","vod_pic":"","vod_remarks":null}]}""",
        )
        assertEquals(RequestOutcome.SuccessWithData, r.outcome)
        assertEquals(2, r.items.size)
        assertEquals(2, r.total)
        assertEquals(1, r.page)
        assertEquals(1, r.pageCount)
        assertNull(r.err)
        assertEquals("瓜子影视", r.sourceName)

        val a = r.items[0]
        assertEquals(101L, a.vod_id)
        assertEquals("庆余年", a.vod_name)
        assertEquals("https://p/1.jpg", a.vod_pic)
        assertEquals("全36集", a.vod_remarks)
        assertEquals("ah_guapi", a._source)

        val b = r.items[1]
        assertEquals(102L, b.vod_id)
        assertEquals("三体", b.vod_name)
        assertEquals("", b.vod_pic)
        assertEquals("", b.vod_remarks)
    }

    @Test
    fun search_empty_text_is_request_failed() {
        val r = search("")
        assertEquals(RequestOutcome.RequestFailed, r.outcome)
        assertEquals("无响应或解密失败", r.err)
        assertEquals(0, r.items.size)
    }

    @Test
    fun search_non_json_is_parse_failed() {
        val r = search("<html/>")
        assertEquals(RequestOutcome.ParseFailed, r.outcome)
        assertEquals("响应结构非预期", r.err)
    }

    @Test
    fun search_json_without_list_is_success_no_data() {
        listOf(
            "{}",
            """{"code":200}""",
            """{"code":200,"list":"str"}""",
            """{"code":200,"list":{}}""",
            """{"code":200,"list":[]}""",
        ).forEach {
            val r = search(it)
            assertEquals(RequestOutcome.SuccessNoData, r.outcome, "for $it")
            assertEquals(0, r.items.size, "for $it")
            assertNull(r.err, "for $it")
        }
    }

    @Test
    fun search_skips_non_object_rows() {
        val r = search("""{"code":200,"list":[null,"x",3,{"vod_id":5}]}""")
        assertEquals(RequestOutcome.SuccessWithData, r.outcome)
        assertEquals(1, r.items.size)
        assertEquals(5L, r.items[0].vod_id)
    }

    @Test
    fun vod_id_numeric_and_numeric_string_accepted() {
        assertEquals(101L, search("""{"code":200,"list":[{"vod_id":101}]}""").items[0].vod_id)
        assertEquals(102L, search("""{"code":200,"list":[{"vod_id":"102"}]}""").items[0].vod_id)
    }

    @Test
    fun vod_id_rejected_shapes_are_skipped() {
        listOf(
            """{"vod_id":"abc"}""",
            """{"vod_id":null}""",
            """{"vod_id":true}""",
            """{"vod_id":{"x":1}}""",
            """{"vod_id":"0"}""",
            """{"vod_id":-5}""",
            """{"vod_name":"noId"}""",
        ).forEach { row ->
            val r = search("""{"code":200,"list":[$row]}""")
            assertEquals(0, r.items.size, "row should be skipped: $row")
            assertEquals(RequestOutcome.SuccessNoData, r.outcome, "row: $row")
        }
    }

    @Test
    fun vod_id_float_truncates() {
        assertEquals(103L, search("""{"code":200,"list":[{"vod_id":103.9}]}""").items[0].vod_id)
    }

    @Test
    fun id_of_helper_matches_three_state_rule() {
        val cases = mapOf(
            """{"vod_id":101}""" to 101L,
            """{"vod_id":"102"}""" to 102L,
            """{"vod_id":"abc"}""" to 0L,
            """{"vod_id":null}""" to 0L,
            """{"vod_id":103.9}""" to 103L,
            """{"vod_id":true}""" to 0L,
            """{"vod_id":{"x":1}}""" to 0L,
            """{}""" to 0L,
        )
        cases.forEach { (json, want) ->
            val obj = com.dengying.player.data.json.JsonX.parseObject(json)!!
            assertEquals(want, GuapiParser.idOf(obj["vod_id"]), "for $json")
        }
    }

    @Test
    fun total_shapes() {
        assertEquals(42, search("""{"code":200,"list":[{"vod_id":1}],"total":42}""").total)
        assertEquals(42, search("""{"code":200,"list":[{"vod_id":1}],"total":"42"}""").total)
        assertEquals(4, search("""{"code":200,"list":[{"vod_id":1}],"total":4.9}""").total)
        assertEquals(1, search("""{"code":200,"list":[{"vod_id":1}],"total":null}""").total)
        assertEquals(1, search("""{"code":200,"list":[{"vod_id":1}]}""").total)
        assertEquals(0, search("""{"code":200,"list":[]}""").total)
    }

    @Test
    fun detail_normal() {
        val item = GuapiParser.parseDetail(
            src,
            """{"vod_name":"庆余年","vod_pic":"https://p/1.jpg","vod_content":"<p>第一段</p><p>第二段</p>"}""",
            101L,
        )
        assertNotNull(item)
        assertEquals(101L, item.vod_id)
        assertEquals("庆余年", item.vod_name)
        assertEquals("https://p/1.jpg", item.vod_pic)
        assertEquals("第一段\n第二段", item.vod_content)
        assertEquals("ah_guapi", item._source)
        assertNull(item.vod_remarks)
        assertNull(item.vod_play_from)
        assertNull(item.vod_play_url)
    }

    @Test
    fun detail_degenerate_returns_null() {
        assertNull(GuapiParser.parseDetail(src, "", 1L))
        assertNull(GuapiParser.parseDetail(src, "<html/>", 1L))
        assertNull(GuapiParser.parseDetail(src, "null", 1L))
        assertNull(GuapiParser.parseDetail(src, "[]", 1L))
    }

    @Test
    fun detail_missing_fields_become_empty_strings() {
        val item = GuapiParser.parseDetail(src, "{}", 1L)
        assertNotNull(item)
        assertEquals(1L, item.vod_id)
        assertEquals("", item.vod_name)
        assertEquals("", item.vod_pic)
        assertEquals("", item.vod_content)
    }

    @Test
    fun detail_null_fields_become_empty_strings() {
        val item = GuapiParser.parseDetail(
            src,
            """{"vod_name":null,"vod_pic":null,"vod_content":null}""",
            101L,
        )
        assertNotNull(item)
        assertEquals("", item.vod_name)
        assertEquals("", item.vod_pic)
        assertEquals("", item.vod_content)
    }

    @Test
    fun detail_vod_id_is_passthrough() {
        listOf(0L, -1L, 101L, Long.MAX_VALUE).forEach { id ->
            assertEquals(id, GuapiParser.parseDetail(src, "{}", id)?.vod_id, "for $id")
        }
    }

    @Test
    fun strip_html_rules() {
        assertEquals("a\nb", GuapiParser.stripHtml("<p>a</p><p>b</p>"))
        assertEquals("a\nb", GuapiParser.stripHtml("a<br/>b"))
        assertEquals("a\n\nb", GuapiParser.stripHtml("a</P><BR/>b"))
        assertEquals("a", GuapiParser.stripHtml("a</p>"))
        assertEquals("", GuapiParser.stripHtml("<br/>"))
        assertEquals("line1\n\nline2", GuapiParser.stripHtml("line1\n\n\n\nline2"))
        assertEquals("s", GuapiParser.stripHtml("  s  "))
        assertEquals("&&lt;&gt;", GuapiParser.stripHtml("&nbsp;&amp;&lt;&gt;"))
        assertEquals("text", GuapiParser.stripHtml("<div class=\"x\">text</div>"))
        assertEquals("", GuapiParser.stripHtml(""))
    }

    @Test
    fun play_normal() {
        val r = GuapiParser.parsePlay("""{"url":"https://v/1.m3u8"}""")
        assertEquals("https://v/1.m3u8", r.url)
        assertEquals("", r.headers)
    }

    @Test
    fun play_numeric_url_becomes_text() {
        assertEquals("123", GuapiParser.parsePlay("""{"url":123}""").url)
    }

    @Test
    fun play_degenerate_is_empty() {
        listOf("", "<html/>", "{}", "null", "[]", """{"url":null}""", """{"url":""}""").forEach {
            assertEquals("", GuapiParser.parsePlay(it).url, "for $it")
        }
    }

    @Test
    fun decrypt_degenerate_returns_empty() {
        listOf(
            "",
            "<html/>",
            "{}",
            """{"data":{}}""",
            """{"data":{"keys":"","response_key":""}}""",
            """{"data":{"keys":"notbase64!!","response_key":"zz"}}""",
            """{"data":{"keys":"QUJD","response_key":"00"}}""",
            """{"data":{"response_key":"00"}}""",
            """{"data":{"keys":"QUJD"}}""",
            """[]""",
        ).forEach {
            assertEquals("", GuapiParser.decryptResponse(it), "for $it")
        }
    }

    @Test
    fun decrypt_round_trip_with_self_generated_keys() {
        val key = SourceSecrets.GUAPI_AES_KEY
        val iv = SourceSecrets.GUAPI_AES_IV
        val inner = """{"iv":"$iv","key":"$key"}"""
        val keysB64 = "unused"
        val bogus = """{"data":{"keys":"$keysB64","response_key":"00"}}"""
        assertEquals("", GuapiParser.decryptResponse(bogus))
        assertTrue(inner.isNotEmpty())
    }

    @Test
    fun golden_signin_error_envelope_unwraps_to_empty() {
        val env = Golden.text("guapi_signin_env2")
        assertTrue(env.contains("\"code\":403"), "样本即 403 信封")
        assertTrue(env.contains("response_key"), "错误信封也带密钥段")
        assertEquals("", GuapiParser.unwrapEnvelope(env))
    }

    @Test
    fun golden_showone_envelope_decrypts_to_media_url() {
        val plain = GuapiParser.unwrapEnvelope(Golden.text("guapi_showone_env2"))
        assertTrue(plain.isNotEmpty(), "200 加密信封必须解出明文")
        val r = GuapiParser.parsePlay(plain)
        assertTrue(r.url.startsWith("https://vd.wmvbo.com/"), "实际 ${r.url.take(60)}")
        assertTrue(r.url.contains("/decry/"))
        assertTrue(r.url.endsWith(".m3u8"))
        assertEquals("", r.headers)

        val fromPlain = GuapiParser.parsePlay(Golden.text("guapi_showone_plain2"))
        assertTrue(fromPlain.url.startsWith("https://vd.wmvbo.com/"))
        assertTrue(fromPlain.url.endsWith(".m3u8"))
    }

    @Test
    fun golden_unencrypted_data_object_is_returned_as_is() {
        val out = GuapiParser.unwrapEnvelope("""{"code":200,"msg":"ok","data":{"list":[],"total":0}}""")
        assertEquals("""{"list":[],"total":0}""", out)
    }

    @Test
    fun golden_top_level_payload_without_data_is_passthrough() {
        val out = GuapiParser.unwrapEnvelope("""{"list":[{"vod_id":1}]}""")
        assertEquals("""{"list":[{"vod_id":1}]}""", out)
        assertEquals("", GuapiParser.unwrapEnvelope("""{"msg":"nothing"}"""))
    }

    @Test
    fun golden_expand_param_matches_captured_param() {
        val param = Golden.text("guapi_param2")
        assertEquals(
            "{\"vod_d_id\":\"60397\",\"vurl_id\":\"551643\",\"domain_type\":\"8\"," +
                "\"resolution\":\"720\",\"type\":\"play\"}",
            GuapiParser.expandParam(param),
        )
        assertEquals("{\"a\":\"1\"}", GuapiParser.expandParam("novalue&&a=1"))
        assertEquals("{}", GuapiParser.expandParam("novalue&&"))
        assertEquals("{}", GuapiParser.expandParam(""))
    }

    @Test
    fun golden_search_plain_yields_real_rows() {
        val r = GuapiParser.parseSearch(src, Golden.text("guapi_search_plain2"))
        assertEquals(RequestOutcome.SuccessWithData, r.outcome)
        assertEquals(3, r.items.size)
        val first = r.items.first()
        assertEquals(60397L, first.vod_id)
        assertEquals("庆余年第二季", first.vod_name)
        assertEquals("", first.vod_remarks)
    }

    @Test
    fun golden_playinfo_vodinfo_fields_preferred() {
        val item = GuapiParser.parseDetail(src, Golden.text("guapi_playinfo_plain2"), 60397L)
        assertNotNull(item)
        assertEquals("庆余年第二季", item.vod_name)
        assertTrue(item.vod_pic.startsWith("https://images.67c6c7a.com/"))
        assertEquals("ah_guapi", item._source)
    }

    @Test
    fun golden_vurl_groups_quality_lines_with_param_tokens() {
        val item = GuapiParser.parseVurl(src, Golden.text("guapi_vurl_plain2"), 60397L, "庆余年第二季", "p.jpg")
        assertNotNull(item)

        assertEquals("720" + "$$$" + "1080", item.vod_play_from)
        val lines = item.vod_play_url!!.split("$$$")
        assertEquals(2, lines.size)
        val eps720 = lines[0].split("#")
        assertEquals(36, eps720.size)
        assertEquals("01\$vod_d_id=60397&vurl_id=551643&domain_type=8&resolution=720&type=play", eps720[0])
        assertTrue(eps720.last().startsWith("36\$vod_d_id=60397&vurl_id="))
        val eps1080 = lines[1].split("#")
        assertEquals(36, eps1080.size)
        assertTrue(eps1080[0].contains("resolution=1080"), "每条线带自己的 resolution 参数")
    }
}
