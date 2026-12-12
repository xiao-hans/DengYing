package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSources
import com.dengying.player.core.RequestOutcome
import com.dengying.player.core.WebIdMode
import com.dengying.player.core.WebTokenPlayRule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 两个BT（`ah_bttwo`）适配器搜索、详情与播放全链路金样本测试。
 *
 * 校验动态变化的 `userlink` 非空及结构完整，并确保多集页面的 `dataid` 严格按当前页路径精准锚定。
 */
class BttwoGoldenTest {

    private val rule: WebTokenPlayRule by lazy {
        val src = CmsSources.byKey("ah_bttwo")
        assertNotNull(src, "源清单里应有 ah_bttwo")
        assertNotNull(src.rule, "ah_bttwo 应带 rule")
        assertNotNull(src.rule.tokenPlay, "ah_bttwo 应带 tokenPlay 规则")
        src.rule.tokenPlay
    }

    private val webRule = CmsSources.byKey("ah_bttwo")!!.rule!!

    @Test
    fun search_real_golden_returns_three_items() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val r = WebParser.parseSearchHtml(src, Golden.text("bttwo_search"), webRule)
        assertEquals(RequestOutcome.SuccessWithData, r.outcome)
        assertEquals(3, r.items.size, "真实搜索样本应有 3 条")
        assertEquals(3, r.total)
        assertEquals(1, r.page)
        assertEquals(1, r.pageCount)
        assertEquals("两个BT", r.sourceName)
    }

    @Test
    fun search_items_have_slug_ids_not_zero() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val r = WebParser.parseSearchHtml(src, Golden.text("bttwo_search"), webRule)
        for (it in r.items) {
            assertTrue(it.vod_id > 0, "slug 型 id 必须 > 0：${it.vod_name} -> ${it.vod_id}")
        }
    }

    @Test
    fun search_names_and_uris_are_real() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val r = WebParser.parseSearchHtml(src, Golden.text("bttwo_search"), webRule)
        val names = r.items.map { it.vod_name }
        assertEquals(listOf("流浪地球", "流浪地球2", "流浪地球：飞跃2020特别版"), names)
        for (it in r.items) {
            assertTrue(
                it.vod_uri?.startsWith("https://www.bttwo.life/play/") == true,
                "详情链接应补成绝对地址：${it.vod_uri}",
            )
            assertEquals("ah_bttwo", it._source)
        }
    }

    @Test
    fun search_slug_id_is_stable_and_matches_manual_hash() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val r = WebParser.parseSearchHtml(src, Golden.text("bttwo_search"), webRule)
        val first = r.items.first { it.vod_uri!!.endsWith("/play/ch2mo68f3") }
        assertEquals(WebParser.slugId("/play/ch2mo68f3"), first.vod_id)
        assertEquals(first.vod_id, WebParser.slugId("/play/ch2mo68f3"))
    }

    @Test
    fun search_empty_html_is_no_data_not_failure() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val r = WebParser.parseSearchHtml(src, "", webRule)
        assertEquals(RequestOutcome.SuccessNoData, r.outcome)
        assertEquals(0, r.items.size)
    }

    @Test
    fun detail_real_golden_yields_fourteen_episodes() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val item = WebParser.parseDetailHtml(src, Golden.text("bttwo_detail"), webRule, 0L)
        assertNotNull(item, "播放页应能解析出剧集")
        val url = item.vod_play_url ?: ""
        assertEquals(14, url.split("#").size, "样本是 14 集条目")
        assertEquals("线路1", item.vod_play_from)
        assertEquals("ah_bttwo", item._source)
    }

    @Test
    fun detail_episode_names_are_sequential_numbers() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val item = WebParser.parseDetailHtml(src, Golden.text("bttwo_detail"), webRule, 0L)!!
        val labels = item.vod_play_url!!.split("#").map { it.substringBefore('$') }
        assertEquals((1..14).map { "第${it}集" }, labels, "该站剧集名是「第N集」")
    }

    @Test
    fun detail_episode_links_are_absolute_play_urls() {
        val src = CmsSources.byKey("ah_bttwo")!!
        val item = WebParser.parseDetailHtml(src, Golden.text("bttwo_detail"), webRule, 0L)!!
        for (one in item.vod_play_url!!.split("#")) {
            val href = one.substringAfter('$')
            assertTrue(href.startsWith("https://www.bttwo.life/play/"), "剧集链接应绝对化：$href")
        }
    }

    @Test
    fun detail_empty_html_is_null() {
        val src = CmsSources.byKey("ah_bttwo")!!
        assertNull(WebParser.parseDetailHtml(src, "", webRule, 0L))
    }

    @Test
    fun userlink_is_present_in_real_page() {
        val link = WebParser.userlinkOf(rule, Golden.text("bttwo_detail"))
        assertTrue(link.isNotEmpty(), "真实播放页应下发 userlink")
        assertTrue(link.length >= 16, "userlink 长度异常：$link")
    }

    @Test
    fun dataid_of_real_page_matches_its_own_path() {
        val pageUrl = "https://www.bttwo.life/play/ch4q7lov1"
        assertEquals("40985", WebParser.dataIdOf(rule, Golden.text("bttwo_detail"), pageUrl))
    }

    @Test
    fun dataid_anchors_on_path_not_first_match() {
        val sameHtml = Golden.text("bttwo_detail")
        assertEquals("40985", WebParser.dataIdOf(rule, sameHtml, "https://www.bttwo.life/play/ch4q7lov1"))
        assertEquals("40986", WebParser.dataIdOf(rule, sameHtml, "https://www.bttwo.life/play/ch4q7lovh"))
        assertEquals("40987", WebParser.dataIdOf(rule, sameHtml, "https://www.bttwo.life/play/ch4q7lovx"))
    }

    @Test
    fun dataid_of_unknown_path_is_empty() {
        assertTrue(
            WebParser.dataIdOf(rule, Golden.text("bttwo_detail"), "https://www.bttwo.life/play/nosuch").isEmpty(),
        )
    }

    @Test
    fun slug_of_play_url_is_path_tail() {
        assertEquals("ch4q7lov1", WebParser.slugOf("https://www.bttwo.life/play/ch4q7lov1"))
        assertEquals("ch4q7lov1", WebParser.slugOf("https://www.bttwo.life/play/ch4q7lov1?x=1"))
        assertEquals("ch4q7lov1", WebParser.slugOf("https://www.bttwo.life/play/ch4q7lov1/"))
    }

    @Test
    fun play_response_yields_m3u8_url() {
        val r = WebParser.playFromTokenResponse(rule, Golden.text("bttwo_play"))
        assertNotNull(r, "真实 200 响应应解析出媒体地址")
        assertTrue(r.url.startsWith("https://"), "媒体地址应为绝对地址：${r.url}")
        assertTrue(r.url.contains(".m3u8"), "媒体地址应为 m3u8：${r.url}")
        assertEquals("", r.headers, "实测该 m3u8 不需要自定义请求头")
    }

    @Test
    fun play_response_with_non_ok_code_is_rejected() {
        val body = """{"code":401,"message":"请提供访问令牌","data":{"play_id":0,"quality_urls":[]}}"""
        assertNull(WebParser.playFromTokenResponse(rule, body))
    }

    @Test
    fun play_response_404_record_not_found_is_rejected() {
        val body = """{"code":404,"message":"record not found","data":{"play_id":0,"quality_urls":[]}}"""
        assertNull(WebParser.playFromTokenResponse(rule, body))
    }

    @Test
    fun play_response_missing_list_is_null() {
        val body = """{"code":200,"message":"OK","data":{"play_id":1}}"""
        assertNull(WebParser.playFromTokenResponse(rule, body))
    }

    @Test
    fun play_response_empty_list_is_null() {
        val body = """{"code":200,"message":"OK","data":{"play_id":1,"quality_urls":[]}}"""
        assertNull(WebParser.playFromTokenResponse(rule, body))
    }

    @Test
    fun play_response_blank_url_is_null() {
        val body = """{"code":200,"message":"OK","data":{"quality_urls":[{"url":"   "}]}}"""
        assertNull(WebParser.playFromTokenResponse(rule, body))
    }

    @Test
    fun play_response_non_json_is_null() {
        assertNull(WebParser.playFromTokenResponse(rule, "<html>not json</html>"))
    }

    @Test
    fun play_response_picks_first_quality() {
        val body = """{"code":200,"data":{"quality_urls":[
            {"bitrate":1080,"url":"https://cdn/a.m3u8"},
            {"bitrate":720,"url":"https://cdn/b.m3u8"}]}}"""
        assertEquals("https://cdn/a.m3u8", WebParser.playFromTokenResponse(rule, body)?.url)
    }

    @Test
    fun play_response_skips_locked_placeholder_quality() {
        val body = """{"code":200,"data":{"quality_urls":[
            {"mtype":"m3u8","bitrate":2160,"title":"4K","locked":true,"isvip":true,"url":"1"},
            {"mtype":"m3u8","bitrate":1080,"title":"1080p","locked":false,"isvip":false,"url":"https://zijieapi.douyinbyte.com/m3u8/real.m3u8"}]}}"""
        assertEquals(
            "https://zijieapi.douyinbyte.com/m3u8/real.m3u8",
            WebParser.playFromTokenResponse(rule, body)?.url,
            "locked 档位的占位地址不得交给引擎",
        )
    }

    @Test
    fun play_response_all_locked_is_null() {
        val body = """{"code":200,"data":{"quality_urls":[
            {"bitrate":2160,"locked":true,"url":"1"},
            {"bitrate":1080,"locked":true,"url":"1"}]}}"""
        assertNull(WebParser.playFromTokenResponse(rule, body))
    }

    @Test
    fun id_mode_trailing_number_unchanged() {
        assertEquals(13691L, WebParser.idOf("/view/13691.html", WebIdMode.TrailingNumber))
        assertEquals(3L, WebParser.idOf("/play/ch2mo68f3", WebIdMode.TrailingNumber))
        assertEquals(6L, WebParser.idOf("/play/ch2o8cy6q", WebIdMode.TrailingNumber))
        assertEquals(0L, WebParser.idOf("/play/abcdefgh", WebIdMode.TrailingNumber))
    }

    @Test
    fun id_mode_slug_hash_handles_real_links() {
        for (u in listOf("/play/ch2mo68f3", "/play/ch0nvstnc", "/play/ch2o8cy6q")) {
            assertTrue(WebParser.idOf(u, WebIdMode.SlugHash) > 0, "slug 链接应有正 id：$u")
        }
    }

    @Test
    fun slug_id_of_empty_is_zero() {
        assertEquals(0L, WebParser.slugId(""))
    }

    @Test
    fun slug_hash_algorithm_is_frozen() {
        assertEquals(461647865884208940L, WebParser.slugId("/play/ch2mo68f3"))
    }
}
