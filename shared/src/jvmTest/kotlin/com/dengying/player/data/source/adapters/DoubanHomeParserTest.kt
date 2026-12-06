package com.dengying.player.data.source.adapters

import com.dengying.player.data.json.JsonX
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 豆瓣首页字段映射守卫：集合 / 推荐两种响应、缺字段、空数组、错误码。
 */
class DoubanHomeParserTest {

    @Test
    fun collection_maps_landscape_poster_subtitle_rating_and_comment() {
        val root = JsonX.parseObject(
            """
            {
              "subject_collection_items": [
                {
                  "id": "37100984",
                  "title": "后会友期",
                  "cover_url": "https://img.example.com/land.jpg",
                  "pic": {
                    "normal": "https://img.example.com/normal.jpg",
                    "large": "https://img.example.com/large.jpg"
                  },
                  "card_subtitle": "2026 / 中国大陆 / 真人秀 / 赵文海 / 李维嘉",
                  "rating": {"value": 8.7},
                  "year": "2026",
                  "comment": "一组朋友重新出发的旅行故事。"
                }
              ]
            }
            """.trimIndent()
        )

        val item = DoubanHomeParser.items(root, "综艺").single()
        assertEquals(37100984L, item.vod_id)
        assertEquals("后会友期", item.vod_name)
        assertEquals("https://img.example.com/normal.jpg", item.vod_pic)
        assertEquals("https://img.example.com/land.jpg", item.vod_pic_land)
        assertEquals("2026 / 中国大陆 / 真人秀 / 赵文海 / 李维嘉", item.vod_subtitle)
        assertEquals("8.7", item.vod_rating)
        assertEquals("真人秀", item.vod_genre)
        assertEquals("", item.vod_badge)
        assertEquals("2026", item.vod_year)
        assertEquals("综艺", item.type_name)
        assertEquals("一组朋友重新出发的旅行故事。", item.vod_content)
        assertEquals(DoubanHomeParser.SOURCE_KEY, item._source)
        assertNull(item.vod_remarks)
        assertNull(item.vod_play_url)
    }

    @Test
    fun recommend_uses_large_as_landscape_and_episodes_as_remarks() {
        val root = JsonX.parseObject(
            """
            {
              "items": [
                {
                  "id": "35235320",
                  "title": "两京十五日",
                  "pic": {
                    "normal": "https://img.example.com/n.jpg",
                    "large": "https://img.example.com/l.jpg"
                  },
                  "card_subtitle": "2026 / 中国大陆 / 剧情 古装 / 张黎 / 成毅",
                  "rating": {"value": 0},
                  "episodes_info": "26集全",
                  "comment": {"comment": "对象形态的短评", "user": "x"}
                }
              ]
            }
            """.trimIndent()
        )

        val item = DoubanHomeParser.items(root, "电视剧").single()
        assertEquals("https://img.example.com/n.jpg", item.vod_pic)
        assertEquals("https://img.example.com/l.jpg", item.vod_pic_land)
        assertEquals("26集全", item.vod_remarks)
        assertEquals("", item.vod_rating)
        assertEquals("剧情", item.vod_genre)
        assertNull(item.vod_content, "对象型 comment 不能当简介")
    }

    @Test
    fun missing_fields_degrade_without_throwing() {
        val root = JsonX.parseObject("""{"items":[{"id":"1","title":"只有标题"}]}""")
        val item = DoubanHomeParser.items(root).single()
        assertEquals(1L, item.vod_id)
        assertEquals("只有标题", item.vod_name)
        assertEquals("", item.vod_pic)
        assertEquals("", item.vod_pic_land)
        assertEquals("", item.vod_subtitle)
        assertEquals("", item.vod_rating)
        assertEquals("", item.vod_genre)
        assertEquals("", item.vod_badge)
        assertNull(item.vod_remarks)
        assertNull(item.vod_year)
        assertNull(item.vod_content)
        assertNull(item.type_name)
    }

    @Test
    fun collection_type_is_localized() {
        val root = JsonX.parseObject("""{"items":[{"id":"1","title":"欢迎来龙餐馆","type":"movie"}]}""")
        val item = DoubanHomeParser.items(root).single()
        assertEquals("电影", item.type_name)
    }

    @Test
    fun collection_rank_becomes_hot_badge_when_episodes_are_missing() {
        val root = JsonX.parseObject("""{"items":[{"id":"1","title":"两京十五日","rank":2,"rating":{"value":0}}]}""")
        val item = DoubanHomeParser.items(root).single()
        assertEquals("热播", item.vod_remarks)
    }

    @Test
    fun collection_rating_wins_badge_over_rank() {
        val root = JsonX.parseObject("""{"items":[{"id":"1","title":"泥面人","rank":1,"rating":{"value":7.9}}]}""")
        val item = DoubanHomeParser.items(root).single()
        assertNull(item.vod_remarks)
        assertEquals("7.9", item.vod_rating)
    }

    @Test
    fun recent_playable_date_becomes_new_arrival_badge() {
        val root = JsonX.parseObject(
            """
            {"items":[
              {"id":"1","title":"欢迎来龙餐馆","playable_date_info":"2天前上架"},
              {"id":"2","title":"旧片","playable_date_info":"10天前上架"}
            ]}
            """.trimIndent()
        )
        val items = DoubanHomeParser.items(root)
        assertEquals("新上架", items[0].vod_badge)
        assertEquals("", items[1].vod_badge)
    }

    @Test
    fun empty_and_error_bodies_return_empty_list() {
        assertTrue(DoubanHomeParser.items(JsonX.parseObject("""{"items":[]}""")).isEmpty())
        assertTrue(DoubanHomeParser.items(JsonX.parseObject("""{"code":997,"msg":"bad"}""")).isEmpty())
        assertTrue(DoubanHomeParser.items(null).isEmpty())
    }
}
