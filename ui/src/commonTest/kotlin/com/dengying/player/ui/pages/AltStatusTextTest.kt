package com.dengying.player.ui.pages

import com.dengying.player.ui.viewmodel.AltItem
import kotlin.test.Test
import kotlin.test.assertEquals

class AltStatusTextTest {
    @Test
    fun searchingWithoutAlternativesShowsSearching() {
        assertEquals("查找中…", altStatusText(emptyList(), "cur", complete = false))
        assertEquals(
            "查找中…",
            altStatusText(listOf(alt("cur")), "cur", complete = false),
        )
    }

    @Test
    fun searchingWithAlternativesShowsCountAndContinues() {
        assertEquals(
            "已找到 2 个 · 继续查找…",
            altStatusText(listOf(alt("cur"), alt("a"), alt("b")), "cur", complete = false),
        )
    }

    @Test
    fun completedWithoutAlternativesShowsEmpty() {
        assertEquals("暂无其他源", altStatusText(listOf(alt("cur")), "cur", complete = true))
        assertEquals("暂无其他源", altStatusText(emptyList(), "cur", complete = true))
    }

    @Test
    fun completedWithAlternativesShowsFinalCount() {
        assertEquals(
            "另有 2 个",
            altStatusText(listOf(alt("cur"), alt("a"), alt("b")), "cur", complete = true),
        )
    }

    private fun alt(key: String) =
        AltItem(sourceKey = key, sourceName = key, vodId = key.hashCode().toLong(), vodName = "片名")
}
