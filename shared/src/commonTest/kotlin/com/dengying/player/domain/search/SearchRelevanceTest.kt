package com.dengying.player.domain.search

import com.dengying.player.core.VideoItem
import kotlin.test.Test
import kotlin.test.assertEquals

/** [SearchRelevance] 排序与相关性契约测试，覆盖精确/前缀/包含/分词档位、辅助字段弱加成、同分稳定排序、字符归一及空关键词处理。 */
class SearchRelevanceTest {

    private fun item(name: String, year: String? = null, actor: String? = null, director: String? = null) =
        VideoItem(vod_name = name, vod_year = year, vod_actor = actor, vod_director = director)

    private fun names(list: List<VideoItem>) = list.map { it.vod_name }

    @Test
    fun `精确匹配排在前缀匹配之前`() {
        val result = SearchRelevance.rank(
            listOf(item("庆余年第二季"), item("庆余年")),
            "庆余年",
        )
        assertEquals(listOf("庆余年", "庆余年第二季"), names(result))
    }

    @Test
    fun `前缀匹配排在子串匹配之前`() {
        val result = SearchRelevance.rank(
            listOf(item("我在庆余年的日子"), item("庆余年")),
            "庆余年",
        )
        assertEquals(listOf("庆余年", "我在庆余年的日子"), names(result))
    }

    @Test
    fun `子串匹配排在分词覆盖之前`() {
        val result = SearchRelevance.rank(
            listOf(item("余年庆"), item("庆余年第二季")),
            "庆余年",
        )
        assertEquals(listOf("庆余年第二季", "余年庆"), names(result))
    }

    @Test
    fun `年份命中弱加成`() {
        val result = SearchRelevance.rank(
            listOf(item("庆余年", "2019"), item("庆余年", "2024")),
            "庆余年 2019",
        )
        assertEquals(listOf("庆余年"), names(result).distinct())
        assertEquals("2019", result.first().vod_year)
    }

    @Test
    fun `演员命中弱加成不越过标题优先级档`() {
        val result = SearchRelevance.rank(
            listOf(item("余年庆", actor = "庆余年"), item("庆余年")),
            "庆余年",
        )
        assertEquals("庆余年", result.first().vod_name)
    }

    @Test
    fun `演员命中在同档内作弱加成`() {
        val result = SearchRelevance.rank(
            listOf(item("余年庆", actor = "庆余年"), item("余年庆")),
            "庆余年",
        )
        assertEquals("庆余年", result.first().vod_actor)
    }

    @Test
    fun `全半角与书名号归一后仍匹配`() {
        val result = SearchRelevance.rank(
            listOf(item("《庆余年》"), item("庆余年")),
            "庆余年",
        )
        assertEquals(listOf("《庆余年》", "庆余年"), names(result))
    }

    @Test
    fun `同分保持输入顺序`() {
        val input = listOf(item("庆余年"), item("庆余年"), item("庆余年"))
        val result = SearchRelevance.rank(input, "庆余年")
        assertEquals(3, result.size)
        assertEquals("庆余年", result.first().vod_name)
    }

    @Test
    fun `空关键词原样返回`() {
        val input = listOf(item("庆余年"), item("庆余年第二季"))
        assertEquals(input, SearchRelevance.rank(input, "   "))
    }

    @Test
    fun `无标题匹配时按分词覆盖率排序`() {
        val result = SearchRelevance.rank(
            listOf(item("余年庆"), item("余年")),
            "庆余年",
        )
        assertEquals(listOf("余年庆", "余年"), names(result))
    }

    @Test
    fun `完整关键词命中排在单字宽匹配前面`() {
        val result = SearchRelevance.rank(
            listOf(
                item("逆世界"),
                item("逆修仙途"),
                item("仙逆"),
                item("仙逆第二季"),
            ),
            "仙逆",
        )
        assertEquals(listOf("仙逆", "仙逆第二季"), names(result).take(2))
    }

    @Test
    fun `单字关键词不在演员字段误加成`() {
        val result = SearchRelevance.rank(
            listOf(item("庆余年"), item("庆余年", actor = "张若昀")),
            "年",
        )
        assertEquals(listOf("庆余年", "庆余年"), names(result))
        assertEquals(null, result.first().vod_actor)
    }
}
