package com.dengying.player.domain.search

import com.dengying.player.core.DiscoverFeed
import com.dengying.player.core.DiscoverItem
import com.dengying.player.core.DiscoverKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 发现页展示规则的契约测试，验证联想词过滤与榜单缺图兜底等纯数据变换逻辑。 */
class DiscoverRulesTest {

    private fun item(
        title: String,
        pic: String = "",
        entity: Boolean = true,
        kind: DiscoverKind = DiscoverKind.IqiyiSuggest,
    ) = DiscoverItem(title = title, pic = pic, kind = kind, isEntity = entity)

    private fun feed(vararg items: DiscoverItem, kind: DiscoverKind = DiscoverKind.IqiyiSuggest) =
        DiscoverFeed(kind = kind, items = items.toList())

    @Test
    fun `联想区丢弃纯联想词`() {
        val f = feed(
            item("实体片", entity = true),
            item("联想词", entity = false),
        )
        val out = DiscoverRules.suggestItems(f)
        assertEquals(listOf("实体片"), out.map { it.title })
    }

    @Test
    fun `联想区保留全部实体条目且保序`() {
        val f = feed(item("A"), item("B"), item("C"))
        assertEquals(listOf("A", "B", "C"), DiscoverRules.suggestItems(f).map { it.title })
    }

    @Test
    fun `联想区不因缺封面而丢弃`() {
        val f = feed(item("无图", pic = ""))
        assertEquals(1, DiscoverRules.suggestItems(f).size)
    }

    @Test
    fun `联想区对 null 与无条目返回空`() {
        assertTrue(DiscoverRules.suggestItems(null).isEmpty())
        assertTrue(DiscoverRules.suggestItems(feed()).isEmpty())
    }

    @Test
    fun `豆瓣条目恒为实体故全部保留`() {
        val f = feed(
            item("豆瓣片1", pic = "http://x/1.jpg", kind = DiscoverKind.DoubanAnime),
            item("豆瓣片2", pic = "http://x/2.jpg", kind = DiscoverKind.DoubanAnime),
        )
        assertEquals(2, DiscoverRules.suggestItems(f).size)
    }

    @Test
    fun `榜位丢弃无封面条目`() {
        val f = feed(
            item("有图", pic = "http://x/a.jpg"),
            item("无图", pic = ""),
        )
        assertEquals(listOf("有图"), DiscoverRules.rankingItems(f).map { it.title })
    }

    @Test
    fun `榜位同时丢弃非实体条目`() {
        val f = feed(
            item("有图实体", pic = "http://x/a.jpg", entity = true),
            item("有图联想词", pic = "http://x/b.jpg", entity = false),
            item("无图实体", pic = "", entity = true),
        )
        assertEquals(listOf("有图实体"), DiscoverRules.rankingItems(f).map { it.title })
    }

    @Test
    fun `榜位对 null 返回空`() {
        assertTrue(DiscoverRules.rankingItems(null).isEmpty())
    }

    @Test
    fun `两条规则对封面要求不同这不合并成一个函数__suggest 留图 ranking 要图`() {
        val f = feed(item("无图", pic = ""))
        assertEquals(1, DiscoverRules.suggestItems(f).size)
        assertEquals(0, DiscoverRules.rankingItems(f).size)
    }
}
