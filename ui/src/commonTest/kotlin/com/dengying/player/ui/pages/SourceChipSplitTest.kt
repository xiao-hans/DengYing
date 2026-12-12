package com.dengying.player.ui.pages

import kotlin.test.Test
import kotlin.test.assertEquals

/** 验证详情页播放源列表的折叠规则：默认最多展示 20 个候选源（当前源以选中态原位展示），超出部分收拢至更多菜单。 */
class SourceChipSplitTest {

    @Test
    fun `候选不足上限时全部铺出`() {
        assertEquals(0 to 0, splitSourceChips(0))
        assertEquals(6 to 0, splitSourceChips(6))
        assertEquals(20 to 0, splitSourceChips(20))
    }

    @Test
    fun `超过上限时余下的收进更多`() {
        assertEquals(20 to 0, splitSourceChips(20))
        assertEquals(20 to 1, splitSourceChips(21))
        assertEquals(20 to 80, splitSourceChips(100))
    }

    @Test
    fun `上限可注入且退化时不出负数`() {
        assertEquals(3 to 0, splitSourceChips(3, max = 3))
        assertEquals(1 to 2, splitSourceChips(3, max = 1))
        assertEquals(0 to 3, splitSourceChips(3, max = 0))
    }
}
