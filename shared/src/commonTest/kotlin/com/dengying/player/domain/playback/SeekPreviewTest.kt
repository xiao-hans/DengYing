package com.dengying.player.domain.playback

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

/** 滑动 seek 预览的契约测试，验证滑动距离与时长映射、以手势起点为基准计算差值及 seek 落地前忽略引擎位置。 */
class SeekPreviewTest {

    private val total = 6_000_000L

    @Test
    fun `滑过一个屏幕宽度走完整片`() {
        assertEquals(total, SeekPreview.targetOf(fromMs = 0, deltaX = 1000f, viewWidth = 1000f, totalMs = total))
    }

    @Test
    fun `半个屏幕宽度走一半`() {
        assertEquals(
            total / 2,
            SeekPreview.targetOf(fromMs = 0, deltaX = 500f, viewWidth = 1000f, totalMs = total),
        )
    }

    @Test
    fun `向左滑回退但不越过片头`() {
        assertEquals(
            0L,
            SeekPreview.targetOf(fromMs = 30_000, deltaX = -1000f, viewWidth = 1000f, totalMs = total),
        )
        assertEquals(
            0L,
            SeekPreview.targetOf(fromMs = 3_000_000, deltaX = -500f, viewWidth = 1000f, totalMs = total),
        )
    }

    @Test
    fun `向右滑不越过片尾`() {
        assertEquals(
            total,
            SeekPreview.targetOf(fromMs = total - 10_000, deltaX = 800f, viewWidth = 1000f, totalMs = total),
        )
    }

    @Test
    fun `时长或宽度未知时保持起点不崩`() {
        assertEquals(12_345L, SeekPreview.targetOf(12_345L, 400f, 1000f, totalMs = 0))
        assertEquals(12_345L, SeekPreview.targetOf(12_345L, 400f, 1000f, totalMs = -1))
        assertEquals(9_000L, SeekPreview.targetOf(9_000L, 400f, viewWidth = 0f, totalMs = total))
    }

    @Test
    fun `差额文案带符号且省略不足一秒`() {
        assertEquals(SeekPreview.deltaLabel(60_000, 140_000), "+1:20")
        assertEquals(SeekPreview.deltaLabel(140_000, 105_000), "-0:35")
        assertEquals(SeekPreview.deltaLabel(60_000, 60_400), "")
        assertEquals(SeekPreview.deltaLabel(60_000, 70_500), "+0:10")
    }

    @Test
    fun `零位移时方向归快进，与空差值不矛盾`() {
        assertTrue(SeekPreview.isForward(fromMs = 60_000, targetMs = 60_000))
        assertEquals(SeekPreview.deltaLabel(60_000, 60_000), "")
    }

    /** 验证拖动时间差值以手势起点为基准计算，静止按压时不随当前播放进度推进而变化。 */
    @Test
    fun `手指不动时差值不随播放进度缩水`() {
        val from = 60_000L
        val target = 140_000L
        val curTime = 90_000L
        assertEquals(SeekPreview.deltaLabel(from, target), "+1:20")
        assertEquals(SeekPreview.deltaLabel(curTime, target), "+0:50")
    }

    @Test
    fun `seek 落地前不采信引擎位置`() {
        val target = 3_000_000L
        assertFalse(SeekPreview.shouldAdoptEnginePosition(2_940_000, target))
        assertTrue(SeekPreview.shouldAdoptEnginePosition(3_000_400, target))
        assertTrue(SeekPreview.shouldAdoptEnginePosition(2_999_000, target))
        assertTrue(SeekPreview.shouldAdoptEnginePosition(123_456, pendingTargetMs = 0))
    }
}
