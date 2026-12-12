package com.dengying.player.domain.page

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

/** 列表分批加载与「首批即渲染」纯函数判据的单元测试，覆盖首屏门槛与并发调度边界。 */
class ListBatchTest {

    @Test
    fun `空结果不上屏`() {
        assertFalse(ListBatch.shouldEmitFirstBatch(mergedCount = 0, alreadyEmitted = false))
    }

    @Test
    fun `未达门槛不上屏`() {
        assertFalse(
            ListBatch.shouldEmitFirstBatch(
                mergedCount = ListBatch.FIRST_BATCH_MIN - 1,
                alreadyEmitted = false,
            )
        )
    }

    @Test
    fun `刚好达门槛就上屏`() {
        assertTrue(
            ListBatch.shouldEmitFirstBatch(
                mergedCount = ListBatch.FIRST_BATCH_MIN,
                alreadyEmitted = false,
            )
        )
    }

    @Test
    fun `已上屏过就不再重复上屏`() {
        assertFalse(
            ListBatch.shouldEmitFirstBatch(
                mergedCount = ListBatch.FULL_BATCH_TARGET,
                alreadyEmitted = true,
            )
        )
    }

    @Test
    fun `凑满目标条数就停`() {
        assertTrue(ListBatch.shouldStop(mergedCount = ListBatch.FULL_BATCH_TARGET, remainingTasks = 99))
    }

    @Test
    fun `任务拉完就停`() {
        assertTrue(ListBatch.shouldStop(mergedCount = 3, remainingTasks = 0))
    }

    @Test
    fun `还有任务且未满时继续`() {
        assertFalse(ListBatch.shouldStop(mergedCount = 3, remainingTasks = 5))
    }

    @Test
    fun `首批并发是闸门的一半`() {
        assertEquals(3, ListBatch.concurrencyFor(firstEmitted = false, gateLimit = 6))
    }

    @Test
    fun `闸门很小时首批仍有下限 2`() {
        assertEquals(2, ListBatch.concurrencyFor(firstEmitted = false, gateLimit = 2))
    }

    @Test
    fun `闸门很大时首批封顶 4`() {
        assertEquals(4, ListBatch.concurrencyFor(firstEmitted = false, gateLimit = 20))
    }

    @Test
    fun `首批上屏后回落到 2`() {
        assertEquals(2, ListBatch.concurrencyFor(firstEmitted = true, gateLimit = 6))
        assertEquals(2, ListBatch.concurrencyFor(firstEmitted = true, gateLimit = 20))
    }

    @Test
    fun `非法闸门值不会算出 0 并发`() {
        assertEquals(2, ListBatch.concurrencyFor(firstEmitted = false, gateLimit = 0))
        assertEquals(2, ListBatch.concurrencyFor(firstEmitted = true, gateLimit = -1))
    }

    @Test
    fun `没有剩余任务时窗口为 0`() {
        assertEquals(0, ListBatch.windowFor(firstEmitted = false, gateLimit = 6, remaining = 0))
        assertEquals(0, ListBatch.windowFor(firstEmitted = false, gateLimit = 6, remaining = -3))
    }

    @Test
    fun `剩余任务少于窗口时按剩余数开`() {
        assertEquals(1, ListBatch.windowFor(firstEmitted = false, gateLimit = 6, remaining = 1))
        assertEquals(2, ListBatch.windowFor(firstEmitted = false, gateLimit = 6, remaining = 2))
    }

    @Test
    fun `剩余任务充足时窗口等于并发上限`() {
        assertEquals(
            ListBatch.concurrencyFor(firstEmitted = false, gateLimit = 6),
            ListBatch.windowFor(firstEmitted = false, gateLimit = 6, remaining = 100),
        )
    }

    @Test
    fun `首批上屏后窗口随之回落`() {
        assertEquals(3, ListBatch.windowFor(firstEmitted = false, gateLimit = 6, remaining = 100))
        assertEquals(2, ListBatch.windowFor(firstEmitted = true, gateLimit = 6, remaining = 100))
    }

    @Test
    fun `窗口永不为负`() {
        for (gate in listOf(0, 1, 2, 6, 20)) {
            for (remaining in listOf(0, 1, 3, 50)) {
                for (emitted in listOf(false, true)) {
                    val w = ListBatch.windowFor(emitted, gate, remaining)
                    assertTrue(w >= 0, "gate=$gate remaining=$remaining emitted=$emitted → $w")
                }
            }
        }
    }

}
