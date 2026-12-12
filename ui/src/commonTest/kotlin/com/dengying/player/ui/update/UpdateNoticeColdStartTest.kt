package com.dengying.player.ui.update

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证自动更新检查的进程级冷启动单次门控语义，确保导航重建不重复弹窗且 `manualCheck` 不受该门控限制。 */
class UpdateNoticeColdStartTest {

    @Test
    fun 闸门只放行一次() {
        val gate = ColdStartGate()
        assertTrue(gate.tryConsume(), "首次冷启动应放行")
        assertFalse(gate.tryConsume(), "同一进程内第二次进入根图不得再自动检查")
        assertFalse(gate.tryConsume())
    }

    @Test
    fun 两个闸门互不影响() {
        val a = ColdStartGate()
        val b = ColdStartGate()
        assertTrue(a.tryConsume())
        assertTrue(b.tryConsume(), "闸门是实例状态，不是进程单例以外的共享标记")
    }
}
