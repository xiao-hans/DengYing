package com.dengying.player.domain.page

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 校验按请求分组取消并发闸门排队者时，不会误取消下载、详情等其他业务等待者（BUG-14）。 */
class ConcurrencyGateGroupCancelTest {

    private suspend fun awaitTrue(ms: Long = 2000, cond: suspend () -> Boolean): Boolean =
        withTimeoutOrNull(ms) {
            while (!cond()) yield()
            true
        } ?: false

    @Test
    fun cancelQueuedByGroupLeavesUnrelatedForegroundAndBackgroundWaitersAlive() = runBlocking {
        val gate = ConcurrencyGate(limit = 2, reservedForForeground = 1)
        assertTrue(gate.acquire(background = true))
        assertTrue(gate.acquire(background = false))

        val searchWaiter = async(start = CoroutineStart.UNDISPATCHED) {
            gate.acquire(background = false, group = "search:1")
        }
        val detailWaiter = async(start = CoroutineStart.UNDISPATCHED) {
            gate.acquire(background = false, group = "detail:1")
        }
        val downloadWaiter = async(start = CoroutineStart.UNDISPATCHED) {
            gate.acquire(background = true, group = null)
        }
        assertTrue(awaitTrue { gate.pendingCount() == 3 })

        val dropped = gate.cancelQueued(group = "search:1")

        assertEquals(1, dropped, "只应取消属于 search:1 分组的 1 个排队者")
        assertEquals(false, withTimeoutOrNull(500) { searchWaiter.await() })
        assertEquals(2, gate.pendingCount(), "详情与下载排队者必须保留在队列中")

        gate.release(background = false)
        assertEquals(true, withTimeoutOrNull(500) { detailWaiter.await() }, "详情等待者应正常拿到空位")

        gate.release(background = true)
        assertEquals(true, withTimeoutOrNull(500) { downloadWaiter.await() }, "后台下载等待者应正常拿到空位")

        gate.resetForTest()
    }
}
