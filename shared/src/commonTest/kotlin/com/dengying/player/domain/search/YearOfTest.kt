package com.dengying.player.domain.search

import com.dengying.player.core.VideoItem
import kotlin.test.Test
import kotlin.test.assertEquals

class YearOfTest {
    @Test
    fun `yearOf prefers explicit year`() {
        assertEquals(2026, TitleKey.yearOf(VideoItem(vod_year = "2026")))
    }

    @Test
    fun `yearOf falls back to card subtitle`() {
        assertEquals(2026, TitleKey.yearOf(VideoItem(vod_subtitle = "2026 / 美国 / 科幻")))
    }

    @Test
    fun `yearOf returns zero when year is absent`() {
        assertEquals(0, TitleKey.yearOf(VideoItem()))
    }
}
