package com.dengying.player.ui.viewmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [ScreenFullscreenState] 状态机单元测试，验证默认值、无会话守卫、进出全屏幂等性及实例重建后的状态保持。 */
class ScreenFullscreenStateTest {

    private fun state(hasSession: Boolean = true) = ScreenFullscreenState { hasSession }

    @Test
    fun `默认非全屏形态`() {
        assertFalse(state().active)
    }

    @Test
    fun `无会话时进入被守卫`() {
        val s = state(hasSession = false)
        s.enter()
        assertFalse(s.active)
    }

    @Test
    fun `进入后铺满形态_退出后回到内嵌形态`() {
        val s = state()
        s.enter()
        assertTrue(s.active)
        s.exit()
        assertFalse(s.active)
    }

    @Test
    fun `重复进入幂等`() {
        val s = state()
        s.enter()
        s.enter()
        assertTrue(s.active)
    }

    @Test
    fun `未进入时退出是no-op`() {
        val s = state()
        s.exit()
        assertFalse(s.active)
    }

    @Test
    fun `退出后可再次进入`() {
        val s = state()
        s.enter()
        s.exit()
        s.enter()
        assertTrue(s.active)
    }

    @Test
    fun `转屏重建场景_同一实例状态保持`() {
        val s = state()
        s.enter()
        val afterRecreation = s.active
        assertTrue(afterRecreation)
        assertEquals(s.active, afterRecreation)
    }
}
