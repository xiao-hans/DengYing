package com.dengying.player.domain.playback

import kotlin.test.assertEquals
import kotlin.test.Test

/** 全屏手势方向仲裁的契约测试，确保斜向、等量、分区及边界手势每次仅触发单一交互模式。 */
class GestureRulesTest {

    private val w = 1000f

    @Test
    fun `位移未越阈值时不判定`() {
        assertEquals(
            GestureRules.Action.Undecided,
            GestureRules.decide(totalX = 5f, totalY = 3f, startX = 100f, viewWidth = w, brightnessAvailable = true),
        )
        assertEquals(
            GestureRules.Action.Undecided,
            GestureRules.decide(totalX = 20f, totalY = 0f, startX = 100f, viewWidth = w, brightnessAvailable = true),
        )
    }

    @Test
    fun `横向主导判 seek`() {
        assertEquals(
            GestureRules.Action.Seek,
            GestureRules.decide(totalX = 60f, totalY = 25f, startX = 100f, viewWidth = w, brightnessAvailable = true),
        )
    }

    @Test
    fun `横向与竖向等量时归 seek`() {
        assertEquals(
            GestureRules.Action.Seek,
            GestureRules.decide(totalX = 80f, totalY = 80f, startX = 100f, viewWidth = w, brightnessAvailable = true),
        )
    }

    @Test
    fun `竖向主导且起点在左半屏判亮度`() {
        assertEquals(
            GestureRules.Action.Brightness,
            GestureRules.decide(totalX = 10f, totalY = 90f, startX = 499f, viewWidth = w, brightnessAvailable = true),
        )
    }

    @Test
    fun `竖向主导且起点在右半屏判音量`() {
        assertEquals(
            GestureRules.Action.Volume,
            GestureRules.decide(totalX = 10f, totalY = 90f, startX = 501f, viewWidth = w, brightnessAvailable = true),
        )
        assertEquals(
            GestureRules.Action.Volume,
            GestureRules.decide(totalX = 10f, totalY = 90f, startX = 501f, viewWidth = w, brightnessAvailable = false),
        )
    }

    @Test
    fun `左半屏但亮度不可调时作废而不是退回 seek`() {
        assertEquals(
            GestureRules.Action.Discard,
            GestureRules.decide(totalX = 10f, totalY = 90f, startX = 100f, viewWidth = w, brightnessAvailable = false),
        )
    }

    @Test
    fun `半屏边界按左半屏处理`() {
        assertEquals(
            GestureRules.Action.Brightness,
            GestureRules.decide(totalX = 0f, totalY = 90f, startX = w / 2f, viewWidth = w, brightnessAvailable = true),
        )
    }

    @Test
    fun `画面宽度未知时分区退化但不崩溃`() {
        assertEquals(
            GestureRules.Action.Volume,
            GestureRules.decide(totalX = 0f, totalY = 90f, startX = 10f, viewWidth = 0f, brightnessAvailable = true),
        )
    }

    @Test
    fun `竖向反向位移不影响分区判定`() {
        assertEquals(
            GestureRules.Action.Brightness,
            GestureRules.decide(totalX = 0f, totalY = -90f, startX = 100f, viewWidth = w, brightnessAvailable = true),
        )
        assertEquals(
            GestureRules.Action.Volume,
            GestureRules.decide(totalX = 0f, totalY = -90f, startX = 900f, viewWidth = w, brightnessAvailable = true),
        )
    }

    @Test
    fun `任何输入都只返回一个动作`() {
        val actions = GestureRules.Action.values().toSet()
        for (x in listOf(-200f, -30f, 0f, 30f, 200f)) {
            for (y in listOf(-200f, -30f, 0f, 30f, 200f)) {
                for (sx in listOf(0f, 250f, 500f, 750f, 1000f)) {
                    for (avail in listOf(true, false)) {
                        val a = GestureRules.decide(x, y, sx, w, avail)
                        assertEquals(true, a in actions, "返回值必须在枚举内")
                    }
                }
            }
        }
    }
}
