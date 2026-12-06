package com.dengying.player.ui.pages

import com.dengying.player.core.HOME_HOT_TITLE
import com.dengying.player.core.HomeSection
import com.dengying.player.core.VideoItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeFeedLayoutTest {

    @Test
    fun hotSectionBecomesHeroAndGridWhileRailsStaySeparate() {
        val hot = videos(1, 12)
        val rails = listOf(
            HomeSection("电影推荐", videos(2, 6)),
            HomeSection("电视剧推荐", videos(3, 6)),
        )

        val layout = buildHomeFeedLayout(listOf(HomeSection(HOME_HOT_TITLE, hot)) + rails)

        assertEquals(hot.take(6), layout.hero)
        assertEquals(hot.drop(6), layout.grid)
        assertEquals(rails, layout.rails)
    }

    @Test
    fun sectionWithoutHotTitleFallsBackToFirstSection() {
        val first = HomeSection("电影推荐", videos(1, 5))
        val layout = buildHomeFeedLayout(listOf(first, HomeSection("电视剧推荐", videos(2, 5))))

        assertEquals(5, layout.hero.size)
        assertEquals(0, layout.grid.size)
        assertEquals(listOf(HomeSection("电视剧推荐", videos(2, 5))), layout.rails)
    }

    @Test
    fun emptySectionsProduceEmptyLayout() {
        val layout = buildHomeFeedLayout(emptyList())
        assertTrue(layout.hero.isEmpty())
        assertTrue(layout.grid.isEmpty())
        assertTrue(layout.rails.isEmpty())
    }

    @Test
    fun wideSplitNeedsBothHeroAndGrid() {
        assertTrue(canSplitHeroGrid(heroWithGrid = true, heroCount = 6, gridCount = 9))
        assertFalse(canSplitHeroGrid(heroWithGrid = false, heroCount = 6, gridCount = 9))
        assertFalse(canSplitHeroGrid(heroWithGrid = true, heroCount = 0, gridCount = 9))
        assertFalse(canSplitHeroGrid(heroWithGrid = true, heroCount = 6, gridCount = 0))
    }

    @Test
    fun posterBadgeFallsBackToRatingWhenSourceRemarksAreMissing() {
        val item = VideoItem(vod_name = "可能的爱", vod_rating = "8.6")
        assertEquals("豆瓣 8.6", posterBadge(item))
        assertEquals("26集全", posterBadge(item.copy(vod_remarks = "26集全")))
        assertEquals("", posterBadge(item.copy(vod_rating = "")))
    }

    @Test
    fun posterShowsGenreAndStacksNewArrivalAboveStatus() {
        val item = VideoItem(
            vod_name = "欢迎来龙餐馆",
            vod_genre = "剧情",
            vod_badge = "新上架",
            vod_rating = "8.7",
        )
        assertEquals("剧情", posterTypeBadge(item))
        assertEquals(listOf("新上架", "豆瓣 8.7"), posterStatusBadges(item))
        assertEquals(
            listOf("新上架", "26集全"),
            posterStatusBadges(item.copy(vod_rating = "", vod_remarks = "26集全")),
        )
    }

    private fun videos(source: Int, count: Int): List<VideoItem> = (1..count).map { i ->
        VideoItem(
            vod_id = source * 100L + i,
            vod_name = "片$source-$i",
            vod_pic = "https://img/$source/$i.jpg",
            _source = "src$source",
        )
    }
}
