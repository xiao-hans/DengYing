package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSources
import com.dengying.player.core.RequestOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 农民影视（`nmystv.com`）HTML 与播放页解析的金样本测试。
 *
 * 校验搜索条目锚点、详情页 `module-play-list-content` 分组切分及 [com.dengying.player.core.WebRule.playerAaaa] 播放地址解码。
 */
class NongminGoldenTest {

    private val nongmin = CmsSources.byKey("ah_nongmin")!!

    @Test
    fun golden_search_yields_card_items() {
        val r = WebParser.parseSearchHtml(nongmin, Golden.text("nongmin2_search"), nongmin.rule!!)

        assertEquals(RequestOutcome.SuccessWithData, r.outcome)
        assertEquals(14, r.items.size)

        val first = r.items.first()
        assertEquals(135630L, first.vod_id)
        assertEquals("庆余年第一季粤语", first.vod_name)
        assertEquals("全45集", first.vod_remarks)
        assertEquals("https://pic3.yzzyimg.online/upload/vod/2025-05-14/17472101161.jpg", first.vod_pic)
        assertEquals("https://nmystv.com/index.php/vod/detail/id/135630.html", first.vod_uri)
        assertEquals("ah_nongmin", first._source)
    }

    @Test
    fun golden_detail_groups_episodes_into_named_line() {
        val v = WebParser.parseDetailHtml(
            nongmin, Golden.text("nongmin2_detail"), nongmin.rule!!, 135630L,
        )!!

        assertEquals("农民副线", v.vod_play_from)
        val eps = v.vod_play_url!!.split("#")
        assertEquals(45, eps.size)
        assertEquals(
            "第01集\$https://nmystv.com/index.php/vod/play/id/135630/sid/1/nid/1.html",
            eps.first(),
        )
        assertEquals(
            "第45集\$https://nmystv.com/index.php/vod/play/id/135630/sid/1/nid/45.html",
            eps.last(),
        )
    }

    @Test
    fun golden_play_page_player_aaaa_yields_media_url() {
        val pp = Ap2233PlayPageParser.parse(Golden.text("nongmin2_play"))
        assertNotNull(pp)

        assertEquals("1080zyk", pp.from)
        assertEquals(0, pp.encrypt)
        assertEquals(1, pp.sid)
        assertEquals(1, pp.nid)
        assertEquals(
            "https://vvip.high26-playback.com/20250515/7008_decc2e06/index.m3u8",
            pp.decodedUrl,
        )
    }
}
