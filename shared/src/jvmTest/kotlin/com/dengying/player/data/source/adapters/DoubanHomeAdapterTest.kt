package com.dengying.player.data.source.adapters

import com.dengying.player.core.CmsSources
import com.dengying.player.core.HOME_HOT_TITLE
import com.dengying.player.core.SourceProtocol
import com.dengying.player.core.SourceSecrets
import com.dengying.player.core.VideoItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 豆瓣首页适配器的纯逻辑守卫：URL、版块顺序/截断、源注册与分派能力位。
 */
class DoubanHomeAdapterTest {

    @Test
    fun http_200_error_bodies_are_distinct_from_valid_empty_pages() {
        for (code in listOf(997, 1062)) {
            val result = DoubanHomeAdapter.parseSegment(200, """{"code":$code,"items":[]}""")
            assertEquals(DoubanHomeAdapter.SegmentStatus.API_ERROR, result.status)
            assertEquals(code, result.code)
            assertTrue(result.items.isEmpty())
        }
        assertEquals(
            DoubanHomeAdapter.SegmentStatus.INVALID_BODY,
            DoubanHomeAdapter.parseSegment(200, """{"code":0}""").status,
        )
        assertEquals(
            DoubanHomeAdapter.SegmentStatus.INVALID_BODY,
            DoubanHomeAdapter.parseSegment(200, """{"items":{}}""").status,
        )
        assertEquals(
            DoubanHomeAdapter.SegmentStatus.SUCCESS,
            DoubanHomeAdapter.parseSegment(200, """{"items":[]}""").status,
        )
        assertEquals(
            DoubanHomeAdapter.SegmentStatus.HTTP_ERROR,
            DoubanHomeAdapter.parseSegment(503, """{"items":[]}""").status,
        )
    }

    @Test
    fun urls_carry_miniprogram_apikey_and_encoded_tag() {
        val hot = DoubanHomeAdapter.hotUrl("movie_real_time_hotest")
        assertTrue(hot.startsWith("https://frodo.douban.com/api/v2/subject_collection/movie_real_time_hotest/items"))
        assertTrue(hot.contains("count=6"))
        assertTrue(hot.contains("apikey=${SourceSecrets.DOUBAN_APIKEY}"))

        val rail = DoubanHomeAdapter.recommendUrl("tv", "动漫")
        assertTrue(rail.startsWith("https://frodo.douban.com/api/v2/tv/recommend"))
        assertTrue(rail.contains("tags=%E5%8A%A8%E6%BC%AB"))
        assertTrue(rail.contains("sort=U"))
        assertTrue(rail.contains("count=20"))
    }

    @Test
    fun sections_keep_ah_order_and_hide_short_blocks() {
        val hot = items(5, "hot")
        val sections = DoubanHomeAdapter.buildSections(
            hot,
            listOf(
                "电视剧" to items(5, "tv"),
                "电影" to items(3, "movie"),
                "动漫" to items(5, "anime"),
                "综艺" to items(5, "show"),
            ),
        )

        assertEquals(listOf(HOME_HOT_TITLE, "电视剧推荐", "动漫推荐", "综艺推荐"), sections.map { it.title })
        assertEquals(5, sections.first().items.size)
    }

    @Test
    fun sections_cap_hot_and_rails_to_layout_limits() {
        val sections = DoubanHomeAdapter.buildSections(
            items(30, "hot"),
            listOf("电视剧" to items(30, "tv")),
        )
        assertEquals(12, sections.first().items.size)
        assertEquals(14, sections[1].items.size)
    }

    @Test
    fun hot_merge_interleaves_movie_and_tv_for_mixed_banners() {
        val movie = items(6, "movie", idBase = 100)
        val tv = items(6, "tv", idBase = 200)
        val merged = DoubanHomeAdapter.mergeHot(listOf(movie, tv))

        assertEquals(movie[0], merged[0])
        assertEquals(tv[0], merged[1])
        assertEquals(movie[1], merged[2])
        assertEquals(tv[1], merged[3])
        assertEquals(movie[2], merged[4])
        assertEquals(tv[2], merged[5])
    }

    @Test
    fun hot_badge_takes_episode_label_from_same_title_rail_item() {
        val hot = listOf(
            VideoItem(
                vod_id = 1,
                vod_name = "庆余年",
                vod_remarks = "热播",
                _source = DoubanHomeParser.SOURCE_KEY,
            ),
            VideoItem(
                vod_id = 2,
                vod_name = "流浪地球",
                vod_remarks = null,
                _source = DoubanHomeParser.SOURCE_KEY,
            ),
        )
        val rails = listOf(
            "电视剧" to listOf(
                VideoItem(vod_name = "庆余年", vod_remarks = "更新至36集"),
            ),
        )

        val enriched = DoubanHomeAdapter.enrichHot(hot, rails)

        assertEquals("更新至36集", enriched[0].vod_remarks)
        assertNull(enriched[1].vod_remarks)
    }

    @Test
    fun all_empty_blocks_yield_no_sections() {
        assertTrue(DoubanHomeAdapter.buildSections(emptyList(), emptyList()).isEmpty())
        assertTrue(
            DoubanHomeAdapter.buildSections(
                items(1, "hot"),
                listOf("电影" to items(2, "movie")),
            ).isEmpty()
        )
    }

    @Test
    fun source_is_home_only_and_does_not_join_search_aggregation() {
        val source = CmsSources.ALL.first { it.key == "douban_home" }
        assertEquals(SourceProtocol.Douban, source.protocol)
        assertTrue(source.caps.home)
        assertFalse(source.caps.detail, "首页源不在 data 层承接详情，点开由 UI 走同名搜索桥接")
        assertFalse(source.caps.search)
        assertFalse(source.caps.category)
        assertFalse(source.caps.token)
        assertFalse(source.playGap.isNullOrBlank())
    }

    private fun items(count: Int, prefix: String, idBase: Int = 0): List<VideoItem> =
        (0 until count).map { i ->
            VideoItem(
                vod_id = idBase + i + 1L,
                vod_name = "$prefix-$i",
                _source = DoubanHomeParser.SOURCE_KEY,
            )
        }
}
